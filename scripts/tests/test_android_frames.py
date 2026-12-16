"""Exercise the FrameTimeline query and driver without a connected device."""
import importlib.util
import io
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch, MagicMock

SCRIPT = Path(__file__).resolve().parents[1] / "perf/android-frames.py"
spec = importlib.util.spec_from_file_location("android_frames", SCRIPT)
frames = importlib.util.module_from_spec(spec)
spec.loader.exec_module(frames)


class FrameQueryTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            CREATE TABLE process(upid, name);
            INSERT INTO process VALUES (1, 'com.universalmusic.player'), (2, 'other');
            CREATE TABLE actual_frame_timeline_slice(upid, surface_frame_token, ts, jank_type, layer_name, dur);
            CREATE TABLE stats(name, value, severity);
        """)

    def sample(self, token, reason="None", layer="MainActivity", process=1):
        self.db.execute("INSERT INTO actual_frame_timeline_slice VALUES (?, ?, ?, ?, ?, 1)",
                        (process, token, token, reason, layer))

    def result(self):
        return self.db.execute(frames.SQL).fetchone()

    def test_duplicates_mixed_reasons_and_compositor(self):
        self.sample(1, "SurfaceFlinger CPU Deadline Missed")
        self.sample(1, "App Deadline Missed, Display HAL")
        self.sample(1, "Unknown Jank")
        self.sample(2, "Display HAL")
        self.sample(3)
        self.sample(4, "Unknown Jank")
        self.sample(5, process=2)
        self.sample(6, layer=None)
        self.sample(7, layer="Popup")
        self.sample(0)
        row = self.result()
        self.assertEqual((row["frames"], row["janky"], row["pct"], row["first_three"]), (4, 2, 50, 1))
        self.assertIn("Display HAL=1", row["layer_counts"])
        with self.assertRaisesRegex(ValueError, "deadline"):
            frames.validate(row, True)

    def test_minimum_and_missing_classification(self):
        for i in range(1, 200):
            self.sample(i)
        frames.validate(self.result(), True)
        with self.assertRaisesRegex(ValueError, "too few"):
            frames.validate(self.result(), False)
        self.sample(200)
        frames.validate(self.result(), False)
        for label in (None, ""):
            self.sample(201, label)
            with self.assertRaisesRegex(ValueError, "classification"):
                frames.validate(self.result(), False)
            self.db.execute("DELETE FROM actual_frame_timeline_slice WHERE surface_frame_token = 201")

    def test_idle_capture_and_unmatched_layers(self):
        for i in range(1, 210):
            self.sample(i, layer="Popup")
        for first in (True, False):
            with self.assertRaisesRegex(ValueError, "too few"):
                frames.validate(self.result(), first)

    def test_packet_loss(self):
        for token in range(1, 4):
            self.sample(token)
        for name, severity in (("other", "data_loss"), ("traced_buf_trace_writer_packet_loss", "info"),
                               ("traced_buf_chunks_discarded", "info"), ("traced_buf_chunks_overwritten", "info")):
            self.db.execute("DELETE FROM stats")
            self.db.execute("INSERT INTO stats VALUES (?, 1, ?)", (name, severity))
            with self.assertRaisesRegex(ValueError, name):
                frames.validate(self.result(), True)

    def test_median_and_spread(self):
        self.assertEqual(frames.budget([6, 4, 5], 2), dict(median=5, low=4, high=6, passed=True))
        self.assertFalse(frames.budget([5, 5, 1], 1)["passed"])
        self.assertFalse(frames.budget([6, 6, 1])["passed"])
        with self.assertRaises(ValueError):
            frames.budget([1, 2])


class DriverTest(unittest.TestCase):
    def setUp(self):
        self.args = SimpleNamespace(serial="emulator-5564", allow_physical=False, pause_ms=0,
                                    first_open=False, swipe=[[1, 2, 3, 4, 50], [3, 4, 1, 2, 50]])

    def test_device_refusal(self):
        for serial, qemu in (("ABC", "1"), ("emulator-5564", "0")):
            self.args.serial = serial
            with patch.object(frames, "shell", return_value=qemu), self.assertRaisesRegex(ValueError, "physical"):
                frames.check_device(self.args)

    def test_wrong_foreground_and_failed_input_abort(self):
        with patch.object(frames, "shell", return_value="mCurrentFocus=Window{u0 other/.MainActivity}") as shell:
            with self.assertRaisesRegex(ValueError, "foreground"):
                frames.replay(self.args, 10)
            self.assertEqual(shell.call_count, 1)
        with patch.object(frames, "shell", side_effect=["mCurrentFocus=Window{u0 com.universalmusic.player/.MainActivity}",
                                                       subprocess.CalledProcessError(1, "input")]) as shell:
            with self.assertRaises(subprocess.CalledProcessError):
                frames.replay(self.args, 10)
            self.assertEqual(shell.call_count, 2)

    def capture_setup(self):
        self.stem = Path(self.enterContext(tempfile.TemporaryDirectory())) / "trace"
        self.remote = "/data/misc/perfetto-traces/trace.pftrace"
        self.events = []
        self.display = iter(["mActiveModeId=1"] * 2)
        self.thermal = iter(["Thermal Status: 0"] * 2)
        self.ready = self.enterContext(patch.object(frames.select, "select", return_value=([1], [], [])))
        self.start = self.enterContext(patch.object(subprocess, "Popen"))
        self.recorder = self.start.return_value.__enter__.return_value
        self.recorder.stdout.read.side_effect = lambda _: self.events.append("ready") or b"\0"
        self.recorder.poll.return_value = None
        self.recorder.wait.side_effect = lambda **kw: self.events.append("finish") or 0
        self.pull = self.enterContext(patch.object(subprocess, "run", side_effect=self.run_pull))
        self.enterContext(patch.object(subprocess, "check_output", self.output))

    def run_pull(self, cmd, **kwargs):
        self.assertEqual(cmd[3:], ["pull", self.remote, str(self.stem.with_suffix(".pftrace"))])
        self.events.append("pull")

    def output(self, cmd, **kwargs):
        if cmd[0] == "trace_processor":
            self.events.append("query")
            return "frames,janky,loss,unclassified,first_three\n200,8,[NULL],0,0\n"
        self.assertEqual(cmd[:4], ["adb", "-s", "emulator-5564", "shell"])
        if cmd[4] == "input":
            self.events.append(cmd[-5])
            return ""
        if cmd[4] == "rm":
            self.assertEqual(cmd[4:], ["rm", "-f", self.remote])
            self.events.append("rm")
            return ""
        if cmd[-1] == "display":
            return next(self.display)
        if cmd[-1] == "thermalservice":
            return next(self.thermal)
        self.focus = cmd[4:]
        return "mCurrentFocus=Window{u0 com.universalmusic.player/.MainActivity}"

    def test_ready_then_ten_round_trips_then_pull(self):
        self.capture_setup()
        self.assertEqual(frames.capture(self.args, self.stem), 4)
        self.assertIn("--notify-fd", self.start.call_args.args[0])
        self.assertEqual(self.events, ["ready", *(["1", "3"] * 10), "finish", "pull", "rm", "query"])

    def test_first_open_focus_and_tail(self):
        self.capture_setup()
        self.args.first_open = True
        self.args.swipe = self.args.swipe[:1]
        frames.capture(self.args, self.stem)
        self.assertEqual(self.focus, ["dumpsys", "window", "displays"])
        self.assertIn(b"duration_ms: 5050", self.recorder.stdin.write.call_args.args[0])

    def test_failed_pull_removes_trace(self):
        self.capture_setup()
        self.pull.side_effect = subprocess.CalledProcessError(1, "pull")
        with self.assertRaises(subprocess.CalledProcessError):
            frames.capture(self.args, self.stem)
        self.assertEqual(self.events[-2:], ["finish", "rm"])

    def test_failed_readiness_never_sends_input(self):
        self.capture_setup()
        self.recorder.stdout.read.side_effect = [b"\x01"]
        with self.assertRaisesRegex(ValueError, "readiness"):
            frames.capture(self.args, self.stem)
        self.assertEqual(self.events, ["finish", "rm"])

    def test_stuck_recorder_on_abort(self):
        for failure in ("readiness", "replay", "wait"):
            with self.subTest(failure=failure):
                self.capture_setup()
                if failure == "readiness":
                    self.ready.return_value = ([], [], [])
                self.recorder.wait.side_effect = subprocess.TimeoutExpired("adb", 2)
                error = subprocess.TimeoutExpired if failure == "wait" else ValueError
                abort = ValueError("replay") if failure == "replay" else None
                with patch.object(frames, "replay", side_effect=abort), self.assertRaises(error):
                    frames.capture(self.args, self.stem)
                self.recorder.terminate.assert_called_once()
                self.recorder.kill.assert_called_once()
                self.assertEqual(self.events, ["rm"] if failure == "readiness" else ["ready", "rm"])

    def test_unparseable_conditions(self):
        for service in ("display", "thermalservice"):
            with self.subTest(service=service):
                self.capture_setup()
                setattr(self, "thermal" if service == "thermalservice" else service, iter(["unknown\nformat"]))
                with self.assertRaisesRegex(ValueError, service + ".*2 lines"):
                    frames.conditions(self.args, self.stem, "before")

    def test_changed_conditions(self):
        for service, changed in (("display", "mActiveModeId=2"), ("thermal", "Thermal Status: 1")):
            with self.subTest(service=service):
                self.capture_setup()
                setattr(self, service, iter([next(getattr(self, service)), changed]))
                with self.assertRaisesRegex(ValueError, "changed"):
                    frames.capture(self.args, self.stem)

    def test_dry_run_never_contacts_device(self):
        with patch.object(sys, "argv", ["frames", "--serial", "ABC", "--case", "scroll", "--baseline",
                                       "--swipe", "1", "2", "3", "4", "100", "--pause-ms", "20", "--dry-run"]), \
                patch.object(sys, "stdout", new_callable=io.StringIO) as out, patch.object(subprocess, "Popen") as start:
            self.assertEqual(frames.main(), 0)
            start.assert_not_called()
            self.assertIn("adb -s ABC shell input swipe 1 2 3 4 100", out.getvalue())


if __name__ == "__main__":
    unittest.main()
