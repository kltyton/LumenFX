"""Synthetic trace alignment regressions. No client or GL device needed."""
import unittest

from frame_gaps import report


class FrameAlignment(unittest.TestCase):
    def setUp(self):
        self.rows = [dict(sequence=i+1, startedNanos=t, recordingNanos=d)
                     for i, (t, d) in enumerate([(96, 2), (101, 3), (107, 2), (111, 24), (144, 1)])]

    def test_leading_partial_frame(self):
        result = report([5, 5, 32, 4], self.rows, 20)
        gap, = result["gaps"]
        self.assertEqual((-1, 3, 4, 8), (result["traceToFrameOffset"], gap["frame"],
                                        gap["trace"]["sequence"], gap["outside"]))
        self.assertTrue(gap["before"][0] <= 1 <= gap["before"][1])
        self.assertTrue(gap["after"][0] <= 7 <= gap["after"][1])

    def test_absolute_anchors_resolve_regular_cadence(self):
        samples = [dict(sequence=i, startedNanos=100*i+10, recordingNanos=8) for i in range(8)]
        rows = [dict(start_ns=100*i, duration_ns=100, cpu_ns=64) for i in range(1, 7)]
        result = report([100]*6, samples, 100, rows)
        gap = result["gaps"][2]
        self.assertEqual((300, 64, [10, 10], [82, 82]),
                         (gap["startNanos"], gap["threadCpuNanos"], gap["before"], gap["after"]))
        samples[3]["recordingNanos"] = 91
        with self.assertRaisesRegex(ValueError, "does not fit"):
            report([100]*6, samples, 100, rows)
        rows[2]["duration_ns"] = 101
        with self.assertRaisesRegex(ValueError, "disagree"):
            report([100]*6, samples, 100, rows)

    def test_device_join_is_sparse_and_validates_host_clock(self):
        row = dict(sequence=4, begin_ns=110, end_ns=136, gpu_ns=900)
        expected = report([5, 5, 32, 4], self.rows, 20, device=[row])
        self.assertEqual((900, 1, 4), (expected["gaps"][0]["deviceIntervalNanos"],
                                      expected["deviceSamples"], expected["deviceMissing"]))
        missing = report([5, 5, 32, 4], self.rows, 20, device=[])
        self.assertIsNone(missing["gaps"][0]["deviceIntervalNanos"])
        for bad in ([row, row], [dict(row, begin_ns=112)], [dict(row, end_ns=120)],
                    [dict(row, sequence=6)], [dict(row, gpu_ns=-1)]):
            with self.assertRaises(ValueError):
                report([5, 5, 32, 4], self.rows, 20, device=bad)

    def test_reject_unprovable_alignment(self):
        with self.assertRaisesRegex(ValueError, "not unique"):
            report([10]*6, [dict(sequence=i, startedNanos=10*i, recordingNanos=1)
                            for i in range(6)], 0)
        del self.rows[1]
        with self.assertRaisesRegex(ValueError, "Missing"):
            report([5, 5, 32, 4], self.rows, 20)


if __name__ == "__main__":
    unittest.main()
