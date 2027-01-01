"""Vertex-face CCD on live, folded and torn cloth. Use --vulkan DIR DEVICE with ValidateJsonKernels."""
import argparse

import moderngl
import numpy as np

from test_json_physics import run, shader_source


def exercise(ctx, program, only=None):
    def fold(start=.35, end=-.35, side=.26, *, z0=0, z1=0, drop=None, point=16, mode=2, tear=0,
             box=None, flat=False, first=3, span=.8, count=18):
        n = max(count, (point // 3 + 1) * 3)
        cloth = np.zeros((n, 3), dtype="f4")
        corners = [first + k for k in (0, 1, 3, 4)]
        cloth[corners] = [[0, 0, z1], [span, 0, z1], [0, -span, z1], [span, -span, z1]]
        if flat:
            cloth[corners, 1] = 0
        cloth[point] = [side, -side, end]
        last = cloth.copy()
        last[corners, 2] = z0
        last[point, 2] = start
        dead = set(range(n)) - set(corners) - {point}
        if drop is not None:
            dead.add(drop)
        options = [0, 0, 0, mode] + ([tear, 0, 0, 0] if tear else [])
        result = run(ctx, program, 6, cloth, (cloth-last)/.05, last, columns=3,
                     dead=sorted(dead), lattice=options, box=box)
        if tear:
            assert result.view("u4")[first + 1, 14] >> 28 & 8, "missing tear on shared diagonal"
        assert result[point, 3] > 0
        return result[point, [2, 6]]

    cases = [
        ("points", dict(mode=1), [-.35, -14]),
        ("front", {}, [.1001, 7]),
        ("back", dict(start=-.35, end=.35, side=.54), [-.1001, -7]),
        ("diagonal", dict(side=.4), [.1001, 7]),
        ("translated", dict(start=0, end=0, z0=-.3, z1=.3), [.4001, 18]),
        ("torn", dict(tear=1.5), [-.35, -14]),
        ("hole", dict(drop=3), [-.35, -14]),
        ("sibling", dict(side=.54, drop=3), [.1001, 7]),
        ("clear", dict(side=1.05), [-.35, -14]),
        ("box", dict(box=[(.1, -.4, .12), (.5, -.1, .16)]), [.2601, 7]),
        ("leaving", dict(start=.05, end=.30), [.3501, 5]),
        ("flat", dict(flat=True), [-.35, -14]),
        ("other_group", dict(point=193), [.1001, 7]),
        # The broad phase must retain faces without a corner in the point's query cells.
        ("wide", dict(span=4, side=1.6), [.1001, 7]),
        ("tail", dict(first=13, point=4, span=4, side=2.3), [.1001, 7]),
        ("last_strip", dict(first=1015, point=4, count=1020, span=4, side=1.9), [.1001, 7]),
        ("large_hash", dict(point=1024), [.1001, 7]),
    ]
    assert not only or set(only) <= {x[0] for x in cases}
    for label, kwargs, expected in cases:
        if only and label not in only:
            continue
        actual = fold(**kwargs)
        np.testing.assert_allclose(actual, expected, rtol=0, atol=2e-5, err_msg=label)
        print("PASS", label, *actual)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--vulkan", nargs=2)
    parser.add_argument("--only", nargs="+")
    args = parser.parse_args()
    if args.vulkan:
        from vulkan_probe import Device
        with Device(args.vulkan[0], int(args.vulkan[1])) as device:
            print(device.name)
            exercise(device, device.kernel("Physics"), args.only)
            print("Dispatches", device.dispatches)
    else:
        context = moderngl.create_standalone_context(require=430)
        print(context.info["GL_RENDERER"])
        exercise(context, context.compute_shader(shader_source()), args.only)
