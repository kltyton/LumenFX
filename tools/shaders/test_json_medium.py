"""Validate closed liquid surfaces, multiphase forces and emitted volume tiles on actual devices."""
from collections import Counter
import struct
import moderngl
import numpy as np
from test_json_physics import run, SOURCE, shader_source


def medium_source():
    return shader_source().split("layout(local_size")[0] + (
        SOURCE / "JsonMediumShader.java").read_text(encoding="utf8").split('"""')[1]


def reconstruct(ctx, program, points, kind, res, extinction=3., limit=None, eye=(0., 0., -4.), fraction=0., surface_steps=0):
    count = len(points)
    maximum = limit if limit is not None else (3*res**3 if kind == 2 else res**2)
    emitter = np.zeros(32, "f4")
    emitter[12:16] = 1
    emitter.view("u4")[20:22] = [0, count]
    cmd = np.array([6, 0, 0, 0], "u4")
    pool = np.array([0, maximum, 0, 0], "u4")
    verts = np.full((maximum+1, 59), -31.25, "f4")
    buffers = [ctx.buffer(reserve=160), ctx.buffer(points), ctx.buffer(emitter),
               ctx.buffer(reserve=max(16, ((8 if fraction else 4)*res**3 if kind == 2 else 16))),
               ctx.buffer(verts), ctx.buffer(cmd), ctx.buffer(pool)]
    try:
        buffers[0].bind_to_uniform_block(0)
        for index, buffer in enumerate(buffers[1:], 1):
            buffer.bind_to_storage_buffer(index)
        for step in ([0, 1, 2] if kind == 2 else [kind]):
            buffers[0].write(struct.pack("=8f96x4I", *eye, .1, .3, -surface_steps if surface_steps else extinction, .25, fraction if kind == 2 else 8., step, 0, 0, res))
            size = count if step == 1 else res**3 if kind == 2 else res**2
            program.run(group_x=(size+63)//64)
            ctx.memory_barrier()
        count = int(np.frombuffer(buffers[5].read(), "u4")[1])
        assert count <= maximum
        result = np.frombuffer(buffers[4].read(), "f4").reshape(-1, 59)
        assert (result[-1] == -31.25).all(), "overwrite after pool"
        result = result[:count]
        assert np.isfinite(result).all() and (result[:, 44] == (327695 if surface_steps else 65551)).all()
        return result
    finally:
        for buf in buffers:
            buf.release()


def verify(ctx, kernel, physics):
    start = [(-.07, 0, 0), (.07, 0, 0)]
    a = run(ctx, physics, 3, start, mixture=[.5, .5, 10, 4])
    b = run(ctx, physics, 3, start)
    assert a[0,5] > 0 > a[1,5] and a[0,4] < b[0,4], (a,b)
    np.testing.assert_allclose(.5*a[0,4:7] + a[1,4:7], 0, atol=2e-6)
    points = np.zeros((2,16), "f4")
    points[:, :3] = start
    points[:, 12:14].view("f2")[:] = 1
    result = reconstruct(ctx, kernel, points, 2, 19)
    mixed = reconstruct(ctx, kernel, points, 2, 19, fraction=.5)
    assert len(mixed) == len(result)
    ratio = mixed[:, 12]
    assert ratio.min() < .01 and ratio.max() > .99 and ((ratio > .1) & (ratio < .9)).any()
    np.testing.assert_array_equal(mixed[:, 12:16], np.repeat(ratio[:, None], 4, axis=1))
    np.testing.assert_array_equal(mixed[:, 16:20], np.tile([1, 0, 1, 0], (len(ratio), 1)))
    edges = Counter()
    for verts in result[:, :12].reshape((-1, 4, 3)):
        for i,j in [(0,1),(1,3),(3,2),(2,0)]:
            edges[tuple(sorted((tuple(verts[i]),tuple(verts[j]))))] += 1
    assert len(result) > 12 and set(edges.values()) == {2}, Counter(edges.values())
    vertex_count = len({v for pair in edges for v in pair})
    assert vertex_count-len(edges)+len(result) == 2, "the two overlapping lobes should form one surface"
    assert len(reconstruct(ctx, kernel, points, 2, 19, limit=3)) == 3
    points[:,3] = -1
    assert not len(reconstruct(ctx, kernel, points, 2, 19))
    gas = np.zeros((512, 16), "f4")
    gas[:,14] = .55
    gas[:,15:].view("f2")[:,0] = .85
    fog = reconstruct(ctx, kernel, gas, 3, 43)
    dense = reconstruct(ctx, kernel, gas, 3, 43, 6.)
    fire = reconstruct(ctx, kernel, gas, 4, 43)
    assert len(fog)>100 and fog[:,23].mean()<dense[:,23].mean()<=1
    assert fire[:,20].mean()>fog[:,20].mean()
    inside = reconstruct(ctx, kernel, gas, 3, 43, eye=(0.,.35,0.))
    assert len(inside) == 6 * int(np.sqrt(43**2/6))**2
    assert len({tuple(n) for n in inside[:,28:31]}) == 6
    gas[:,14] = 0.
    assert not len(reconstruct(ctx, kernel, gas, 3, 43))
    print("PASS phase mass, closed surface", len(result), "quads, guard region, dead slots,",
          len(fog), "volume tiles, extinction", fog[:,23].mean(), dense[:,23].mean(), "fire radiance")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Enable assertions")
    context = moderngl.create_standalone_context(require=430)
    verify(context, context.compute_shader(medium_source()), context.compute_shader(shader_source()))
