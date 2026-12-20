#!/usr/bin/env python3
"""GlassPlayer D17: comparable before/after screenshots of 10 screens. Emulator only, 1080p, EN and AR.

Captures debug ScreenMatrixActivity fixtures into DIR/<label>-<name>-<lang>.png, plus detail_cast_similar2 (three more
DOWN presses). `profiles` is the profile picker fixture; `player_overlay` is the player HUD with its settings sheet opened
(WAKE, FORWARD x5 to the last pill, OK; see KEYS). Both builds need the detail "full" and home "library" variants: without them the plain screen renders silently.

Usage: tools/gp-d17-shots.py --label before|after --out DIR [--contact] [--max-seconds N]
       tools/gp-d17-shots.py --contact --out DIR   (contact sheets from existing shots, no adb)
       tools/gp-d17-shots.py --selftest            (no adb)
Exit: 0 done, 1 selftest failed, 2 could not run (app not installed or not running, not an emulator, another walker
running, parent died), 124 --max-seconds expired, 128+N stopped by signal N. A stopped run writes partial-verdict.txt.
"""
import argparse
import importlib.util
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import gp_walker_guard as guard  # noqa: E402

LABELS = ("before", "after")
LOCALES = (("en", "en-US"), ("ar", "ar-KW"))
WIDTH, HEIGHT, DENSITY = 1920, 1080, 320
# (fixture screen, extra `am start` args, ((shot name, DOWN presses before it[, key tokens after them]), ...)) from one launch
# Key tokens are expanded per locale by KEYS. FORWARD is toward the END of a mirrored row: the player overlay walks its
# pills "logically", so physical RIGHT in en but LEFT in ar (PlayerRtl.kt). The fixture is not paused, so the HUD hides
# 4.5 s after launch; WAKE (DOWN, idempotent on a visible HUD) shows it before the walk, otherwise RIGHT would seek.
PILL_WALK = ("WAKE",) + ("FORWARD",) * 5 + ("OK",)  # PLAY..SETTINGS is at most 5 pills (clamped at the last)
KEYS = {
    "WAKE": {"en": "KEYCODE_DPAD_DOWN", "ar": "KEYCODE_DPAD_DOWN"},
    "FORWARD": {"en": "KEYCODE_DPAD_RIGHT", "ar": "KEYCODE_DPAD_LEFT"},
    "OK": {"en": "KEYCODE_DPAD_CENTER", "ar": "KEYCODE_DPAD_CENTER"},
}
LAUNCHES = (
    ("home", (), (("home", 0),)),
    ("browse", (), (("browse", 0),)),
    ("search", ("--es", "state", "comedy"), (("search", 0),)),
    ("detail", ("--es", "variant", "full"), (("detail_top", 0),)),
    ("versions_simple", (), (("detail_versions", 0),)),
    ("detail", ("--es", "variant", "full"), (("detail_cast_similar", 3), ("detail_cast_similar2", 3))),
    ("home", ("--es", "variant", "library"), (("library", 0),)),
    ("settings", (), (("settings", 0),)),
    ("profiles", (), (("profiles", 0),)),
    ("player", (), (("player_overlay", 0, PILL_WALK),)),
)
NAMES = tuple(shot[0] for _, _, shots in LAUNCHES for shot in shots)
SHEET_ROWS = tuple(name for name in NAMES if name != "detail_cast_similar2")
CELL_W, CELL_H, LEFT, TOP, GAP = 640, 360, 200, 40, 8


def load_gate():
    """gp-d6-reach.py owns the adb helpers, the emulator serial and the display reset."""
    spec = importlib.util.spec_from_file_location("gp_d6_reach", HERE / "gp-d6-reach.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def screenshot(gate, path):
    done = subprocess.run(gate.A + ["exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    if done.returncode != 0 or not done.stdout.startswith(b"\x89PNG"):
        raise RuntimeError("screencap failed")
    path.write_bytes(done.stdout)


def capture(gate, label, out, taken):
    """The device part; only ever runs inside guard.run_guarded(). Appends each finished shot to `taken`."""
    if gate.adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        print("ERROR emulator-5554 is not an emulator", file=sys.stderr)
        return 2
    if "versionName=" not in gate.adb("shell", "dumpsys", "package", gate.PKG):
        print(f"ERROR {gate.PKG} is not installed", file=sys.stderr)
        return 2
    out.mkdir(parents=True, exist_ok=True)
    (out / "partial-verdict.txt").unlink(missing_ok=True)  # an earlier stopped run's
    # an earlier run's shots of this label must not pass for this one's
    for lang, _ in LOCALES:
        for name in NAMES:
            (out / f"{label}-{name}-{lang}.png").unlink(missing_ok=True)
    gate.adb("shell", "wm", "size", f"{WIDTH}x{HEIGHT}")
    gate.adb("shell", "wm", "density", str(DENSITY))
    gate.adb("shell", "settings", "put", "system", "font_scale", "1.0")
    for lang, locale in LOCALES:
        gate.set_locale(locale)
        for screen, extra, shots in LAUNCHES:
            gate.adb("shell", "am", "force-stop", gate.PKG)
            started = gate.adb("shell", "am", "start", "-n", gate.ACTIVITY, "--es", "screen", screen, *extra)
            if "Error" in started:
                raise RuntimeError(f"am start failed: {started.strip()}")
            gate.time.sleep(4)
            for name, downs, *rest in shots:
                for press in range(downs):
                    if press:
                        gate.time.sleep(1)
                    gate.adb("shell", "input", "keyevent", "KEYCODE_DPAD_DOWN")
                if downs:
                    gate.time.sleep(2)
                for token in (rest[0] if rest else ()):
                    gate.adb("shell", "input", "keyevent", KEYS[token][lang])
                    gate.time.sleep(0.5)
                if rest:
                    gate.time.sleep(2)  # the sheet slides in
                gate.adb("shell", "pidof", gate.PKG)  # raises if the app died: not a shot of this screen
                path = out / f"{label}-{name}-{lang}.png"
                screenshot(gate, path)
                taken.append(path)
                print(f"{name}-{lang}: {path}", flush=True)
    return 0


def load_pil():
    try:
        from PIL import Image, ImageDraw
    except ImportError:
        return None
    return Image, ImageDraw


def contact(out, pil):
    """One sheet per locale, before on the left and after on the right. Without PIL, only the file list."""
    out.mkdir(parents=True, exist_ok=True)
    for lang, _ in LOCALES:
        rows = [(name, [out / f"{label}-{name}-{lang}.png" for label in LABELS]) for name in SHEET_ROWS]
        missing = sum(not path.is_file() for _, paths in rows for path in paths)
        if pil is None:
            listing = out / f"contact-{lang}.txt"
            listing.write_text("".join(f"{path}{'' if path.is_file() else ' (missing)'}\n"
                                       for _, paths in rows for path in paths), encoding="utf-8")
            print(f"PIL missing: {listing} missing={missing}")
            continue
        image_module, draw_module = pil
        sheet = image_module.new("RGB", (LEFT + 2 * CELL_W + GAP, TOP + len(rows) * (CELL_H + GAP)), "white")
        draw = draw_module.Draw(sheet)
        for column, label in enumerate(LABELS):
            draw.text((LEFT + column * (CELL_W + GAP) + CELL_W // 2, TOP // 2), label, fill="black")
        for row, (name, paths) in enumerate(rows):
            top = TOP + row * (CELL_H + GAP)
            draw.text((8, top + CELL_H // 2), name, fill="black")
            for column, path in enumerate(paths):
                left = LEFT + column * (CELL_W + GAP)
                if path.is_file():
                    with image_module.open(path) as shot:
                        sheet.paste(shot.convert("RGB").resize((CELL_W, CELL_H)), (left, top))
                else:
                    draw.rectangle((left, top, left + CELL_W - 1, top + CELL_H - 1), fill="gray")
                    draw.text((left + CELL_W // 2, top + CELL_H // 2), "missing", fill="white")
        target = out / f"contact-{lang}.png"
        sheet.save(target)
        print(f"contact {target} missing={missing}")


def selftest():
    bad = []
    if len(SHEET_ROWS) != 10 or len(NAMES) != 11 or len(set(NAMES)) != len(NAMES) \
            or not {"profiles", "player_overlay"} <= set(SHEET_ROWS):
        bad.append(f"shot names: {NAMES}")
    tokens = {token for _, _, shots in LAUNCHES for shot in shots for token in (shot[2] if len(shot) > 2 else ())}
    if not tokens <= set(KEYS) or any(set(keys) != {lang for lang, _ in LOCALES} for keys in KEYS.values()):
        bad.append(f"key tokens: {sorted(tokens)}")
    # an unknown screen name renders Home without any error, so every launched one needs its own branch
    source = load_gate().MATRIX.read_text(encoding="utf-8")
    body = source.split("private fun Screen(name: String)", 1)[1].split("private fun Home(", 1)[0]
    wanted = {screen for screen, _, _ in LAUNCHES}
    wanted |= {extra[2] for _, extra, _ in LAUNCHES if extra[1:2] == ("variant",)}
    absent = sorted(name for name in wanted if f'"{name}"' not in body)
    if absent:
        bad.append(f"no fixture for: {absent}")
    with tempfile.TemporaryDirectory() as folder:
        out = Path(folder)
        contact(out, None)
        listed = (out / "contact-ar.txt").read_text(encoding="utf-8").splitlines()
        if len(listed) != 20 or not all(line.endswith("(missing)") for line in listed):
            bad.append("file list is wrong")
        pil = load_pil()
        if pil:
            contact(out, pil)
            if not (out / "contact-en.png").is_file():
                bad.append("no contact sheet written")
    print(f"selftest {'FAIL ' + str(bad) if bad else 'PASS'}")
    return 1 if bad else 0


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--label", choices=LABELS)
    parser.add_argument("--out", type=Path, metavar="DIR")
    parser.add_argument("--contact", action="store_true")
    parser.add_argument("--selftest", action="store_true")
    guard.add_max_seconds(parser)
    args = parser.parse_args()
    if args.selftest:
        return selftest()
    if args.out is None:
        parser.error("--out DIR is required")
    if args.label is None and not args.contact:
        parser.error("--label before|after is required to capture (or --contact alone)")
    code = 0
    if args.label:
        gate = load_gate()
        taken = []

        def partial(reason):
            line = (f"PARTIAL VERDICT: INCOMPLETE, not a pass ({reason}). "
                    f"shots_taken={len(taken)} of {len(NAMES) * len(LOCALES)}")
            args.out.mkdir(parents=True, exist_ok=True)
            (args.out / "partial-verdict.txt").write_text(line + "\n", encoding="utf-8")
            print(line, flush=True)

        code = guard.run_guarded(lambda: capture(gate, args.label, args.out, taken), serial=gate.SERIAL,
                                 package=gate.PKG, max_seconds=args.max_seconds,
                                 extra_cleanup=gate.DISPLAY_RESET, on_stop=partial)
    if args.contact and code == 0:
        contact(args.out, load_pil())
    return code


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (RuntimeError, OSError, subprocess.TimeoutExpired) as failure:
        print(f"ERROR {failure}", file=sys.stderr)
        sys.exit(2)
