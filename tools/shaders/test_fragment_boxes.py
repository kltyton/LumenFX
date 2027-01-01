"""Exercise triangle/voxel contacts through the real mesh step on headless GL."""
import sys
import moderngl
import numpy as np

from test_json_physics import HEADER, SOURCE


def source():
    path = SOURCE.parent / "fragment"
    chunks = (path / "FragmentKernels.java").read_text("utf8").split('"""')[1::2]
    def body(name):
        return (path / (name + ".java")).read_text("utf8").split('"""')[1]
    shared, rigid, predict, _, integrate = chunks[:5]
    return (HEADER + "#define LFX_TRIANGLE_WALLS 1\\n" + shared + rigid + predict
            + body("TriangleNarrowPhase") + body("TriangleBoxContacts") + integrate)


def shot(ctx, kernel, triangles, pos, velocity, box, spin=(0, 0, 0), dt=.04):
    points = np.asarray(triangles, "f4").reshape(-1, 3)
    support = np.zeros((len(points), 4), "f4")
    support[:, :3] = points
    support[:3, 3] = [0, len(triangles), -1]
    verts = np.zeros((len(points), 12), "f4")
    verts[:, :3] = points
    body = np.zeros((5, 4), "f4")
    body[0, 3] = 1
    body[1:4, :3] = np.eye(3)
    body[4] = [0, len(points), np.max(np.linalg.norm(points, axis=1)), 0]
    pose = np.zeros((4, 4), "f4")
    pose[0, :3], pose[1, 3], pose[2, :3], pose[3, :3] = pos, 1, velocity, spin
    control = np.zeros((4, 4), "f4")
    control[0], control[1] = [dt, 0, -100, .5], [0, 0, 0, -1]
    walls = np.zeros((len(box), 2, 4), "f4")
    walls[:, :, :3] = box
    buffers = [ctx.buffer(v) for v in (body, support, pose, control, walls, np.full((2, 4, 4), 42., "f4"), verts)]
    try:
        for i, buf in enumerate(buffers):
            buf.bind_to_storage_buffer(i)
        kernel.run(group_x=1)
        ctx.memory_barrier()
        data = np.frombuffer(buffers[5].read(), "f4").reshape(2, 4, 4)
        if hasattr(ctx, "error"):
            assert ctx.error == "GL_NO_ERROR"
        assert np.isfinite(data[0]).all() and np.all(data[1] == 42)
        return data[0]
    finally:
        for b in buffers:
            b.release()


def test(ctx, kernel, name):
    a, b, c, d = [(-1,-1,0), (1,-1,0), (1,1,0), (-1,1,0)]
    plate = [[a, b, c], [a, d, c]]
    slab = [((-.4,-.4,0), (.4,.4,.025))]
    if name == "sweep":
        for side in [-1, 1]:
            p = shot(ctx, kernel, plate, (0,0,side), (0,0,-50*side), slab)
            assert side*p[0,2] > .49 and side*p[2,2] > 24.99, p
            np.testing.assert_allclose(p[3,:3], 0, atol=1e-4)
    elif name == "torque":
        p = shot(ctx, kernel, plate, (0,0,-1), (0,0,50), [((.6,-.1,0),(.8,.1,.08))])
        assert p[3,1] > 15 and abs(p[3,0]) < .005, p
    elif name == "empty":
        # A swept AABB hit inside an empty half of the triangle's bounds.
        p = shot(ctx, kernel, [[a,b,c]], (0,0,-1), (0,0,50), [((-.8,.7,0),(-.5,.9,.1))])
        np.testing.assert_allclose(p[0,:3], (0,0,1), atol=1e-6)
    elif name == "embedded":
        p = shot(ctx, kernel, plate, (0,0,.01), (0,0,0), slab)
        np.testing.assert_allclose(p[0,2], 0., atol=1e-5)
    elif name == "rotation":
        p = shot(ctx, kernel, plate, (0,0,0), (0,0,0), [((.65,-.3,-.4),(.8,.3,-.3))], spin=(0,16,0))
        assert p[3,1] < 15 and p[2,2] > 0, p
    elif name == "earliest":
        near = [((-.2,-.2,-.25),(.2,.2,-.2))]
        p = shot(ctx, kernel, plate, (0,0,-1), (0,0,50), slab + near)
        q = shot(ctx, kernel, plate, (0,0,-1), (0,0,50), near + slab)
        np.testing.assert_allclose(p, q, atol=1e-4)
        assert p[0,2] < -.85
    else:
        raise ValueError(name)
    print("PASS", name, flush=True)


if __name__ == "__main__":
    with moderngl.create_standalone_context(require=430) as ctx:
        print(ctx.info["GL_RENDERER"], flush=True)
        kernel = ctx.compute_shader(source())
        for name in sys.argv[1:] or ["sweep", "torque", "empty", "embedded", "rotation", "earliest"]:
            test(ctx, kernel, name)
