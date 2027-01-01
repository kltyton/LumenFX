"""Offline UI Toolkit graph snapshots. GPU sampling requires ModernGL and no editor window."""
import argparse
import json
import math
from pathlib import Path
import struct
import subprocess
import sys

from check_nodes import build, FOG, node


VALUES = [.125, .25, .375, .5]
TINT = [.8, .6, .4, .75]
COMBINED = [a*b for a, b in zip(TINT, VALUES)]
GRADIENT = [.625, .25, .875, .625]
KINDS = ["solid", "texture", "sdfText", "bitmapText", "gradient"]
DEFAULTS = ["DefaultSolidNode", "DefaultTextureNode", "DefaultSDFTextNode", "DefaultBitmapTextNode", "DefaultGradientNode"]
PORTS = [0, 2, 1, 1, 0]
HOST = dict(renderType="texture", uv=[1, 1, 0, 0], layout=[.5, -.5, .25, .75], tint=TINT, opacity=.25,
            forcedGamma=False, texture="_Image", gradientTexture="_Gradient", sdfScale=2)
GRAD = [a*b for a, b in zip(TINT, GRADIENT)]
GLYPH = TINT[:3] + [.375]
COLORS = [TINT, COMBINED, GLYPH, GLYPH, GRAD]
URP = "UnityEditor.Rendering.Universal.ShaderGraph."
CRT = "UnityEditor.Rendering.CustomRenderTexture.ShaderGraph."


def cases(out):
    def case(tag, kind, port, expected=None, *, host=HOST, error="", args=(), links=None, target=None,
             automatic=True, vertex=False, keys=None):
        result = node(kind, args, **(keys or {}))
        docs, edges = [result], []
        if port >= 2004 and result["m_Slots"]:
            result["m_Slots"][0]["m_Id"] = 1000 + port - 2000

        def edge(source, output, owner, index):
            edges.append(dict(m_InputSlot=dict(m_Node=dict(m_Id=owner), m_SlotId=index),
                              m_OutputSlot=dict(m_Node=dict(m_Id=source), m_SlotId=output)))

        for index, dep in (links or {}).items():
            dep["m_ObjectId"] = "input" + str(index)
            docs.append(dep)
            edge(dep["m_ObjectId"], 0, "result", index)
        if target:
            docs.extend([dict(m_Type=target[0], m_ObjectId="target", m_ActiveSubTarget=dict(m_Id="sub"),
                              m_Datas=[dict(m_Id="data")], m_ZWriteControl=1, m_RenderFace=2),
                         dict(m_Type=target[1], m_ObjectId="sub"),
                         dict(m_Type="UnityEditor.Rendering.UITK.ShaderGraph.UIData", m_ObjectId="data",
                              m_AutomaticOpacity=automatic)])
            outputs = (0, 1) if kind == "CustomTextureSize" else (5, 6)
            for block, output, value in (("BaseColor", outputs[0], [0, 0, 0]), ("Alpha", outputs[1], 1)):
                docs.append(node("BlockNode", [value], block, m_SerializedDescriptor="SurfaceDescription." + block))
                edge("result", output, block, 0)
        graph = node("GraphData", name="root", m_Nodes=[dict(m_Id=d["m_ObjectId"]) for d in docs], m_Edges=edges,
                     m_ActiveTargets=[dict(m_Id="target")] if target else [])
        source = out / (tag + ".shadergraph")
        source.write_text("\n".join(map(json.dumps, [graph, *docs])), encoding="utf8")
        if host is not None:
            payload = dict(version=1, crt=host) if kind == "CustomTextureSize" else dict(version=1, ui=host)
            source.with_suffix(".lfxhost.json").write_text(json.dumps(payload), encoding="utf8")
        rows.append(dict(source=str(source), name=tag, kind=kind, port=port, target=bool(target), vertex=vertex,
                         expected=expected, error=error))

    rows = []
    case("layout", "ElementLayoutUV", 0, [.4375, .5625])
    case("uv", "ElementTextureUVNode", 0, [.375, .375])
    case("uv-channel", "ElementTextureUVNode", 0, [.1875, .75], host=dict(HOST, textureChannel=2))
    case("opacity", "ElementOpacityNode", 0, [.25])
    case("tint", "ElementTintNode", 0, TINT)
    case("force", "IsForcedGammaNode", 0, [1], host=dict(HOST, forcedGamma=True))
    for p, val in enumerate((4, 2, .25, .5)):
        case(f"size-{p}", "ElementTextureUVSize", p, [val])
    for i, kind in enumerate(KINDS):
        host = dict(HOST, renderType=kind)
        case("kind-" + kind, "RenderTypeNode", i, [1], host=host)
        case("not-" + kind, "RenderTypeNode", (i+1) % 5, [0], host=host)
        case("default-" + kind, DEFAULTS[i], PORTS[i], COLORS[i], host=host)
        case("branch-rgb-" + kind, "RenderTypeBranchNode", 5, COLORS[i][:3], host=host)
        case("branch-alpha-" + kind, "RenderTypeBranchNode", 6, COLORS[i][3:], host=host)
        case("override-" + kind, "RenderTypeBranchNode", 6, [.875], host=dict(renderType=kind),
             links={i: node("Vector4Node", [None, .1, .2, .5, .875])})
    case("inactive", "DefaultBitmapTextNode", 1, [1]*4, host=dict(renderType="solid"))
    case("texture-inputs", "DefaultTextureNode", 2, [.5, .5, .375, .25],
         links={0: node("Vector2Node", [None, .875, .375]), 1: node("Vector4Node", [None, .5, 1, .5, .25])})
    case("texture-unpremultiply", "DefaultTextureNode", 2, [x*2 for x in COMBINED[:3]] + [.375],
         host=dict(HOST, premultiplied=True))
    case("texture-already-gamma", "DefaultTextureNode", 2, COMBINED, host=dict(HOST, forcedGamma=True, skipGammaConversion=True))
    sdf = dict(HOST, renderType="sdfText")
    case("sdf-stroke", "DefaultSDFTextNode", 1, [.1, .2, .4, .6], host=dict(sdf, outlineWidth=.125, outlineColor=[.1, .2, .4, .6]))
    case("sdf-underlay", "DefaultSDFTextNode", 1, [(.375*x + .25*y)/.625 for x, y in zip(TINT, [1, 0, 0])] + [.625],
         host=dict(sdf, underlayColor=[1, 0, 0, .4], underlayOffset=[-2, 0], underlaySoftness=.25))
    case("sdf-dilate", "DefaultSDFTextNode", 1, TINT, host=dict(sdf, dilateTexels=.125))
    case("raw-sample", "SampleElementTextureNode", 10, VALUES, args=([.375, .375],))
    case("input-sampler", "SampleElementTextureNode", 10, VALUES, args=([.375, .375],),
         links={5: node("SamplerStateNode", m_filter=1, m_wrap=1)})
    case("gamma-sample", "SampleElementTextureNode", 13, [1.055 * x**(1/2.4) - .055 for x in VALUES[:3]] + [.5],
         args=(None, None, None, [.375, .375]), host=dict(HOST, forcedGamma=True, skipGammaConversion=True))
    case("extended-port", "SampleElementTextureNode", 2031, [1, .5, .75, 1],
         keys=dict(m_SampleCount=32), args=([.875, .375],))
    case("explicit-mip", "SampleElementTextureNode", 2004, [.875, .375, .25, .625],
         keys=dict(m_SampleCount=5, m_MipSamplingMode=1), args=([.25, .375], None, None, None, 1))
    target = (URP + "UniversalTarget", URP + "UniversalUISubTarget")
    case("ui-automatic", "RenderTypeBranchNode", 5, COMBINED[:3] + [.09375], target=target)
    case("ui-manual", "RenderTypeBranchNode", 5, COMBINED, target=target, automatic=False)
    case("ui-mask", "RenderTypeBranchNode", 5, COMBINED[:3] + [.046875], target=target, host=dict(HOST, clipTexture="_Mask"))
    case("ui-requires-host", "RenderTypeBranchNode", 5, error="Host snapshot missing", target=target, host=None)
    case("canvas", "RenderTypeBranchNode", 5, error="active sub-target", target=(target[0], URP + "UniversalCanvasSubTarget"))
    case("wrong-pipeline", "RenderTypeBranchNode", 5, error="active sub-target", target=(CRT + "CustomRenderTextureTarget", target[1]))
    case("wrong-crt", "RenderTypeBranchNode", 5, error="active sub-target", target=(target[0], CRT + "CustomTextureSubTarget"))
    crt = (CRT + "CustomRenderTextureTarget", CRT + "CustomTextureSubTarget")
    case("crt-pass", "CustomTextureSize", 0, [7, 7, 7, 1], host=dict(size=[7, 1, 2]), target=crt)
    case("crt-no-binding", "CustomTextureSize", 0, error="Host snapshot missing", host=None, target=crt)
    case("invalid-tint", "ElementTintNode", 0, host=dict(tint=[1, 1]), error="4 components")
    case("invalid-uv", "ElementTextureUVNode", 0, host=dict(HOST, textureChannel=.5), error="integer")
    case("invalid-opacity", "ElementOpacityNode", 0, host=dict(opacity=2), error="out of range")
    case("invalid-sdf", "DefaultSDFTextNode", 1, host=dict(sdf, sdfScale=0), error="out of range")
    case("invalid-branch", "RenderTypeBranchNode", 5, host=dict(renderType="mesh"), error="renderType")
    case("invalid-texture", "DefaultTextureNode", 2, host=dict(HOST, texture="_Unbound"), error="_Unbound")
    case("invalid-sampler", "SampleElementTextureNode", 10, links={5: node("Vector2Node")}, error="Sampler State")
    case("invalid-stage", "DefaultSolidNode", 0, vertex=True, error="fragment stage")
    case("no-vertex-lod", "SampleElementTextureNode", 10, vertex=True, error="explicit LOD")
    case("invalid-size-port", "ElementTextureUVSize", 4, error="output port")
    case("invalid-mip", "SampleElementTextureNode", 10, keys=dict(m_MipSamplingMode=2), error="m_MipSamplingMode")
    case("invalid-count", "SampleElementTextureNode", 10, keys=dict(m_SampleCount=33), error="m_SampleCount")
    case("unused-port", "SampleElementTextureNode", 2004, error="sample count")
    case("reserved-port", "SampleElementTextureNode", 2000, keys=dict(m_SampleCount=8), error="sample count")
    for kind, port in {r["kind"]: r["port"] for r in rows if not r["error"] and not r["target"]}.items():
        case("missing-" + kind, kind, port, host=None, error="Host snapshot missing")
    return rows


def run(data, out, selected):
    import moderngl
    out.mkdir(exist_ok=False, parents=True)
    rows = [r for r in cases(out) if not selected or r["name"] in selected]
    if not rows or selected and {r["name"] for r in rows} != set(selected):
        raise ValueError("Unknown case selection")
    command, env = build(data, out, "ShaderGraphUiProbe.cs", ("LUMENFX_UI_TESTS",))
    input_path, output_path = out / "index.jsons", out / "emitted.json"
    input_path.write_text("\n".join(map(json.dumps, rows)), encoding="utf8")
    subprocess.run([*command, input_path, output_path], env=env, cwd=out, check=True)
    emitted = json.loads(output_path.read_text(encoding="utf8"))
    assert len(emitted) == len(rows)
    ctx = moderngl.create_standalone_context(require=330)
    fbo = ctx.simple_framebuffer((4, 4), components=4, dtype="f4")
    fbo.use()
    pixels = [[0, 0, 0, 0], VALUES, [.5, 0, 1, .75], [1, .5, .75, 1]] * 2
    image = ctx.texture((4, 2), 4, struct.pack("32f", *(v for p in pixels for v in p)), dtype="f4")
    image.build_mipmaps()
    image.write(struct.pack("8f", *([.875, .375, .25, .625] * 2)), level=1)
    image.filter = (moderngl.NEAREST_MIPMAP_NEAREST, moderngl.NEAREST)
    textures = [image] + [ctx.texture((1, 1), 4, struct.pack("4f", *x), dtype="f4") for x in (GRADIENT, [0, 0, 0, .5])]
    for unit, texture in enumerate(textures):
        texture.use(unit)
    vs = """#version 330
out vec4 lfxSgUV0, lfxSgUV2;
void main() {
    gl_Position=vec4(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1,0,1);
    lfxSgUV0=vec4(gl_Position.xy*.5+.5,0,1);
    lfxSgUV2=lfxSgUV0 * vec4(.5,2.,1.,1.);
}"""
    results = []
    for row, result in zip(rows, emitted):
        assert result["name"] == row["name"]
        expected, error = row["expected"], row["error"]
        entry = dict(name=row["name"], kind=row["kind"], expected=error or expected, issues=result["issues"])
        if error:
            passed = any(error in issue for issue in result["issues"]) and not result["fragment"]
        elif result["issues"] or not result["fragment"]:
            passed = False
        else:
            try:
                program = ctx.program(vertex_shader=vs, fragment_shader=result["fragment"].replace(
                    "#moj_import <lumenfx:material_fog.glsl>", FOG.read_text(encoding="utf8")))
                for unit in range(len(textures)):
                    if "Sampler" + str(unit) in program:
                        program["Sampler" + str(unit)].value = unit
                vao = ctx.vertex_array(program, [])
                fbo.clear(-1, -1, -1, -1)
                vao.render(vertices=3)
                actual = struct.unpack("4f", fbo.read(viewport=(1, 1, 1, 1), components=4, dtype="f4"))[:result["width"]]
                entry["actual"] = actual
                passed = len(actual) == len(expected) and all(math.isclose(x, y, abs_tol=3e-5) for x, y in zip(actual, expected))
                if row["target"]:
                    state = [result["blend"], result["depth"], result["cull"]]
                    entry["state"] = state
                    passed = passed and state == ["alpha", False, row["kind"] == "CustomTextureSize"]
                vao.release()
                program.release()
            except moderngl.Error as exc:
                entry["shaderError"] = str(exc)
                passed = False
        entry["passed"] = passed
        results.append(entry)
        if not passed:
            print(entry)
    count = sum(row["passed"] for row in results)
    print(f"{count}/{len(rows)} UI and target cases passed on {ctx.info['GL_RENDERER']}")
    (out/"report.json").write_text(json.dumps(dict(cases=results, gpu=ctx.info["GL_RENDERER"]), indent=2), encoding="utf8")
    return int(count != len(rows))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("out", type=Path, help="New isolated output directory")
    parser.add_argument("--only", nargs="+")
    args = parser.parse_args()
    sys.exit(run(args.data.resolve(), args.out.resolve(), args.only))
