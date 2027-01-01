import io
import unittest

from .trace import COLUMNS, summarize


def make(**changes):
    record = dict.fromkeys(COLUMNS, "0")
    record.update(sequence=1, startedNanos=-50, firstRejection="", truncated="false", birthScale=1)
    record.update(changes)
    return "\t".join(str(record[k]) for k in COLUMNS)


def inspect(*lines):
    return summarize(io.StringIO("\t".join(COLUMNS) + "\n" + "\n".join(lines)))


class TraceTest(unittest.TestCase):
    def test_no_submissions_have_no_timings(self):
        self.assertIsNone(inspect()["recordingMs"])

    def test_capture_gaps_costs_and_scope(self):
        info = inspect(make(sequence=4, recordingNanos=300, rejected=2, firstRejection="budget",
                            truncated="true", birthScale=.75, dispatches=8),
                       make(sequence=6, recordingNanos=200, dispatches=11, trackedBytes=100,
                            trackedPeak=130, jsonBufferBytes=120))
        self.assertEqual(info["samples"], 2)
        self.assertEqual(info["missing"], 4)
        self.assertEqual(info["recordingMs"]["p100"], .0003)
        self.assertEqual(info["recordingMs"]["p50"], .0002)
        self.assertEqual(info["firstRejectionBySubmission"], {"budget": 1})
        self.assertEqual(info["totals"]["rejected"], 2)
        self.assertEqual(info["totals"]["truncatedSubmissions"], 1)
        self.assertEqual(info["totals"]["reducedSubmissions"], 1)
        self.assertEqual(info["totals"]["dispatches"], 19)
        self.assertEqual(info["maxima"]["accountingDeficitBytes"], 20)
        self.assertEqual(info["minBirthScale"], .75)

    def test_bad_shape_and_order(self):
        for rows in [("1\t2",), (make(), make()), (make(), make(sequence=2, startedNanos=-100)),
                     (make(birthScale="NaN"),), (make(emitters=-1),), (make(truncated="yes"),),
                     (make(firstRejection="x"*4096),), (make(sequence=2**64),)]:
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                inspect(*rows)
        with self.assertRaises(ValueError):
            summarize(io.StringIO("sequence\tx\n"))
