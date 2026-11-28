#!/usr/bin/env python3
"""Score phone playback traces: how often Spotify drops, stops and needs the listener.

Reads the Android playback trace (Settings -> Advanced -> Playback log, `playback-trace*.log`)
and prints numbers to compare one build or one trip with another. Everything is what the app
logged, so "playing" means the app reported PLAYING; silence the app did not notice is not seen.

  - Spotify listening time; starts that played or failed, split into adopted (librespot had
    already moved into the song) and loaded; hung starts (no sound and no failure for over 3 s
    until something else replaced them); start latency of loaded starts
  - AP drop episodes (drops under 60 s apart are one), and those that began while playing
  - audible stops: the app left PLAYING mid-song after at least 2 s of sound, with no listener
    action, track change or system pause in the 3 s before. Each ends one way: back by itself,
    back after a tap, the listener moved on (paused, skipped or picked another song), the app
    moved on (skipped by itself), or unobserved (the process or the export ended first).
    Back means PLAYING again for at least 2 s; a shorter return continues the same stop.
  - system pauses: audio focus lost to another app, or headphones unplugged; not stops
  - the process ending while playing or starting (a cold start follows; "after a crash" when an
    uncaught exception was logged first), skip cascades (three or more failure skips with no
    listener action or successful play between), held starts (paused instead of skipped), lost
    sign-ins and AP login refusals
  - rescues: everything the listener had to fix by hand (stops back after a tap or that the
    listener moved on from, holds, hung starts they replaced, and the process ending while
    playing or starting), per listening hour

The whole trace is replayed so playback state is known at --since; only events inside
--since/--until are counted. Overlapping exports are fine: identical lines count once.

  scripts/trace-score.py                       # every ~/playback-trace*.log
  scripts/trace-score.py --since 2026-11-28 --by network
  scripts/trace-score.py --events --since '2026-11-19 09:00' --until '2026-11-19 10:00'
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
START = re.compile(r"^startCurrent '.*' \[(\w+)\] .* gen=(\d+) ")
ENGINE_PLAY = re.compile(r"^engine\.play .* via (\w+) gen=(\d+)")
ENGINE_STATE = re.compile(r"^engine -> (\w+) gen=(\d+) \(session gen=(\d+)")
COLD_START = re.compile(r"^engine -> IDLE gen=0 \(session gen=0 ")
DROP = re.compile(r"^AP connection dropped(?: on (.+?))?;")
NETWORK = re.compile(r"^(?:playTrack \S+(?: at \d+ ms)? on |default network changed to )(.+?)(?:;|$)")
REFUSED = re.compile(r"^AP refused the login: (\w+)")

# The listener acting. A Play the app sends itself on regaining audio focus is not one.
USER_ACTIONS = ("pauseTransport", "togglePlayPause", "playTransport", "skipToNext", "skipToPrevious",
                "playQueueIndex", "seekTo")
USER_PLAYS = ("togglePlayPause", "playTransport", "skipToNext", "skipToPrevious", "playQueueIndex")
# The queue moving on by itself; a state change right after one of these is expected too.
TRANSITIONS = ("natural completion", "advanceAfterTerminalFailure", "startCurrent")
HOLDS = ("pausing instead of skipping", "rate limited starting")
# Lines after which the app pauses itself; the pauseTransport that follows is not the listener.
SYSTEM_PAUSES = ("audio focus LOSS -> PAUSE", "audio focus TRANSIENT_LOSS -> PAUSE", "became noisy")
# Lines just before a startCurrent the app made by itself rather than for the listener.
AUTO_ADVANCES = ("natural completion", "advanceAfterTerminalFailure")  # Plus Librespot's "librespot advanced to".

EXPECTED_WINDOW = timedelta(seconds=3)
SYSTEM_WINDOW = timedelta(milliseconds=100)
DROP_EPISODE_GAP = timedelta(seconds=60)
SIGN_IN_GAP = timedelta(seconds=60)
HUNG_AFTER = timedelta(seconds=3)
MIN_PLAYED = timedelta(seconds=2)
# A trace can go quiet while music plays (screen off); never count more than this per stretch.
MAX_PLAYING_STRETCH = timedelta(minutes=20)
CASCADE_MIN = 3
CRASH_WINDOW = timedelta(seconds=60)
# Android restarts a crashed app about 5 s later.
DYING_WINDOW = timedelta(seconds=30)
# The engine's own callbacks can still log a stop just after the crash.
AFTER_CRASH = timedelta(seconds=5)


def network_class(label: str | None) -> str:
    label = (label or "").lower()
    for name in ("vpn", "wifi", "cellular"):
        if name in label:
            return name
    return "unknown"


def percentile(values: list[float], pct: int) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, round(pct / 100 * (len(ordered) - 1)))], 1)


@dataclass
class Bucket:
    listening: timedelta = timedelta()
    starts: int = 0
    adopted_starts: int = 0
    failed_starts: int = 0
    hung_starts: int = 0
    hung_replaced_by_listener: int = 0
    loaded_latencies_s: list[float] = field(default_factory=list)
    drop_episodes: int = 0
    drop_episodes_while_playing: int = 0
    stops_back_alone: int = 0
    stops_back_after_tap: int = 0
    stops_listener_moved_on: int = 0
    stops_app_moved_on: int = 0
    stops_unobserved: int = 0
    back_alone_durations_s: list[float] = field(default_factory=list)
    system_pauses: int = 0
    died_while_playing: int = 0
    died_while_starting: int = 0
    died_after_crash: int = 0
    cascades: int = 0
    longest_cascade: int = 0
    holds: int = 0
    sign_in_lost: int = 0
    refusals: dict[str, int] = field(default_factory=dict)

    def summary(self) -> dict:
        hours = self.listening.total_seconds() / 3600
        per_hour = lambda n: round(n / hours, 2) if hours > 0 else None  # noqa: E731
        rescues = (self.stops_back_after_tap + self.stops_listener_moved_on + self.holds
                   + self.hung_replaced_by_listener + self.died_while_playing + self.died_while_starting)
        stops = (self.stops_back_alone + self.stops_back_after_tap + self.stops_listener_moved_on
                 + self.stops_app_moved_on + self.stops_unobserved)
        return {
            "listening_hours": round(hours, 2),
            "starts": self.starts,
            "adopted_starts": self.adopted_starts,
            "failed_starts": self.failed_starts,
            "hung_starts": self.hung_starts,
            "loaded_start_p50_s": percentile(self.loaded_latencies_s, 50),
            "loaded_start_p90_s": percentile(self.loaded_latencies_s, 90),
            "drop_episodes": self.drop_episodes,
            "drop_episodes_while_playing": self.drop_episodes_while_playing,
            "drops_while_playing_per_listening_hour": per_hour(self.drop_episodes_while_playing),
            "audible_stops": stops,
            "stops_back_alone": self.stops_back_alone,
            "stops_back_after_tap": self.stops_back_after_tap,
            "stops_listener_moved_on": self.stops_listener_moved_on,
            "stops_app_moved_on": self.stops_app_moved_on,
            "stops_unobserved": self.stops_unobserved,
            "back_alone_p50_s": percentile(self.back_alone_durations_s, 50),
            "back_alone_p90_s": percentile(self.back_alone_durations_s, 90),
            "system_pauses": self.system_pauses,
            "died_while_playing": self.died_while_playing,
            "died_while_starting": self.died_while_starting,
            "died_after_crash": self.died_after_crash,
            "skip_cascades": self.cascades,
            "longest_cascade": self.longest_cascade,
            "holds": self.holds,
            "rescues": rescues,
            "rescues_per_listening_hour": per_hour(rescues),
            "sign_in_lost": self.sign_in_lost,
            "login_refusals": dict(sorted(self.refusals.items())),
        }


@dataclass
class Start:
    gen: int
    began: datetime
    adopted: bool = False


@dataclass
class Stop:
    started: datetime
    network: str | None
    tapped: bool = False
    back_at: datetime | None = None


class Scorer:
    def __init__(self, by: str | None = None, since: datetime | None = None, until: datetime | None = None):
        self.by, self.since, self.until = by, since, until
        self.total = Bucket()
        self.groups: dict[str, Bucket] = {}
        self.log: list[tuple[datetime, str]] = []
        self.network: str | None = None
        self.spotify = False
        self.pending: Start | None = None
        # Sound since: when the app last went to PLAYING. Listening time is counted from
        # segment_since, which also moves at a network change so each network gets its own share.
        self.playing_since: datetime | None = None
        self.segment_since: datetime | None = None
        self.playing_network: str | None = None
        self.stop: Stop | None = None
        self.last_expected: datetime | None = None
        self.last_focus_resume: datetime | None = None
        self.last_system_pause: datetime | None = None
        self.last_auto_advance: datetime | None = None
        self.last_drop: datetime | None = None
        self.last_sign_in: datetime | None = None
        self.last_crash: datetime | None = None
        self.previous: datetime | None = None
        self.cascade: list[datetime] = []

    # --- counting -------------------------------------------------------------------------

    def counts(self, at: datetime) -> bool:
        return (self.since is None or at >= self.since) and (self.until is None or at < self.until)

    def buckets(self, at: datetime, network: str | None) -> list[Bucket]:
        if not self.counts(at):
            return []
        if self.by is None:
            return [self.total]
        key = at.strftime("%Y-%m-%d") if self.by == "day" else network_class(network)
        return [self.total, self.groups.setdefault(key, Bucket())]

    def add(self, at: datetime, network: str | None = None, **counts) -> None:
        for bucket in self.buckets(at, network or self.network):
            for name, value in counts.items():
                if isinstance(value, float):
                    getattr(bucket, name).append(value)
                else:
                    setattr(bucket, name, getattr(bucket, name) + value)

    def note(self, at: datetime, what: str) -> None:
        if self.counts(at):
            self.log.append((at, what))

    # --- state ----------------------------------------------------------------------------

    def set_network(self, at: datetime, label: str) -> None:
        if self.playing_since is not None and network_class(label) != network_class(self.network):
            self.count_listening(at)
            self.segment_since, self.playing_network = at, label
        self.network = label

    def end_playing(self, at: datetime) -> None:
        if self.playing_since is None:
            return
        self.count_listening(at)
        self.playing_since = self.segment_since = None

    def count_listening(self, at: datetime) -> None:
        begin, end = self.segment_since, min(at, self.segment_since + MAX_PLAYING_STRETCH)
        if self.since is not None:
            begin = max(begin, self.since)
        if self.until is not None:
            end = min(end, self.until)
        if end > begin:
            for bucket in self.buckets(begin, self.playing_network):
                bucket.listening += end - begin

    def close_stop(self, at: datetime, how: str) -> None:
        stop, self.stop = self.stop, None
        if stop is None:
            return
        where = network_class(stop.network)
        if how == "back":
            how = "back_after_tap" if stop.tapped else "back_alone"
            if how == "back_alone":
                self.add(stop.started, stop.network, back_alone_durations_s=(at - stop.started).total_seconds())
            self.note(stop.started, f"stop, {how.replace('_', ' ')} in {(at - stop.started).total_seconds():.1f} s ({where})")
        elif how == "moved_on":
            how = "listener_moved_on" if stop.tapped else "app_moved_on"
            self.note(stop.started, f"stop, {how.replace('_', ' ')} after {(at - stop.started).total_seconds():.1f} s ({where})")
        else:
            self.note(stop.started, f"stop, {how.replace('_', ' ')} ({where})")
        self.add(stop.started, stop.network, **{f"stops_{how}": 1})

    def settle_stop(self, at: datetime) -> None:
        """A stop whose music has been back for MIN_PLAYED is over."""
        if self.stop is not None and self.stop.back_at is not None and at - self.stop.back_at >= MIN_PLAYED:
            self.close_stop(self.stop.back_at, "back")

    def resolve_start(self, at: datetime, outcome: str, by_listener: bool = False) -> None:
        start, self.pending = self.pending, None
        if start is None:
            return
        if outcome == "played":
            self.add(at, starts=1, adopted_starts=1 if start.adopted else 0)
            if not start.adopted:
                self.add(at, loaded_latencies_s=(at - start.began).total_seconds())
        elif outcome == "failed":
            self.add(at, starts=1, failed_starts=1)
        elif outcome == "replaced" and at - start.began > HUNG_AFTER:
            self.add(start.began, starts=1, failed_starts=1, hung_starts=1,
                     hung_replaced_by_listener=1 if by_listener else 0)
            self.note(start.began, f"hung start, replaced after {(at - start.began).total_seconds():.1f} s"
                      + (" by the listener" if by_listener else ""))

    def finish_cascade(self) -> None:
        if len(self.cascade) >= CASCADE_MIN:
            first = self.cascade[0]
            self.add(first, cascades=1)
            for bucket in self.buckets(first, self.network):
                bucket.longest_cascade = max(bucket.longest_cascade, len(self.cascade))
            self.note(first, f"skip cascade of {len(self.cascade)}")
        self.cascade = []

    def cold_start(self, at: datetime) -> None:
        # A crash logged within a minute of the process's last line is what ended it.
        crashed = self.last_crash is not None and self.previous is not None and self.previous - self.last_crash <= CRASH_WINDOW
        died = self.last_crash if crashed else (self.previous or at)
        cause = " after a crash" if crashed else ""
        # A stop that began shortly before the crash (or, with no crash, before the restart) is
        # the dying process, not a stop of its own.
        dying = self.stop is not None and (
            (crashed and -AFTER_CRASH <= self.last_crash - self.stop.started <= DYING_WINDOW)
            or at - self.stop.started <= DYING_WINDOW)
        if dying:
            self.stop = None
        if self.playing_since is not None or dying:
            self.add(died, died_while_playing=1, died_after_crash=1 if crashed else 0)
            self.note(died, f"process ended while playing{cause}")
        elif self.pending is not None:
            self.add(died, died_while_starting=1, died_after_crash=1 if crashed else 0)
            self.note(died, f"process ended while starting a song{cause}")
        self.end_playing(died)
        if self.stop is not None:
            self.close_stop(died, "unobserved")
        self.pending = None
        self.last_crash = None
        self.spotify = False
        self.finish_cascade()

    # --- events ---------------------------------------------------------------------------

    def feed(self, at: datetime, tag: str, message: str) -> None:
        self.settle_stop(at)
        try:
            self.handle(at, tag, message)
        finally:
            self.previous = at

    def handle(self, at: datetime, tag: str, message: str) -> None:
        if tag == "Crash":
            self.last_crash = at
            return
        if tag == "Engine":
            if "audio focus GAIN -> RESUME" in message:
                self.last_focus_resume = at
            elif any(pause in message for pause in SYSTEM_PAUSES):
                self.last_system_pause = self.last_expected = at
                if self.playing_since is not None:
                    self.add(at, system_pauses=1)
            elif "needs a one-time librespot sign-in" in message:
                if self.last_sign_in is None or at - self.last_sign_in > SIGN_IN_GAP:
                    self.add(at, sign_in_lost=1)
                    self.note(at, "Spotify sign-in lost")
                self.last_sign_in = at
            return
        if tag == "Librespot":
            self.handle_librespot(at, message)
            return
        if tag == "Session":
            self.handle_session(at, message)

    def handle_librespot(self, at: datetime, message: str) -> None:
        drop = DROP.match(message)
        if drop:
            if drop.group(1):
                self.set_network(at, drop.group(1))
            if self.last_drop is None or at - self.last_drop > DROP_EPISODE_GAP:
                self.add(at, drop_episodes=1)
                if self.playing_since is not None:
                    self.add(at, drop_episodes_while_playing=1)
            self.last_drop = at
            return
        if message.startswith("librespot advanced to"):
            self.last_auto_advance = at
            return
        if message.startswith("adopted librespot's own advance") and self.pending is not None:
            self.pending.adopted = True
            return
        network = NETWORK.match(message)
        if network:
            self.set_network(at, network.group(1))
            return
        refused = REFUSED.match(message)
        if refused:
            for bucket in self.buckets(at, self.network):
                bucket.refusals[refused.group(1)] = bucket.refusals.get(refused.group(1), 0) + 1

    def handle_session(self, at: datetime, message: str) -> None:
        if COLD_START.match(message):
            self.cold_start(at)
            return

        def within(moment: datetime | None) -> bool:
            return moment is not None and at - moment <= SYSTEM_WINDOW

        system = (within(self.last_focus_resume) and message.startswith("playTransport")) or \
            (within(self.last_system_pause) and message.startswith("pauseTransport"))
        if message.startswith(AUTO_ADVANCES):
            self.last_auto_advance = at
        if message.startswith(USER_ACTIONS) and not system:
            self.last_expected = at
            self.finish_cascade()
            if self.stop is not None:
                if message.startswith(USER_PLAYS):
                    self.stop.tapped = True
                elif message.startswith("pauseTransport"):
                    self.stop.tapped = True
                    self.close_stop(at, "moved_on")
            if self.pending is not None and message.startswith(("skipToNext", "skipToPrevious", "playQueueIndex", "pauseTransport")):
                self.resolve_start(at, "replaced", by_listener=True)
        elif message.startswith(TRANSITIONS):
            self.last_expected = at

        if message.startswith("advanceAfterTerminalFailure -> skip to"):
            self.cascade.append(at)
            if self.spotify:
                self.resolve_start(at, "failed")
        if any(hold in message for hold in HOLDS):
            self.add(at, holds=1)
            self.note(at, "held start (paused, kept)")
            self.resolve_start(at, "failed")

        start = START.match(message)
        if start:
            # A start with no automatic advance just before it came from the listener (a skip, or a
            # song picked in Library or Search).
            by_listener = not within(self.last_auto_advance)
            if by_listener and self.stop is not None:
                self.stop.tapped = True
            self.resolve_start(at, "replaced", by_listener=by_listener)
            self.end_playing(at)
            if self.stop is not None:
                self.close_stop(at, "moved_on")
            self.spotify = start.group(1) == "SPOTIFY"
            if self.spotify:
                self.pending = Start(int(start.group(2)), at)
            return

        play = ENGINE_PLAY.match(message)
        if play:
            gen = int(play.group(2))
            spotify = play.group(1) == "SPOTIFY"
            if self.pending is not None and self.pending.gen == gen and not spotify:
                self.resolve_start(at, "failed")  # Spotify failed over to another source.
            elif spotify and (self.pending is None or self.pending.gen != gen):
                self.resolve_start(at, "replaced")
                self.pending = Start(gen, at)
            self.spotify = spotify
            return

        state = ENGINE_STATE.match(message)
        if state and state.group(2) == state.group(3):
            self.engine_state(at, state.group(1), int(state.group(2)))

    def engine_state(self, at: datetime, status: str, gen: int) -> None:
        if status == "PLAYING":
            self.finish_cascade()
            if not self.spotify:
                return
            if self.pending is not None and self.pending.gen == gen:
                self.resolve_start(at, "played")
            if self.stop is not None and self.stop.back_at is None:
                self.stop.back_at = at
            if self.playing_since is None:
                self.playing_since = self.segment_since = at
                self.playing_network = self.network
            return
        if self.stop is not None and self.stop.back_at is not None:
            # Back for less than MIN_PLAYED: still the same stop.
            self.stop.back_at = None
            self.end_playing(at)
            return
        played = at - self.playing_since if self.playing_since is not None else None
        self.end_playing(at)
        if status == "FAILED" and self.pending is not None and self.pending.gen == gen:
            self.resolve_start(at, "failed")
            return
        if played is None or played < MIN_PLAYED or not self.spotify or status == "ENDED" or self.stop is not None:
            return
        if self.last_expected is not None and at - self.last_expected <= EXPECTED_WINDOW:
            return
        self.stop = Stop(started=at, network=self.network)

    def finish(self, at: datetime | None) -> None:
        if at is None:
            return
        self.settle_stop(at)
        self.end_playing(at)
        if self.stop is not None:
            self.close_stop(at, "unobserved")
        self.finish_cascade()


def read_lines(paths: list[str]) -> list[tuple[datetime, str, str]]:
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
                events.append((at, match.group(2), re.sub(r" \([\w-]+\)$", "", match.group(3))))
    events.sort(key=lambda event: event[0])
    return events


def score(events, by: str | None = None, since: datetime | None = None, until: datetime | None = None) -> Scorer:
    scorer = Scorer(by, since, until)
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


def print_text(paths, events, scorer: Scorer, since, until) -> None:
    counted = [e for e in events if scorer.counts(e[0])]
    span = f"{counted[0][0]:%Y-%m-%d %H:%M} to {counted[-1][0]:%Y-%m-%d %H:%M}" if counted else "no events"
    t = scorer.total.summary()
    print(f"Phone trace score, {span} ({len(paths)} files, {len(counted)} lines counted)")
    print()
    print(f"Spotify listening   {t['listening_hours']} h; {t['starts']} starts ({t['adopted_starts']} adopted), "
          f"{t['failed_starts']} failed ({t['hung_starts']} hung); loaded start p50 {fmt(t['loaded_start_p50_s'])} s, "
          f"p90 {fmt(t['loaded_start_p90_s'])} s")
    print(f"AP drop episodes    {t['drop_episodes']}, {t['drop_episodes_while_playing']} while playing "
          f"({fmt(t['drops_while_playing_per_listening_hour'])} per listening hour)")
    print(f"Audible stops       {t['audible_stops']}: {t['stops_back_alone']} back alone "
          f"(p50 {fmt(t['back_alone_p50_s'])} s, p90 {fmt(t['back_alone_p90_s'])} s), {t['stops_back_after_tap']} back after a tap, "
          f"{t['stops_listener_moved_on']} the listener moved on, {t['stops_app_moved_on']} the app moved on, "
          f"{t['stops_unobserved']} unobserved")
    print(f"System pauses       {t['system_pauses']} (audio focus lost or headphones unplugged)")
    print(f"Process ended       {t['died_while_playing']} while playing, {t['died_while_starting']} while starting "
          f"({t['died_after_crash']} right after a logged crash)")
    print(f"Skip cascades       {t['skip_cascades']} (longest {t['longest_cascade']}); held starts {t['holds']}")
    print(f"Rescues             {t['rescues']} ({fmt(t['rescues_per_listening_hour'])} per listening hour)")
    refusals = ", ".join(f"{code} x{n}" for code, n in t["login_refusals"].items()) or "none"
    print(f"Sign-in lost        {t['sign_in_lost']}; AP login refusals: {refusals}")
    if scorer.groups:
        print()
        print(f"{'by ' + scorer.by:<14}{'hours':>7}{'starts':>8}{'failed':>8}{'drops*':>8}{'drops*/h':>10}"
              f"{'stops':>7}{'rescues':>9}{'rescues/h':>11}")
        for key in sorted(scorer.groups):
            g = scorer.groups[key].summary()
            print(f"{key:<14}{g['listening_hours']:>7}{g['starts']:>8}{g['failed_starts']:>8}"
                  f"{g['drop_episodes_while_playing']:>8}{fmt(g['drops_while_playing_per_listening_hour']):>10}"
                  f"{g['audible_stops']:>7}{g['rescues']:>9}{fmt(g['rescues_per_listening_hour']):>11}")
        print("(* drops that began while playing)")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("files", nargs="*", help="trace files (default: ~/playback-trace*.log)")
    parser.add_argument("--since", type=parse_time, help="count events at or after this local time")
    parser.add_argument("--until", type=parse_time, help="count events before this local time")
    parser.add_argument("--by", choices=("day", "network"), help="add a table split by day or by network")
    parser.add_argument("--json", action="store_true", help="print JSON instead of text")
    parser.add_argument("--events", action="store_true", help="also list each stop, hung start, cascade, death and lost sign-in")
    args = parser.parse_args(argv)
    paths = args.files or sorted(glob.glob(os.path.expanduser("~/playback-trace*.log")))
    if not paths:
        print("No trace files given and none found at ~/playback-trace*.log", file=sys.stderr)
        return 2
    events = read_lines(paths)
    scorer = score(events, args.by, args.since, args.until)
    if args.json:
        result = {"files": paths, "total": scorer.total.summary()}
        if scorer.groups:
            result["by_" + args.by] = {key: bucket.summary() for key, bucket in sorted(scorer.groups.items())}
        if args.events:
            result["events"] = [{"at": f"{at:%Y-%m-%d %H:%M:%S}", "what": what} for at, what in sorted(scorer.log)]
        print(json.dumps(result, indent=2))
        return 0
    print_text(paths, events, scorer, args.since, args.until)
    if args.events:
        print()
        for at, what in sorted(scorer.log):
            print(f"{at:%Y-%m-%d %H:%M:%S}  {what}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
