"""Compare trusted local ValidateMaterial Vulkan output to a CheckKernel OpenGL recording."""
import argparse
from hashlib import sha256
import json
import math
from pathlib import Path
import struct

import numpy as np


def recording(graph, path):
    if path.stat().st_size > 32 * 1024 * 1024:
        raise ValueError("LFKC exceeds 32 MiB")
    data = path.read_bytes()
    if len(data) < 88 or sha256(data[:-32]).digest() != data[-32:]:
        raise ValueError("Invalid recording integrity")
    magic, version, count, steps, frames, hz = struct.unpack_from("<4s5I", data)
    if ((magic, version, hz) != (b"LFKC", 1, 60) or not 1 <= count <= 65536 or not 1 <= steps <= 8
            or not 1 <= frames <= 600 or len(data) != 88 + (frames + 1) * 16 * count):
        raise ValueError("Invalid LFKC dimensions")
    if (graph["format"] != "lumenfx.compute" or graph["version"] != 1 or graph["count"] != count
            or graph["steps"] != steps or sha256(graph["opengl"].encode()).digest() != data[24:56]):
        raise ValueError("Source or dispatch mismatch")
    grid = graph.get("grid", [count, 1, 1])
    if len(grid) != 3 or any(type(n) is not int or n < 1 for n in grid) or math.prod(grid) != count:
        raise ValueError("Invalid grid shape")
    w, h, depth = grid
    init = np.zeros((count, 4), dtype="<f4")
    init[w // 2 + w * (h // 2 + h * (depth // 2)), 0] = 1
    states = np.frombuffer(data, "<f4", (frames + 1) * count * 4, 56).reshape(frames + 1, count, 4)
    if not np.isfinite(states).all() or not np.array_equal(init, states[0]):
        raise ValueError("Invalid recording or initial pulse")
    return states


def compare(graph, module, capture, adapter, tolerance):
    from vulkan_probe import Device, Kernel

    states = recording(graph, capture)
    count, steps = graph["count"], graph["steps"]
    bindings = [(b["binding"], b["access"], b["bytes"]) for b in graph["bindings"]]
    if bindings != [(0, "uniform", 16), (1, "read_only", 16 * count), (2, "write_only", 16 * count)]:
        raise ValueError("Expected one uniform and two ping-pong state bindings")
    layout = [{"set": 0, "gl": idx, "vk": idx, "access": access.upper()} for idx, access, _ in bindings]
    catalog = {"programs": {"graph": {"bindings": layout}}}
    peak, worst, index = 0.0, 1, 0
    with Device(module.parent, adapter, catalog=catalog) as ctx:
        shader = Kernel(ctx, "graph", spirv=module.read_bytes())
        uniform = ctx.buffer(reserve=16)
        uniform.bind_to_uniform_block(0)
        src, dst = ctx.buffer(states[0]), ctx.buffer(reserve=16 * count)
        for frame, expected in enumerate(states[1:]):
            uniform.write(struct.pack("<4f", frame / 60, 1 / 60 / steps, 0, 0))
            for _ in range(steps):
                src.bind_to_storage_buffer(1)
                dst.bind_to_storage_buffer(2)
                shader.run((count + 63) // 64)
                ctx.memory_barrier()
                src, dst = dst, src
            observed = np.frombuffer(src.read(), "<f4").reshape(count, 4)
            if not np.isfinite(observed).all():
                raise ValueError(f"Non-finite output at frame {frame + 1}")
            diff = np.abs(observed.astype("f8") - expected)
            error = float(diff.max())
            if error > peak:
                peak, worst, index = error, frame + 1, int(diff.argmax())
        result = dict(device=ctx.name, kernel=graph["name"], dispatches=ctx.dispatches, values=states[1:].size,
                      maxError=peak, worstFrame=worst, index=index, tolerance=tolerance)
        print(json.dumps(result))
        if peak > tolerance:
            raise ValueError("Vulkan and OpenGL diverged beyond the specified absolute tolerance")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kernel", type=Path)
    parser.add_argument("module", type=Path, help="Trusted matching -vk.spv, validated with spirv-val")
    parser.add_argument("capture", type=Path, help="CheckKernel LFKC file")
    parser.add_argument("--adapter", type=int, default=0)
    parser.add_argument("--atol", type=float, default=2e-5)
    args = parser.parse_args()
    if not math.isfinite(args.atol) or args.atol < 0 or args.adapter < 0:
        parser.error("Choose a nonnegative adapter index and finite absolute tolerance")
    compare(json.loads(args.kernel.read_text(encoding="utf8")), args.module, args.capture, args.adapter, args.atol)
