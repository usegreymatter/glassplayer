#!/usr/bin/env python3
"""GlassPlayer D6 gate: the D5 D-pad reachability gate plus Arabic label coverage and RTL flip.

The walk, profiles, required() lists and default screens are those of the D5 gate. Emulator only.
In rtl_ar, each screen also gets a coverage check after its walk, and the RTL flip runs after the walks.
After the run, logcat is read once: only GlassPlayer's own deaths (a FATAL EXCEPTION block whose
`Process:` line names com.glassplayer.tv) and its own VerifyErrors fail the gate. uiautomator's crashes, which the
walker itself provokes, are not the app's. One walker at a time (lock file gp-d6-logs/walker.lock).

Usage: tools/gp-d6-reach.py [--profiles rtl_ar] [--screens home,qr] [--out fail-before.md] [--wait]
       tools/gp-d6-reach.py --selftest   (no adb)
Exit: 0 all pass, 1 any FAIL, 2 could not run (including: another walker holds the lock and --wait is not given).
"""
import argparse
import fcntl
import os
import re
import signal
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET  # parses only the emulator's own uiautomator dump
from pathlib import Path

OUT = os.path.expanduser("~/.hermes/operations/workspaces/gp-d6-logs")
A = ["adb", "-s", "emulator-5554"]  # fixed on purpose: no flag can point this at a real device
PKG = "com.glassplayer.tv"
ACTIVITY = PKG + "/.debug.ScreenMatrixActivity"
REPO = Path(__file__).resolve().parent.parent
MATRIX = REPO / "app/src/debug/java/com/glassplayer/tv/debug/ScreenMatrixActivity.kt"
PROFILES = [("720p", "1280x720", 213, "1.0", "en-US"), ("1080p", "1920x1080", 320, "1.0", "en-US"),
            ("font1.3", "1920x1080", 320, "1.3", "en-US"), ("rtl_ar", "1920x1080", 320, "1.0", "ar-KW")]
# "player" and "screensaver" are not gated by default; pass them with --screens.
SCREENS = ["home", "detail", "versions_simple", "versions_full", "settings", "profiles", "kids", "qr", "qr_modal",
           "first_run", "first_run_connected", "search"]
MAXPRESS = 40
COVERAGE_MOVES = 3

ARABIC = re.compile("[\u0600-\u06ff]")
BIDI = re.compile("[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]")
URLISH = re.compile(
    r"https?://\S+|(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?|"
    r"(?<![\w.])(?:[a-z0-9-]+\.)+[a-z]{2,}(?![\w])(?::\d+)?(?:/\S*)?"
)
TECH = re.compile(  # picture and sound names stay Latin in Arabic; (?<=\d)p covers 2160p/1080p/720p
    r"(?<![A-Za-z])(?:GlassPlayer|4K|8K|Full[ \u00a0]HD|FHD|UHD|HD|SD|HDR10\+?|HDR|SDR|DV|Dolby|Atmos|Vision|"
    r"HEVC|H\.264|AV1|EAC3|AC3|DTS|TrueHD|Hz|fps|kbps|Mbps|GB|MB|(?<=\d{3})p|(?<=\d{4})p)(?![A-Za-z])",
    re.IGNORECASE,
)


# ---- D5 reachability walk ----

def sh(*a): return subprocess.run(A + list(a), capture_output=True, text=True, timeout=60).stdout


def dump():
    sh("shell", "uiautomator", "dump", "/sdcard/u.xml")
    x = sh("shell", "cat", "/sdcard/u.xml"); i = x.find("<?xml")
    try: return ET.fromstring(x[i:])
    except Exception: return None


def focused_tag(root):
    for n in root.iter("node"):
        if n.get("focused") == "true":
            return n.get("resource-id", "").split("/")[-1] or "(untagged)"
    return None


def required(screen):
    # required tags come from the debug activity: `am start ... --es screen X --ez dump_required true` logs them
    src = open(os.path.expanduser("~/glassplayer-audit/app/src/debug/java/com/glassplayer/tv/debug/ScreenMatrixActivity.kt")).read()
    block = src.split("REQUIRED_TAGS: Map<String, List<String>> = mapOf(")[1].split("const val LAN")[0]
    m = re.search(r'"' + re.escape(screen) + r'"\s+to\s+listOf\(([^)]*)\)', block, re.S)
    sh("shell", "am", "force-stop", PKG)
    sh("shell", "am", "start", "-n", PKG + "/.debug.ScreenMatrixActivity", "--es", "screen", screen)
    time.sleep(4)
    return [f"reach:{screen}:{n}" for n in re.findall(r'"([^"]+)"', m[1])] if m else None


def walk(screen):
    req = required(screen)
    if req is None: return None, ["NO_REQUIRED_LIST_LOGGED"]
    got = set(); budget = [500]
    def look():
        r = dump(); budget[0] -= 1
        ft = focused_tag(r) if r is not None else None
        if ft: got.add(ft)
        return set(req) <= got
    if look(): return req, []
    # entry-point seeds (D5 reset): from the start focus, first key X then a vertical run each way
    for first in ("KEYCODE_DPAD_RIGHT", "KEYCODE_DPAD_LEFT", "KEYCODE_DPAD_UP", "KEYCODE_DPAD_DOWN"):
        sh("shell", "am", "force-stop", PKG)
        sh("shell", "am", "start", "-n", PKG + "/.debug.ScreenMatrixActivity", "--es", "screen", screen)
        time.sleep(4)
        sh("shell", "input", "keyevent", first); time.sleep(0.6)
        if look(): return req, []
        for hz in ("KEYCODE_DPAD_LEFT", "KEYCODE_DPAD_RIGHT"):
            for _ in range(6):
                sh("shell", "input", "keyevent", hz); time.sleep(0.5)
                if look(): return req, []
        for vert in ("KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_UP"):
            for _ in range(12):
                sh("shell", "input", "keyevent", vert); time.sleep(0.5)
                if look(): return req, []
            for hz in ("KEYCODE_DPAD_RIGHT", "KEYCODE_DPAD_LEFT"):
                for _ in range(6):
                    sh("shell", "input", "keyevent", hz); time.sleep(0.5)
                    if look(): return req, []
    # pure vertical pass first (sidebars, lists), then back
    for vert in ("KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_UP"):
        for _ in range(14):
            sh("shell", "input", "keyevent", vert); time.sleep(0.25)
            if look(): return req, []
    # boustrophedon sweep: along a row both ways, step DOWN, repeat; then back UP the same way
    for vert in ("KEYCODE_DPAD_DOWN", "KEYCODE_DPAD_UP", "KEYCODE_DPAD_DOWN"):
        for row in range(14):
            for horiz in ("KEYCODE_DPAD_RIGHT", "KEYCODE_DPAD_LEFT"):
                for _ in range(9):
                    sh("shell", "input", "keyevent", horiz); time.sleep(0.25)
                    if look() or budget[0] <= 0: return req, sorted(set(req) - got)
            sh("shell", "input", "keyevent", vert); time.sleep(0.25)
            if look() or budget[0] <= 0: return req, sorted(set(req) - got)
    return req, sorted(set(req) - got)


# ---- D6: Arabic coverage and RTL flip ----

def read_matrix():
    """Returns (screen -> required tag names, seed-data strings, seed titles) from the debug activity."""
    src = MATRIX.read_text(encoding="utf-8")
    block = src.split("REQUIRED_TAGS: Map<String, List<String>> = mapOf(", 1)[1].split("const val LAN", 1)[0]
    tags = {m[1]: re.findall(r'"(\w+)"', m[2]) for m in re.finditer(r'"(\w+)" to listOf\(([^)]*)\)', block)}
    long_title = re.search(r'const val LONG_TITLE = "([^"]+)"', src)[1]
    overview = re.search(r'overview = "([^"]+)"', src)[1]
    names = re.findall(r'UserProfile\([^)]*?name = "([^"]+)"', src)
    movies = int(re.search(r"val movies = \(1\.\.(\d+)\)", src)[1])
    streams = int(re.search(r"fun streams\(\)[^=]*= \(1\.\.(\d+)\)", src)[1])
    titles = {long_title, *(f"Sample Film {i}" for i in range(2, movies + 1))}
    data = {overview, *titles, *names, *(n[0] for n in names)}  # n[0]: avatar initial
    data.add(re.search(r'const val PERSON = "([^"]+)"', src)[1])  # the Search fixture's person
    data |= {f"Sample.Film.{'1080p' if i % 3 == 0 else '2160p'}.WEB-DL-FX{i}" for i in range(1, streams + 1)}
    return tags, data, titles


def classify(label, data, titles):
    """'arabic', 'allowed' or 'english'. Length never allows a label: long ones face the same rules."""
    text = BIDI.sub("", label).strip()
    if ARABIC.search(text):
        return "arabic"
    if any(re.match(rf"{re.escape(title)}(?!\w)", text) for title in titles):  # title plus year etc.
        return "allowed"
    for item in sorted(data, key=len, reverse=True):  # exact seed strings, whole words only
        text = re.sub(rf"(?<!\w){re.escape(item)}(?!\w)", " ", text)
    text = TECH.sub(" ", URLISH.sub(" ", text))
    return "english" if any(c.isalpha() for c in text) else "allowed"


def adb(*args):
    """Like sh(), but a failed command raises."""
    done = subprocess.run(A + list(args), capture_output=True, text=True, timeout=60)
    if done.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} -> {done.returncode}: {done.stderr.strip()}")
    return done.stdout


def fresh_dump():
    """Like dump(), but a stale file is never reused and a failed dump raises."""
    for _ in range(4):
        sh("shell", "rm", "-f", "/sdcard/u.xml")
        root = dump()
        if root is not None:
            return root
        time.sleep(1)
    raise RuntimeError("uiautomator dump failed 4 times")


def app_nodes(root):
    return [n for n in root.iter("node") if n.get("package") == PKG]


def labels(root):
    return {v.strip() for n in app_nodes(root) for v in (n.get("text"), n.get("content-desc")) if v and v.strip()}


def center_x(root, tag):
    for n in app_nodes(root):
        if n.get("resource-id", "").split("/")[-1] == tag:
            left, _, right, _ = map(int, re.findall(r"-?\d+", n.get("bounds")))
            return (left + right) // 2
    return None


def set_locale(locale):
    adb("shell", "cmd", "locale", "set-app-locales", PKG, "--locales", locale)
    got = adb("shell", "cmd", "locale", "get-app-locales", PKG)
    if locale not in got:
        raise RuntimeError(f"locale {locale} did not apply: {got.strip()}")


def launch(screen):
    adb("shell", "am", "force-stop", PKG)
    out = adb("shell", "am", "start", "-n", ACTIVITY, "--es", "screen", screen)
    if "Error" in out:
        raise RuntimeError(f"am start failed: {out.strip()}")
    time.sleep(4)


def coverage(screen, data, titles):
    """Fresh dump plus a few D-pad moves, so items below the fold are read too."""
    launch(screen)
    found = labels(fresh_dump())
    if screen != "screensaver":  # any key dismisses it
        for _ in range(COVERAGE_MOVES):
            adb("shell", "input", "keyevent", "KEYCODE_DPAD_DOWN")
            time.sleep(0.5)
            found |= labels(fresh_dump())
    groups = {"arabic": [], "allowed": [], "english": []}
    for label in sorted(found):
        groups[classify(label, data, titles)].append(label)
    return groups


def flip_ok(x_en, x_ar, width, en_on_left):
    if x_en is None or x_ar is None:
        return False
    return (x_en < width / 2 < x_ar) if en_on_left else (x_ar < width / 2 < x_en)


def rtl_flip(width):
    """Settings sidebar is start-aligned (EN left); the home capsule is end-aligned (EN right)."""
    checks = (
        ("rtl_flip", "settings", "reach:settings:sidebar_picture_sound", True),
        ("home_capsule_flip", "home", "reach:home:settings", False),
    )
    lines, ok = [], True
    for title, screen, tag, en_on_left in checks:
        xs = []
        for locale in ("en-US", "ar-KW"):
            set_locale(locale)
            launch(screen)
            xs.append(center_x(fresh_dump(), tag))
        passed = flip_ok(xs[0], xs[1], width, en_on_left)
        ok &= passed
        lines.append(f"{title}={'PASS' if passed else 'FAIL'} x_en={xs[0]} x_ar={xs[1]} width={width} tag={tag}")
    return lines, ok


# ---- crash check and single-walker lock ----

APP_PROCESS = re.compile(rf"Process: {re.escape(PKG)}(?![\w.])")
APP_NAMED = re.compile(rf"{re.escape(PKG)}(?!\w)")  # the package or a class in it, not a longer package name
CRASH_LOOKAHEAD = 12  # the crashing process's own lines after FATAL EXCEPTION in which Process: must appear
APP_PID = re.compile(
    rf"Start proc (\d+):{re.escape(PKG)}(?![\w.])|Process: {re.escape(PKG)}(?::\w+)?, PID: (\d+)"
)
LOG_PID = re.compile(r"^\d\d-\d\d\s+[\d:.]+\s+(\d+)\s")  # logcat's default threadtime format


def count_app_crashes(text):
    """FATAL EXCEPTION blocks that belong to the app: the block's first Process: line names it."""
    lines = text.splitlines()
    count = 0
    for index, line in enumerate(lines):
        if "FATAL EXCEPTION" not in line:
            continue
        pid = LOG_PID.match(line)
        own = 0
        for after in lines[index + 1:]:
            other = LOG_PID.match(after)
            if pid and (not other or other[1] != pid[1]):
                continue  # another process logging in between does not use up the bound
            own += 1
            if own > CRASH_LOOKAHEAD or "FATAL EXCEPTION" in after:
                break
            if "Process: " in after:
                count += bool(APP_PROCESS.search(after))
                break
    return count


def count_verify_errors(text):
    """VerifyError lines naming the app's package or logged by one of its processes."""
    pids = {a or b for a, b in APP_PID.findall(text)}
    count = 0
    for line in text.splitlines():
        if "VerifyError" not in line:
            continue
        pid = LOG_PID.match(line)
        if APP_NAMED.search(line) or (pid and pid[1] in pids):
            count += 1
    return count


def read_logcat():
    done = subprocess.run(A + ["logcat", "-d"], capture_output=True, timeout=120)
    if done.returncode != 0:
        raise RuntimeError(f"adb logcat -d -> {done.returncode}: {done.stderr.decode(errors='replace').strip()}")
    return done.stdout.decode("utf-8", errors="replace")


def acquire_lock(path, wait=False):
    """Exclusive lock held for as long as the returned file stays open; None when another walker has it."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    handle = open(path, "a", encoding="utf-8")
    try:
        fcntl.flock(handle, fcntl.LOCK_EX if wait else fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        handle.close()
        return None
    return handle


def crash_selftest():
    head = "12-19 10:00:00.000  {0}  {0} E AndroidRuntime: "
    uiautomator = "\n".join(head.format(111) + s for s in (
        "FATAL EXCEPTION: main", "PID: 111",
        "java.lang.IllegalStateException: UiAutomationService already registered!"))
    app = "\n".join(head.format(222) + s for s in (
        "FATAL EXCEPTION: main", "Process: com.glassplayer.tv, PID: 222", "java.lang.NullPointerException"))
    verify = head.format(222) + "java.lang.VerifyError: Verifier rejected class androidx.example.Thing"
    named = head.format(333) + "java.lang.VerifyError: Verifier rejected class com.glassplayer.tv.Thing"
    other = head.format(444) + "java.lang.VerifyError: Verifier rejected class com.example.other.Thing"
    lookalike = head.format(555) + "java.lang.VerifyError: Verifier rejected class com.glassplayer.tvother.Thing"
    fatal, rest = app.split("\n", 1)
    interleaved = "\n".join((fatal, *[other] * CRASH_LOOKAHEAD, uiautomator, lookalike, rest))
    started = "12-19 09:59:00.000  500  500 I ActivityManager: Start proc 222:com.glassplayer.tv/u0a99 for activity"
    bad = []
    if count_app_crashes(uiautomator) != 0:
        bad.append("uiautomator FATAL was counted")
    if count_app_crashes("\n".join((uiautomator, app))) != 1:
        bad.append("app FATAL was not counted once")
    if count_app_crashes(interleaved) != 1:
        bad.append("app FATAL with other processes' lines in between was not counted once")
    if count_app_crashes(app.replace("com.glassplayer.tv,", "com.glassplayer.tvother,")) != 0:
        bad.append("another package with the same prefix was counted")
    if count_verify_errors("\n".join((started, verify, named, other, lookalike))) != 2:
        bad.append("VerifyError attribution is wrong")
    with tempfile.TemporaryDirectory() as tmp:
        path = os.path.join(tmp, "walker.lock")
        first = acquire_lock(path)
        second = acquire_lock(path)
        if first is None or second is not None:
            bad.append("a second walker was not refused")
        if first:
            first.close()
        again = acquire_lock(path)
        if again is None:
            bad.append("the lock was not released")
        else:
            again.close()
    return bad


# ---- run ----

def run_profile(profile, screens, data, titles, emit):
    """Returns the number of failures: reach, coverage and flip each count once."""
    pname, size, dens, fs, loc = profile
    sh("shell", "wm", "size", size); sh("shell", "wm", "density", str(dens))
    sh("shell", "settings", "put", "system", "font_scale", fs)
    set_locale(loc)
    fail = 0
    for sc in screens:
        req, miss = walk(sc)
        ok = req is not None and not miss
        fail += 0 if ok else 1
        emit(f"{pname}/{sc}: {'PASS' if ok else 'FAIL'} required={len(req or [])} unreachable={miss}")
        if pname != "rtl_ar":
            continue
        try:
            g = coverage(sc, data, titles)
            total = sum(map(len, g.values()))
            covered = total > 0 and not g["english"]
            detail = (f"arabic_ui_labels={len(g['arabic'])} english_ui_labels={len(g['english'])} {g['english']}"
                      f" allowlisted={len(g['allowed'])} {g['allowed']}" + ("" if total else " (no labels read)"))
        except (RuntimeError, subprocess.TimeoutExpired) as error:
            covered, detail = False, f"ERROR {error}"
        fail += 0 if covered else 1
        emit(f"{pname}/{sc} coverage: {'PASS' if covered else 'FAIL'} {detail}")
    if pname == "rtl_ar":
        try:
            lines, flipped = rtl_flip(int(size.split("x")[0]))
        except (RuntimeError, subprocess.TimeoutExpired) as error:
            lines, flipped = [f"rtl_flip=FAIL ERROR {error}"], False
        for line in lines:
            emit(line)
        fail += 0 if flipped else 1
    return fail


def reset():
    for args in (
        ("wm", "size", "reset"),
        ("wm", "density", "reset"),
        ("settings", "put", "system", "font_scale", "1.0"),
        ("cmd", "locale", "set-app-locales", PKG, "--locales", "en-US"),
    ):
        try:
            adb("shell", *args)
        except Exception as error:  # keep resetting the rest
            print(f"RESET FAILED {' '.join(args)}: {error}", file=sys.stderr)


def selftest(tags, data, titles):
    long_title = max(titles, key=len)
    english = ["Play", "Finish TV Setup", "Kids", "128 min", "Resume Sample Film 2", "Add Kid profile", "Sample",
               "Sample Film 20 minutes left", "Scan this code with your phone to finish setting up"]
    allowed = ["12:34", "85%", "GlassPlayer", "http://example.invalid:8765", "192.0.2.1:8765",
               "\u20664K\u2069 \u00b7 HDR10+ \u00b7 Dolby Vision", "1080p", "2160p \u00b7 12.5 GB",
               "Sample Film 7", "Sample Film 7 (2024)", long_title, long_title + " \u00b7 2024",
               "Fixture overview.", "Sam", "Sample.Film.2160p.WEB-DL-FX1"]
    tokens = ["HD", "Full HD", "FHD", "UHD", "SD", "4K", "8K", "HDR", "HDR10", "HDR10+", "Dolby", "Dolby Vision",
              "Atmos", "SDR", "DV", "2160p", "1080p", "720p"]
    allowed += tokens + [f"\u2066{t}\u2069" for t in tokens]
    allowed += ["4K \u00b7 HDR10 \u00b7 Dolby Atmos", "\u2066UHD\u2069 \u00b7 \u2066DV\u2069 | SDR / 720p, 24",
                " \u00b7 ".join(tokens)]
    english += ["Full", "DVD", "SDK", "HD Quality", "Play in HD", "Full screen HD", "Dolby Atmos sound"]
    bad = [s for s in english if classify(s, data, titles) != "english"]
    bad += [s for s in allowed if classify(s, data, titles) != "allowed"]
    bad += [s for s in ["\u062a\u0634\u063a\u064a\u0644", "\u062a\u0634\u063a\u064a\u0644 Netflix"]
            if classify(s, data, titles) != "arabic"]
    if not (flip_ok(200, 1700, 1920, True) and flip_ok(1700, 200, 1920, False)):
        bad.append("flip: mirrored bounds rejected")
    if flip_ok(200, 200, 1920, True) or flip_ok(None, 1700, 1920, True):
        bad.append("flip: unmirrored or missing bounds accepted")
    if not all(tags.get(s) for s in SCREENS):
        bad.append(f"matrix parse: {tags}")
    bad += crash_selftest()
    print(f"selftest {'FAIL ' + str(bad) if bad else 'PASS'} screens={len(tags)} data_strings={len(data)}")
    return 1 if bad else 0


def main():
    tags, data, titles = read_matrix()
    names = [p[0] for p in PROFILES]
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--profiles", default=",".join(names))
    parser.add_argument("--screens", default=",".join(SCREENS))
    parser.add_argument("--out", default="reach-gate.md", help="file name inside gp-d6-logs/")
    parser.add_argument("--selftest", action="store_true")
    parser.add_argument("--wait", action="store_true", help="queue behind a running walker instead of exiting 2")
    args = parser.parse_args()
    if args.selftest:
        return selftest(tags, data, titles)
    profiles, screens = args.profiles.split(","), args.screens.split(",")
    unknown = [p for p in profiles if p not in names] + [s for s in screens if s not in tags]
    if unknown:
        parser.error(f"unknown profile or screen: {unknown}")

    lock = acquire_lock(os.path.join(OUT, "walker.lock"), args.wait)  # held until the process exits
    if lock is None:
        print(f"ERROR another walker is running ({OUT}/walker.lock is locked). Use --wait to queue.", file=sys.stderr)
        return 2
    os.makedirs(OUT, exist_ok=True)
    out = os.path.join(OUT, Path(args.out).name)
    head = subprocess.run(["git", "-C", str(REPO), "rev-parse", "--short", "HEAD"], capture_output=True, text=True)

    with open(out, "w", encoding="utf-8") as report:
        def emit(line):
            print(line, flush=True)
            report.write(line + "\n")
            report.flush()

        if adb("shell", "getprop", "ro.kernel.qemu").strip() != "1":
            emit("ERROR emulator-5554 is not an emulator")
            return 2
        version = re.search(r"versionName=(\S+)", adb("shell", "dumpsys", "package", PKG))
        if not version:
            emit(f"ERROR {PKG} is not installed")
            return 2
        emit("# D6 reachability gate (emulator-5554, DPAD only)")
        emit(f"# repo HEAD {head.stdout.strip()}, installed versionName {version[1]}")
        signal.signal(signal.SIGTERM, lambda *_: sys.exit(2))
        fail = 0
        sh("logcat", "-G", "16M")  # a long walk must not rotate an early crash out of the buffer
        adb("logcat", "-c")  # checked: stale crashes in the buffer would be blamed on this run
        try:
            for profile in PROFILES:
                if profile[0] in profiles:
                    fail += run_profile(profile, screens, data, titles, emit)
        finally:
            reset()
        log = read_logcat()
        crashes, verify_errors = count_app_crashes(log), count_verify_errors(log)
        emit(f"app_crashes={crashes} verify_errors={verify_errors}")
        fail += (crashes > 0) + (verify_errors > 0)
        emit(f"FAILED combos: {fail}")
    return 1 if fail else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (RuntimeError, OSError, subprocess.TimeoutExpired) as failure:
        print(f"ERROR {failure}", file=sys.stderr)
        sys.exit(2)
