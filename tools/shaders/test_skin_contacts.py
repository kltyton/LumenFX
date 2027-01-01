"""Dispatch the packed skinned BVH writer, then consume the result with the physics kernel."""
import moderngl
import numpy as np
from test_json_physics import run, SOURCE, shader_source


def verify(ctx, skin, physics):
    for count in (1, 64, 65, 145, 2048):
        # Only the last face intersects. Any incorrect page skip misses the rising slab.
        prev = np.zeros((count * 3, 8), "f4")
        prev[:, :3] = np.tile([[-1, 0, -1], [1, 0, -1], [0, 0, 1]], (count, 1))
        prev[:-3, 0] += 20
        curr = prev.copy()
        curr[:, 1] += .5
        size = count * 8 + ((count + 63) // 64) * 2
        prefix = np.full((size + 4, 4), -27, "f4")
        buffers = [ctx.buffer(v) for v in (prev, curr, np.arange(count * 3, dtype="u4"), prefix)]
        try:
            for i, buf in enumerate(buffers):
                buf.bind_to_storage_buffer(i)
            skin.run(group_x=(count + 63) // 64)
            ctx.memory_barrier()
            packed = np.frombuffer(buffers[-1].read(), "f4").reshape(-1, 4)
            assert (packed[:4] == -27).all()
            nodes = packed[4:]
            assert np.isfinite(nodes).all()
            assert nodes[0, 3] == 2 + min(count, 64) * 8
            assert nodes[-8, 3] == 8 and nodes[-7, 3] == 1 and nodes[-7, 1] == .5
            np.testing.assert_allclose(nodes[-3:, :3], curr[-3:, :3] - prev[-3:, :3])
            out = run(ctx, physics, 0, [(0, .3, 0)], collider=[0, 0, 0, size, *nodes.ravel()])
            assert .599 < out[0, 1] < .602 and out[0, 5] > 9.9, out
        finally:
            for buf in buffers:
                buf.release()
    print("PASS skinned swept contact at 1, 64, 65, 145 and 2048 triangles, prefix preserved")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Enable assertions")
    gl = moderngl.create_standalone_context(require=430)
    text = (SOURCE.parent / "skinning/SkinKernels.java").read_text("utf8")
    src = text.split("String SWEPT_NODES = ", 1)[1].split('"""')[1]
    verify(gl, gl.compute_shader("#version 430\n#define LFX_BINDING(n) binding=n\n" + src),
           gl.compute_shader(shader_source()))
