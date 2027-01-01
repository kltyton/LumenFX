"""Inspect a bounded GpuPhysicsTrace capture without loading a game or allocating GPU memory."""
import argparse
import json
import math
import sys
from collections import Counter
from pathlib import Path

COLUMNS = (
    "sequence startedNanos recordingNanos worldScanNanos emitters rejected firstRejection "
    "reservedSlots solverBudgetUsed solverNodes dispatches workgroups drawBatches worldScans "
    "sharedWindows boxes truncated stagingUploadBytes jsonBufferBytes trackedBytes trackedPeak birthScale"
).split()
LIMIT = 65536


def summarize(lines):
    """One capture per file. Keep only the two timed distributions, never full frame records."""
    if next(lines, "").rstrip("\r\n").split("\t") != COLUMNS:
        raise ValueError("Expected GpuPhysicsTrace.Sample TSV header")
    recording, extraction = [], []
    reasons = Counter()
    totals, peaks = Counter(), Counter()
    lost = previous = 0
    previous_time = None
    minimum_scale = 1.0
    for line_no, line in enumerate(lines, 2):
        values = line.rstrip("\r\n").split("\t")
        if len(recording) >= LIMIT or len(line) > 4096 or len(values) != len(COLUMNS):
            raise ValueError(f"Line {line_no}: invalid capture size or column count")
        row = dict(zip(COLUMNS, values))
        reason = row.pop("firstRejection")
        flag = row.pop("truncated")
        try:
            scale = float(row.pop("birthScale"))
            numbers = {key: int(value) for key, value in row.items()}
        except ValueError as error:
            raise ValueError(f"Line {line_no}: invalid number") from error
        seq, stamp = numbers["sequence"], numbers["startedNanos"]
        if (not math.isfinite(scale) or not 0 <= scale <= 1 or flag not in ("true", "false")
                or any(v < 0 or v > 2**63-1 for k, v in numbers.items() if k != "startedNanos")
                or not -(2**63) <= stamp < 2**63 or seq <= previous
                or previous_time is not None and stamp < previous_time):
            raise ValueError(f"Line {line_no}: invalid counters, out-of-order sample or scale")
        lost += seq - previous - 1
        previous, previous_time = seq, stamp
        minimum_scale = min(minimum_scale, scale)
        recording.append(numbers["recordingNanos"])
        extraction.append(numbers["worldScanNanos"])
        for key in ("rejected", "dispatches", "workgroups", "drawBatches", "worldScans",
                    "sharedWindows", "stagingUploadBytes"):
            totals[key] += numbers[key]
        if numbers["rejected"]:
            reasons[reason or "unspecified"] += 1
        totals["truncatedSubmissions"] += flag == "true"
        totals["reducedSubmissions"] += scale < 1
        deficit = max(0, numbers["jsonBufferBytes"] - numbers["trackedBytes"])
        totals["undercountedSubmissions"] += deficit > 0
        totals["inconsistentPeak"] += numbers["trackedBytes"] > numbers["trackedPeak"]
        peaks["accountingDeficitBytes"] = max(peaks["accountingDeficitBytes"], deficit)
        for key in ("emitters", "reservedSlots", "solverBudgetUsed", "solverNodes", "boxes",
                    "jsonBufferBytes", "trackedBytes", "trackedPeak", "stagingUploadBytes"):
            peaks[key] = max(peaks[key], numbers[key])

    def timing(values):
        values.sort()
        return {f"p{q}": values[(len(values)-1)*q//100] / 1_000_000 for q in (50, 95, 99, 100)} if values else None

    return dict(samples=len(recording), missing=lost, totals=dict(totals), maxima=dict(peaks),
                firstRejectionBySubmission=dict(reasons), minBirthScale=minimum_scale if recording else None,
                recordingMs=timing(recording), worldScanMs=timing(extraction))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("captures", nargs="+", type=Path)
    parser.add_argument("--strict", action="store_true",
                        help="Reject missing rows, truncated windows, accounting inconsistencies and rejected emitters")
    args = parser.parse_args()
    summaries = []
    failures = False
    for file in args.captures:
        try:
            if file.stat().st_size > (LIMIT + 1) * 4096:
                raise ValueError("File exceeds capture limit")
            with file.open(encoding="utf-8-sig") as stream:
                report = summarize(iter(lambda: stream.readline(4097), ""))
        except (OSError, ValueError) as error:
            print(f"{file}: {error}", file=sys.stderr)
            return 2
        failures |= bool(report["missing"] or any(report["totals"].get(k) for k in (
            "rejected", "truncatedSubmissions", "undercountedSubmissions", "inconsistentPeak")))
        summaries.append({"file": file.name, **report})
    print(json.dumps(summaries, indent=2, allow_nan=False))
    return int(args.strict and failures)


if __name__ == "__main__":
    raise SystemExit(main())
