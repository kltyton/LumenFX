"""Direct tests of the lattice projection against analytical small configurations."""
import moderngl
import numpy as np
from test_json_physics import run, shader_source


def volume(points):
    g = points[:, :3].reshape(2, 2, 2, 3)
    edges = [np.diff(g, axis=a).reshape(4, 3).mean(0) for a in (2, 0, 1)]
    return np.linalg.det(edges)


def main():
    ctx = moderngl.create_standalone_context(require=430)
    program = ctx.compute_shader(shader_source())
    print(ctx.info["GL_RENDERER"], ctx.info["GL_VERSION"])
    # Rest-length links at a right angle. Only bending can move the free end.
    path = [(0, 0, 0), (0, -.2, 0), (.2, -.2, 0)]
    bent = run(ctx, program, 5, path, lattice=(1, 0, 0, 0))
    np.testing.assert_allclose(np.linalg.norm(bent[2, :3]), np.sqrt(.08) * .75 + .1, atol=1e-6)
    # The last endpoint follows its rest anchor, even when a contact is active.
    pinned = run(ctx, program, 5, path, lattice=(.7, 0, 1, 1), steps=8)
    np.testing.assert_allclose(pinned[[0, 2], :3], [(0, 0, 0), (0, -.4, 0)], atol=1e-6)
    # Non-adjacent endpoint on top of a fixed node. The contact pass must use
    # the initialized snapshot, not stale pre-birth positions from the ring.
    overlap = path[:2] + [(0, 0, 0)]
    free = run(ctx, program, 5, overlap)
    contacts = run(ctx, program, 5, overlap, lattice=(0, 0, 0, 1))
    assert np.linalg.norm(free[2, :3]) < 1e-6
    np.testing.assert_allclose(np.linalg.norm(contacts[2, :3]), .2, atol=1e-6)
    np.testing.assert_allclose(contacts[0, :3], 0, atol=1e-6)
    cloth = run(ctx, program, 6, np.zeros((72,3)), columns=9, reset=True, steps=8, lattice=(1,0,1,1))
    np.testing.assert_allclose(cloth[:, 1], np.repeat(-np.arange(8)*.2,9), atol=1e-5)
    cube = np.array([(x, y, z) for y in (0,.1) for z in (0,.2) for x in (0,.2)], dtype="f4")
    old = run(ctx, program, 7, cube, columns=2)
    new = run(ctx, program, 7, cube, columns=2, lattice=(0,1,0,0))
    np.testing.assert_allclose(new[:, :3].mean(0), cube.mean(0), atol=1e-6)
    assert volume(old) < volume(new) <= .00801
    print("PASS bend, fixed endpoints, self contact, 72-node cloth, compressed cell volume",
          volume(cube), volume(old), volume(new))
    # Translation and rotation invariance of the projection, plus a missing corner.
    rotation = np.array([[0,1,0],[-1,0,0],[0,0,1]])
    moved = run(ctx, program, 7, cube @ rotation + 8, columns=2, lattice=(0,1,0,0))
    np.testing.assert_allclose(moved[:, :3], new[:, :3] @ rotation + 8, atol=2e-6)
    dead = run(ctx, program, 7, cube, columns=2, dead=(1,), lattice=(0,1,0,0))
    baseline = run(ctx, program, 7, cube, columns=2, dead=(1,))
    np.testing.assert_allclose(dead, baseline)
    print("PASS rigid transform, incomplete and inactive cells")
    program.release()
    ctx.release()


if __name__ == "__main__":
    main()
