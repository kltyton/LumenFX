"""Check exported atlas addressing and filtering without opening the editor. Requires ModernGL."""
import argparse
import json
import math
from pathlib import Path
import struct
import subprocess
import sys

from check_nodes import build, FOG, node


def fixtures():
    def sample(tag, kind, uv, expected, *, level=0, layer=0, port=0, filtering=0, wrap=1, normal=None):
        inputs = [None, None, uv]
        if kind == "SampleTexture2DArrayNode":
            inputs.extend([None] * 5 + [layer, None, level])
            index = 0
        else:
            inputs.extend([normal, level])
            index = 1 if kind == "SampleTexture3DNode" else 2
        return dict(name=tag, node=node(kind, inputs, m_MipSamplingMode=1), kind=kind, atlas=index,
                    port=port, filter=filtering, wrap=wrap, expected=expected)

    rows = []
    array, volume = "SampleTexture2DArrayNode", "SampleTexture3DNode"
    rows.append(sample("array-slice", array, [.25, .75], 6, layer=1))
    rows.append(sample("array-bilinear", array, [.5, .5], 5.5, layer=1, filtering=1))
    rows.append(sample("array-mip", array, [.25, .25], 9, layer=1, level=1))
    rows.append(sample("array-border", array, [-.25, .25], 1, wrap=0))
    rows.append(sample("array-mirror", array, [1.25, .25], 1, wrap=2))
    rows.append(sample("array-once", array, [-.75, .25], 1, wrap=3))
    rows.append(sample("array-alpha", array, [.25, .25], 3, port=7))
    rows.append(sample("volume-trilinear", volume, [.5, .5, .5], 3.5, filtering=1))
    rows.append(sample("volume-red", volume, [.75, .25, .75], 5, port=5))
    rows.append(sample("volume-blue", volume, [.75, .25, .75], 7, port=7))
    rows.append(sample("volume-mips", volume, [.5, .5, .5], 5.75, filtering=2, level=.5))
    for face in range(6):
        uv = [0, 0, 0]
        uv[face//2] = -1 if face % 2 else 1
        rows.append(sample("cube-" + str(face), "SampleRawCubemapNode", uv, face*4+1.5, filtering=1))
    rows.append(sample("cube-reflected", "SampleCubemapNode", [1, 0, 0], 25, normal=[0, 1, 0], level=1))
    rows.append(sample("cube-orientation", "SampleRawCubemapNode", [1, -.5, .5], 2))
    return rows


def run(data, out, only):
    import moderngl
    cases = [case for case in fixtures() if not only or case["name"] in only]
    if not cases or (only and set(only) != {case["name"] for case in cases}):
        raise ValueError("Invalid atlas selection")
    out.mkdir(exist_ok=True, parents=True)
    cmd, env = build(data, out, "ShaderGraphAtlasProbe.cs", ("LUMENFX_ATLAS_PROBE",))
    source, result = out / "cases.jsons", out / "emitted.json"
    source.write_text("\n".join(map(json.dumps, cases)), encoding="utf8")
    subprocess.run([*cmd, source, result], cwd=out, env=env, check=True)
    emitted = json.loads(result.read_text(encoding="utf8"))
    assert len(emitted) == len(cases)
    ctx = moderngl.create_standalone_context(require=330)
    fbo = ctx.simple_framebuffer((2, 2), components=4, dtype="f4")
    fbo.use()
    rows = []
    for case, entry in zip(cases, emitted):
        w, h = entry["width"], entry["height"]
        assert sorted(entry["indices"]) == list(range(w*h))
        pixels = [None] * (w*h)
        for i, dst in enumerate(entry["indices"]):
            pixels[dst] = bytes(i + c for c in range(4))
        raw = b"".join(b"".join(pixels[r*w:r*w+w]) for r in reversed(range(h)))
        fs = entry["fragment"].replace("#moj_import <lumenfx:material_fog.glsl>", FOG.read_text(encoding="utf8"))
        vs = "#version 330\nvoid main(){gl_Position=vec4(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1,0,1);}"
        program = ctx.program(vertex_shader=vs, fragment_shader=fs)
        texture = ctx.texture((w, h), 4, raw)
        texture.use(0)
        vao = ctx.vertex_array(program, [])
        fbo.clear(1, 1, 1, 1)
        vao.render(vertices=3)
        red = struct.unpack("f", fbo.read(viewport=(0,0,1,1), components=1, dtype="f4"))[0] * 255
        ok = math.isclose(red, case["expected"], abs_tol=2e-5)
        rows.append(dict(name=case["name"], passed=ok, value=red, expected=case["expected"]))
        if not ok:
            print(rows[-1])
        vao.release()
        texture.release()
        program.release()
    (out/"report.json").write_text(json.dumps(dict(cases=rows, gpu=ctx.info["GL_RENDERER"]), indent=2), encoding="utf8")
    count = sum(row["passed"] for row in rows)
    print(f"{count}/{len(rows)} atlas cases passed")
    return count != len(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--only", nargs="+")
    args = parser.parse_args()
    sys.exit(run(args.data.resolve(), args.out.resolve(), args.only))
