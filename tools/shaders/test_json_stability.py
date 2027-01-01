"""Long integrations of the production GL simulation and physics kernels, no game required."""
import numpy as np
import moderngl
from test_json_physics import run, shader_source
from test_json_pipeline import source


def main():
    ctx = moderngl.create_standalone_context(require=430)
    program = ctx.compute_shader(shader_source())
    sim = ctx.compute_shader(source("SIM_STEP_BODY"))
    print(ctx.info["GL_RENDERER"], ctx.info["GL_VERSION"], flush=True)

    def check(frame, state):
        assert np.isfinite(state[:, :12]).all() and np.all(state[:, 3] >= 0), frame
        assert np.max(np.linalg.norm(state[:, 4:7], axis=1)) <= 30.001, frame

    def simulate(mode, xyz, velocity=None, frames=600, **kw):
        kw.setdefault("dt", lambda i: (1/20, 1/120, 1/60, 1/30, 1/90)[i % 5])
        kw.setdefault("steps", 3)
        data = run(ctx, program, mode, xyz, velocity, frames=frames, integrator=sim, inspect=check, **kw)
        check(frames, data)
        return data

    floor = [(-50, -0.02, -50), (50, 0, 50)]
    a = simulate(1, [(-1, 1, 0), (1, 1, 0)], [(5, -1, 0), (-5, -1, 0)], gravity=-9.81, box=floor)
    print("Floor after 600 frames", a[:, :7], flush=True)
    assert np.all((a[:, 1] >= .0999) & (a[:, 1] < .13))
    assert abs(a[:, 5]).max() < 1e-6
    slide = simulate(1, [(0,.1001,0)], [(2,0,0)], frames=1, dt=1/20, gravity=-9.81, box=floor)
    np.testing.assert_allclose(slide[0,:3], [.1,.1001,0], atol=1e-5)
    # A head-on collision conserves momentum and dissipates kinetic energy.
    a = simulate(1, [(-.15, 0, 0), (.15, 0, 0)], [(3, 0, 0), (-3, 0, 0)], dt=1/120, frames=200)
    np.testing.assert_allclose(a[:, 4:7].sum(axis=0), 0, atol=1e-5)
    assert a[0,4] < 0 and np.square(a[:, 4:7]).sum() <= 18
    print("PASS contact, energy", np.square(a[:, 4:7]).sum()/2, flush=True)
    # Increasing Jacobi iterations should not multiply a smooth force.
    for solver in (2, 3, 4):
        low, high = [simulate(solver, [(-.15,0,0),(.15,0,0)], dt=.001, steps=k, frames=1)
                     for k in (1, 8)]
        print("Force per frame", solver, low[0,4], high[0,4], flush=True)
        np.testing.assert_allclose(low[:, 4:7], high[:, 4:7], rtol=.01, atol=1e-6)
    rng = np.random.default_rng(137)
    for solver in (2, 3, 4):
        xyz = rng.uniform(-1, 1, (512, 3))
        if solver == 4:
            xyz[:,1] += 1.25
        a = simulate(solver, xyz, rng.uniform(-.1, .1, (512, 3)), box=floor if solver == 4 else None,
                     gravity=-9.81 if solver == 4 else 0)
        if solver == 4:
            assert a[:,1].min() >= .0999, a[:,1].min()
        spread = np.std(a[:, :3], axis=0)
        print("PASS 600 steps", solver, "std", spread, flush=True)
        assert np.linalg.norm(spread) > .1
    for solver in (5, 6, 7, 8, 9, 10):
        n = {5:16, 6:64, 7:512, 8:64, 9:512, 10:512}[solver]
        a = simulate(solver, [(0,0,0)]*n, columns=1 if solver == 5 else 8, reset=True, steps=6,
                     gravity=-2 if solver in (5, 6) else 0)
        if solver in (5,6):
            segments = np.linalg.norm(a[:-1 if solver == 5 else -8,:3] - a[1 if solver == 5 else 8:,:3], axis=1)
            print("Stretch", solver, abs(segments - .2).max(), flush=True)
            assert np.max(segments) < .33
        if solver == 8:
            mass = (.25 + .2*np.exp(-.6 * ((np.indices((8,8)) - 3.5)**2).sum(axis=0))).sum()
            np.testing.assert_allclose(a[:,14].sum(), mass, rtol=1e-4)
        print("PASS 600 steps", solver, flush=True)
    # The 5-cube is centred at the origin, with a bottom face at -0.4.
    # Start it clear of the support and let all layers fall from above.
    lower_floor = [(-50, -1.02, -50), (50, -1, 50)]
    for solver, lattice, count, width in [(5, (.12,0,1,1), 16, 1), (6, (.28,0,0,1), 192, 16),
                                           (7, (0,.85,0,0), 125, 5)]:
        a = simulate(solver, [(0,0,0)]*count, columns=width, reset=True, steps=6,
                     gravity=-2, lattice=lattice, box=lower_floor if solver == 7 else None)
        if solver < 7:
            segments = np.linalg.norm(a[:-width,:3] - a[width:,:3], axis=1)
            assert np.max(segments) < .33
        else:
            bottom = a[:, 1].min() - lower_floor[1][1]
            print("Soft body minimum clearance", bottom, flush=True)
            assert .0998 < bottom < .13
        print("PASS extended lattice 600 steps", solver, "max speed", np.linalg.norm(a[:,4:7],axis=1).max(), flush=True)
    sim.release()
    program.release()
    ctx.release()


if __name__ == "__main__":
    main()
