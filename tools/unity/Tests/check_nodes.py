"""Build the UPM editor sources against local Unity metadata. Run only the offline Shader Graph probe."""
import argparse
import json
import math
import os
import re
from pathlib import Path
import struct
import subprocess
import sys

HERE = Path(__file__).resolve().parent
PACKAGE = HERE.parent
FOG = PACKAGE.parents[1] / "common/src/main/resources/assets/lumenfx/shaders/include/material_fog.glsl"
PREFIX = "UnityEditor.ShaderGraph."


def build(data, out, probe="ShaderGraphNodeProbe.cs", flags=("LUMENFX_NODE_PROBE",)):
    dot = data / "DotNetSdk"
    csc = next((dot / "sdk").glob("*/Roslyn/bincore/csc.dll"))
    managed = data / "Managed/UnityEngine"
    references = [data / "NetStandard/ref/2.1.0/netstandard.dll", *sorted(managed.glob("*.dll"))]
    sources = [*sorted((PACKAGE / "Editor").glob("*.cs")), HERE / probe]
    defines = ["UNITY_EDITOR", "UNITY_EDITOR_WIN", *flags, "UNITY_2020_3_OR_NEWER"]
    defines.extend(f"UNITY_{major}_{minor}_OR_NEWER" for major, minors in [(2021, range(1, 4)), (2022, range(1, 4)), (2023, range(1, 3)), (6000, range(7))] for minor in minors)
    rsp = out / "check.rsp"
    exe = out / "check.exe"
    rsp.write_text("\n".join(["-nologo", "-nostdlib+", "-target:exe", "-langversion:9.0",
                              "-define:" + ",".join(defines), f'-out:"{exe}"',
                              *[f'-r:"{p}"' for p in references], *[f'"{p}"' for p in sources]]), encoding="utf-8-sig")
    subprocess.run([dot / "dotnet.exe", csc, "@" + str(rsp)], check=True, cwd=out)
    return [data / "MonoBleedingEdge/bin/mono.exe", exe], dict(os.environ, MONO_PATH=str(managed))


def node(kind, inputs=(), name="result", **kwargs):
    slots = []
    for i, value in enumerate(inputs):
        if value is None:
            continue
        if isinstance(value, list):
            slot_type = "Vector" + str(len(value))
            value = dict(zip("xyzw", value))
        else:
            slot_type = "Boolean" if isinstance(value, bool) else "Vector1"
        slots.append(dict(m_Id=i, m_Type=PREFIX + slot_type + "MaterialSlot", m_Value=value))
    return dict(m_Type=PREFIX + kind, m_ObjectId=name, m_Slots=slots, **kwargs)


def cases():
    rows = []
    def add(kind, args, port, expected, *, name=None, dependencies=(), links=(), error="", vertex=False, texture=False,
            transparent=False, **keys):
        result = node(kind, args, **keys)
        rows.append(dict(kind=kind, name=name or kind, nodes=[result, *dependencies], vertex=vertex, texture=texture,
                         edges=[dict(to=t, port=p, output=o, **{"from": s}) for t, p, s, o in links],
                         port=port, expected=expected, error=error, transparent=transparent))
        return result

    add("ConstantNode", [], 0, [math.pi * 2], m_constant=1)
    for kind, arg, val in [("DegreesToRadians", 90, math.pi / 2), ("RadiansToDegrees", math.pi, 180),
                           ("HyperbolicCosine", 1, math.cosh(1)), ("HyperbolicSine", 1, math.sinh(1)),
                           ("HyperbolicTangent", 1, math.tanh(1)), ("ReciprocalSquareRoot", 4, 0.5),
                           ("SawtoothWave", .75, -.5), ("SquareWave", -.25, -1), ("TriangleWave", .125, -.5),
                           ("DDX", .25, 0), ("DDY", .25, 0), ("DDXY", .25, 0)]:
        add(kind + "Node", [arg], 1, [val])
    add("LogNode", [100], 1, [2], m_LogBase=2)
    add("ExponentialNode", [3], 1, [8], m_ExponentialBase=1)
    add("Arctangent2Node", [1, -1], 2, [math.pi * .75])
    add("SphereMaskNode", [[1, 1], [1, 1], .1, .8], 4, [1])
    add("PosterizeNode", [[.17, .89], 4], 2, [0, .75])
    add("ProjectionNode", [[1, 2, 3], [2, 0, 0]], 2, [1, 0, 0])
    add("RejectionNode", [[1, 2, 3], [2, 0, 0]], 2, [0, 2, 3])
    add("ReflectionNode", [[1, -2, 3], [0, 1, 0]], 2, [1, 2, 3])
    add("RotateAboutAxisNode", [[1, 0, 0], [0, 0, 1], 90], 3, [0, 1, 0], m_Unit=1)
    add("RandomRangeNode", [[0, 0], .1, .3], 3, [.1])
    add("AddNode", [[2, 3, 4], [1, 4]], 2, [3, 7])
    add("ClampNode", [1.5, [0, 2], [1, 3]], 3, [1, 2])
    add("LerpNode", [[1, 2, 3], [2, 3], .5], 3, [1.5, 2.5])
    add("SplitNode", [5], 1, [5])
    add("AppendVectorNode", [[1, 2], [3, 4]], 2, [1, 2, 3, 4])
    add("AppendVectorNode", [[1, 2, 3, 4], [5, 6]], 2, [1, 2, 3, 5], name="AppendColor")
    add("AppendVectorNode", [[1, 2], [5, 6, 7, 8]], 2, [1, 2, 5, 6], name="AppendNarrowB")
    add("FlipNode", [[1, 2, 3]], 1, [1, -2, 3], m_GreenChannel=True)
    for kind, args, val in [("And", [True, False], 0), ("Or", [True, False], 1), ("Nand", [True, True], 0),
                            ("Not", [False], 1), ("Any", [[1, 0]], 1), ("All", [[1, 0]], 0),
                            ("IsNan", [.4], 0), ("IsInfinite", [0], 0)]:
        add(kind + "Node", args, len(args), [val])
    add("IsFrontFaceNode", [], 0, [1])
    add("SwitchNode", [2.6, 0, None, 17, 22], 2, [17], m_cases=[dict(threshold=2, comparisonType=0), dict(threshold=3, comparisonType=2)])
    for kind, key in (("KeywordNode", "Keyword"), ("DropdownNode", "Dropdown")):
        dep = node("Shader" + key, name="choose", m_Value=1, m_Entries=[dict(id=1), dict(id=2)])
        add(kind, [None, 11, 12], 0, [11 if kind == "KeywordNode" else 12], dependencies=[dep], **{"m_" + key: dict(m_Id="choose")})
    add("ColorMaskNode", [[.2, .3, .4], [.2, .3, .55], .1, None, .1], 3, [.5])
    add("ReplaceColorNode", [[.2, .3, .4], [.2, .3, .4], [1, 0, 0], .1, None, .2], 4, [1, 0, 0])
    add("ChannelMixerNode", [[1, 2, 3]], 1, [3, 2, 1], m_ChannelMixer=dict(outRed=dict(z=1), outGreen=dict(y=1), outBlue=dict(x=1)))
    add("BlendNode", [[.4, .6, .8], .5, None, .5], 2, [.3, .45, .6], m_BlendMode=13)
    add("FadeTransitionNode", [None, .25, .5, 1], 0, [.25])
    add("NormalBlendNode", [[0, 0, 1], [.8, 0, .6]], 2, [.8, 0, .6], m_BlendMode=1)
    add("NormalUnpackNode", [[.5, .5, 1, 1]], 1, [0, 0, 1])
    add("NormalReconstructZNode", [[.8, 0]], 2, [.8, 0, .6])
    add("NormalStrengthNode", [[.8, 0, .6], .5], 2, [.4, 0, .8])
    for kind, args, port in [("Ellipse", [[.5, .5], None, .5, .5], 4), ("Rectangle", [[.5, .5], .5, .5], 3),
                              ("RoundedRectangle", [[.5, .5], .5, .5, .2], 4), ("Polygon", [[.5, .5], 5, .5, .5], 4),
                              ("RoundedPolygon", [[.5, .5], .5, .5, 5, .1], 5)]:
        add(kind + "Node", args, port, [1])
    add("CheckerboardNode", [[.1, .1], [.2, .3, .4], [.2, .3, .4], [4, 4]], 4, [.2, .3, .4])
    add("TransformNode", [[1, 2, 3]], 1, [1, 2, -3], m_Conversion=dict(**{"from": 0, "to": 2}), m_ConversionType=1, m_Normalize=False)
    add("ViewVectorNode", [], 0, [-1, -2, 3], m_Space=2)
    for n in (2, 3, 4):
        rows_ = {f"m_Row{i}": {"xyzw"[i]: i + 1} for i in range(n)}
        mat = node(f"Matrix{n}Node", name="mat", **rows_)
        add("MatrixDeterminantNode", [], 1, [math.factorial(n)], name=f"det{n}", dependencies=[mat], links=[("result", 0, "mat", 0)])
    mat = node("MatrixConstructionNode", [[2, 3, 0, 0], [4, 5, 0, 0]], name="mat")
    add("MatrixSplitNode", [], 2, [3, 5], dependencies=[mat, node("MatrixTransposeNode", name="t")],
        links=[("result", 0, "t", 1), ("t", 0, "mat", 6)])
    add("MultiplyNode", [None, [1, 2]], 2, [8, 14], dependencies=[mat], links=[("result", 0, "mat", 6)])
    v = add("MultiplyNode", [None, 3], 2, [12], name="dynamicValue")
    v["m_Slots"].append(dict(m_Type=PREFIX+"DynamicValueMaterialSlot", m_Id=0, m_Value=dict(e00=4)))
    v = add("SubtractNode", [None, 1], 2, [2], name="dynamicVector")
    v["m_Slots"].append(dict(m_Type=PREFIX+"DynamicVectorMaterialSlot", m_Id=0, m_Value=dict(x=3)))
    add("TriplanarNode", [None, None, None, [1, 2, 3], [0, 1, 0], 1, 1], 0, [.25, .5, .75, 1], texture=True)
    add("NormalFromTextureNode", [None, [.25, .75], None, .5, 1], 5, [0, 0, 1], texture=True)
    add("CalculateLevelOfDetailTexture2DNode", [None, None, [.5, .5]], 0, [0], texture=True)
    add("DDXNode", [1], 1, [], name="vertexError", vertex=True, error="fragment output")
    add("UnknownNode", [], 8, [], error="at (4.0, 7.0), slot 8", m_DrawState=dict(m_Position=dict(x=4, y=7)))
    add("AddNode", [], 2, [], name="cycle", error="Cyclic Shader Graph", links=[("result", 0, "result", 2)])
    add("TriplanarNode", [], 0, [], name="missingTexture", error="Texture2D to input 1")
    add("ChannelMaskNode", [[1, 0.25, 0.5, 1]], 1, [1, 0, .5, 0], m_ChannelMask=5)
    add("ChannelMaskNode", [[1, .75]], 1, [0, 0], m_ChannelMask=0, name="emptyMask")
    add("ChannelMaskNode", [[1, .25]], 1, [1, .25], name="defaultMask")
    add("GatherTexture2DNode", [None, None, [.5, .5], None, [0, 0]], 0, [.75, 1, .5, .25], texture=True)
    add("GatherTexture2DNode", [None, None, [.5, .5], None, [1, 0]], 5, [1], texture=True, name="gatherWrap")
    add("ScreenNode", [], 0, [4])
    add("ScreenPositionNode", [], 0, [-.25, -.25, 0, 0], m_ScreenSpaceType=2)
    add("ScreenPositionNode", [], 0, [1.5, 1.5, 0, 0], m_ScreenSpaceType=4, name="pixel")
    add("DitherNode", [[.5, .75], [.375, .375]], 2, [.5-5/17, .75-5/17])
    add("SceneColorNode", [], 1, [10*.25**4, 10*.5**4, 10*.75**4], transparent=True)
    add("SceneColorNode", [], 1, [], name="opaqueScene", error="transparent material")
    add("SceneDepthNode", [], 1, [.25], m_DepthSamplingMode=1)
    add("SceneDepthNode", [], 1, [.25], m_DepthSamplingMode=0, name="linear01")
    add("SceneDepthNode", [], 1, [2.5], m_DepthSamplingMode=2, name="eyeDepth")
    add("SceneDepthNode", [], 1, [], vertex=True, name="depthVertex", error="fragment output")
    add("SceneDepthDifferenceNode", [None, None, [0, 0, -3.5]], 0, [1], m_DepthSamplingMode=2)
    add("SceneDepthDifferenceNode", [None, None, [0, 0, -3.5]], 0, [-.1], m_DepthSamplingMode=1, name="rawDifference")
    add("CameraNode", [], 4, [10])
    add("CameraNode", [], 2, [1], name="ortho")
    add("CameraNode", [], 6, [1], name="orthoExtents")
    add("CameraNode", [], 7, [.5], name="orthoHeight")
    add("RefractNode", [[0, 0, 1], [0, 0, -1], 1, 1.5], 4, [0, 0, 1])
    add("RefractNode", [[0, 0, 1], [0, 0, -1], 1, 1.5], 5, [.96], name="intensity")
    add("RefractNode", [[1, 0, 0], [0, 0, -1], 1.6, 1], 5, [0], name="totalInternal")
    add("SaturationNode", [[1, 0, 0], 0], 2, [.2126729]*3)
    add("ContrastNode", [[.1, .2, .3], 1], 2, [.1, .2, .3])
    add("HueNode", [[1, 0, 0], 120], 2, [0, 1, 0])
    add("HueNode", [[1, 0, 0], 1/3], 2, [0, 1, 0], name="hueNormalized", m_HueMode=1)
    add("InvertColorsNode", [[.25, .5, .75]], 1, [.75, .5, .25], m_RedChannel=True, m_BlueChannel=True)
    add("ColorspaceConversionNode", [[0, 1, 0]], 1, [1/3, 1, 1], m_Conversion={"from":0,"to":2})
    add("Vector1Node", [None,.75], 0, [.75], m_Value=0)
    add("Vector1Node", [], 0, [.375], name="floatWire", dependencies=[node("Vector1Node", name="src", m_Value=.375)],
        links=[("result",1,"src",0)])
    add("BlendNormalRNM", [[.8,0,.6],[0,.8,.6]], 2, [.48, .8, .36])
    add("NoiseSineWaveNode", [[0, math.pi/2], [.25,.25]], 2, [.25,1.25])
    for kind,port,fields,expect,name in [
        ("Keyword",0,dict(m_KeywordType=0,m_Value=1),1,"boolTrue"),
        ("Keyword",0,dict(m_KeywordType=0,m_Value=0),2,"boolFalse"),
        ("Keyword",0,dict(m_KeywordType=1,m_Value=1,m_Entries=[dict(id=1),dict(id=3)]),3,"enumId"),
        ("Dropdown",0,dict(m_Value=0,m_Entries=[dict(id=3),dict(id=1)]),3,"dropdownId")]:
        add(kind+"Node", [None, 1,2,3], port,[expect],name=name,dependencies=[node("Shader"+kind,name="sel",**fields)],
            **{"m_"+kind:dict(m_Id="sel")})
    add("SceneDepthNode", [],1,[.25],name="defaultSceneUV",m_DepthSamplingMode=1)["m_Slots"].append(
        dict(m_Type=PREFIX+"ScreenPositionMaterialSlot", m_Id=0))
    add("ObjectNode", [],0,[.75,1.5,-2])
    add("ObjectNode", [],1,[1,1,1],name="objScale")
    add("ObjectNode", [],3,[],name="objBounds",error="renderer AABB")
    for i,expect in enumerate([[1.75,3.5,-5,1],[.25,.5,-5,1],[1,2,-3,1],[1,2,-3,1],
                               [2,8,1.5,1],[.5,.5,6,1],[2,8,-1.5,1],[.5,.5,-6,1]]):
        add("MultiplyNode", [None,[1,2,3,1]],2,expect,name=f"transformMatrix{i}",
            dependencies=[node("TransformationMatrixNode",name="m",m_MatrixType=i)],links=[("result",0,"m",0)])
    add("FogNode", [], 0, [0,0,0,0], name="noFogColor")
    add("FogNode", [], 1, [0], name="noFogDensity")
    pom = [None]*4 + [10, 17, [.5,.5], 0, 4, None, [1,1], [.1,0], [1,1]]
    add("ParallaxOcclusionMappingNode", pom, 1, [.625,.55], texture=True)
    add("ParallaxOcclusionMappingNode", pom, 0, [.075 * math.sqrt(14)/3], name="pomDepth",texture=True)
    add("ParallaxOcclusionMappingNode", pom[:7]+[5]+pom[8:], 1, [.6,.5], name="pomFade",texture=True)
    bridge = node("BlockNode", [0], "bridge", m_SerializedDescriptor="VertexDescription.Cycle#1")
    interp = dict(customBlockNodeName="Cycle", serializedType=1)
    for kind, value in [("VertexIDNode", .5625), ("InstanceIDNode", 0)]:
        add("CustomInterpolatorNode", [], 0, [value], name="varying"+kind, **interp,
            dependencies=[bridge, node(kind,name="source")],links=[("bridge",0,"source",0)])
    for size in (2,3,4):
        vec = [.125,.25,.5,.75][:size]
        b = node("BlockNode", [vec], "block", m_SerializedDescriptor=f"VertexDescription.Hue#{size}")
        add("CustomInterpolatorNode", [], 0, vec, name=f"varying{size}", dependencies=[b], customBlockNodeName="Hue", serializedType=size)
    add("CustomInterpolatorNode", [], 0, [], name="varyingMissing", **interp,error="Missing matching numeric vertex block")
    add("CustomInterpolatorNode", [], 0, [], name="varyingCycle", **interp, dependencies=[bridge],
        links=[("bridge",0,"result",0)],error="fragment input")
    add("CustomInterpolatorNode", [], 0, [], name="varyingDerivative", **interp, dependencies=[bridge,node("DDXNode",[1],"dx")],
        links=[("bridge",0,"dx",1)],error="Derivatives require a fragment output")
    for row in json.loads((HERE/"Fixtures~"/"physical-colors.json").read_text(encoding="utf-8-sig")):
        add(row["kind"], row["inputs"], row["port"], row["expected"], name=row["name"], error=row["error"], **row["fields"])
    return rows


def subgraph_cases(data, out):
    # Use the installed package in place. This fixture stores no upstream graph content.
    sample = data / "Resources/PackageManager/BuiltInPackages/com.unity.shadergraph/Samples~/CustomLighting/Components/HalfAngle.shadersubgraph"
    guid = re.search(r"(?m)^guid: (\w+)", sample.with_suffix(".shadersubgraph.meta").read_text(encoding="utf8"))[1]
    props = re.findall(r'"m_GuidSerialized":\s*"([\w-]+)"', sample.read_text(encoding="utf-8-sig"))
    assert len(props) == 2
    files = {guid: str(sample)}
    def sub(key, name, values=(), guids=()):
        obj = node("SubGraphNode", values, name, m_SerializedSubGraph=json.dumps(dict(subGraph=dict(guid=key))),
                   m_PropertyGuids=guids, m_PropertyIds=[-1234, 54321][:len(guids)])
        for i, slot in enumerate(obj["m_Slots"]):
            slot["m_Id"] = obj["m_PropertyIds"][i]
        return obj
    def wire(src, port, dst, target):
        return dict(m_OutputSlot=dict(m_Node=dict(m_Id=src), m_SlotId=port),
                    m_InputSlot=dict(m_Node=dict(m_Id=dst), m_SlotId=target))
    def save(key, inner, extra=(), links=()):
        root = dict(m_Type=PREFIX+"GraphData", m_ObjectId="graph", m_OutputNode=dict(m_Id="exit"),
                    m_Properties=[dict(m_Id=prop["m_ObjectId"]) for prop in extra if prop["m_Type"].endswith("Property")],
                    m_Edges=[wire("inside", 1 if inner["m_Type"].endswith("SubGraphNode") else 3, "exit", 1), *links])
        exit_node = node("SubGraphOutputNode", [[0,0,0]], "exit")
        exit_node["m_Slots"][0]["m_Id"] = 1
        path = out / (key + ".shadersubgraph")
        path.write_text("\n".join(map(json.dumps, [root, inner, exit_node, *extra])), encoding="utf8")
        files[key] = str(path)
    def case(name, nodes, expected=(), links=(), error="", port=1):
        return dict(kind="SubGraphNode", name=name, nodes=nodes, vertex=False, texture=False, edges=list(links), port=port,
                    expected=expected, error=error, subgraphs=files)
    outer, cycle, branch = "1"*32, "2"*32, "3"*32
    first = sub(guid, "inside", [[1, 0, 0], [0, 1, 0]], props)
    save(outer, first)
    save(cycle, sub(cycle, "inside"))
    prop = dict(m_Type=PREFIX+"Internal.Vector3ShaderProperty", m_ObjectId="p", m_Guid=dict(m_GuidSerialized="field"))
    ref = node("PropertyNode", name="ref", m_Property=dict(m_Id="p"))
    save(branch, node("BranchOnInputConnectionNode", [None,[.5,.4,.3],[.8,.7,.6]], "inside"),
         [prop, ref], [wire("ref", 0, "inside", 0)])
    caller = sub(branch, "result", [[.2,.4,.6]], ["field"])
    other = sub(guid, "other", [[0, 0, 1], [0, 0, 1]], props)
    h = .5**.5
    return [
        case("nested", [sub(outer, "result")], [h,h,0]),
        case("twoInstances", [node("AddNode"), first, other], [h,h,1],
             [{"to":"result", "port":i, "from":source, "output":1} for i,source in enumerate(["inside", "other"])], port=2),
        case("branchDefault", [caller], [.8,.7,.6]),
        case("branchConnected", [caller, node("Vector1Node", name="input", m_Value=1)], [.5,.4,.3],
             [{"to":"result", "port":-1234, "from":"input", "output":0}]),
        case("recursive", [sub(cycle, "result")], error="Cyclic subgraph dependency"),
        case("missingChild", [sub("4"*32, "result")], error="Missing .shadersubgraph"),
        case("staleOutput", [sub(outer, "result")], error="Missing subgraph output", port=404)]


def run(data, out, only, json_cases=None):
    import moderngl
    out.mkdir(parents=True, exist_ok=True)
    cmd, env = build(data, out)
    all_cases = cases()
    if json_cases:
        all_cases = []
        for record in json.loads(json_cases.read_text(encoding="utf-8-sig")):
            kind = record["kind"]
            obj = node(kind, record.get("inputs", []), **record.get("fields", {}))
            all_cases.append(dict(kind=kind, name=record.get("name", kind), nodes=[obj], vertex=False, texture=False,
                                  edges=[], port=record.get("port", 0), expected=record.get("expected", []),
                                  error=record.get("error", ""), transparent=False))
    elif not only or set(only) - {x["name"] for x in all_cases}:
        all_cases.extend(subgraph_cases(data, out))
    items = [case for case in all_cases if not only or case["name"] in only]
    if not items:
        raise ValueError("No matching cases")
    if only and set(only) != {x["name"] for x in items}:
        raise ValueError("Unrecognized case names: " + str(set(only) - {x["name"] for x in items}))
    source, results = out / "samples.jsons", out / "expressions.json"
    source.write_text("\n".join(json.dumps(case) for case in items), encoding="utf8")
    subprocess.run([*cmd, source, results], env=env, cwd=out, check=True)
    emitted = json.loads(results.read_text(encoding="utf8"))
    assert len(emitted) == len(items)
    ctx = moderngl.create_standalone_context(require=330)
    fbo = ctx.simple_framebuffer((4, 4), components=4, dtype="f4")
    fbo.use()
    tex = ctx.texture((1, 1), 4, struct.pack("4f", .25, .5, .75, 1), dtype="f4")
    tex.use(0)
    gather = ctx.texture((2, 2), 1, struct.pack("4f", .25, .5, .75, 1), dtype="f4")
    vs = """#version 330
out vec3 effectPosition,lfxSgObjXMC,lfxSgObjYMC,lfxSgObjZMC,lfxSgFragPosOS;
out vec3 effectMaterialVertexNormal,effectMaterialVertexTangent;
out float effectMaterialBasisDeterminant;
void main(){vec2 xy = vec2(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1);
gl_Position=vec4(xy,0,1); effectPosition=vec3(1,2,3);
lfxSgFragPosOS=vec3(.25,.5,1);
effectMaterialVertexNormal=vec3(0,0,-1); effectMaterialVertexTangent=vec3(1,0,0); effectMaterialBasisDeterminant=1;
lfxSgObjXMC=vec3(1,0,0);lfxSgObjYMC=vec3(0,1,0);lfxSgObjZMC=vec3(0,0,1);}"""
    fog = FOG.read_text(encoding="utf8")
    status = []
    for test, actual in zip(items, emitted):
        try:
            assert test["name"] == actual["name"]
            if test["error"]:
                assert any(test["error"] in msg for msg in actual["issues"]), actual["issues"]
                value = actual["issues"]
            else:
                assert not actual["issues"], actual["issues"]
                expected = test["expected"]
                assert actual["width"] == len(expected), actual["width"]
                fs = actual["fragment"].replace("#moj_import <lumenfx:material_fog.glsl>", fog)
                fs = fs.replace("#moj_import <minecraft:dynamictransforms.glsl>", "const mat4 ModelViewMat=mat4(1.0);")
                fs = fs.replace("#moj_import <minecraft:projection.glsl>", "const mat4 ProjMat=mat4(2,0,0,0,0,4,0,0,0,0,.5,0,0,0,0,1);")
                for include in ["material_view.glsl", "material_scene_color.glsl"]:
                    fs = fs.replace("#moj_import <lumenfx:" + include + ">", (FOG.parent/include).read_text(encoding="utf8"))
                if test["kind"] == "SceneColorNode":
                    assert actual["scene"] and (actual["view"] & 2)
                    fs = fs.replace("#version 330", "#version 330\n#define LFX_SCENE_COLOR 1")
                if test["kind"].startswith("SceneDepth"):
                    assert actual["depth"]
                fs = fs.replace("#version 330", "#version 330\nuniform sampler2D probeTexture;")
                if len(expected) == 4:
                    fs = fs.replace("float sgAlpha = 1.0;", "float sgAlpha = ("+actual["code"]+").w;")
                source_vs = vs
                if actual["interpolatorVertex"]:
                    source_vs = actual["interpolatorVertex"] + """
void main() {
    vec2 xy=vec2(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1);
    lfxVertexPreSkinnedPosition=vec3(0);
    vec3 p=vec3(xy,0);
    gl_Position=vec4(p+lfx_material_vertex_current(p,vec3(0)),1);
}"""
                program = ctx.program(vertex_shader=source_vs, fragment_shader=fs)
                (gather if test["kind"] == "GatherTexture2DNode" else tex).use(0)
                buffers = []
                for binding, block, values in [(1, "EffectView", [1, 0, 0, 1, 0, 1, 0, .25, 0, 0, 0, .25, 1000, 1, 0, 1]),
                                                (2, "MaterialView", [0, 0, 0, 0, 0, 0, 1, 0])]:
                    if block not in program:
                        continue
                    program[block].binding = binding
                    size = program[block].size
                    if block == "EffectView":
                        assert size == (64 if actual["projection"] else 48)
                    buf = ctx.buffer(struct.pack("16f" if binding == 1 else "8f", *values)[:size].ljust(size, b"\0"))
                    buf.bind_to_uniform_block(binding)
                    buffers.append(buf)
                vao = ctx.vertex_array(program, [])
                fbo.clear(10, 10, 10, 10)
                vao.render(vertices=3)
                value = struct.unpack("4f", fbo.read(viewport=(1, 1, 1, 1), components=4, dtype="f4"))[:len(expected)]
                vao.release()
                for buf in buffers:
                    buf.release()
                program.release()
                assert all(math.isclose(a, b, abs_tol=2e-5) for a, b in zip(value, expected)), (value, expected)
            status.append(dict(name=test["name"], status="pass", value=value))
        except Exception as exc:
            status.append(dict(name=test["name"], status="fail", error=str(exc)))
            print(test["name"], str(exc))
    summary = dict(gpu=ctx.info["GL_RENDERER"], cases=status)
    (out / "report.json").write_text(json.dumps(summary, indent=2), encoding="utf8")
    passed = sum(row["status"] == "pass" for row in status)
    print(f"{passed}/{len(items)} passed on {summary['gpu']}")
    return passed != len(items)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path, help="Unity 6 Editor/Data directory")
    parser.add_argument("out", type=Path)
    parser.add_argument("--only", nargs="+")
    parser.add_argument("--cases-json", type=Path, help="Run an external array of single-node numeric fixtures exclusively")
    args = parser.parse_args()
    sys.exit(run(args.data.resolve(), args.out.resolve(), args.only, args.cases_json))
