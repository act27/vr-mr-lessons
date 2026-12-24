import io
import unittest

from scripts.hand_report import COLUMNS, PATH, REPEATS, analyze, demo


def read(*rows):
    return analyze(io.StringIO(",".join(COLUMNS) + "\n" + "\n".join(rows)))


def extended(*rows):
    return analyze(io.StringIO(",".join(COLUMNS + REPEATS) + "\n" + "\n".join(rows)))


def traced(*rows, repeats=False):
    cols = COLUMNS + (REPEATS if repeats else []) + PATH
    return analyze(io.StringIO(",".join(cols) + "\n" + "\n".join(rows)))


class HandReportTests(unittest.TestCase):
    def test_rejected_spike_does_not_refresh_held_pose(self):
        d = traced("200000000,sample,20,1,1,1,,,,,,",
                   "200000000,frame,20,,,,1,1,,20,20,FOLLOW",
                   "210000000,sample,21,1,1,1,,,,,,",
                   "215000000,sample,22,1,1,1,,,,,,",
                   "220000000,frame,21,,,,0,1,0,22,20,HOLD")
        self.assertEqual(d["max_step_context"]["palm_path"], {
            "display_mode": "HOLD", "processed_seq": 22, "accepted_seq": 21, "display_seq": 20,
            "processed_age_ms": 5, "accepted_age_ms": 10, "display_age_ms": 20,
        })
        self.assertEqual(d["palm_path"]["modes"]["HOLD"], 1)
        self.assertEqual(d["palm_path"]["display_age_ms"]["max"], 20)
        self.assertFalse(d["max_step_context"]["wrote"])

    def test_repeats_refer_to_the_display_target(self):
        d = traced("0,sample,0,1,1,1,,,,,,,,,",
                   "10,sample,1,1,1,1,,,,1,0,0,,,",
                   "15,frame,1,,,,1,1,,,,,1,1,PREDICT",
                   "20,sample,2,1,1,1,,,,0,0,0,,,",
                   "25,frame,2,,,,1,1,0,,,,2,1,FADE",
                   "35,frame,2,,,,0,0,,,,,-1,-1,HIDDEN", repeats=True)
        self.assertEqual(d["position_repeats"]["palm_same"]["peak_source"]["same"], True)
        self.assertEqual(d["palm_path"]["display_age_ms"]["n"], 2)
        self.assertEqual(d["palm_path"]["processed_age_ms"]["n"], 2)
        self.assertEqual(d["palm_path"]["accepted_age_ms"]["n"], 3)

    def test_missing_before_first_and_legacy_unknown(self):
        d = traced("0,frame,-1,,,,0,0,,-1,-1,HIDDEN", "5,sample,1,0,0,0,,,,,,",
                   "6,frame,-1,,,,0,0,,1,-1,HIDDEN")
        self.assertIsNone(d["palm_path"]["accepted_age_ms"])
        self.assertIsNone(d["palm_path"]["display_age_ms"])
        self.assertIsNone(read("0,frame,-1,,,,0,0,")["palm_path"])

    def test_rejects_bad_path_or_source_order(self):
        for tail in ("2,1,HOLD", "0,1,HOLD", "1,1,HIDDEN", "1,0,FOLLOW", "1,-1,FADE",
                     "-2,1,HOLD", "1,1,OTHER", "0,0,HOLD", "1,1,", "1,,HOLD"):
            with self.subTest(tail=tail), self.assertRaises(ValueError):
                traced("0,sample,0,1,1,1,,,,,,", "5,sample,1,1,1,1,,,,,,",
                       "10,frame,1,,,,1,1,,1,1,FOLLOW", "20,frame,1,,,,1,1,0," + tail)
        with self.assertRaises(ValueError):
            traced("0,sample,0,1,1,1,,,,1,1,HOLD", "10,frame,0,,,,1,1,,0,0,FOLLOW")

    def test_repeated_positions_are_distinct_from_repeated_ids(self):
        d = extended("0,sample,0,1,1,0,,,,,,", "0,frame,0,,,,1,1,,,,",
                     "10000000,sample,1,1,1,0,,,,1,0,1",
                     "20000000,sample,2,1,1,0,,,,1,0,",
                     "30000000,sample,3,1,1,0,,,,1,0,",
                     "40000000,sample,4,1,1,0,,,,0,0,1",
                     "41000000,sample,5,1,1,0,,,,1,0,1",
                     "42000000,frame,4,,,,1,1,40,,,")
        self.assertEqual(d["same_id_again"], 0)
        stats = d["position_repeats"]
        self.assertEqual(stats["palm_same"],
                         {"compared": 5, "same": 4, "longest_ms": 30, "end_ms": 30,
                          "peak_source": {"same": False, "prior_repeat_ms": 30}})
        self.assertEqual(stats["index_same"]["same"], 0)
        self.assertEqual(stats["middle_same"]["compared"], 3)
        self.assertEqual(stats["middle_same"]["longest_ms"], 11)
        self.assertEqual(stats["middle_same"]["peak_source"]["prior_repeat_ms"], 0)

    def test_unavailable_position_comparisons(self):
        d = extended("0,frame,-1,,,,0,0,,,,")
        for stats in d["position_repeats"].values():
            self.assertEqual(stats["compared"], 0)
            self.assertIsNone(stats["longest_ms"])
            self.assertIsNone(stats["peak_source"])

    def test_bad_position_comparisons(self):
        for row in ("10,sample,1,1,1,0,,,,1,0,x", "10,sample,2,1,1,0,,,,1,0,0",
                    "10,frame,0,,,,1,1,5,,0,"):
            with self.subTest(row=row), self.assertRaises(ValueError):
                extended("0,sample,0,1,1,0,,,,,,", row, "20,frame,0,,,,1,1,,,,")
        with self.assertRaises(ValueError):
            extended("0,sample,0,1,1,0,,,,1,,", "10,frame,0,,,,1,1,,,,")

    def test_demo(self):
        d = analyze(demo())
        self.assertIsNone(d["position_repeats"])
        self.assertAlmostEqual(d["deliveries"]["mean_hz"], 30)
        self.assertAlmostEqual(d["frames"]["mean_hz"], 90)
        self.assertEqual(d["longest_without_write_frames"], 9)
        self.assertAlmostEqual(d["gaps_ms_in_frame_window"]["write"], 1000/9, places=5)
        self.assertEqual(d["visible_step_mm"]["max"], 50)
        self.assertEqual(d["tips_ok"], 28)
        self.assertEqual(d["same_id_again"], 60)
        p = d["max_step_context"]
        self.assertEqual(p["at_ms"], d["max_step_at_ms"])
        self.assertAlmostEqual(p["frame_interval_ms"], 1000/90, places=5)
        self.assertAlmostEqual(p["write_interval_ms"], 1000/9, places=5)
        self.assertEqual(p["preceding_unwritten_frames"], 9)
        self.assertEqual(p["deliveries_since_frame"], 1)
        self.assertEqual(p["since_previous_write"], {"sample": 4, "root_ok": 4, "tips_ok": 1, "ready": 1})
        self.assertEqual(p["used_age_ms"], 0)
        self.assertTrue(p["wrote"])
        self.assertFalse(p["same_delivery"])

    def test_first_peak_without_previous_write_or_source(self):
        d = read("0,frame,-1,,,,0,1,", "10000000,frame,-1,,,,0,1,4",
                 "30000000,frame,-1,,,,1,1,4")
        p = d["max_step_context"]
        self.assertEqual(p["at_ms"], 10)
        self.assertEqual(p["preceding_unwritten_frames"], 1)
        self.assertFalse(p["wrote"])
        for key in ("write_interval_ms", "since_previous_write", "used_age_ms", "same_delivery"):
            self.assertIsNone(p[key])

    def test_peak_after_frame_gap_with_newer_pending_samples(self):
        d = read("0,sample,0,1,1,1,,,", "0,frame,0,,,,1,1,", "10000000,sample,1,1,0,0,,,",
                 "40000000,sample,2,1,1,0,,,", "60000000,frame,0,,,,1,1,8")
        p = d["max_step_context"]
        self.assertEqual(p["frame_interval_ms"], 60)
        self.assertTrue(p["same_delivery"])
        self.assertEqual(p["used_age_ms"], 60)
        self.assertEqual(p["deliveries_since_frame"], 2)
        self.assertEqual(p["since_previous_write"], {"sample": 2, "root_ok": 2, "tips_ok": 1, "ready": 0})

    def test_tail_and_first_use(self):
        d = read("0,frame,-1,,,,0,0,",
                 "1000000,sample,47,1,1,1,,,",
                 "12000000,frame,47,,,,1,1,",
                 "34000000,sample,48,0,0,0,,,",
                 "36000000,frame,48,,,,1,1,8.5",
                 "240000000,frame,48,,,,0,0,")
        self.assertEqual(d["gaps_ms_in_frame_window"],
                         {"sample": 206, "root": 239, "tips": 239, "write": 204})
        self.assertEqual(d["first_use_ms"]["max"], 11)
        self.assertEqual(d["age_ms"]["max"], 206)
        self.assertEqual(d["max_step_at_ms"], 36)
        self.assertEqual(d["hidden_frames"], 2)

    def test_source_off(self):
        d = read("0,frame,-1,,,,0,0,", "32000000,frame,-1,,,,0,0,")
        self.assertIsNone(d["deliveries"]["mean_hz"])
        self.assertIsNone(d["first_use_ms"])
        self.assertEqual(d["gaps_ms_in_frame_window"]["sample"], 32)
        self.assertEqual(d["no_source"], 2)

    def test_interleaved_append_and_old_consumer(self):
        d = read("20000000,frame,1,,,,1,1,",
                 "1000000,sample,1,1,1,1,,,",
                 "15000000,sample,2,1,1,1,,,",
                 "20000000,press,1,,,,,,",
                 "240000000,cancel,-1,,,,,,")
        self.assertEqual(d["older_than_latest"], 1)
        self.assertEqual(d["edges"], {"press": 1, "release": 0, "cancel": 1})

    def test_no_visible_bridge_over_hidden_frames(self):
        d = read("0,frame,-1,,,,0,1,", "10000000,frame,-1,,,,0,0,",
                 "20000000,frame,-1,,,,0,1,500")
        self.assertIsNone(d["visible_step_mm"])
        self.assertIsNone(d["max_step_context"])

    def test_invalid(self):
        for row in ("1,frame,23,,,,0,0,", "1,frame,-1,,,,0,0,2", "-1,frame,-1,,,,0,1,",
                    "1,press,20,,,,,,\n2,frame,-1,,,,0,0,", "1,release,-1,,,,,,\n2,frame,-1,,,,0,0,",
                    "1,other,-1,,,,,,", "1,frame,-1,,,,0,1,nan", "1,frame,-1,,,,0,1,-1",
                    "1,frame,-1,,,,0,1,5,6", "1,frame,-1,,,,,1,",
                    "1,sample,1,1,1,1,,,\n2,sample,1,1,1,1,,,\n3,frame,1,,,,0,1,"):
            with self.subTest(row=row), self.assertRaises(ValueError):
                read(row)
