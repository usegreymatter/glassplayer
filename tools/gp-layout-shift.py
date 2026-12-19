#!/usr/bin/env python3
"""Counts layout shifts on Home after a cold start (emulator-5554 only).

Force-stops the installed app, starts it, and samples uiautomator bounds of every labelled node and scrollable
container every 0.5 s from t=0.5 s to t=6 s. A "shift event" is a pair of consecutive samples in which something
present in both moved or changed size. Nothing is pressed, so any change is the screen settling on its own.

Only counts and timings are printed: on-screen text is used to match nodes between samples and is never written.
adb, package and dump come from gp-d6-reach.py, so the device cannot be changed. gp_walker_guard.py limits the
runtime, keeps one walker per serial, watches the parent, and leaves the app in en-US with no adb forwards.

Usage:  python3 -I tools/gp-layout-shift.py --label after [--runs 3] [--out layout-shift.md] [--max-seconds N]
        python3 -I tools/gp-layout-shift.py --selftest
uiautomator takes about a second or more per dump, so samples run late; the report lists the real sample times.
A shift that happens and settles between two samples is not seen.
"""
import argparse
import importlib.util
import os
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # -I leaves the script's folder off the path
import gp_walker_guard as guard  # noqa: E402

_spec = importlib.util.spec_from_file_location("gp_d6_reach", Path(__file__).resolve().parent / "gp-d6-reach.py")
d6 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(d6)

OUT = os.path.expanduser("~/.hermes/operations/workspaces/gp-d9-logs")
TIMES = [0.5 * i for i in range(1, 13)]


def boxes(root):
    """{(identity, ordinal): bounds} for the app's labelled nodes and scrollable containers."""
    found, seen = {}, {}
    for node in d6.app_nodes(root):
        label = (node.get("text") or node.get("content-desc") or "").strip()
        if not label and node.get("scrollable") != "true":
            continue
        identity = label or "scrollable:" + node.get("class", "")
        seen[identity] = seen.get(identity, 0) + 1
        found[(identity, seen[identity])] = node.get("bounds")
    return found


def count_shifts(samples):
    """(shift events, most nodes moved in one event) over consecutive samples; None entries (failed dumps) are skipped."""
    events = worst = 0
    usable = [s for s in samples if s]
    for before, after in zip(usable, usable[1:]):
        moved = sum(1 for key in before.keys() & after.keys() if before[key] != after[key])
        if moved:
            events += 1
            worst = max(worst, moved)
    return events, worst


def one_run():
    d6.adb("shell", "am", "force-stop", d6.PKG)
    d6.adb("shell", "am", "start", "-n", d6.PKG + "/.MainActivity",
           "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LEANBACK_LAUNCHER")
    started = time.monotonic()
    samples, taken = [], []
    for target in TIMES:
        if taken and taken[-1] >= target:
            continue  # the previous dump already ran past this slot
        time.sleep(max(0.0, target - (time.monotonic() - started)))
        d6.sh("shell", "rm", "-f", "/sdcard/u.xml")
        root = d6.dump()
        taken.append(round(time.monotonic() - started, 1))
        samples.append(None if root is None else boxes(root))
    return samples, taken


def selftest():
    a = {("row", 1): "[0,100][10,200]", ("card", 1): "[0,120][10,190]"}
    b = {("row", 1): "[0,140][10,240]", ("card", 1): "[0,160][10,230]"}
    checks = [
        ("still", count_shifts([a, a, a]), (0, 0)),
        ("one move of two nodes", count_shifts([a, b, b]), (1, 2)),
        ("failed dump skipped", count_shifts([a, None, b]), (1, 2)),
        ("new nodes are not shifts", count_shifts([{}, a, {**a, ("late", 1): "[0,0][1,1]"}]), (0, 0)),
    ]
    bad = [f"{name}: got {got}, want {want}" for name, got, want in checks if got != want]
    print("\n".join(bad) or f"selftest ok ({len(checks)} checks)")
    return 1 if bad else 0


def measure(runs, lines, write):
    """The device part; only ever runs inside guard.run_guarded()."""
    if d6.adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        print("ERROR emulator-5554 is not an emulator", file=sys.stderr)
        return 2
    for run in range(1, runs + 1):
        samples, taken = one_run()
        usable = [s for s in samples if s]
        if len(usable) < 2 or not usable[-1]:
            lines.append(f"| {run} | not measured (fewer than 2 dumps) | - | - | {taken} |")
            continue
        events, worst = count_shifts(samples)
        lines.append(f"| {run} | {events} | {worst} | {len(usable[-1])} | {taken} |")
    write(lines)
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--label", default="after", help="which build is installed, e.g. before / after")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--out", default="layout-shift.md", help="file name inside gp-d9-logs/ (appended)")
    parser.add_argument("--selftest", action="store_true")
    guard.add_max_seconds(parser)
    args = parser.parse_args()
    if args.selftest:
        return selftest()

    lines = [f"\n## {args.label}", "", "| run | shift events | most nodes moved at once | nodes in last sample | sample times (s) |",
             "|---|---|---|---|---|"]
    header = len(lines)

    def write(rows):
        os.makedirs(OUT, exist_ok=True)
        with open(os.path.join(OUT, Path(args.out).name), "a", encoding="utf-8") as report:
            report.write("\n".join(rows) + "\n")
        print("\n".join(rows), flush=True)

    def partial(reason):
        write(lines + [f"PARTIAL VERDICT: INCOMPLETE ({reason}). runs_finished={len(lines) - header} of {args.runs}"])

    return guard.run_guarded(lambda: measure(args.runs, lines, write), serial=d6.SERIAL, package=d6.PKG,
                             max_seconds=args.max_seconds, on_stop=partial)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (RuntimeError, OSError, subprocess.TimeoutExpired) as failure:
        print(f"ERROR {failure}", file=sys.stderr)
        sys.exit(2)
