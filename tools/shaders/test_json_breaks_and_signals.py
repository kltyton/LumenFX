"""Standalone GPU checks for constraint loss and compact event output. No game required."""
import moderngl
import numpy as np
from test_json_physics import SOURCE, run, shader_source
from test_json_pipeline import source


def breaks(ctx):
    physics = ctx.compute_shader(shader_source())
    try:
        # A stretched middle link cannot pull the lower segment back through
        # a two-hop bend constraint, even after several projection iterations.
        rope = [(0, 0, 0), (0, -.2, 0), (0, -.8, 0), (0, -1., 0)]
        limits = (1, 0, 0, 0, 1.5, 0, 0, 0)
        broken = run(ctx, physics, 5, rope, steps=6, lattice=limits, frames=3)
        np.testing.assert_array_equal(broken.view('u4')[:, 14] >> 28, [0, 1, 0, 0])
        np.testing.assert_allclose(broken[:, :3], rope, atol=1e-6)
        intact = run(ctx, physics, 5, rope, steps=6, lattice=(1, 0, 0, 0))
        assert intact[2, 1] > -.75
        # Pull a complete row off the two pinned columns. Vertical links and
        # each of the two diagonal directions have distinct owner bits.
        cloth = [(-.1, 0, 0), (.1, 0, 0), (-.1, -.65, 0), (.1, -.65, 0)]
        result = run(ctx, physics, 6, cloth, columns=2, steps=4, lattice=limits)
        np.testing.assert_array_equal(result.view('u4')[:, 14] >> 28, [5, 9, 0, 0])
        np.testing.assert_allclose(result[:, :3], cloth, atol=1e-6)
        print("PASS rope tear, bend isolation, intact control, cloth diagonal owners")
    finally:
        physics.release()


def ribbon(ctx):
    # Stroke chronology is 2,3,4,0,1. Its last physical slot cannot bridge
    # back to zero. Break 2->3 as well, preserving both neighboring spans.
    kernel = ctx.compute_shader(source('EMIT_RIBBONS_BODY'))
    frame = np.zeros(36, 'f4')
    frame.view('u4')[32:36] = [1, 0, 1, 0]
    definition = np.zeros(64, 'f4')
    definition.view('u4')[45] = 2
    emitter = np.zeros(32, 'f4')
    emitter.view('u4')[20:28] = [1, 5, 0, 7, 0, 0, 0, 8]
    particles = np.zeros((6, 16), 'f4')
    particles[1:, 0] = np.arange(5)
    particles[:, 2] = 2.
    particles[:, 7:9] = 1.
    particles.view('u4')[3, 14] = 1 << 28
    buffers = []
    inputs = (frame, definition, emitter, particles, np.ones((768, 2), 'f4'),
              np.zeros(2, 'u4'), np.full((6, 59), 42, 'f4'),
              np.zeros(5, 'u4'), np.array([1, 4, 0, 0], 'u4'))
    try:
        for i, value in enumerate(inputs):
            buf = ctx.buffer(value)
            buffers.append(buf)
            if i == 0:
                buf.bind_to_uniform_block(i)
            else:
                buf.bind_to_storage_buffer(i)
        kernel.run(1)
        ctx.memory_barrier()
        assert np.frombuffer(buffers[7].read(), 'u4')[1] == 4
        rows = np.frombuffer(buffers[6].read(), 'f4').reshape(-1, 59)
        assert np.all(rows[[0, -1]] == 42)
        np.testing.assert_allclose(rows[1:5, [53, 56]], [[3, 3.5], [3.5, 4], [0, .5], [.5, 1]])
        print("PASS rope ribbon endpoints, split at torn edge and ring wrap, 4 subdivisions")
    finally:
        for buf in buffers:
            buf.release()
        kernel.release()


def signals(ctx, return_only=False):
    body = (SOURCE / 'JsonSignalReadback.java').read_text(encoding='utf8').split('"""')[1]
    program = ctx.compute_shader(source('COMMON_STRUCTS') + body)
    # Use the first and last workgroups, nonzero particle and node bases, and
    # a wrapped spawn range. Compact records need not have a deterministic order.
    particles = np.zeros((80, 16), 'f4')
    particles[:, 3] = .3
    particles[3:7, :3] = [[1, 2, 3], [2, 1, 0], [0, 2, 1], [-1, -1, 0]]
    particles[3:7, 4:7] = [0, 1, 0]
    particles[4, 3] = -1
    emitters = np.zeros((2, 32), 'f4')
    emitters[0, [3, 7, 11, 19]] = [2, 3, 1, 4]
    emitters[0, 4:7] = [10, 20, 30]
    emitters.view('u4')[:, 20:25] = [[3, 4, 0, 3, 2], [8, 71, 0, 0, 71]]
    work = np.zeros((82, 24), 'f4')
    work[7, 23] = 3.25
    work[9, 23] = 7.5
    # Skip a non-finite local particle instead of emitting an invalid event.
    particles[8, 0] = np.nan
    words = np.zeros((64 + 65 * 64 + 1, 4), 'u4')
    words[0] = [0, 7, 4, 15]
    words[63] = [1, 11, 71, 1]
    words[-1] = 0xfeedbeef
    buffers = []
    try:
        for i, array in enumerate((particles, emitters, work, words)):
            buf = ctx.buffer(array)
            buffers.append(buf)
            buf.bind_to_storage_buffer(i)
        if return_only:
            # World space, no scheduled births. Only the new return and a fresh
            # evaporation should report. Existing dormant slots are silent.
            emitters.view("u4")[0, 24] = 0
            particles[3:7, 3] = [0, -2, -2, 0]
            work[7:11, 3] = [-2, -2, .4, .3]
            words[0, 3] = 3
            for buf, src in zip(buffers, (particles, emitters, work, words)):
                buf.write(src.tobytes())
        program.run(64)
        ctx.memory_barrier()
        actual = np.frombuffer(buffers[-1].read(), 'u4').reshape(-1, 4)
        np.testing.assert_array_equal(actual[:64], words[:64])
        np.testing.assert_array_equal(actual[-1], words[-1])
        counts = actual[64:-1:65, 0]
        if return_only:
            assert counts[0] == 2, counts
            assert set(actual[65:69:2, 3]) == {0, (1 << 30) | 2}
            print("PASS stream: return birth, evaporation death, no dormant replay")
            return
        assert (counts[0], counts[-1]) == (5, 70) and not counts[1:-1].any(), counts
        compact = actual[65:75].reshape(5, 8)
        expected = {(0, 3): 3, (0, 0): 3, (1, 1): 3, (2, 0): 3.25, (2, 2): 7.5}
        for record in compact:
            kind, slot = divmod(int(record[3]), 1 << 30)
            values = record.view('f4')
            assert values[7] == expected.pop((kind, slot))
            np.testing.assert_allclose(values[:3], particles[3 + slot, :3] * [2, 3, 4] + [10, 20, 30])
            np.testing.assert_allclose(values[4:7], [0, 3, 0])
        assert not expected
        tags = actual[64 + 63 * 65 + 1:-1:2, 3]
        assert len(set(tags)) == 32 and np.all((tags > 0) & (tags < 71))
        # Only newly allocated event slots have age zero, independently of the CPU ring.
        words[0] = [0, 7, 4, 17]
        particles[5, 3] = 0
        buffers[0].write(particles)
        buffers[-1].write(words)
        program.run(1)
        ctx.memory_barrier()
        child = np.frombuffer(buffers[-1].read(), 'u4').reshape(-1, 4)
        assert child[64, 0] == 1 and child[65, 3] == 2
        print("PASS child-pool births, independent of the wrapped CPU range")
        print("PASS birth/death/impact, wrapped slots, local scale, 64 routes, 70 found / 32 written, guard")
    finally:
        for buf in buffers:
            buf.release()
        program.release()


if __name__ == '__main__':
    device = moderngl.create_standalone_context(require=430)
    try:
        print(device.info['GL_RENDERER'])
        breaks(device)
        ribbon(device)
        signals(device)
        assert device.error == 'GL_NO_ERROR'
    finally:
        device.release()
