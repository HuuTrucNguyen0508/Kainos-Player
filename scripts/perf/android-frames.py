#!/usr/bin/env python3
r"""Measure a prepared Kainos MainActivity on Android 12+ with Perfetto v59.1.

Example (repeat --swipe for each gesture and return in the cycle):
  android-frames.py --serial emulator-5554 --case library --baseline \
    --swipe 500 1700 500 700 350 --swipe 500 700 500 1700 350 --pause-ms 300

Match skin, queue, art, scroll position, orientation, motion and refresh mode.
Review before/after display and thermal logs. Discard changed conditions.
Use --main BASELINE_JSON on head, or --new-gesture without a baseline.
For --first-open prepare a fresh launch on Library. A stationary swipe taps.
"""
import argparse
import csv
import json
from pathlib import Path
import re
import select
import statistics
import subprocess
import sys
import time
import uuid

APP = "com.universalmusic.player"
CONFIG = """
buffers { size_kb: 32768 fill_policy: RING_BUFFER }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true } } }
duration_ms: %d
"""
SQL = """
WITH samples AS (
  SELECT f.upid, f.surface_frame_token, f.ts, f.layer_name, f.jank_type AS reason
  FROM actual_frame_timeline_slice f JOIN process p USING (upid)
  WHERE p.name = 'com.universalmusic.player' AND f.dur > 0
    AND f.surface_frame_token > 0 AND f.layer_name LIKE '%MainActivity%'
), frames AS (
  SELECT upid, surface_frame_token, min(ts) AS start_ts,
         max(CASE WHEN reason LIKE '%App Deadline Missed%' OR reason LIKE '%Unknown Jank%'
                  THEN 1 ELSE 0 END) AS gated,
         max(reason IS NULL OR reason = '') AS missing
  FROM samples GROUP BY upid, surface_frame_token
), loss AS (
  SELECT group_concat(name || '=' || value) AS errors FROM stats
  WHERE value != 0 AND (severity = 'data_loss' OR name IN
    ('traced_buf_chunks_overwritten','traced_buf_chunks_discarded','traced_buf_trace_writer_packet_loss'))
)
SELECT count(*) AS frames, sum(gated) AS janky, 100.0 * avg(gated) AS pct,
       (SELECT sum(gated) FROM (SELECT gated FROM frames ORDER BY start_ts LIMIT 3)) AS first_three,
       sum(missing) AS unclassified, (SELECT errors FROM loss) AS loss,
       (SELECT group_concat(reason || '=' || n) FROM
         (SELECT reason, count(*) AS n FROM samples GROUP BY reason)) AS layer_counts,
       (SELECT group_concat(DISTINCT layer_name) FROM samples) AS layers
FROM frames;
"""


def validate(row, first_open):
    if row["loss"] not in (None, "[NULL]", ""):
        raise ValueError(f"trace loss: {row['loss']}")
    if int(row["frames"]) < (3 if first_open else 200):
        raise ValueError("too few distinct MainActivity frames")
    if int(row["unclassified"]):
        raise ValueError("missing jank classifications")
    if first_open and int(row["first_three"]):
        raise ValueError("first open missed a deadline in the first three frames")


def budget(values, main=None):
    if len(values) != 3:
        raise ValueError("need three valid traces")
    median = statistics.median(values)
    return dict(median=median, low=min(values), high=max(values),
                passed=median <= 5 and (main is None or median <= main + 3))


def adb(args, *cmd):
    return ["adb", "-s", args.serial, *cmd]


def shell(args, *cmd):
    return subprocess.check_output(adb(args, "shell", *cmd), text=True, timeout=15).strip()


def check_device(args):
    emulator = re.fullmatch(r"emulator-\d+", args.serial) and (
        shell(args, "getprop", "ro.kernel.qemu") or shell(args, "getprop", "ro.boot.qemu")) == "1"
    if not emulator and not args.allow_physical:
        raise ValueError("physical device refused without --allow-physical for this invocation")
    if int(shell(args, "getprop", "ro.build.version.sdk")) < 31:
        raise ValueError("FrameTimeline requires Android 12+")


def foreground(args):
    # Display state retains the focused window, including overlays that can intercept input.
    focus = re.search(r"mCurrentFocus=([^\n]*)", shell(args, "dumpsys", "window", "displays"))
    if not focus or not re.search(rf"\s{re.escape(APP)}/[\w.]*\bMainActivity\b", focus[1]):
        raise ValueError("Kainos MainActivity is not in the foreground")


def replay(args, cycles, recorder=None):
    for _ in range(cycles):
        for swipe in args.swipe:
            foreground(args)
            if recorder and recorder.poll() is not None:
                raise ValueError("capture ended before input")
            output = shell(args, "input", "swipe", *map(str, swipe))
            if output:
                raise ValueError(f"input failed: {output}")
            time.sleep(args.pause_ms / 1000)
    foreground(args)


def conditions(args, stem, phase):
    status = {}
    for service, pattern in (("display", r"mActiveModeId=(\d+)"), ("thermalservice", r"Thermal Status: (\d+)")):
        dump = shell(args, "dumpsys", service)
        stem.with_suffix(f".{phase}.{service}.txt").write_text(dump)
        status[service] = re.findall(pattern, dump)
        if not status[service]:
            raise ValueError(f"unrecognized {service} dump ({len(dump.splitlines())} lines)")
    return status


def record(args, cmd):
    with subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as recorder:
        try:
            # For first open, keep just the gesture and settle, allowing for wireless adb and both focus checks.
            duration = args.swipe[0][-1] + args.pause_ms + 5000 if args.first_open else 20000
            recorder.stdin.write((CONFIG % duration).encode())
            recorder.stdin.close()
            if not select.select([recorder.stdout], [], [], 35)[0] or recorder.stdout.read(1) != b"\0":
                raise ValueError("Perfetto did not confirm capture readiness")
            replay(args, 1 if args.first_open else 10, recorder)
            if recorder.poll() is not None:
                raise ValueError("cycle timing exceeded capture duration")
            if recorder.wait(timeout=30):
                raise ValueError("Perfetto recording failed")
        except BaseException:
            # Popen.__exit__ waits indefinitely unless we stop adb first.
            recorder.terminate()
            try:
                recorder.wait(timeout=2)
            except subprocess.TimeoutExpired:
                recorder.kill()
            raise


def capture(args, stem):
    trace = stem.with_suffix(".pftrace")
    remote = f"/data/misc/perfetto-traces/{trace.name}"
    before = conditions(args, stem, "before")
    cmd = adb(args, "shell", "perfetto", "--notify-fd", "1", "--txt", "-c", "-", "-o", remote)
    try:
        record(args, cmd)
        after = conditions(args, stem, "after")
        subprocess.run(adb(args, "pull", remote, str(trace)), check=True, timeout=60)
    finally:
        shell(args, "rm", "-f", remote)
    csv_text = subprocess.check_output(["trace_processor", "--no-agent", "query", str(trace)],
                                       input=SQL, text=True, timeout=60)
    stem.with_suffix(".csv").write_text(csv_text)
    row, = csv.DictReader(csv_text.splitlines())
    print(row, flush=True)
    if before != after:
        raise ValueError("display mode or thermal status changed during capture")
    validate(row, args.first_open)
    return 100 * int(row["janky"]) / int(row["frames"])


def main():
    parser = argparse.ArgumentParser(allow_abbrev=False, description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--case", required=True)
    parser.add_argument("--swipe", type=int, nargs=5, action="append", required=True,
                        metavar=("X1", "Y1", "X2", "Y2", "MS"))
    parser.add_argument("--pause-ms", type=int, required=True)
    parser.add_argument("--allow-physical", action="store_true")
    parser.add_argument("--dry-run", action="store_true")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--baseline", action="store_true")
    mode.add_argument("--main", type=Path)
    mode.add_argument("--new-gesture", action="store_true")
    mode.add_argument("--first-open", action="store_true")
    args = parser.parse_args()
    if args.pause_ms < 0 or any(min(s) < 0 for s in args.swipe):
        parser.error("coordinates and timings must be nonnegative")
    if args.first_open and len(args.swipe) != 1:
        parser.error("first open requires a single gesture")
    if sum(s[-1] + args.pause_ms for s in args.swipe) >= (20000 if args.first_open else 2000):
        parser.error("gestures will not fit the trace")
    scenario = dict(serial=args.serial, case=args.case, swipe=args.swipe, pause_ms=args.pause_ms)
    baseline = None
    if args.main:
        previous = json.loads(args.main.read_text())
        if previous.get("scenario") != scenario or not previous.get("baseline"):
            parser.error("main must be a matching baseline")
        baseline = budget(previous["values"])["median"]
    if args.dry_run:
        print("first open after 30s idle" if args.first_open else "2 warmups, 3 traces of 10 cycles")
        for swipe in args.swipe:
            print(*adb(args, "shell", "input", "swipe", *map(str, swipe)), "pause ms", args.pause_ms)
        return 0
    check_device(args)
    foreground(args)
    version = subprocess.check_output(["trace_processor", "--version"], text=True).strip()
    run = uuid.uuid4().hex
    directory = Path("logs") / f"android-frames-{run}"
    directory.mkdir(parents=True)
    print(directory, version, scenario, flush=True)
    (directory / "scenario.json").write_text(json.dumps(dict(scenario=scenario, version=version), indent=2))
    if args.first_open:
        time.sleep(30)
    else:
        replay(args, 2)
    values = [capture(args, directory / f"{run}-{i}") for i in range(1 if args.first_open else 3)]
    result = {"passed": True} if args.first_open else budget(values, baseline)
    summary = dict(scenario=scenario, version=version, baseline=args.baseline, first_open=args.first_open,
                   values=values, main_median=baseline, **result)
    (directory / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print(summary, "Review conditions before accepting.")
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
