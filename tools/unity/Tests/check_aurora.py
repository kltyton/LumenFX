"""Compile and sample a complete URP Unlit, zero-texture custom-function graph offline."""
import argparse
import json
from pathlib import Path
import shutil
import struct
import subprocess
import moderngl
import numpy as np
from PIL import Image
from check_nodes import build, FOG, HERE


def render(out):
    assets = out / "assets/lfx_lab"
    material = json.loads((assets / "lumenfx/effects/sg_aurora.json").read_text(encoding="utf8"))["materials"]["aurora"]
    shader = assets / "shaders" / (material["fragment_shader"].split(":")[1] + ".fsh")
    fs = shader.read_text(encoding="utf8").replace("#moj_import <lumenfx:material_fog.glsl>", FOG.read_text(encoding="utf8"))
    vs = """#version 330
out vec4 lfxSgUV0;
void main(){
    vec2 xy = vec2(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1);
    gl_Position=vec4(xy,0,1); lfxSgUV0=vec4(xy*0.5+0.5,0,0);
}"""
    ctx = moderngl.create_standalone_context(require=330)
    target = ctx.simple_framebuffer((256, 256), components=4, dtype="f4")
    target.use()
    program = ctx.program(vertex_shader=vs, fragment_shader=fs)
    clock = ctx.buffer(reserve=48)
    clock.bind_to_uniform_block(program["EffectFrame"].binding)
    vao = ctx.vertex_array(program, [])
    assert material["blend"] == "additive"
    ctx.enable(moderngl.BLEND)
    ctx.blend_func = moderngl.SRC_ALPHA, moderngl.ONE
    frames = []
    samples = []
    for t in (0.0, 1.0):
        clock.write(struct.pack("12f", t, *([0] * 11)))
        target.clear(0, 0, 0, 0)
        vao.render(vertices=3)
        rgba = np.frombuffer(target.read(components=4, dtype="f4"), dtype=np.float32).reshape(256, 256, 4)
        assert np.isfinite(rgba).all()
        corners = rgba[::255, ::255].reshape(4, 4)
        assert not corners.any()
        rgb = rgba[::-1, :, :3]
        samples.append(dict(corners=corners.tolist(), peak=rgb.max(axis=(0, 1)).tolist()))
        frames.append(rgb)
        assert (rgb[:, :, 0] - rgb[:, :, 1] > 0.25).sum() > 500
        assert (rgb[:, :, 1] - rgb[:, :, 0] > 0.25).sum() > 500
    difference = np.abs(frames[0] - frames[1]).mean().item()
    assert difference > 0.05
    Image.fromarray((255 * np.clip(np.concatenate(frames, axis=1), 0, 1)).astype("uint8")).save(out / "two_times.png")
    report = dict(renderer=ctx.info["GL_RENDERER"], framesSeconds=[0, 1], meanRGBChange=difference,
                  blend="SRC_ALPHA,ONE", pixels=samples)
    (out / "frames.json").write_text(json.dumps(report, indent=2), encoding="utf8")
    print(report)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("out", type=Path, help="New output folder, or existing export for --render-only")
    parser.add_argument("--render-only", action="store_true")
    args = parser.parse_args()
    data, out = args.data.resolve(), args.out.resolve()
    if not args.render_only:
        scratch = out.with_name(out.name + "-build")
        scratch.mkdir(parents=True)
        cmd, env = build(data, scratch, "AuroraProbe.cs", ("LUMENFX_HLSL_TESTS", "LUMENFX_AURORA_PROBE"))
        fixture = HERE / "Fixtures~" / "Aurora.shadergraph"
        subprocess.run([*cmd, data, fixture, out], env=env, cwd=scratch, check=True)
        shutil.copyfile(fixture, out / "Aurora.shadergraph")
    render(out)
