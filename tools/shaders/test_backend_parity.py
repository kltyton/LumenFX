"""Compare actual native JSON GPU particle buffers across GL and Vulkan. This is not a timer."""
import argparse
import moderngl
import numpy as np
from test_json_physics import run, shader_source
from test_json_pipeline import source, check_compute
from test_json_events import check_events
from vulkan_probe import Device
from test_json_mesh import verify as check_mesh
from test_json_medium import verify as check_medium


def cases():
    yield 0, [(0, -1, 0)], dict(velocity=[(0, -30, 0)], previous=[(512, 1, 0)],
        shift=(512, 0, 0), box=((-1, -0.01, -1), (1, 0, 1)), shared=True)
    for mode in (1, 2, 3, 4):
        yield mode, [(-.04, 0, 0), (.04, 0, 0), (0, 0, 0)], dict(
            velocity=[(1, 1, 0), (-1, -1, 0), (0, 0, 0)], dead=[2])
    for mode, cols, count in [(5, 1, 16), (6, 9, 72), (7, 5, 125)]:
        lattice = [.4, 0, 1, 1] if mode != 7 else [0, .75, 0, 1]
        yield mode, [(0, 0, 0)] * count, dict(columns=cols, steps=4, reset=True, lattice=lattice)
    yield 8, [(0, 0, 0)] * 256, dict(columns=16, steps=4, reset=True, drive=.3)
    for mode in (9, 10):
        yield mode, [(0, 0, 0)] * 125, dict(columns=5, steps=6, reset=True)
    yield 9, [(0, 0, 0)] * 125, dict(columns=5, steps=6, reset=True,
        box=((-1, .1, -1), (1, .3, 1)), shared=True)


def check_state(a, b, mode):
    # The last four words are uvec4 colorRibbon. Only grid quantity is an fp32.
    cols = list(range(12))
    ulps = 0
    if mode >= 8:
        cols.append(14)
        # Water, smoke and fire store nonnegative fp16 RGBA and foam/heat/fuel.
        halves = [x[:, [12, 13, 15]].copy().view("f2") for x in (a, b)]
        assert all(np.isfinite(h).all() and (h >= 0).all() for h in halves)
        bits = [h.view("u2").astype("i4") for h in halves]
        ulps = int(np.max(np.abs(bits[0] - bits[1])))
        assert ulps <= 1, (mode, "half float ULPs", ulps)
    else:
        np.testing.assert_array_equal(a[:, 12:].view("u4"), b[:, 12:].view("u4"))
    ref, got = a[:, cols], b[:, cols]
    np.testing.assert_allclose(got, ref, rtol=2e-5, atol=2e-6, equal_nan=False, err_msg=f"mode {mode}")
    return np.max(np.abs(ref - got)), ulps


def compare(gl, vk):
    print("GL", gl.info["GL_RENDERER"], "VK", vk.name, flush=True)
    physics = gl.compute_shader(shader_source())
    sim = gl.compute_shader(source("SIM_STEP_BODY"))
    sprite = gl.compute_shader(source("EMIT_SPRITES_BODY"))
    solver = vk.kernel("Physics")
    from test_skin_contacts import verify as check_skin
    from vulkan_probe import Kernel
    check_skin(vk, Kernel(vk, "lfsk_v1_swept_nodes"), solver)
    check_mesh(vk, solver)
    check_medium(vk, vk.kernel("Medium"), solver)
    # Compile the ribbon pipeline too. Draw and numerical assertions below cover sprites.
    vk.kernel("EmitRibbons")
    a = check_compute(gl, sim, sprite, physics)
    b = check_compute(vk, vk.kernel("SimStep"), vk.kernel("EmitSprites"), solver)
    np.testing.assert_allclose(a, b, rtol=2e-5, atol=2e-6)
    check_events(vk, vk.kernel("Events"), vk.name)
    for mode, xyz, args in cases():
        a = run(gl, physics, mode, xyz, **args)
        b = run(vk, solver, mode, xyz, **args)
        error, ulps = check_state(a, b, mode)
        print("PASS", mode, len(a), "shared" if args.get("shared") else "private",
              "fp32 max abs", error, "fp16 max ULPs", ulps, flush=True)
    assert gl.error == "GL_NO_ERROR"
    print("PASS", vk.dispatches, "Vulkan dispatches")
    for obj in (physics, sim, sprite):
        obj.release()


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Enable assertions")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("compiled", help="Trusted local output of ValidateJsonKernels")
    parser.add_argument("--adapter", type=int, default=0)
    options = parser.parse_args()
    with Device(options.compiled, options.adapter) as device:
        context = moderngl.create_standalone_context(require=430)
        try:
            compare(context, device)
        finally:
            context.release()
