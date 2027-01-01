"""Run the runtime GLSL on a standalone GL 4.3 device. Requires moderngl and numpy."""
from pathlib import Path
import struct
import statistics
import time
import moderngl
import numpy as np

SOURCE = Path(__file__).resolve().parents[2] / "common/src/main/java/com/kltyton/lumenfx/client/render/gpu/json"
HEADER = "#version 430 core\n#define LFX_BINDING(b) binding=b\n"


def shader_source():
    common = (SOURCE / "JsonGpuShaders.java").read_text(encoding="utf-8").split('COMMON_STRUCTS = """')[1].split('"""')[0]
    kernel = (SOURCE / "JsonPhysicsShader.java").read_text(encoding="utf-8").split('"""')[1]
    return HEADER + common + kernel


def run(ctx, program, mode, xyz, velocity=None, previous=None, columns=1, steps=1, box=None,
        dt=0.05, shift=(0, 0, 0), dead=(), stress=False, reset=False, surface=None, fields=None, drive=0, frames=1, project=True,
        integrator=None, gravity=0, inspect=None, lattice=None, shared=False, collider=None, mixture=None, outflow=0):
    n = len(xyz)
    groups = (n + 63) // 64
    state = np.zeros((n + 1, 16), dtype="f4")
    state[-1] = 42
    state[:n, :3] = previous if previous is not None else xyz
    state[:n, 3] = 0.2
    state[list(dead), 3] = -1
    if velocity is not None:
        state[:n, 4:7] = velocity
    emitter = np.zeros(32, dtype="f4")
    emitter.view("u4")[20:28] = (0, n, 0, 0, n if reset else 0, 0, 0, 2 if reset else 0)
    emitter.view("u4")[27] |= outflow << 8
    parameters = [n, mode, steps, 0, 0.1, 0.5, columns, 0, 4, 0.3, 1, 0,
                  0.5, 0.25, 30, 24, 0, 0, 1, 0, 0, 0, 0, 0, int(box is not None), 0, 0, 0]
    if box is not None:
        for corner in box:
            parameters.extend((*corner, 0))
    if fields or drive or collider is not None:
        header = len(parameters) // 4
        parameters[23] = header
        parameters.extend([header+1 if fields or collider is not None else 0, 0, 0, drive])
        if fields or collider is not None:
            parameters.extend([len(fields or []), 0, 0, 0])
            for field in fields or []:
                parameters.extend(field)
            if collider is not None:
                parameters[4*(header+1)+1] = len(parameters)//4
                parameters.extend(collider)
    if mixture is not None:
        parameters[7] = len(parameters)//4
        parameters.extend(mixture)
    if lattice is not None:
        assert mode in (5, 6, 7) and surface is None
        parameters[7] = len(parameters) // 4
        parameters.extend(lattice)
        if len(lattice) == 8:
            parameters[3] = 2  # world-space lattice followed by tear_ratio
    if surface is not None:
        emitter[[3, 7, 11, 19]] = 1
        parameters[7] = len(parameters) // 4
        parameters.extend(surface)
    offset = 0
    if shared:
        assert box is not None and len(parameters) == 36
        # An earlier emitter owns the box list. Alias its count, not its water state.
        offset = len(parameters) // 4
        parameters.extend(parameters[:28])
        parameters[offset * 4 + 24] = -7
    tiles = np.array([(offset, i * 64, 0, 0) for i in range(groups)], dtype="u4")
    buffers = [ctx.buffer(reserve=160), ctx.buffer(state), ctx.buffer(emitter),
               ctx.buffer(np.array(parameters, dtype="f4")), ctx.buffer(tiles), ctx.buffer(reserve=96 * n)]
    buffers[0].bind_to_uniform_block(0)
    for pos, buffer in enumerate(buffers[1:], 1):
        buffer.bind_to_storage_buffer(pos)

    if integrator is not None:
        # Start with deterministic live particles. Only the grid/lattice birth
        # detector uses the first reset bit. The generic step must not respawn them.
        assert previous is None and not stress
        state[:n, 7] = 1e4
        buffers[1].write(state)
        d = np.zeros(64, "f4")
        d[13] = gravity
        d.view("u4")[44:48] = (n, 1, 1, 65537)
        sim_tiles = np.array([(0, i * 64) for i in range(groups)], "u4")
        defs, curves, vector, work = ctx.buffer(d), ctx.buffer(bytes(8192)), ctx.buffer(bytes(16)), ctx.buffer(sim_tiles)
        sim_buffers = (defs, curves, vector, work)

    def stage(index, iteration=0):
        data = struct.pack("=16x4f96x4I", *shift, dt, index, iteration, 0, 0)
        buffers[0].write(data)
        program.run(group_x=groups)
        ctx.memory_barrier()

    def execute():
        stage(0)
        if integrator is not None:
            live = emitter.copy()
            live.view("u4")[[24, 27]] = 0
            buffers[2].write(live)
            buffers[0].write(struct.pack("=16x4f96x4I", *shift, dt, 1, groups, 1, 0))
            for index, buf in enumerate([defs, buffers[2], buffers[1], curves, vector, work], 1):
                buf.bind_to_storage_buffer(index)
            integrator.run(group_x=groups)
            ctx.memory_barrier()
            for index, buf in enumerate(buffers[1:], 1):
                buf.bind_to_storage_buffer(index)
            buffers[2].write(emitter)
        if previous is not None:
            state[:n, :3] = xyz
            buffers[1].write(state)
        for iteration in range(steps):
            stage(1, iteration)
            if mode in (1, 2, 3, 4) or (lattice and lattice[3]):
                stage(2, iteration)
            if mode == 3 or mode >= 5:
                stage(3, iteration)
            stage(4, iteration)
        if mode >= 9 and project:
            stage(5)
            for iteration in range(steps):
                stage(6, iteration)
                stage(7, iteration)
            stage(8)

    try:
        schedule = dt if callable(dt) else None
        elapsed = 0
        if schedule:
            dt = schedule(0)
        execute()
        for frame in range(1, frames):
            elapsed += dt
            if schedule:
                dt = schedule(frame)
            if inspect is not None and frame % 20 == 0:
                inspect(frame, np.frombuffer(buffers[1].read(), "f4").reshape((-1, 16))[:n])
            emitter.view("u4")[[24, 27]] = (0, outflow << 8)  # one-shot birth count and GPU reset flag
            emitter[31] = elapsed
            buffers[2].write(emitter)
            execute()
        if stress:
            ctx.finish()
            samples = []
            for _ in range(40):
                start = time.perf_counter_ns()
                execute()
                ctx.finish()
                samples.append((time.perf_counter_ns() - start) / 1e6)
            print(f"{n} boids, 40 dispatch batches with host fences, median {statistics.median(samples):.3f} ms,"
                  f" p95 {sorted(samples)[37]:.3f} ms")
        out = np.frombuffer(buffers[1].read(), "f4").reshape((-1, 16))
        assert np.all(out[n] == 42), "out-of-range particle write"
        assert np.isfinite(out).all()
        if isinstance(ctx, moderngl.Context):
            assert ctx.error == "GL_NO_ERROR"
        return out[:n]
    finally:
        for b in buffers:
            b.release()
        if integrator is not None:
            for b in sim_buffers:
                b.release()


def main():
    ctx = moderngl.create_standalone_context(require=430)
    print(ctx.info["GL_RENDERER"], ctx.info["GL_VERSION"])
    program = ctx.compute_shader(shader_source())
    def triangle(z):
        data = [1, 1, 1, 0, 1, 0, 0, 1]
        for x, y in ((0, 0), (1, 0), (0, 1)):
            data.extend([x, y, z, x, 1, 1, 1, 1])
        return data + [0x8040, 0xffff, 0, 0]

    def sample(motion, progress, sampling=0):
        source = [9, 18, motion, sampling, progress, 2, 0.01, 0] + triangle(1) + triangle(3)
        return run(ctx, program, 0, [(0, 0, 0)] * 129, surface=source)
    a = sample(0, 0)
    assert np.all(a[:, :2] >= 0) and np.all(a[:, :2].sum(axis=1) <= 1.00001)
    np.testing.assert_allclose(a[:, 2], 1, atol=1e-6)
    colors = a[:, 12:14].copy().view("f2")
    np.testing.assert_allclose(colors.mean(axis=0, dtype="f4"), [1, 128/255, 64/255, 1], atol=0.001)
    np.testing.assert_allclose(sample(3, .5)[:, 2], 2, atol=1e-6)
    np.testing.assert_allclose(sample(2, 1)[:, :3], a[:, :3], atol=1e-6)
    assert np.all(sample(1, 1)[:, 1] > a[:, 1])
    assert np.all(sample(0, 0, 1)[:, :2] % 1 == 0)
    print("PASS: 129 GPU surface slots, UV color, vertex sampling, dissolution, reassembly, morph")
    a = run(ctx, program, 0, [(0, -1, 0)], [(0, -30, 0)], previous=[(512, 1, 0)],
            shift=(512, 0, 0), box=((-1, -0.01, -1), (1, 0, 1)))
    np.testing.assert_allclose(a[0, [1, 5]], [0.1001, 15], atol=1e-5)
    alias = run(ctx, program, 0, [(0, -1, 0)], [(0, -30, 0)], previous=[(512, 1, 0)],
                shift=(512, 0, 0), box=((-1, -0.01, -1), (1, 0, 1)), shared=True)
    np.testing.assert_allclose(alias, a, atol=1e-5)
    for mode in (1, 4):
        a = run(ctx, program, mode, [(-0.04, 0, 0), (0.04, 0, 0)], [(1, 1, 0), (-1, -1, 0)])
        np.testing.assert_allclose(a[:, 0], [-0.1, 0.1], atol=1e-5)
        np.testing.assert_allclose(a[:, 4], [-0.5, 0.5], atol=1e-5)
        assert 0 < a[0, 5] < 1
    for mode in (2, 3):
        a = run(ctx, program, mode, [(-0.04, 0, 0), (0.04, 0, 0), (0, 0, 0)], dead=[2])
        assert a[0, 4] < 0 < a[1, 4] and a[2, 3] == -1
        np.testing.assert_allclose(a[:, 4].sum(), 0, atol=1e-6)
    for mode, width in ((5, 1), (6, 3)):
        p = [(0, 0, 0)] * (width * 4)
        a = run(ctx, program, mode, p, columns=width, steps=4, reset=True)
        np.testing.assert_allclose(a[:, 1], np.repeat([0, -0.2, -0.4, -0.6], width), atol=1e-5)
        p = a[:, :3].copy()
        p[-1, 1] -= 0.3
        b = run(ctx, program, mode, p, columns=width, steps=6)
        assert -0.9 < b[-1, 1] < -0.55
        np.testing.assert_allclose(b[:width, :3], p[:width, :3], atol=1e-5)
    print("PASS: origin shift, thin slab sweep, contact, friction, dead slots, flocking, density, rope, cloth")
    p = [(0, 0, 0)] * 125
    soft = run(ctx, program, 7, p, columns=5, steps=4, reset=True)
    np.testing.assert_allclose(soft[:, :3].mean(axis=0), [0, 0, 0], atol=1e-6)
    displaced = soft[:, :3].copy()
    displaced[0, 0] -= 0.3
    relaxed = run(ctx, program, 7, displaced, columns=5, steps=6)
    assert relaxed[0, 0] > displaced[0, 0]
    np.testing.assert_allclose(relaxed[:, :3].mean(axis=0), displaced.mean(axis=0), atol=1e-5)
    pool = run(ctx, program, 8, p[:25], columns=5, steps=6, reset=True)
    q = pool.view("u4")[:, 14].view("f4").reshape(5, 5)
    initial = 0.25 + 0.2 * np.exp(-0.6 * np.sum((np.indices((5, 5)) - 2) ** 2, axis=0))
    assert q[2, 2] < initial[2, 2] and q[2, 0] > initial[2, 0]
    np.testing.assert_allclose(q.sum(), initial.sum(), atol=1e-5)
    smoke, fire = [run(ctx, program, mode, p, columns=5, steps=8, reset=True) for mode in (9, 10)]
    assert fire[12, 5] > smoke[12, 5] > 0
    assert smoke.view("u4")[37, 14].view("f4") > 0
    blocked = run(ctx, program, 9, p, columns=5, steps=8, reset=True, box=((-1, 0.1, -1), (1, 0.3, 1)))
    assert blocked[37, 8] == 0 and blocked.view("u4")[62, 14] == 0
    shared = run(ctx, program, 9, p, columns=5, steps=8, reset=True, box=((-1, 0.1, -1), (1, 0.3, 1)), shared=True)
    np.testing.assert_allclose(shared, blocked, atol=1e-5)
    print("PASS: shared collision windows match inline sweeps and grid obstacles")
    print("PASS: deformable lattice center of mass, shallow water volume, buoyancy, combustion, solid boundary")
    waves = run(ctx, program, 8, [(0, 0, 0)]*256, columns=16, steps=8, reset=True, drive=12, frames=35)
    foam = waves[:,15].copy().view("f2")[::2].astype("f4")
    assert np.max(foam) > .1 and np.min(foam) == 0 and np.all(foam <= 1)
    mass = waves[:,14].sum()
    start_mass = (.25 + .2 * np.exp(-.6 * ((np.indices((16,16)) - 7.5)**2).sum(axis=0))).sum()
    np.testing.assert_allclose(mass, start_mass, rtol=1e-5)
    for shape in range(6):
        field = [0,0,0, 2, 0,1,0, 1, 0,shape,10,1]
        a = run(ctx, program, 0, [(.5,0,0), (3,3,3)], fields=[field])
        assert a[0,5] > .01 and a[1,5] == 0
    for kind in range(1,7):
        field = [0,0,0, 2, 0,1,0, 1, kind,0,10,1]
        a = run(ctx, program, 0, [(1.6,0,0)], [(1,0,0)], fields=[field])
        expected = [(1.1,0,0), (1,0,-.1), (.9,0,0), (1,0,.1), (1.5,0,0), (1-.1/(1+16*.8**2),0,0)]
        np.testing.assert_allclose(a[0,4:7], expected[kind-1], atol=1e-6)
    print(f"PASS: 7 forces in 6 volumes, 35 driven water frames, foam peak {foam.max():.3f}, mass error {mass-start_mass:.6g}")
    rng = np.random.default_rng(137)
    def divergence(gas):
        flow = gas[:,4:7].copy().reshape(8,8,8,3)
        result = np.zeros((8,8,8))
        for axis, direction in enumerate([2,0,1]):
            faces = flow[:,:,:,axis]
            closed = [slice(None)]*3
            closed[direction] = -1
            faces[tuple(closed)] = 0
            result += faces - np.roll(faces, 1, axis=direction)
        return np.linalg.norm(result)
    velocities = rng.uniform(-1, 1, (512, 3))
    before, after = [run(ctx,program,9,[(0,0,0)]*512, velocities,columns=8,steps=6,project=x)
                     for x in (False,True)]
    assert divergence(after) < .18*divergence(before)
    np.testing.assert_allclose(before[:,14], after[:,14])
    print(f"PASS: staggered gas pressure solve, divergence {divergence(before):.5f} -> {divergence(after):.5f}")
    rng = np.random.default_rng(137)
    for n in (1025, 8192, 32768):
        a = run(ctx, program, 2, rng.uniform(-8, 8, (n, 3)), stress=True)
        assert np.any(np.abs(a[:, 4:7]) > 0)
    program.release()
    ctx.release()


if __name__ == "__main__":
    main()
