import importlib.util
import json
import os
import sys
import unittest

sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location(
    "gp_diag_report", os.path.join(os.path.dirname(os.path.abspath(__file__)), "gp-diag-report.py")
)
report = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(report)

FRAMES_A = "screen=home frames=100 janky=10.0 p50=8.0 p90=20.0 hz=60.00"
FRAMES_B = "screen=home frames=300 janky=2.0 p50=12.0 p90=24.0 hz=60.00"
OPEN = "screen=detail ms=840"


class GpDiagReportTest(unittest.TestCase):
    def test_text_tsv_and_json_exports_parse_alike(self):
        text = f"# header\n[t] [INFO ] [SYSTEM  ] screen_frames | {FRAMES_A}\n[t] [INFO ] [SYSTEM  ] screen_open | {OPEN}\n"
        tsv = f"1\tSYSTEM\tINFO\tscreen_frames\t{FRAMES_A}\n2\tSYSTEM\tINFO\tscreen_open\t{OPEN}\n"
        exported = json.dumps({"entries": [
            {"event": "screen_frames", "detail": FRAMES_A},
            {"event": "screen_open", "detail": OPEN},
            {"event": "first_frame", "detail": "ttff=1ms"},
        ]})
        parsed = report.parse_events(text)
        self.assertEqual(2, len(parsed))
        self.assertEqual(parsed, report.parse_events(tsv))
        self.assertEqual(parsed, report.parse_events(exported))

    def test_windows_are_frame_weighted(self):
        rows = report.summarize([("screen_frames", dict(p.split("=") for p in f.split())) for f in (FRAMES_A, FRAMES_B)])
        self.assertEqual(1, len(rows))
        self.assertEqual(400, rows[0]["frames"])
        self.assertAlmostEqual(4.0, rows[0]["janky"])
        self.assertAlmostEqual(11.0, rows[0]["p50"])

    def test_open_only_screen_renders_dashes(self):
        table = report.render(report.summarize(report.parse_events(f"screen_open | {OPEN}")))
        self.assertIn("detail", table)
        self.assertIn("840", table)
        self.assertIn("-", table)

    def test_malformed_lines_are_skipped_and_counted(self):
        text = "\n".join([
            f"screen_frames | {FRAMES_A}",
            "screen_frames | screen=home frames=abc janky=1.0 p50=1.0 p90=1.0",
            "screen_frames | screen=home frames=10",
            "screen_open | screen=detail ms=",
            f"screen_open | {OPEN}",
        ])
        events, skipped = report.parse_report(text)
        self.assertEqual(2, len(events))
        self.assertEqual(3, skipped)
        self.assertIn("detail", report.render(report.summarize(events)))

    def test_broken_json_does_not_crash(self):
        self.assertEqual(([], 1), report.parse_report('{"entries": ['))
        events, skipped = report.parse_report(json.dumps({"entries": [None, {"event": "screen_open", "detail": OPEN}]}))
        self.assertEqual((1, 1), (len(events), skipped))

    def test_empty_input(self):
        self.assertEqual("No smoothness events found.", report.render([]))


if __name__ == "__main__":
    unittest.main()
