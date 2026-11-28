#!/usr/bin/env python3
"""Score phone playback traces: how often Spotify drops, stops and needs a tap.

Reads the Android playback trace (Settings -> Advanced -> Playback log, `playback-trace*.log`)
and prints numbers to compare one build or one trip with another:

  - Spotify listening time, starts that played or failed, failed starts and start latency
  - access point (AP) drop episodes, per listening hour and by network
  - audible stops: playback leaving PLAYING mid-song (after at least 2 s of sound, for at least
    1 s) with no user action or track change just before it, split into recovered by itself,
    needed a tap, and never recovered
  - skip cascades (three or more failure skips in a row) and held starts (paused, kept)
  - lost sign-ins and AP login refusals

Overlapping exports are fine: identical lines are counted once.

  scripts/trace-score.py                       # every ~/playback-trace*.log
  scripts/trace-score.py --since 2026-11-28 ~/playback-trace*.log
  scripts/trace-score.py --by day --json FILES
"""
from __future__ import annotations

import argparse
import glob
import json
import os
import re
import sys
from dataclasses import dataclass, field
from datetime import datetime, timedelta

LINE = re.compile(r"^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) \[(\w+)\] (.*)$")
ENGINE_PLAY = re.compile(r"^engine\.play .* via (\w+) gen=(\d+)")
ENGINE_STATE = re.compile(r"^engine -> (\w+) gen=(\d+) \(session gen=(\d+)")
DROP = re.compile(r"^AP connection dropped on (.+?);")
NETWORK = re.compile(r"(?:^playTrack \S+ on |^default network changed to )(.+?)(?:;| \(|$)")
REFUSED = re.compile(r"^AP refused the login: (\w+)")

# Something the listener did, or the queue moving on: a state change right after one is expected.
EXPECTED_BEFORE = (
    "pauseTransport", "togglePlayPause", "playTransport", "skipToNext", "skipToPrevious", "seekTo",
    "playQueueIndex", "natural completion", "advanceAfterTerminalFailure", "startCurrent", "stop(",
)
USER_PLAY = ("togglePlayPause", "playTransport", "skipToNext", "skipToPrevious", "playQueueIndex")
EXPECTED_WINDOW = timedelta(seconds=3)
DROP_EPISODE_GAP = timedelta(seconds=60)
CASCADE_GAP = timedelta(seconds=30)
CASCADE_MIN = 3
# A trace can go quiet while music plays (screen off, process killed); never count more than this per stretch.
MAX_PLAYING_STRETCH = timedelta(minutes=20)
UNRECOVERED_AFTER = timedelta(minutes=10)
# Start-up flaps (PLAYING and BUFFERING a few ms apart before any sound) are not stops.
MIN_PLAYED_BEFORE_STOP = timedelta(seconds=2)
MIN_STOP = timedelta(seconds=1)


def network_class(label: str | None) -> str:
    if not label:
        return "unknown"
    label = label.lower()
    if "vpn" in label:
        return "vpn"
    if "wifi" in label:
        return "wifi"
    if "cellular" in label:
        return "cellular"
    return "unknown"


@dataclass
class Bucket:
    listening: timedelta = timedelta()
    starts: int = 0
    failed_starts: int = 0
    start_latencies_s: list[float] = field(default_factory=list)
    drop_episodes: int = 0
    drop_episodes_while_playing: int = 0
    stops_recovered: int = 0
    stops_tapped: int = 0
    stops_unrecovered: int = 0
    stop_durations_s: list[float] = field(default_factory=list)
    cascades: int = 0
    longest_cascade: int = 0
    holds: int = 0
    sign_in_lost: int = 0
    refusals: dict[str, int] = field(default_factory=dict)

    @property
    def stops(self) -> int:
        return self.stops_recovered + self.stops_tapped + self.stops_unrecovered

    def summary(self) -> dict:
        hours = self.listening.total_seconds() / 3600
        per_hour = lambda n: round(n / hours, 2) if hours > 0 else None  # noqa: E731
        return {
            "listening_hours": round(hours, 2),
            "starts": self.starts,
            "failed_starts": self.failed_starts,
            "start_p50_s": percentile(self.start_latencies_s, 50),
            "start_p90_s": percentile(self.start_latencies_s, 90),
            "drop_episodes": self.drop_episodes,
            "drop_episodes_while_playing": self.drop_episodes_while_playing,
            "drop_episodes_per_listening_hour": per_hour(self.drop_episodes),
            "audible_stops": self.stops,
            "stops_recovered_alone": self.stops_recovered,
            "stops_needing_a_tap": self.stops_tapped,
            "stops_never_recovered": self.stops_unrecovered,
            "taps_per_listening_hour": per_hour(self.stops_tapped + self.stops_unrecovered),
            "stop_p50_s": percentile(self.stop_durations_s, 50),
            "stop_p90_s": percentile(self.stop_durations_s, 90),
            "skip_cascades": self.cascades,
            "longest_cascade": self.longest_cascade,
            "holds": self.holds,
            "sign_in_lost": self.sign_in_lost,
            "login_refusals": dict(sorted(self.refusals.items())),
        }


def percentile(values: list[float], pct: int) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    index = min(len(ordered) - 1, max(0, round(pct / 100 * (len(ordered) - 1))))
    return round(ordered[index], 1)


@dataclass
class Stop:
    started: datetime
    tapped: bool = False


class Scorer:
    def __init__(self, by: str | None):
        self.by = by
        self.total = Bucket()
        self.groups: dict[str, Bucket] = {}
        self.network: str | None = None
        self.spotify = False
        self.session_gen: int | None = None
        self.pending_start: tuple[int, datetime] | None = None
        self.playing_since: datetime | None = None
        self.playing_network: str | None = None
        self.last_expected: datetime | None = None
        self.stop: Stop | None = None
        self.last_drop: datetime | None = None
        self.last_sign_in: datetime | None = None
        self.cascade: list[datetime] = []
        self.log: list[tuple[datetime, str]] = []

    def buckets(self, at: datetime, network: str | None = None) -> list[Bucket]:
        if self.by is None:
            return [self.total]
        key = at.strftime("%Y-%m-%d") if self.by == "day" else network_class(network or self.network)
        return [self.total, self.groups.setdefault(key, Bucket())]

    def add(self, at: datetime, network: str | None = None, **counts) -> None:
        for bucket in self.buckets(at, network):
            for name, value in counts.items():
                if isinstance(value, float):
                    getattr(bucket, name).append(value)
                else:
                    setattr(bucket, name, getattr(bucket, name) + value)

    def end_playing(self, at: datetime) -> None:
        if self.playing_since is not None:
            stretch = min(at - self.playing_since, MAX_PLAYING_STRETCH)
            self.add(self.playing_since, self.playing_network, listening=stretch)
            self.playing_since = None

    def close_stop(self, at: datetime, recovered: bool) -> None:
        stop, self.stop = self.stop, None
        if stop is None:
            return
        if not recovered:
            self.add(stop.started, stops_unrecovered=1)
            self.log.append((stop.started, f"stop, never recovered ({network_class(self.network)})"))
            return
        if at - stop.started < MIN_STOP:
            return
        how = "after a tap" if stop.tapped else "by itself"
        self.log.append((stop.started, f"stop, back {how} in {(at - stop.started).total_seconds():.1f} s ({network_class(self.network)})"))
        self.add(stop.started, stop_durations_s=(at - stop.started).total_seconds())
        self.add(stop.started, **({"stops_tapped": 1} if stop.tapped else {"stops_recovered": 1}))

    def finish_cascade(self) -> None:
        if len(self.cascade) >= CASCADE_MIN:
            first = self.cascade[0]
            self.add(first, cascades=1)
            self.log.append((first, f"skip cascade of {len(self.cascade)}"))
            for bucket in self.buckets(first):
                bucket.longest_cascade = max(bucket.longest_cascade, len(self.cascade))
        self.cascade = []

    def feed(self, at: datetime, tag: str, message: str) -> None:
        if self.stop is not None and at - self.stop.started > UNRECOVERED_AFTER:
            self.close_stop(at, recovered=False)
        if self.cascade and at - self.cascade[-1] > CASCADE_GAP:
            self.finish_cascade()

        if tag == "Librespot":
            drop = DROP.match(message)
            if drop:
                self.network = drop.group(1)
                if self.last_drop is None or at - self.last_drop > DROP_EPISODE_GAP:
                    self.add(at, drop_episodes=1)
                    if self.playing_since is not None:
                        self.add(at, drop_episodes_while_playing=1)
                self.last_drop = at
                return
            network = NETWORK.match(message)
            if network:
                self.network = network.group(1)
            refused = REFUSED.match(message)
            if refused:
                for bucket in self.buckets(at):
                    bucket.refusals[refused.group(1)] = bucket.refusals.get(refused.group(1), 0) + 1
            return

        if tag == "Engine" and "needs a one-time librespot sign-in" in message:
            if self.last_sign_in is None or at - self.last_sign_in > DROP_EPISODE_GAP:
                self.add(at, sign_in_lost=1)
                self.log.append((at, "Spotify sign-in lost"))
            self.last_sign_in = at
            return

        if tag != "Session":
            return
        if message.startswith(EXPECTED_BEFORE):
            self.last_expected = at
            if self.stop is not None and message.startswith(USER_PLAY):
                self.stop.tapped = True
            if self.stop is not None and message.startswith("pauseTransport"):
                # The listener gave up on it; the stop ends here, still unrecovered.
                self.close_stop(at, recovered=False)
        if message.startswith("advanceAfterTerminalFailure"):
            self.cascade.append(at)
            if self.pending_start is not None:
                self.add(at, starts=1, failed_starts=1)
                self.pending_start = None
        if "pausing instead of skipping" in message:
            self.add(at, holds=1)
            if self.pending_start is not None:
                self.add(at, starts=1, failed_starts=1)
                self.pending_start = None

        play = ENGINE_PLAY.match(message)
        if play:
            self.end_playing(at)
            self.spotify = play.group(1) == "SPOTIFY"
            self.session_gen = int(play.group(2))
            self.last_expected = at
            if self.spotify:
                # Counted once it plays or fails, when its network is known; a start the listener skips is not counted.
                self.pending_start = (self.session_gen, at)
            else:
                self.pending_start = None
                if self.stop is not None:
                    self.close_stop(at, recovered=False)
            return

        state = ENGINE_STATE.match(message)
        if not state or state.group(2) != state.group(3):
            return
        status, gen = state.group(1), int(state.group(2))
        if status == "PLAYING":
            if not self.spotify:
                return
            if self.pending_start is not None and self.pending_start[0] == gen:
                self.add(at, starts=1, start_latencies_s=(at - self.pending_start[1]).total_seconds())
                self.pending_start = None
                self.finish_cascade()
            if self.stop is not None:
                self.close_stop(at, recovered=True)
            if self.playing_since is None:
                self.playing_since = at
                self.playing_network = self.network
            return
        played = at - self.playing_since if self.playing_since is not None else None
        self.end_playing(at)
        if status == "FAILED" and self.pending_start is not None and self.pending_start[0] == gen:
            return  # Counted when the session skips or holds.
        if played is None or played < MIN_PLAYED_BEFORE_STOP or not self.spotify or status == "ENDED":
            return
        expected = self.last_expected is not None and at - self.last_expected <= EXPECTED_WINDOW
        if not expected and self.stop is None:
            self.stop = Stop(started=at)

    def finish(self, at: datetime | None) -> None:
        if at is not None:
            self.end_playing(at)
        if self.stop is not None:
            self.close_stop(at or self.stop.started, recovered=False)
        self.finish_cascade()


def read_lines(paths: list[str], since: datetime | None, until: datetime | None) -> list[tuple[datetime, str, str]]:
    seen: set[str] = set()
    events = []
    for path in paths:
        with open(path, encoding="utf-8", errors="replace") as handle:
            for raw in handle:
                line = raw.rstrip("\n")
                match = LINE.match(line)
                if not match or line in seen:
                    continue
                seen.add(line)
                at = datetime.strptime(match.group(1), "%Y-%m-%d %H:%M:%S.%f")
                if (since and at < since) or (until and at >= until):
                    continue
                message = re.sub(r" \([\w-]+\)$", "", match.group(3))
                events.append((at, match.group(2), message))
    events.sort(key=lambda event: event[0])
    return events


def score(events, by: str | None) -> Scorer:
    scorer = Scorer(by)
    for at, tag, message in events:
        scorer.feed(at, tag, message)
    scorer.finish(events[-1][0] if events else None)
    return scorer


def parse_time(value: str) -> datetime:
    for layout in ("%Y-%m-%d %H:%M", "%Y-%m-%dT%H:%M", "%Y-%m-%d"):
        try:
            return datetime.strptime(value, layout)
        except ValueError:
            pass
    raise argparse.ArgumentTypeError(f"expected YYYY-MM-DD or 'YYYY-MM-DD HH:MM', got {value!r}")


def fmt(value) -> str:
    return "-" if value is None else str(value)


def print_text(paths, events, scorer: Scorer) -> None:
    span = f"{events[0][0]:%Y-%m-%d %H:%M} to {events[-1][0]:%Y-%m-%d %H:%M}" if events else "no events"
    t = scorer.total.summary()
    print(f"Phone trace score, {span} ({len(paths)} files, {len(events)} lines)")
    print()
    print(f"Spotify listening   {t['listening_hours']} h, {t['starts']} starts, {t['failed_starts']} failed, "
          f"start p50 {fmt(t['start_p50_s'])} s, p90 {fmt(t['start_p90_s'])} s")
    print(f"AP drop episodes    {t['drop_episodes']} ({fmt(t['drop_episodes_per_listening_hour'])} per listening hour, "
          f"{t['drop_episodes_while_playing']} while playing)")
    print(f"Audible stops       {t['audible_stops']}: {t['stops_recovered_alone']} recovered alone, "
          f"{t['stops_needing_a_tap']} needed a tap, {t['stops_never_recovered']} never recovered "
          f"(p50 {fmt(t['stop_p50_s'])} s, p90 {fmt(t['stop_p90_s'])} s)")
    print(f"Rescues per hour    {fmt(t['taps_per_listening_hour'])} (taps plus never recovered, per listening hour)")
    print(f"Skip cascades       {t['skip_cascades']} (longest {t['longest_cascade']} skips); held starts {t['holds']}")
    refusals = ", ".join(f"{code} x{n}" for code, n in t["login_refusals"].items()) or "none"
    print(f"Sign-in lost        {t['sign_in_lost']}; AP login refusals: {refusals}")
    if scorer.groups:
        print()
        header = f"{'by ' + scorer.by:<14}{'hours':>7}{'starts':>8}{'failed':>8}{'drops':>7}{'drops/h':>9}{'stops':>7}{'taps':>6}{'never':>7}{'rescue/h':>10}"
        print(header)
        for key in sorted(scorer.groups):
            g = scorer.groups[key].summary()
            print(f"{key:<14}{g['listening_hours']:>7}{g['starts']:>8}{g['failed_starts']:>8}{g['drop_episodes']:>7}"
                  f"{fmt(g['drop_episodes_per_listening_hour']):>9}{g['audible_stops']:>7}{g['stops_needing_a_tap']:>6}"
                  f"{g['stops_never_recovered']:>7}{fmt(g['taps_per_listening_hour']):>10}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("files", nargs="*", help="trace files (default: ~/playback-trace*.log)")
    parser.add_argument("--since", type=parse_time, help="count events at or after this local time")
    parser.add_argument("--until", type=parse_time, help="count events before this local time")
    parser.add_argument("--by", choices=("day", "network"), help="add a table split by day or by network")
    parser.add_argument("--json", action="store_true", help="print JSON instead of text")
    parser.add_argument("--events", action="store_true", help="also list each stop, cascade and lost sign-in")
    args = parser.parse_args(argv)
    paths = args.files or sorted(glob.glob(os.path.expanduser("~/playback-trace*.log")))
    if not paths:
        print("No trace files given and none found at ~/playback-trace*.log", file=sys.stderr)
        return 2
    events = read_lines(paths, args.since, args.until)
    scorer = score(events, args.by)
    if args.json:
        result = {"files": paths, "lines": len(events), "total": scorer.total.summary()}
        if scorer.groups:
            result["by_" + args.by] = {key: bucket.summary() for key, bucket in sorted(scorer.groups.items())}
        print(json.dumps(result, indent=2))
    else:
        print_text(paths, events, scorer)
    if args.events and not args.json:
        print()
        for at, what in sorted(scorer.log):
            print(f"{at:%Y-%m-%d %H:%M:%S}  {what}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
