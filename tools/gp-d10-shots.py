#!/usr/bin/env python3
"""GlassPlayer D10: screenshots and layout checks of the TV Search screen. Emulator only, 1080p, EN and AR.

Captures the four Search fixture states of the debug ScreenMatrixActivity and asserts, from uiautomator bounds:
the header ends within 22% of the screen height, the grid starts below it, and at least two rows of six full
cards are inside the grid viewport.

Usage: tools/gp-d10-shots.py [--max-seconds N]
       tools/gp-d10-shots.py --selftest   (no adb)
Exit: 0 all pass, 1 any FAIL, 2 could not run (app not installed, not an emulator, another walker running, parent
died), 124 --max-seconds expired, 128+N stopped by signal N. A stopped run writes partial-verdict.txt.
"""
import argparse
import importlib.util
import os
import re
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import gp_walker_guard as guard  # noqa: E402

OUT = Path(os.path.expanduser("~/.hermes/operations/receipts/glassplayer/d10-evidence"))
# file-name state -> the fixture's `--es state` value
STATES = (("person", "person"), ("person-movies", "person_films"), ("person-shows", "person_shows"),
          ("comedy", "comedy"))
LOCALES = (("en", "en-US"), ("ar", "ar-KW"))
WIDTH, HEIGHT, DENSITY = 1920, 1080, 320
MAX_HEADER = 0.22
COLUMNS, FULL_ROWS = 6, 2


def load_gate():
    """gp-d6-reach.py owns the adb helpers, the emulator serial and the display reset."""
    spec = importlib.util.spec_from_file_location("gp_d6_reach", HERE / "gp-d6-reach.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def bounds(node):
    return tuple(map(int, re.findall(r"-?\d+", node.get("bounds"))))


def check(tagged, height):
    """[tagged] is tag name -> (left, top, right, bottom). Returns (failures, summary)."""
    header, grid = tagged.get("header"), tagged.get("grid")
    if header is None or grid is None:
        return ["header or grid not found (is the installed build current?)"], ""
    cards = [box for name, box in tagged.items() if re.fullmatch(r"result_\d+", name)]
    fails = []
    fraction = header[3] / height
    if fraction > MAX_HEADER:
        fails.append(f"header is {fraction:.1%} of the screen (max {MAX_HEADER:.0%})")
    if grid[1] < header[3] - 1:
        fails.append(f"grid top {grid[1]} is under the header bottom {header[3]}")
    # uiautomator bounds are the visible part, so a cut card is shorter than a whole one.
    tallest = max((b[3] - b[1] for b in cards), default=0)
    full = [b for b in cards if b[3] - b[1] >= tallest - 2 and b[1] >= grid[1] and b[3] <= grid[3]]
    rows = {}
    for box in full:
        rows.setdefault(box[1], set()).add(box[0])
    whole = sum(1 for lefts in rows.values() if len(lefts) == COLUMNS)
    if any(len(lefts) > COLUMNS for lefts in rows.values()) or whole < FULL_ROWS:
        fails.append(f"full rows of {COLUMNS}: {whole} (need {FULL_ROWS}); "
                     f"row sizes {[len(rows[top]) for top in sorted(rows)]}")
    return fails, f"header={fraction:.1%} full_rows={whole} cards_seen={len(cards)}"


def tagged_nodes(gate, root):
    prefix = "reach:search:"
    out = {}
    for node in gate.app_nodes(root):
        tag = node.get("resource-id", "").split("/")[-1]
        if tag.startswith(prefix):
            out[tag[len(prefix):]] = bounds(node)
    return out


def screenshot(gate, path):
    done = subprocess.run(gate.A + ["exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    if done.returncode != 0 or not done.stdout.startswith(b"\x89PNG"):
        raise RuntimeError("screencap failed")
    path.write_bytes(done.stdout)


def selftest():
    def screen(header_bottom, columns, card_heights):
        tagged = {"header": (0, 0, 1920, header_bottom), "grid": (0, header_bottom, 1920, 1080)}
        top, n = header_bottom + 12, 0
        for height in card_heights:
            for col in range(columns):
                tagged[f"result_{n}"] = (96 + col * 290, top, 364 + col * 290, top + height)
                n += 1
            top += height + 20
        return tagged

    bad = []
    if check(screen(208, 6, [346, 346, 120]), 1080)[0]:
        bad.append("a good screen failed")
    if not check(screen(300, 6, [346, 346]), 1080)[0]:
        bad.append("a tall header passed")
    if not check(screen(208, 5, [346, 346]), 1080)[0]:
        bad.append("five columns passed")
    if not check(screen(208, 6, [500, 340]), 1080)[0]:
        bad.append("a cut second row passed")
    if not check({}, 1080)[0]:
        bad.append("a missing screen passed")
    print(f"selftest {'FAIL ' + str(bad) if bad else 'PASS'}")
    return 1 if bad else 0


def capture(gate, results):
    """The device part; only ever runs inside guard.run_guarded(). Appends one failed-flag per finished shot."""
    if gate.adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        print("ERROR emulator-5554 is not an emulator", file=sys.stderr)
        return 2
    if "versionName=" not in gate.adb("shell", "dumpsys", "package", gate.PKG):
        print(f"ERROR {gate.PKG} is not installed", file=sys.stderr)
        return 2
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "partial-verdict.txt").unlink(missing_ok=True)  # an earlier stopped run's
    gate.adb("shell", "wm", "size", f"{WIDTH}x{HEIGHT}")
    gate.adb("shell", "wm", "density", str(DENSITY))
    gate.adb("shell", "settings", "put", "system", "font_scale", "1.0")
    for lang, locale in LOCALES:
        gate.set_locale(locale)
        for name, state in STATES:
            gate.adb("shell", "am", "force-stop", gate.PKG)
            out = gate.adb("shell", "am", "start", "-n", gate.ACTIVITY, "--es", "screen", "search",
                           "--es", "state", state)
            if "Error" in out:
                raise RuntimeError(f"am start failed: {out.strip()}")
            gate.time.sleep(4)
            screenshot(gate, OUT / f"after-{name}-{lang}.png")
            fails, summary = check(tagged_nodes(gate, gate.fresh_dump()), HEIGHT)
            results.append(bool(fails))
            print(f"{name}-{lang}: {'FAIL ' + '; '.join(fails) if fails else 'PASS'} {summary}", flush=True)
    print(f"FAILED: {sum(results)} of {len(STATES) * len(LOCALES)}; screenshots in {OUT}")
    return 1 if any(results) else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--selftest", action="store_true")
    guard.add_max_seconds(parser)
    args = parser.parse_args()
    if args.selftest:
        return selftest()
    gate = load_gate()
    results = []

    def partial(reason):
        line = (f"PARTIAL VERDICT: INCOMPLETE, not a pass ({reason}). "
                f"checks_finished={len(results)} of {len(STATES) * len(LOCALES)} failed={sum(results)}")
        OUT.mkdir(parents=True, exist_ok=True)
        (OUT / "partial-verdict.txt").write_text(line + "\n", encoding="utf-8")
        print(line, flush=True)

    return guard.run_guarded(lambda: capture(gate, results), serial=gate.SERIAL, package=gate.PKG,
                             max_seconds=args.max_seconds, extra_cleanup=gate.DISPLAY_RESET, on_stop=partial)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (RuntimeError, OSError, subprocess.TimeoutExpired) as failure:
        print(f"ERROR {failure}", file=sys.stderr)
        sys.exit(2)
