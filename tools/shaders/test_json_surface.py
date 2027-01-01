"""Check shared corner attributes, thickness bounds and allocation guards on a GL device."""
from collections import defaultdict
import moderngl
import numpy as np
from test_json_medium import medium_source, reconstruct


def main():
    ctx = moderngl.create_standalone_context(require=430)
    shader = ctx.compute_shader(medium_source())
    points = np.zeros((2, 16), "f4")
    points[:, 0] = [-.07, .07]
    points[:, 12:14].view("f2")[:] = 1
    quads = reconstruct(ctx, shader, points, 2, 19, fraction=.5, surface_steps=16)
    corners = defaultdict(list)
    for q in quads:
        for k, offset in enumerate((28, 40, 24, 36)):
            position = tuple(q[3*k:3*k+3])
            corners[position].append([*q[offset:offset+4], q[12+k], q[16+k]])
    for samples in corners.values():
        assert len(samples) >= 3
        np.testing.assert_allclose(np.ptp(samples, axis=0), 0, atol=1e-6)
    values = np.array([samples[0] for samples in corners.values()])
    np.testing.assert_allclose(np.linalg.norm(values[:, :3], axis=1), 1, atol=1e-6)
    np.testing.assert_allclose(values[:, 3], .1)
    assert values[:, 4].min() < .15 and values[:, 4].max() > .85
    assert values[:, 5].min() >= 0 and .15 < values[:, 5].max() < .5
    assert (values[:, 5] > 0).mean() > .65
    short = reconstruct(ctx, shader, points, 2, 19, fraction=.5, surface_steps=1, limit=3)
    assert len(short) == 3 and short[:, 16:20].max() <= .100001
    print(ctx.info["GL_RENDERER"], len(quads), "faces", len(corners), "shared vertices",
          "max thickness", values[:, 5].max(), "pool guard OK")


if __name__ == "__main__":
    main()
