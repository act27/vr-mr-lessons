import io
import unittest

from scripts.frame_report import analyze, demo, distribution


HEADER = "run,phase,frame,target_hz,interval_ms\n"


def read(rows, tolerance=0):
    return analyze(io.StringIO(HEADER + rows), tolerance)


class FrameReportTests(unittest.TestCase):
    def test_same_distribution_different_jank(self):
        a, b = analyze(demo())["groups"]
        self.assertEqual(a["interval"], b["interval"])
        self.assertEqual(a["over_pct"], 2)
        self.assertEqual((a["longest_over"], a["longest_start"]), (10, 201))
        self.assertEqual((b["longest_over"], b["longest_start"]), (1, 50))

    def test_nearest_rank(self):
        self.assertEqual(distribution(range(100, 0, -1)),
                         dict(n=100, p50_ms=50, p95_ms=95, p99_ms=99, max_ms=100))
        self.assertIsNone(distribution([]))

    def test_budget_equality_and_tolerance(self):
        rows = "a,b,0,80,12.5\na,b,1,80,12.6\n"
        self.assertEqual(read(rows)["groups"][0]["over_count"], 1)
        self.assertEqual(read(rows, 0.1)["groups"][0]["over_count"], 0)

    def test_missing_ids_break_runs(self):
        result = read("a,b,0,100,11\na,b,1,100,11\na,b,4,100,11\n")
        group = result["groups"][0]
        self.assertEqual(result["missing_frame_ids_by_run"], {"a": 2})
        self.assertEqual((group["longest_over"], group["longest_start"]), (2, 0))
        self.assertEqual(group["segments"], 2)

    def test_interleaved_runs(self):
        groups = read("a,b,1,90,12\nc,b,7,90,12\na,b,2,90,12\n")["groups"]
        self.assertEqual([g["longest_over"] for g in groups], [2, 1])

    def test_rate_or_phase_breaks_streak(self):
        result = read("a,p,0,90,20\na,q,1,90,20\na,p,2,90,20\na,p,3,80,20\na,p,4,90,20\n")
        self.assertEqual(len(result["groups"]), 3)
        group = result["groups"][0]
        self.assertEqual((group["segments"], group["longest_over"]), (3, 1))

    def test_missing_channels_not_zero(self):
        csv = HEADER.strip() + ",cpu_ms,other\n甲,打球,1,90,12,,x\n甲,打球,2,90,13,6,x\n"
        group = analyze(io.StringIO(csv))["groups"][0]
        self.assertIsNone(group["gpu"])
        self.assertEqual(group["cpu"]["n"], 1)
        self.assertEqual(group["cpu"]["p95_ms"], 6)

    def test_bad_numbers_and_shape(self):
        for row in ("", "a,p,1,90", "a,p,1,90,12,extra", "a,p,1,0,9", "a,p,1,90,nan",
                    "a,p,1,90,inf", "a,p,1,90,0", "a,p,-1,90,9", ",p,1,90,9",
                    "a,p,1,90,9\na,b,1,90,10", "a,p,3,90,9\na,b,2,90,10"):
            with self.subTest(row=row), self.assertRaises(ValueError):
                read(row)

    def test_invalid_tolerance(self):
        for value in (-1, float("nan"), float("inf")):
            with self.subTest(value=value), self.assertRaises(ValueError):
                analyze(demo(), value)

    def test_duplicate_or_missing_header(self):
        for header in ("run,frame", HEADER.strip() + ",frame"):
            with self.subTest(header=header), self.assertRaisesRegex(ValueError, "表头"):
                analyze(io.StringIO(header + "\n"))
