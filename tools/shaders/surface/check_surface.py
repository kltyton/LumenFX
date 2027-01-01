"""Run the actual surface MRT compositor with layer uniforms from ValidateSurfacePack."""
from pathlib import Path
import json
import re
import sys

import moderngl as gl
import numpy as np

SHADERS = Path(__file__).resolve().parents[3] / "common/src/main/resources/assets/lumenfx/shaders"


def source(name):
    return re.sub(r'#moj_import <lumenfx:([^>]+)>',
                  lambda m: (SHADERS / "include" / m[1]).read_text(encoding="utf8"),
                  (SHADERS / "surface" / name).read_text(encoding="utf8"))


def fragment_source():
    # Small host for the real material entry points. No shader pack source is required.
    return ("#version 330 core\n" + source("entity_endfield_fragment.glsl") + """
in vec2 vUv;
uniform sampler2D uBaseAlbedo;
layout(location=0) out vec4 color;
layout(location=1) out vec4 normal;
layout(location=2) out vec4 spec;
void main() {
    color = lfxSurf_texA(uBaseAlbedo, vUv);
    normal = lfxSurf_applyNormal(vec4(0.5, 0.5, 1.0, 1.0), vUv);
    spec = lfxSurf_applySpecular(LFXS_NEUTRAL_SPEC, vUv);
}
""")


def fragment_constants(program, size):
    program["lfxSurf_Active"].value = 1
    program["lfxSurf_ViewParams"].value = size, size, 1 / size, 1 / size
    program["lfxSurf_ViewUp"].value = 0, 1, 0, 0
    program["lfxSurf_ViewSun"].value = 0, .8, .6, 1
    program["lfxSurf_AtlasParams"].value = 1, 1
    program["lfxSurf_Ue5Params"].value = 1, 1, 1, 1
    program["lfxSurf_Ue5Tint"].value = 1, .8, .7, 1
    # Flat panel four blocks ahead of the camera, with a known up axis.
    matrix = np.eye(4, dtype="f4")
    matrix[3, 2] = -4
    program["lfxSurf_ProjInv"].write(matrix.tobytes())
    program["lfxSurf_ViewToWorld"].write(np.eye(3, dtype="f4").tobytes())


def check(ctx, states, fragment):
    program = ctx.program(vertex_shader=source("fullscreen_tri.vsh"),
                          fragment_shader=fragment_source() if fragment else source("entity_pbr_composite.fsh"))
    triangle = ctx.vertex_array(program, [])
    size = int(states["dry"]["uSamplingParams"][3])
    image = np.full((32, 32, 4), (.31, .34, .40, 1), dtype="f4")
    image[:2, :, 3] = .28
    image[-2:, :, 3] = 0
    base = ctx.texture((32, 32), 4, image.tobytes(), dtype="f4")
    base.filter = gl.NEAREST, gl.NEAREST
    targets = [ctx.texture((size, size), 4, dtype="f4") for _ in range(3)]
    fbo = ctx.framebuffer(targets)
    fbo.use()
    base.use(0)
    program["uBaseAlbedo"].value = 0
    if fragment:
        fragment_constants(program, size)
    else:
        program["uInputFlags"].value = 0, 0, 0, 0
    alpha = image[:, :, 3].repeat(size // 32, 0).repeat(size // 32, 1)
    opaque = alpha == 1

    def render(name):
        for field, payload in states[name].items():
            if fragment:
                if field == "uSamplingParams":
                    continue
                field = "lfxSurf_" + field[1:]
            program[field].value = tuple(payload) if isinstance(payload, list) else payload
        triangle.render(vertices=3)
        outputs = [np.frombuffer(tex.read(), "f4").reshape(size, size, 4) for tex in targets]
        assert all(np.isfinite(a).all() for a in outputs), name
        assert np.array_equal(outputs[0][:, :, 3], alpha), f"{name}: changed source alpha"
        return tuple(out[opaque] for out in outputs)

    def normals(a, b):
        return np.count_nonzero(np.max(np.abs(a[1][:, :2] - b[1][:, :2]), axis=1) > .005)

    def gloss(frame):
        return frame[2][:, 0].mean()

    def brightness(frame):
        return frame[0][:, :3].mean()

    start, ice, thaw, melt, end = map(render, ("iceDry", "frozen", "thaw", "melt", "iceEnd"))
    assert all(np.array_equal(a, b) for a, b in zip(start, end)), "melt left stale channels"
    assert brightness(ice) > brightness(thaw) + .03 > brightness(melt) + .03
    assert gloss(ice) > gloss(start) and gloss(melt) > gloss(start)
    assert normals(ice, start) > 1000 and normals(melt, start) > 100
    print(f"PASS frost RGB mean {brightness(start):.5f} -> {brightness(ice):.5f}"
          f" -> {brightness(thaw):.5f} -> {brightness(melt):.5f} -> {brightness(end):.5f}"
          f"; ice normal pixels={normals(ice, start)} melt normal pixels={normals(melt, start)}")
    dry, light, wet, moving, shelter, end = map(render, ("dry", "light", "wet", "moving", "sheltered", "end"))
    assert all(np.array_equal(a, b) for a, b in zip(dry, end)), "drying left stale channels"
    assert gloss(wet) > gloss(light) > gloss(dry) and gloss(shelter) < gloss(wet)
    # The material entry points add a broad reflected sky on this dark panel.
    # The MRT compositor encodes smoothness separately and only darkens its base.
    assert brightness(light) < brightness(dry)
    if fragment:
        assert brightness(wet) > brightness(dry) + .005
    else:
        assert brightness(wet) < brightness(dry)
    assert normals(wet, dry) > 100 and normals(moving, wet) > 100
    print(f"PASS smoothness {gloss(dry):.5f} -> {gloss(light):.5f} -> {gloss(wet):.5f}"
          f" -> {gloss(shelter):.5f} -> {gloss(end):.5f}; wet normal pixels={normals(wet, dry)}"
          f" moving pixels={normals(moving, wet)} opaque pixels={opaque.sum()}")
    assert ctx.error == "GL_NO_ERROR"
    print(f"PASS {size}x{size} alpha preserved in all 11 frames. Both dry returns matched all three targets.")


if __name__ == "__main__":
    with gl.create_standalone_context(require=330) as context:
        print(context.info["GL_RENDERER"], context.info["GL_VERSION"])
        check(context, json.loads(Path(sys.argv[1]).read_text(encoding="utf8")), "--fragment" in sys.argv)
