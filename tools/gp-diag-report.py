#!/usr/bin/env python3
"""Per-screen smoothness table from a GlassPlayer Flight Recorder export.

Usage: gp-diag-report.py [FILE]   (stdin when FILE is omitted or "-")
Accepts the text export, the JSON export or the on-device tab-separated log.
"""
import json
import re
import statistics
import sys

SCREENS = ["home", "browse", "search", "detail", "player-overlay"]
EVENT = re.compile(r"\b(screen_frames|screen_open)(?:\s*\|\s*|\t)(.*)$")


REQUIRED = {
    "screen_frames": {"screen": str, "frames": int, "janky": float, "p50": float, "p90": float},
    "screen_open": {"screen": str, "ms": float},
}


def _is_valid(event, fields):
    try:
        for key, kind in REQUIRED[event].items():
            kind(fields[key])
        float(fields.get("hz", 0))
    except (KeyError, ValueError):
        return False
    return True


def parse_report(text):
    """Returns ([(event, {field: value})], count of malformed lines or entries that were skipped)."""
    skipped = 0
    rows = None
    if text.lstrip().startswith("{"):
        try:
            entries = json.loads(text).get("entries", [])
            rows = [(e.get("event"), str(e.get("detail", ""))) for e in entries if isinstance(e, dict)]
            skipped += len(entries) - len(rows)
        except (ValueError, TypeError):
            skipped += 1  # broken JSON (e.g. a cut-off export): salvage what reads as plain lines
    if rows is None:
        rows = [m.groups() for m in map(EVENT.search, text.splitlines()) if m]
    events = []
    for event, detail in rows:
        if event not in ("screen_frames", "screen_open"):
            continue
        fields = dict(part.split("=", 1) for part in detail.split() if "=" in part)
        if _is_valid(event, fields):
            events.append((event, fields))
        else:
            skipped += 1
    return events, skipped


def parse_events(text):
    """Returns [(event, {field: value})] for every well-formed smoothness line."""
    return parse_report(text)[0]


def summarize(events):
    """One row per screen. janky / p50 / p90 are frame-weighted means of the logged windows."""
    rows = []
    for screen in SCREENS:
        windows = [f for e, f in events if e == "screen_frames" and f.get("screen") == screen]
        opens = [float(f["ms"]) for e, f in events if e == "screen_open" and f.get("screen") == screen and "ms" in f]
        if not windows and not opens:
            continue
        frames = sum(int(w["frames"]) for w in windows)

        def weighted(key):
            return sum(float(w[key]) * int(w["frames"]) for w in windows) / frames if frames else None

        rows.append({
            "screen": screen,
            "windows": len(windows),
            "frames": frames,
            "janky": weighted("janky"),
            "p50": weighted("p50"),
            "p90": weighted("p90"),
            "hz": "/".join(sorted({w["hz"] for w in windows if "hz" in w}, key=float)) or None,
            "opens": len(opens),
            "open_p50": statistics.median(opens) if opens else None,
            "open_max": max(opens) if opens else None,
        })
    return rows


def render(rows):
    if not rows:
        return "No smoothness events found."
    columns = [
        ("screen", "screen", "{}"), ("windows", "windows", "{}"), ("frames", "frames", "{}"),
        ("janky", "janky%", "{:.1f}"), ("p50", "p50 ms", "{:.1f}"), ("p90", "p90 ms", "{:.1f}"),
        ("hz", "Hz", "{}"), ("opens", "opens", "{}"), ("open_p50", "open p50 ms", "{:.0f}"),
        ("open_max", "open max ms", "{:.0f}"),
    ]
    table = [[title for _, title, _ in columns]]
    for row in rows:
        table.append(["-" if row[key] is None else fmt.format(row[key]) for key, _, fmt in columns])
    widths = [max(len(line[i]) for line in table) for i in range(len(columns))]
    return "\n".join("  ".join(cell.ljust(w) for cell, w in zip(line, widths)).rstrip() for line in table)


def main(argv):
    if len(argv) > 1 and argv[1] != "-":
        with open(argv[1], encoding="utf-8", errors="replace") as handle:
            text = handle.read()
    else:
        text = sys.stdin.read()
    events, skipped = parse_report(text)
    print(render(summarize(events)))
    if skipped:
        print(f"Skipped {skipped} malformed line(s).")


if __name__ == "__main__":
    main(sys.argv)
