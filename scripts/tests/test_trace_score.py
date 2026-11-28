"""Check what scripts/trace-score.py counts, on small hand-written phone traces."""
import importlib.util
import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "trace-score.py"
spec = importlib.util.spec_from_file_location("trace_score", SCRIPT)
trace_score = importlib.util.module_from_spec(spec)
sys.modules["trace_score"] = trace_score
spec.loader.exec_module(trace_score)

HEADER = "=== Kainos Player 2026-11-28 | Xiaomi 24122RKC7G | Android 16 (SDK 36) ===\n"


def at(clock, tag, message):
    return f"2026-11-28 {clock} [{tag}] {message} (main)\n"


def start(clock, gen, title="One", source="SPOTIFY"):
    return (at(clock, "Session", f"startCurrent '{title}' [{source}] x:{gen} gen={gen} (cancel previous job + engine.stopForTransition)")
            + at(clock, "Session", f"engine.play '{title}' [{source}] x:{gen} via {source} gen={gen}"))


def state(clock, status, gen):
    return at(clock, "Session", f"engine -> {status} gen={gen} (session gen={gen} armed=true) pos=1 dur=200000")


# One Spotify song: a start-up flap, a two-drop episode with a 4 s stall that comes back by itself,
# a stop the listener taps, a stop that returns for under 2 s and stalls again (one stop), then
# the listener's own pause (not a stop).
PLAYING = (
    HEADER
    + start("10:00:00.000", 1)
    + at("10:00:00.010", "Librespot", "playTrack 1 on cellular 5G NSA validated")
    + state("10:00:00.800", "PLAYING", 1)
    + state("10:00:00.810", "BUFFERING", 1)
    + state("10:00:00.900", "PLAYING", 1)
    + at("10:01:00.000", "Librespot", "AP connection dropped on cellular 5G NSA validated; librespot is reconnecting")
    + at("10:01:10.000", "Librespot", "AP connection dropped on cellular 5G NSA validated; librespot is reconnecting")
    + state("10:01:10.100", "BUFFERING", 1)
    + state("10:01:14.100", "PLAYING", 1)
    + state("10:02:00.000", "PAUSED", 1)
    + at("10:02:05.000", "Session", "togglePlayPause buffering=false isPlaying=false")
    + at("10:02:05.000", "Session", "playTransport buffering=false isPlaying=false engine=PAUSED")
    + state("10:02:06.000", "PLAYING", 1)
    + state("10:02:30.000", "BUFFERING", 1)
    + state("10:02:31.000", "PLAYING", 1)
    + state("10:02:31.500", "BUFFERING", 1)
    + state("10:02:40.000", "PLAYING", 1)
    + at("10:03:00.000", "Session", "pauseTransport engine=PLAYING gen=1 track='One'")
    + state("10:03:00.010", "PAUSED", 1)
)


def run(*args):
    out = io.StringIO()
    with redirect_stdout(out):
        code = trace_score.main(list(args))
    return code, out.getvalue()


class TraceScoreTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.dir.cleanup()

    def trace(self, text, name="playback-trace.log"):
        path = Path(self.dir.name, name)
        path.write_text(text)
        return str(path)

    def total(self, text, *extra):
        code, out = run("--json", *extra, self.trace(text))
        self.assertEqual(0, code)
        return json.loads(out)["total"]

    def test_stops_drops_and_listening(self):
        total = self.total(PLAYING)
        self.assertEqual(1, total["starts"])
        self.assertEqual(0.8, total["loaded_start_p50_s"])
        self.assertEqual(1, total["drop_episodes"], "drops 10 s apart are one episode")
        self.assertEqual(1, total["drop_episodes_while_playing"])
        self.assertEqual(3, total["audible_stops"], "the start-up flap and the listener's pause are not stops")
        self.assertEqual(2, total["stops_back_alone"], "the stall, and the stop whose first return lasted under 2 s")
        self.assertEqual(1, total["stops_back_after_tap"])
        self.assertEqual(1, total["rescues"])
        # 10:00:00.8 to 10:03:00 minus the stalls (4 s, 6 s, 1 s and 8.5 s) is about 159 s.
        self.assertAlmostEqual(159 / 3600, total["listening_hours"], places=2)

    def test_a_window_still_knows_music_was_playing(self):
        total = self.total(PLAYING, "--since", "2026-11-28 10:02")
        self.assertEqual(0, total["starts"], "the start was before the window")
        total = self.total(PLAYING, "--since", "2026-11-28 10:01")
        self.assertEqual(1, total["drop_episodes_while_playing"])
        self.assertEqual(3, total["audible_stops"])

    def test_an_overlapping_export_is_counted_once(self):
        first = self.trace(PLAYING)
        second = self.trace(PLAYING, "playback-trace (2).log")
        code, out = run("--json", first, second)
        self.assertEqual(0, code)
        self.assertEqual(self.total(PLAYING), json.loads(out)["total"])

    def test_a_cold_start_is_a_death_not_a_stop(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + at("10:01:00.000", "Crash", "uncaught on player-queue-1")
                + at("10:01:05.000", "Session", "engine -> IDLE gen=0 (session gen=0 armed=false) pos=0 dur=null")
                + at("10:01:07.000", "Session", "installPaused items=2 index=0 pos=0 track='One'")
                + at("10:01:09.000", "Session", "playTransport buffering=false isPlaying=false engine=IDLE")
                + start("10:01:09.000", 2) + state("10:01:10.000", "PLAYING", 2))
        total = self.total(text)
        self.assertEqual(1, total["died_while_playing"])
        self.assertEqual(0, total["audible_stops"])
        self.assertEqual(1, total["rescues"])
        self.assertEqual(round(59 / 3600, 2), total["listening_hours"], "listening ends at the crash")

    def test_the_listeners_skips_break_a_cascade(self):
        def fail(clock, gen):
            return (start(clock, gen) + at(clock, "Engine", "Spotify Connect playback failed: Spotify in-app playback needs a one-time librespot sign-in.")
                    + at(clock, "Session", f"advanceAfterTerminalFailure -> skip to {gen + 1} (failed=1)"))
        text = (HEADER + fail("10:00:00.000", 1) + fail("10:00:00.100", 2)
                + at("10:00:01.000", "Session", "skipToNext")
                + fail("10:00:01.000", 3) + fail("10:00:01.100", 4) + fail("10:00:01.200", 5)
                + start("10:00:01.300", 6, "Local", "LOCAL"))
        total = self.total(text)
        self.assertEqual(1, total["skip_cascades"])
        self.assertEqual(3, total["longest_cascade"])
        self.assertEqual(5, total["failed_starts"])
        self.assertEqual(1, total["sign_in_lost"], "sign-in failures a moment apart are one loss")

    def test_adopted_starts_stay_out_of_the_load_time(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:02.000", "PLAYING", 1)
                + at("10:03:00.000", "Session", "natural completion of 'One'")
                + start("10:03:00.000", 2)
                + at("10:03:00.010", "Librespot", "adopted librespot's own advance to 2 in 0 ms; no load")
                + state("10:03:00.020", "PLAYING", 2))
        total = self.total(text)
        self.assertEqual(2, total["starts"])
        self.assertEqual(1, total["adopted_starts"])
        self.assertEqual(2.0, total["loaded_start_p50_s"])

    def test_a_hung_start_the_listener_replaces_is_a_failure_and_a_rescue(self):
        text = (HEADER + start("10:00:00.000", 1)
                + at("10:00:20.000", "Session", "skipToNext")
                + start("10:00:20.000", 2) + state("10:00:21.000", "PLAYING", 2))
        total = self.total(text)
        self.assertEqual(1, total["hung_starts"])
        self.assertEqual(1, total["failed_starts"])
        self.assertEqual(1, total["rescues"])

    def test_a_resume_on_audio_focus_is_not_a_tap(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + state("10:01:00.000", "PAUSED", 1)
                + at("10:01:30.000", "Engine", "Spotify audio focus GAIN -> RESUME")
                + at("10:01:30.000", "Session", "playTransport buffering=false isPlaying=false engine=PAUSED")
                + state("10:01:30.010", "PLAYING", 1) + state("10:02:00.000", "PLAYING", 1))
        total = self.total(text)
        self.assertEqual(1, total["stops_back_alone"])
        self.assertEqual(0, total["rescues"])

    def test_an_export_that_ends_mid_stop_is_unobserved(self):
        text = HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1) + state("10:01:00.000", "PAUSED", 1)
        total = self.total(text)
        self.assertEqual(1, total["stops_unobserved"])
        self.assertEqual(0, total["rescues"])

    def test_old_drop_lines_without_a_network_count(self):
        text = HEADER + at("10:00:00.000", "Librespot", "AP connection dropped; librespot is reconnecting")
        self.assertEqual(1, self.total(text)["drop_episodes"])

    def test_a_successful_local_play_ends_a_cascade(self):
        def skip(clock, gen):
            return start(clock, gen, "Missing", "LOCAL") + at(clock, "Session", f"advanceAfterTerminalFailure -> skip to {gen + 1} (failed=1)")
        text = (HEADER + skip("10:00:00.000", 1) + skip("10:00:00.100", 2)
                + start("10:00:00.200", 3, "Local", "LOCAL") + state("10:00:00.300", "PLAYING", 3)
                + at("10:05:00.000", "Session", "natural completion of 'Local'") + skip("10:05:00.000", 4))
        self.assertEqual(0, self.total(text)["skip_cascades"])

    def test_a_failed_state_is_a_failed_start_not_a_hung_one(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.600", "FAILED", 1)
                + start("10:00:30.000", 2) + state("10:00:31.000", "PLAYING", 2))
        total = self.total(text)
        self.assertEqual(1, total["failed_starts"])
        self.assertEqual(0, total["hung_starts"])

    def test_a_cold_start_long_after_a_stop_is_not_a_death(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + state("10:01:00.000", "PAUSED", 1)
                + at("11:30:00.000", "Session", "engine -> IDLE gen=0 (session gen=0 armed=false) pos=0 dur=null"))
        total = self.total(text)
        self.assertEqual(0, total["died_while_playing"])
        self.assertEqual(1, total["stops_unobserved"])
        self.assertEqual(0, total["rescues"])

    def test_a_system_pause_is_neither_a_stop_nor_the_listener(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + at("10:01:00.000", "Engine", "Spotify audio focus LOSS -> PAUSE")
                + at("10:01:00.001", "Session", "pauseTransport engine=PLAYING gen=1 track='One'")
                + state("10:01:00.010", "PAUSED", 1))
        total = self.total(text)
        self.assertEqual(1, total["system_pauses"])
        self.assertEqual(0, total["audible_stops"])

    def test_who_moved_on_from_a_stop_decides_the_rescue(self):
        def stopped(gen, clock_play, clock_stop):
            return start(clock_play, gen) + state(clock_play.replace(".000", ".500"), "PLAYING", gen) + state(clock_stop, "PAUSED", gen)
        by_app = (HEADER + stopped(1, "10:00:00.000", "10:01:00.000")
                  + at("10:01:05.000", "Session", "advanceAfterTerminalFailure -> skip to 2 (failed=1)") + start("10:01:05.000", 2))
        total = self.total(by_app)
        self.assertEqual(1, total["stops_app_moved_on"])
        self.assertEqual(0, total["rescues"])
        from_library = HEADER + stopped(1, "10:00:00.000", "10:01:00.000") + start("10:01:20.000", 2)
        total = self.total(from_library)
        self.assertEqual(1, total["stops_listener_moved_on"])
        self.assertEqual(1, total["rescues"])

    def test_a_crash_just_before_a_cold_start_is_its_cause(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + at("10:00:30.000", "Crash", "uncaught on player-queue-1")
                + at("10:00:30.001", "Session", "engine -> BUFFERING gen=1 (session gen=1 armed=true) pos=1 dur=2")
                + at("10:00:35.000", "Session", "engine -> IDLE gen=0 (session gen=0 armed=false) pos=0 dur=null"))
        total = self.total(text)
        self.assertEqual(1, total["died_after_crash"])

    def test_listening_is_split_at_a_network_change(self):
        text = (HEADER + start("10:00:00.000", 1) + at("10:00:00.010", "Librespot", "playTrack 1 on cellular validated")
                + state("10:00:00.010", "PLAYING", 1)
                + at("10:01:00.010", "Librespot", "default network changed to wifi validated; rebuilding the receiver before its next load")
                + at("10:03:00.010", "Session", "pauseTransport engine=PLAYING gen=1 track='One'") + state("10:03:00.010", "PAUSED", 1))
        code, out = run("--json", "--by", "network", self.trace(text))
        groups = json.loads(out)["by_network"]
        self.assertEqual(round(60 / 3600, 2), groups["cellular"]["listening_hours"])
        self.assertEqual(round(120 / 3600, 2), groups["wifi"]["listening_hours"])

    def test_a_stop_right_after_a_network_change_still_counts(self):
        text = (HEADER + start("10:00:00.000", 1) + at("10:00:00.010", "Librespot", "playTrack 1 on wifi validated")
                + state("10:00:00.010", "PLAYING", 1)
                + at("10:01:00.000", "Librespot", "AP connection dropped on cellular validated; librespot is reconnecting")
                + state("10:01:00.500", "PAUSED", 1) + state("10:01:10.500", "PLAYING", 1)
                + state("10:02:00.000", "ENDED", 1))
        total = self.total(text)
        self.assertEqual(1, total["audible_stops"])
        self.assertEqual(round(110 / 3600, 2), total["listening_hours"])

    def test_a_crash_during_a_stop_is_a_death_however_late_the_restart(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + state("10:01:00.000", "BUFFERING", 1)
                + at("10:01:10.000", "Crash", "uncaught on player-queue-1")
                + at("10:01:10.001", "Session", "engine -> BUFFERING gen=1 (session gen=1 armed=true) pos=1 dur=2")
                + at("10:02:00.000", "Session", "engine -> IDLE gen=0 (session gen=0 armed=false) pos=0 dur=null"))
        total = self.total(text)
        self.assertEqual(1, total["died_while_playing"])
        self.assertEqual(1, total["died_after_crash"])
        self.assertEqual(0, total["audible_stops"])

    def test_a_stop_long_after_a_crash_is_its_own_stop(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + at("10:00:10.000", "Crash", "uncaught on player-queue-1")
                + state("10:01:00.500", "PAUSED", 1)
                + at("10:03:00.000", "Session", "engine -> IDLE gen=0 (session gen=0 armed=false) pos=0 dur=null"))
        total = self.total(text)
        self.assertEqual(1, total["audible_stops"])
        self.assertEqual(0, total["died_while_playing"])

    def test_a_crash_right_before_playing_still_ends_the_process(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + at("10:01:00.000", "Crash", "uncaught on player-queue-1")
                + start("10:01:00.100", 2) + state("10:01:00.130", "PLAYING", 2)
                + at("10:01:06.000", "Session", "engine -> IDLE gen=0 (session gen=0 armed=false) pos=0 dur=null"))
        self.assertEqual(1, self.total(text)["died_after_crash"])

    def test_librespot_moving_on_by_itself_is_not_the_listener(self):
        text = (HEADER + start("10:00:00.000", 1) + state("10:00:01.000", "PLAYING", 1)
                + state("10:01:00.000", "PAUSED", 1)
                + at("10:01:05.000", "Librespot", "librespot advanced to 2 by itself") + start("10:01:05.001", 2))
        total = self.total(text)
        self.assertEqual(1, total["stops_app_moved_on"])
        self.assertEqual(0, total["rescues"])

    def test_text_report_and_events(self):
        code, out = run("--events", "--by", "network", self.trace(PLAYING))
        self.assertEqual(0, code)
        self.assertIn("Audible stops       3:", out)
        self.assertIn("stop, back after tap in 6.0 s (cellular)", out)
        self.assertIn("cellular", out.split("by network")[1])


if __name__ == "__main__":
    unittest.main()
