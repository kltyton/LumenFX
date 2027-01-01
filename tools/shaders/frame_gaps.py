"""Align client head-to-head deltas with a contiguous GpuPhysicsTrace capture.

Works without a common epoch. Reject incomplete/ambiguous joins rather than
assign a gap to an adjacent command recording. All times are monotonic ns.
"""
import argparse
import csv
import json
from itertools import accumulate
from pathlib import Path


def align(deltas, samples):
    if not deltas or not samples or any(v <= 0 for v in deltas):
        raise ValueError("Expected positive frame intervals and trace samples")
    stamps = list(accumulate(deltas, initial=0))
    starts = [int(row["startedNanos"]) for row in samples]
    costs = [int(row["recordingNanos"]) for row in samples]
    seq = [int(row["sequence"]) for row in samples]
    if any(v < 0 for v in costs) or any(
            seq[i] != seq[i-1]+1 or starts[i] < starts[i-1]+costs[i-1] for i in range(1, len(seq))):
        raise ValueError("Missing, overlapping or non-monotone trace samples")
    candidates = []
    # Only the partial frames at the beginning or end can be unmatched.
    for offset in (-1, 0, 1):
        start, end = max(0, -offset), min(len(samples), len(deltas)-offset)
        if end-start < max(len(samples)-2, len(deltas)-2, 2):
            continue
        # epoch + head <= recording start <= recording end <= epoch + next head
        lo = max(starts[i]+costs[i]-stamps[i+offset+1] for i in range(start, end))
        hi = min(starts[i]-stamps[i+offset] for i in range(start, end))
        if lo <= hi:
            candidates.append((offset, lo, hi, start, end))
    if len(candidates) != 1:
        raise ValueError(f"Frame alignment is not unique ({len(candidates)} possible offsets)")
    return stamps, candidates[0]


def join_device(samples, rows):
    """Device timestamps have a separate epoch. Match IDs and check host brackets."""
    by_id = {int(s["sequence"]): s for s in samples}
    joined = {}
    previous = 0
    last_end = None
    for row in rows:
        seq, begin, end, gpu = (int(row[key]) for key in ("sequence", "begin_ns", "end_ns", "gpu_ns"))
        if seq <= previous or seq not in by_id or gpu < 0 or (last_end is not None and last_end > begin):
            raise ValueError("Non-monotone, unknown or invalid device sample")
        sample = by_id[seq]
        point = int(sample["startedNanos"])
        if not begin <= point <= point + int(sample["recordingNanos"]) <= end:
            raise ValueError("Device query bracket does not match host submission")
        previous, last_end = seq, end
        joined[seq] = gpu
    return joined


def report(deltas, samples, threshold, frames=None, device=None):
    if frames is None:
        stamps, (offset, lo, hi, start, end) = align(deltas, samples)
    else:
        if len(frames) != len(deltas) or not frames or not samples:
            raise ValueError("Missing frame stamps or trace samples")
        lo = hi = int(frames[0]["start_ns"])
        stamps = list(accumulate(deltas, initial=0))
        if any(int(row["start_ns"]) != lo + stamps[k] or int(row["duration_ns"]) != deltas[k]
               or deltas[k] <= 0 for k, row in enumerate(frames)):
            raise ValueError("Frame stamps disagree with intervals")
        start = next((i for i, row in enumerate(samples) if int(row["startedNanos"]) >= lo), len(samples))
        offset, end = -start, start + len(frames)
        if start > 1 or end > len(samples) or len(samples) - end > 1:
            raise ValueError("Missing or unexpected trace samples")
        for i, row in enumerate(samples):
            point, length = int(row["startedNanos"]), int(row["recordingNanos"])
            frame = i + offset
            if (length < 0 or (i and int(row["sequence"]) != int(samples[i-1]["sequence"])+1)
                    or frame >= 0 and point < lo + stamps[frame]
                    or frame < len(frames) and point + length > lo + stamps[frame+1]):
                raise ValueError("Trace does not fit absolute frame stamps")
    joined = join_device(samples, device) if device is not None else None
    gaps = []
    for k, duration in enumerate(deltas):
        if duration < threshold:
            continue
        i = k-offset
        if not start <= i < end:
            raise ValueError("Long interval at unmatched boundary")
        row = samples[i]
        elapsed = int(row["startedNanos"]) - stamps[k]
        cost = int(row["recordingNanos"])
        gaps.append(dict(frame=k+1, duration=duration, sinceFirstHead=stamps[k],
                         before=[elapsed-hi, elapsed-lo], outside=duration-cost,
                         after=[duration+lo-elapsed-cost, duration+hi-elapsed-cost], trace=row))
        if joined is not None:
            gaps[-1]["deviceIntervalNanos"] = joined.get(int(row["sequence"]))
        if frames is not None:
            gaps[-1].update(startNanos=lo+stamps[k], threadCpuNanos=int(frames[k]["cpu_ns"]))
    result = dict(unit="ns", traceToFrameOffset=offset, epochBounds=[lo, hi],
                aligned=end-start, intervals=len(deltas), gaps=gaps)
    if joined is not None:
        result.update(deviceSamples=len(joined), deviceMissing=len(samples)-len(joined))
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("intervals", type=Path, help="*.ns with matching *.trace.tsv")
    parser.add_argument("--ms", type=float, default=10)
    args = parser.parse_args()
    with args.intervals.with_suffix(".trace.tsv").open(encoding="utf-8-sig") as stream:
        records = list(csv.DictReader(stream, delimiter="\t"))
    frame_path = args.intervals.with_suffix(".cpu.tsv")
    frames = None
    if frame_path.exists():
        with frame_path.open(encoding="utf-8-sig") as stream:
            frames = list(csv.DictReader(stream, delimiter="\t"))
    device_path = args.intervals.with_suffix(".gpu.tsv")
    device = None
    if device_path.exists():
        with device_path.open(encoding="utf-8-sig") as stream:
            device = list(csv.DictReader(stream, delimiter="\t"))
    print(json.dumps(report([int(v) for v in args.intervals.read_text().split()], records,
                            round(args.ms*1e6), frames, device), indent=2))
