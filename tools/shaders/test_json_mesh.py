"""Production physics shader probes for swept colliders, not a substitute for in-game QA."""
import moderngl
import numpy as np
from test_json_physics import run, shader_source


def triangle(motion=(0, 0, 0), deform=0, offset=(0, 0, 0)):
    a = np.array([[-1., 0, -1], [1, 0, -1], [0, 0, 1]], dtype="f4")
    delta = np.array([motion]*3, dtype="f4")
    delta[2, 1] += deform
    poses = np.vstack([a, a+delta])
    return [*offset, 8, *poses.min(0), 8, *poses.max(0), 1,
            *[v for row in np.vstack([a, delta]) for v in (*row, 0)]]


def verify(ctx, kernel):
    x = [(0,-1,0), (0,-1,-1.06), (.94,-1,.85), (0,1,0)]
    prev = [(a,-b,c) for a,b,c in x]
    vel = [(0,-25,0)]*3+[(0,25,0)]
    out = run(ctx, kernel, 0, x, velocity=vel, previous=prev, collider=triangle())
    assert .099 < out[0,1] < .102 and out[0,5] > 12, out
    assert out[1,2] < -1.06 and out[2,1] == -1 and out[3,1] < -.099, out
    raised = run(ctx, kernel, 0, [(0,.3,0)], collider=triangle((0,.5,0)))
    assert .599 < raised[0,1] < .602 and raised[0,5] > 9.9, raised
    flex = run(ctx, kernel, 0, [(0,.24,0)], collider=triangle(deform=.6))
    assert flex[0,1] > .37 and flex[0,5] > 0, flex
    near = run(ctx, kernel, 0, x[:1], previous=prev[:1], velocity=vel[:1],
               box=((-1, .3, -1), (1, .4, 1)), collider=triangle())
    assert .499 < near[0,1] < .501, near
    tree = [0,0,0,18,-1,0,-1,18,11,0,1,0,9,0,-1,8,11,0,1,1,*([0]*24),*triangle()[4:]]
    skip = run(ctx, kernel, 0, x, velocity=vel, previous=prev, collider=tree)
    np.testing.assert_allclose(skip, out, atol=1e-6)
    print("PASS swept face, edge, outside, reverse, moving, deforming, earlier block, BVH skip")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Enable assertions")
    ctx = moderngl.create_standalone_context(require=430)
    verify(ctx, ctx.compute_shader(shader_source()))
