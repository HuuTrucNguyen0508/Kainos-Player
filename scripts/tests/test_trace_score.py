"""Check what scripts/trace-score.py counts, on a small hand-written phone trace."""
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

TRACE = """\
=== Kainos Player 2026-11-28 | Xiaomi 24122RKC7G | Android 16 (SDK 36) ===
2026-11-28 10:00:00.000 [Session] engine.play 'One' [SPOTIFY] spotify:1 via SPOTIFY gen=1 (main)
2026-11-28 10:00:00.010 [Librespot] playTrack 1 on cellular 5G NSA validated (DefaultDispatcher-worker-1)
2026-11-28 10:00:00.800 [Session] engine -> PLAYING gen=1 (session gen=1 armed=false) pos=0 dur=200000 (main)
2026-11-28 10:00:00.810 [Session] engine -> BUFFERING gen=1 (session gen=1 armed=true) pos=0 dur=200000 (main)
2026-11-28 10:00:00.900 [Session] engine -> PLAYING gen=1 (session gen=1 armed=true) pos=0 dur=200000 (main)
2026-11-28 10:01:00.000 [Librespot] AP connection dropped on cellular 5G NSA validated; librespot is reconnecting (session-packet-receiver)
2026-11-28 10:01:10.000 [Librespot] AP connection dropped on cellular 5G NSA validated; librespot is reconnecting (session-packet-receiver)
2026-11-28 10:01:10.100 [Session] engine -> BUFFERING gen=1 (session gen=1 armed=true) pos=70000 dur=200000 (main)
2026-11-28 10:01:14.100 [Session] engine -> PLAYING gen=1 (session gen=1 armed=true) pos=70000 dur=200000 (main)
2026-11-28 10:02:00.000 [Session] engine -> PAUSED gen=1 (session gen=1 armed=true) pos=116000 dur=200000 (main)
2026-11-28 10:02:05.000 [Session] togglePlayPause buffering=false isPlaying=false (main)
2026-11-28 10:02:05.000 [Session] playTransport buffering=false isPlaying=false engine=PAUSED (main)
2026-11-28 10:02:06.000 [Session] engine -> PLAYING gen=1 (session gen=1 armed=true) pos=116000 dur=200000 (main)
2026-11-28 10:03:00.000 [Session] pauseTransport engine=PLAYING gen=1 track='One' (main)
2026-11-28 10:03:00.010 [Session] engine -> PAUSED gen=1 (session gen=1 armed=true) pos=170000 dur=200000 (main)
2026-11-28 10:10:00.000 [Session] engine.play 'Two' [SPOTIFY] spotify:2 via SPOTIFY gen=2 (main)
2026-11-28 10:10:00.010 [Engine] Spotify Connect playback failed: Spotify in-app playback needs a one-time librespot sign-in. Open Settings. (worker)
2026-11-28 10:10:00.020 [Session] advanceAfterTerminalFailure -> skip to 3 (failed=1) (main)
2026-11-28 10:10:00.030 [Session] engine.play 'Three' [SPOTIFY] spotify:3 via SPOTIFY gen=3 (main)
2026-11-28 10:10:00.040 [Engine] Spotify Connect playback failed: Spotify in-app playback needs a one-time librespot sign-in. Open Settings. (worker)
2026-11-28 10:10:00.050 [Session] advanceAfterTerminalFailure -> skip to 4 (failed=2) (main)
2026-11-28 10:10:00.060 [Session] engine.play 'Four' [SPOTIFY] spotify:4 via SPOTIFY gen=4 (main)
2026-11-28 10:10:00.070 [Session] advanceAfterTerminalFailure -> skip to 5 (failed=3) (main)
2026-11-28 10:10:00.080 [Session] engine.play 'Five' [LOCAL] local:5 via LOCAL gen=5 (main)
2026-11-28 10:10:00.090 [Session] engine -> PLAYING gen=5 (session gen=5 armed=false) pos=0 dur=200000 (main)
2026-11-28 10:20:00.000 [Librespot] AP refused the login: TryAnotherAP (worker)
"""


def run(*args):
    out = io.StringIO()
    with redirect_stdout(out):
        code = trace_score.main(list(args))
    return code, out.getvalue()


class TraceScoreTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.trace = Path(self.dir.name, "playback-trace.log")
        self.trace.write_text(TRACE)

    def tearDown(self):
        self.dir.cleanup()

    def total(self, *extra):
        code, out = run("--json", *extra, str(self.trace))
        self.assertEqual(0, code)
        return json.loads(out)["total"]

    def test_counts_each_kind_once(self):
        total = self.total()
        self.assertEqual(4, total["starts"], "the local start is not a Spotify start")
        self.assertEqual(3, total["failed_starts"])
        self.assertEqual(1, total["drop_episodes"], "drops 10 s apart are one episode")
        self.assertEqual(1, total["drop_episodes_while_playing"])
        # The 4 s stall recovered alone, the pause needed a tap, the user's own pause is not a stop,
        # and the 10 ms start-up flap is ignored.
        self.assertEqual(2, total["audible_stops"])
        self.assertEqual(1, total["stops_recovered_alone"])
        self.assertEqual(1, total["stops_needing_a_tap"])
        self.assertEqual(0, total["stops_never_recovered"])
        self.assertEqual(1, total["skip_cascades"])
        self.assertEqual(3, total["longest_cascade"])
        self.assertEqual(1, total["sign_in_lost"], "two sign-in failures a moment apart are one loss")
        self.assertEqual({"TryAnotherAP": 1}, total["login_refusals"])
        self.assertEqual(0.8, total["start_p50_s"])

    def test_listening_time_stops_at_each_pause(self):
        hours = self.total()["listening_hours"]
        # 10:00:00.8 to 10:03:00, minus the 4 s stall and the 6 s pause, is about 170 s.
        self.assertAlmostEqual(170 / 3600, hours, places=2)

    def test_an_overlapping_export_is_counted_once(self):
        copy = Path(self.dir.name, "playback-trace (2).log")
        copy.write_text(TRACE)
        code, out = run("--json", str(self.trace), str(copy))
        self.assertEqual(0, code)
        self.assertEqual(self.total(), json.loads(out)["total"])

    def test_since_drops_earlier_events(self):
        total = self.total("--since", "2026-11-28 10:05")
        self.assertEqual(3, total["starts"])
        self.assertEqual(0, total["drop_episodes"])
        self.assertEqual(0, total["audible_stops"])

    def test_by_network_splits_the_table(self):
        code, out = run("--json", "--by", "network", str(self.trace))
        self.assertEqual(0, code)
        self.assertEqual(["cellular"], list(json.loads(out)["by_network"]))

    def test_text_report_lists_events(self):
        code, out = run("--events", str(self.trace))
        self.assertEqual(0, code)
        self.assertIn("Audible stops       2:", out)
        self.assertIn("skip cascade of 3", out)
        self.assertIn("Spotify sign-in lost", out)


if __name__ == "__main__":
    unittest.main()
