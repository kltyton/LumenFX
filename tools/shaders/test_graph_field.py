"""Pass the exported whorl.lfxgraph field through the actual JSON simulation shader."""
import argparse
import struct
from zipfile import ZipFile

import moderngl
import numpy as np
from test_json_pipeline import source


def probe(ctx, sim, raw, device):
    magic, version, nx, ny, nz, *bounds, stride = struct.unpack_from("<5I6fI", raw)
    assert (magic, version, nx, ny, nz, stride) == (0x4656464C, 1, 17, 13, 17, 8)
    assert bounds == [-2, -2, -2, 2, 2, 2]
    grid = np.frombuffer(raw, "<f2", offset=48).astype("f4").reshape(nz, ny, nx, 4)
    np.testing.assert_allclose(grid[8, 6, 8, :3], [0, .8, 0], atol=.00025)
    # Independent centre/cell/corner reference. Reuse real quantized samples at half positions.
    points = [(0, 0, 0), (4/17, 0, 0), (0, 0, 4/17), (2/17, 2/13, 2/17),
              (-4, 0, 0), (0, 6, 0), (0, 0, -4/17)]
    expected = np.array([grid[8, 6, 8], grid[8, 6, 9], grid[9, 6, 8],
                         grid[8:10, 6:8, 8:10].mean((0, 1, 2)), grid[8, 6, 8],
                         grid[8, 12, 8], grid[7, 6, 8]])[:, :3]
    assert expected[1, 2] < -2 and expected[2, 0] > 2 and expected[6, 0] < -2
    n = len(points)
    states = np.zeros((n, 16), "f4")
    states[:, :3] = points
    states[:, 7] = 1
    em = np.zeros(32, "f4")
    em.view("u4")[21] = n
    definition = np.zeros(64, "f4")
    definition.view("u4")[7] = 1 | 32 | 128  # local, field, tile X only
    definition[15:19] = 1
    definition[28:31], definition[32:35] = bounds[:3], bounds[3:]
    definition.view("u4")[40:44] = [nx, ny, nz, 1]
    frame = np.zeros(40, "f4")
    frame[7] = .01
    frame.view("u4")[32:34] = 1
    fields = np.concatenate((np.full((1, 4), 100, "f4"), grid.reshape(-1, 4)))
    buffers = [ctx.buffer(data) for data in [frame, definition, em, states, bytes(1024), fields, bytes(8)]]
    try:
        buffers[0].bind_to_uniform_block(0)
        for i, buf in enumerate(buffers[1:], 1):
            buf.bind_to_storage_buffer(i)
        sim.run(group_x=1)
        ctx.memory_barrier()
        observed = np.frombuffer(buffers[3].read(), "f4").reshape(n, 16)
        error = np.max(np.abs(observed[:, 4:7] - expected * .01))
        np.testing.assert_allclose(observed[:, 4:7], expected * .01, atol=1e-7, rtol=1e-5)
        np.testing.assert_allclose(observed[:, :3], states[:, :3] + expected * .00005, atol=1e-7)
        print("PASS", device, "7 vector field queries, velocity max absolute error", error)
    finally:
        for buf in buffers:
            buf.release()


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Enable assertions")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", help="whorl.zip built from the graph example")
    parser.add_argument("--compiled", help="Optional trusted local ValidateJsonKernels directory")
    parser.add_argument("--adapter", type=int, default=0)
    args = parser.parse_args()
    with ZipFile(args.pack) as pack:
        raw = pack.read("assets/lumenfx_graph/lumenfx/vector_fields/whorl/flow.lfvf")
    if args.compiled:
        from vulkan_probe import Device
        with Device(args.compiled, args.adapter) as ctx:
            probe(ctx, ctx.kernel("SimStep"), raw, ctx.name)
    else:
        ctx = moderngl.create_standalone_context(require=430)
        try:
            sim = ctx.compute_shader(source("SIM_STEP_BODY"))
            probe(ctx, sim, raw, ctx.info["GL_RENDERER"])
            assert ctx.error == "GL_NO_ERROR"
        finally:
            ctx.release()
