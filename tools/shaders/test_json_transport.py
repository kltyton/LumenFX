"""Exercise asymmetric heat exchange and the integrated light path on a GL 4.3 GPU."""
import struct

import moderngl
import numpy as np

from test_json_medium import medium_source
from test_json_physics import shader_source


def bind(buffers):
    buffers[0].bind_to_uniform_block(0)
    for i, buf in enumerate(buffers[1:], 1):
        buf.bind_to_storage_buffer(i)


def exchange(ctx, kernel):
    # All particles share a cell. With a three-neighbour budget the reverse
    # link usually does not exist. Vary capacity independently of temperature.
    n = 193
    xyz = np.zeros((n, 16), "f4")
    xyz[:, 3] = .2
    xyz[:, 14] = np.where(np.arange(n) % 2, 90., 10.)
    xyz.view("u4")[:, 15] = np.arange(n) % 3 == 0
    capacity = 1. + xyz.view("u4")[:, 15]
    emitter = np.zeros(32, "f4")
    emitter.view("u4")[20:22] = (0, n)
    params = [n, 3, 1, 0, .1, .5, 1, -7, 4, .3, 1, 0, .5, .25, 30, 3,
              0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0,
              0, 1, 0, 0, 2, 20, 0, 0, 0, 1, 87608, 0]
    for c in (1, 2):
        params.extend((.5*c, 1, .5, 0, 20, 20, c, 0, 10000, -1, -273, -1, 1, 1, 1, 0))
    tiles = np.array([(0, i, 0, 0) for i in range(0, n, 64)], "u4")
    buffers = [ctx.buffer(reserve=160), ctx.buffer(xyz), ctx.buffer(emitter),
               ctx.buffer(np.array(params, "f4")), ctx.buffer(tiles), ctx.buffer(reserve=n*96)]
    try:
        bind(buffers)
        for stage in range(5):
            buffers[0].write(struct.pack("=28xf96x4I", .05, stage, 0, 0, 0))
            kernel.run(group_x=len(tiles))
            ctx.memory_barrier()
        work = np.frombuffer(buffers[5].read(), "i4").reshape(n, 24)
        temp = np.frombuffer(buffers[1].read(), "f4").reshape(n, 16)[:, 14]
        assert work[:, 19].sum(dtype="i8") == 0 and np.any(work[:, 19] != 0)
        assert np.all(work[:, 23] == 0), "heat tickets leaked into collision events"
        assert temp.min() >= 10 and temp.max() <= 90
        delta = temp - xyz[:, 14]
        err = abs(capacity @ delta)
        assert np.any(delta > 0) and np.any(delta < 0) and err < .001, (err, temp)
        print("truncated heat", n, "integer residual 0, temperature energy residual", err)
    finally:
        for buf in buffers:
            buf.release()


def plume(ctx, kernel, steps, obstacle=False, orders=1):
    res, width = 32, 8
    points = np.zeros((width**3, 16), "f4")
    points[:, 14] = .4
    if obstacle:
        points.view("u4")[5*width**2:6*width**2, 14] = 0x80000000
    emitter = np.zeros(32, "f4")
    emitter[12:16] = 1
    emitter.view("u4")[20:22] = (0, len(points))
    verts = np.full((res**2+1, 59), -1, "f4")
    buffers = [ctx.buffer(reserve=320), ctx.buffer(points), ctx.buffer(emitter),
               ctx.buffer(reserve=32*res**2), ctx.buffer(verts),
               ctx.buffer(np.array([6, 0, 0, 0], "u4")), ctx.buffer(np.array([0, res**2, 0, 0], "u4"))]
    try:
        bind(buffers)
        for stage in (5, 6):
            buffers[0].write(struct.pack("=12f4i8I8f96x", 0., .35, -4., .1, 0., 3., 0., width,
                                         0., 0., 0., 0., 1, 0, 0, 0, 0, 0, 1, (orders << 16) | (steps << 8) | 8,
                                         stage, 0, 0, res, 0., 1., 0., 0., 1., 1., 1., 1.))
            kernel.run(group_x=(res**2 + 63)//64)
            ctx.memory_barrier()
        count = int(np.frombuffer(buffers[5].read(), "u4")[1])
        data = np.frombuffer(buffers[4].read(), "f4").reshape(-1, 59)
        assert 0 < count <= res**2 and (data[-1] == -1).all()
        assert np.all(data[:count, 44] == 0x11000f)
        corners = np.stack([data[:count, offset:offset+4] for offset in (20, 32, 24, 36)], axis=1)
        shared = {}
        for xyz, colors in zip(data[:count, :12].reshape(-1, 4, 3), corners):
            for point, color in zip(xyz, colors):
                previous = shared.setdefault(tuple(np.round(point, 5)), color)
                np.testing.assert_array_equal(previous, color)
        assert len(shared) < 4*count and np.ptp(corners[:, :, 3], axis=1).max() > .001
        rgba = corners.mean(axis=1)
        assert np.isfinite(corners).all() and np.all(rgba[:, 3] > 0)
        return rgba
    finally:
        for buf in buffers:
            buf.release()


if __name__ == "__main__":
    with moderngl.create_standalone_context(require=430) as ctx:
        print(ctx.info["GL_RENDERER"], ctx.info["GL_VERSION"])
        exchange(ctx, ctx.compute_shader(shader_source()))
        integrated = medium_source().replace("#version 430 core", "#version 430 core\n#define LFX_INTEGRATE 1")
        shader = ctx.compute_shader(integrated)
        direct, bounce, wall = plume(ctx, shader, 0), plume(ctx, shader, 3), plume(ctx, shader, 3, True)
        np.testing.assert_array_equal(np.sort(direct[:, 3]), np.sort(bounce[:, 3]))
        values = [img[:, :3].mean() for img in (direct, bounce, wall)]
        assert values[1] > values[0] and values[1] > values[2], values
        print("mean RGB direct / bounce / obstructed", *values)
