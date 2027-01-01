"""Index local Shader Graph declarations and serialized package graph instances, without opening Unity."""
import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path
import re

PACKAGE = Path(__file__).resolve().parents[1]
SPECIAL = {"PropertyNode", "KeywordNode", "DropdownNode", "CustomInterpolatorNode", "SubGraphNode"}
ROLE = {"Texture2DAssetNode": "texture binding", "SamplerStateNode": "sampler binding"}
HOST = {
    "CustomTextureSize": "CRT dimensions", "CustomTextureSlice": "CRT face and slice",
    "CustomTextureSelf": "previous CRT texture", "TerrainTexture": "static terrain layers",
    "TerrainPropertiesNode": "terrain constants", "MainLightDirectionNode": "light direction",
    "AmbientNode": "ambient colors", "BakedGINode": "SH or lightmaps",
    "ReflectionProbeNode": "equirectangular probe", "EyeIndexNode": "single eye",
    "LinearBlendSkinningNode": "joint palette and weights", "ComputeDeformNode": "vertex data texture",
    "SampleVirtualTextureNode": "resident layers", "ProceduralVirtualTextureNode": "resident texture binding",
    "ElementLayoutUV": "layout stream", "ElementTextureUVNode": "texture stream",
    "ElementTextureUVSize": "bound texture dimensions", "ElementOpacityNode": "element opacity",
    "ElementTintNode": "straight tint", "IsForcedGammaNode": "draw gamma flag",
    "RenderTypeNode": "one draw type", "RenderTypeBranchNode": "selected branch or UI default",
    "DefaultTextureNode": "texture and tint", "DefaultSolidNode": "solid tint",
    "DefaultBitmapTextNode": "bitmap alpha", "DefaultSDFTextNode": "glyph atlas and resolved styles",
    "DefaultGradientNode": "baked SVG gradient", "SampleElementTextureNode": "1–32 texture reads",
}
ATLAS = {"CubemapAssetNode", "Texture2DArrayAssetNode", "Texture3DAssetNode"}
ATLAS_SAMPLING = {"SampleRawCubemapNode", "SampleCubemapNode", "SampleTexture3DNode", "SampleTexture2DArrayNode"}
BOUNDS = {
    "CustomFunctionNode": "offline HLSL, constrained",
    "SubGraphNode": "numeric subgraph",
    "BranchOnInputConnectionNode": "subgraph property",
    "SceneColorNode": "transparent scene copy",
    "SceneDepthNode": "read-only depth",
    "SceneDepthDifferenceNode": "view depth + projection",
    "CameraNode": "orthographic extents via projection",
    "ObjectNode": "position and scale only",
    "TransformationMatrixNode": "camera-relative, current enum",
    "CustomInterpolatorNode": "up to 8 float/vector varyings",
    "FogNode": "host fog",
    "NoiseSineWaveNode": "procedural, different hash",
    "ParallaxOcclusionMappingNode": "1–128 ray steps, UV / offset",
    "BlackbodyNode": "temperature approximation",
    "MetalReflectanceNode": "10 F0 presets",
    "DielectricSpecularNode": "presets and IOR",
    "WhiteBalanceNode": "temperature and tint",
    "ScreenPositionNode": "host viewport",
    "SwitchNode": "≤26 saved cases",
    "KeywordNode": "snapshot", "DropdownNode": "snapshot",
    "PropertyNode": "typed properties",
    "VertexIDNode": "draw-local", "InstanceIDNode": "draw-local",
    "TriplanarNode": "color only",
    "CalculateLevelOfDetailTexture2DNode": "analytic gradients",
    "GatherTexture2DNode": "base red samples",
    "ParallaxMappingNode": "tangent offset",
    "TransformNode": "surface frames",
    "NoiseNode": "procedural", "GradientNoiseNode": "procedural", "VoronoiNode": "procedural",
}
FRAGMENT = set("SceneDepthNode SceneColorNode SceneDepthDifferenceNode ScreenNode ScreenPositionNode DitherNode "
               "DDXNode DDYNode DDXYNode IsFrontFaceNode NormalFromHeightNode NormalFromTextureNode "
               "FogNode CustomInterpolatorNode TriplanarNode ParallaxMappingNode ParallaxOcclusionMappingNode "
               "CalculateLevelOfDetailTexture2DNode RenderTypeBranchNode DefaultTextureNode DefaultSolidNode "
               "DefaultBitmapTextNode DefaultSDFTextNode DefaultGradientNode".split())
VERTEX = {"VertexIDNode", "InstanceIDNode", "LinearBlendSkinningNode", "ComputeDeformNode"}
HELPERS = {"BlockNode", "RedirectNodeData", "SubGraphOutputNode", "ProviderNode"}


def declarations(text):
    ints = dict(re.findall(r"\bconst\s+int\s+(\w+)\s*=\s*(-?\d+)\s*;", text))
    data = set()
    for index, direction, kind in re.findall(r"\[Slot\(\s*(\w+),[^\]]*\)\]\s*(out\s+)?(\w+)\s+\w+", text):
        index = ints.get(index, index)
        if index.isdigit():
            data.add((int(index), bool(direction), kind.replace("DynamicDimension", "Dynamic")))
    for kind, index, args in re.findall(r"AddSlot\(\s*new\s+(\w+)MaterialSlot\(\s*(\w+)\s*,([^;]*?)\)\s*\);", text, re.S):
        index = ints.get(index, index)
        if not index.isdigit():
            continue
        direction = re.search(r"SlotType\.(Input|Output)", args)
        if direction or kind in ("UV", "Texture2DInput", "Texture3DInput", "CubemapInput", "Texture2DArrayInput",
                                 "DefaultVector2", "DefaultVector4", "Tangent", "Normal", "Position", "VirtualTextureInput"):
            data.add((int(index), direction is not None and direction[1] == "Output", kind))
    return data


def generated_ports(name):
    # Conditional slots and loop-generated IDs in 17.6.0. The saved count, LOD mode and
    # selected texture layer set determine which of these ports exist on an instance.
    if name == "SampleElementTextureNode":
        return {(i if i < 4 else 1000+i, False, "Vector2") for i in range(32)} | {
            (10+i if i < 4 else 2000+i, True, "Vector4") for i in range(32)}
    if name == "TerrainPropertiesNode":
        return {(i, True, "Vector1") for i in range(3)}
    if name == "SampleVirtualTextureNode":
        return {(i, True, "Vector4") for i in range(11, 15)} | {
            (2, False, "Vector1"), (3, False, "Vector1"), (4, False, "Vector2"), (5, False, "Vector2")}
    return set()


def assets(root):
    counts, seen, unparsed, links, files = Counter(), defaultdict(set), [], Counter(), Counter()
    targets, outgoing = Counter(), Counter()
    decoder = json.JSONDecoder()
    for f in sorted(root.rglob("*")):
        if f.suffix not in (".shadergraph", ".shadersubgraph"):
            continue
        files[f.suffix] += 1
        data = f.read_text(encoding="utf-8-sig")
        pos, docs = 0, {}
        try:
            while pos < len(data):
                if data[pos].isspace():
                    pos += 1
                    continue
                doc, pos = decoder.raw_decode(data, pos)
                if "m_ObjectId" in doc:
                    docs[doc["m_ObjectId"]] = doc
            graph = next(doc for doc in docs.values() if doc.get("m_Type") == "UnityEditor.ShaderGraph.GraphData")
        except (ValueError, StopIteration):
            unparsed.append(f.relative_to(root).as_posix())
            continue
        for ref in graph.get("m_ActiveTargets", []):
            targets[docs.get(ref["m_Id"], {}).get("m_Type", "missing")] += 1
        wired = {edge["m_OutputSlot"]["m_Node"]["m_Id"] for edge in graph.get("m_Edges", [])}
        for ref in graph.get("m_Nodes", []):
            node = docs.get(ref.get("m_Id"), {})
            name = node.get("m_Type", "").split(".")[-1]
            counts[name] += 1
            if ref["m_Id"] in wired:
                outgoing[name] += 1
            if name == "SubGraphNode":
                match = re.search(r'"guid"\s*:\s*"(\w+)"', node.get("m_SerializedSubGraph", ""))
                if match:
                    links[match[1]] += 1
            for slot in node.get("m_Slots", []):
                data = docs.get(slot.get("m_Id"))
                if not data or not isinstance(data.get("m_Id"), int):
                    continue
                kind = data["m_Type"].split(".")[-1].removesuffix("MaterialSlot")
                seen[name].add((data["m_Id"], data.get("m_SlotType", 0) == 1, kind))
    local = set()
    for path in root.rglob("*.shadersubgraph.meta"):
        match = re.search(r"(?m)^guid:\s*(\w+)", path.read_text(encoding="utf8"))
        if match:
            local.add(match[1])
    report = dict(files=dict(files), unparsed=unparsed, subgraphReferences=sum(links.values()), uniqueSubgraphs=len(links),
                  resolvedInPackage=len(local & links.keys()), outsidePackage=len(links.keys() - local),
                  targets=dict(sorted(targets.items())), wiredInstances=dict(sorted(outgoing.items())),
                  helperInstances={k: counts[k] for k in sorted(HELPERS)})
    return counts, seen, report


def slots(metadata, output):
    ports = defaultdict(set)
    for index, direction, kind in metadata:
        if output == direction:
            ports[index].add(kind)
    return ", ".join(str(index) + ":" + "/".join(sorted(items)) for index, items in sorted(ports.items())) or "—"


def collect(root):
    version = json.loads((root / "package.json").read_text(encoding="utf8"))["version"]
    compiler = "\n".join(p.read_text(encoding="utf-8-sig") for p in (PACKAGE / "Editor").glob("LumenFxShaderGraph*.cs"))
    routes = set(re.findall(r'case "(\w+)"(?:\s+when [^:\n]+)?:', compiler))
    counts, seen, report = assets(root)
    rows = []
    for path in sorted((root / "Editor").rglob("*.cs")):
        text = path.read_text(encoding="utf-8-sig")
        for title, name in re.findall(r"\[Title\(([^\n]*?)\)\].*?\bclass\s+(\w+)", text, re.S):
            full = re.search(r"namespace\s+([\w.]+)", text)[1] + "." + name
            category = " / ".join(re.findall(r'"([^"]+)"', title))
            origin = "library"
            if name in SPECIAL:
                origin = "context"
            elif re.search(r"ExposeToSearcher[^;\n]*=>\s*false", text):
                origin = "hidden"
            pipeline = re.findall(r"\[SubTargetFilter(?:Attribute)?\([^\n]*?typeof\((\w+)\)", text)
            if re.search(r"allowedInMainGraph\s*=>\s*false", text):
                pipeline.append("subgraph")
            aliases = re.findall(r'\[FormerName\("([^"]+)"\)', text)
            route = ROLE.get(name, BOUNDS.get(name, "emitter") if name in routes else "unbound")
            if name in ATLAS and "." + name in compiler and "AtlasSource(" in compiler:
                route = "RGBA8 atlas asset (CPU or GPU)"
            if name in ATLAS_SAMPLING and name in routes:
                route = "static RGBA8 atlas"
            if name in HOST and name in routes:
                route = HOST[name]
            support = ("unbound" if route == "unbound" else "snapshot" if name in HOST else
                       "direct" if route == "emitter" else "bounded")
            stage = "fragment" if name in FRAGMENT else "vertex" if name in VERTEX else "port"
            if name == "CameraNode":
                stage = "2–5 fragment, other ports either"
            elif name == "SampleElementTextureNode":
                stage = "vertex needs LOD"
            elif name == "SampleVirtualTextureNode":
                stage = "vertex needs LOD, no feedback"
            declared = declarations(text) | generated_ports(name)
            # Subgraphs can expose arbitrary signed per-instance port hashes. All variants are in JSON.
            actual = seen[name]
            meta = declared | actual
            rows.append(dict(category=category, name=name, type=full, former=aliases, origin=origin,
                             pipeline=pipeline, route=route, support=support, stage=stage, instances=counts[name],
                             inputs=slots(meta, False), outputs=slots(meta, True),
                             declared=sorted(declared), observed=sorted(actual)))
    assert len(set(row["type"] for row in rows)) == len(rows)
    report["additionalInstanceTypes"] = {k: counts[k] for k in sorted(counts.keys() - {r["name"] for r in rows} - HELPERS)}
    return dict(version=version, sampleIndex=report, nodes=sorted(rows, key=lambda r: r["category"]))


def markdown(data):
    rows = data["nodes"]
    sample = data["sampleIndex"]
    lines = ["# Shader Graph " + data["version"] + " node inventory", "",
             "Generated by [node_inventory.py](Tests/node_inventory.py) from the local Unity package. "
             "The library denominator follows the search provider's titled classes, including filtered subtargets. "
             "Blackboard entries, asset subgraphs and custom interpolators are separate. A route indicates a compiler "
             "or resource-binding path, not numerical parity, successful conversion of a graph or pipeline support.", "",
             "**Direct** uses the normal graph expression path. **Bounded** uses a specialized conversion, "
             "stage or asset binding described in the route column. **Snapshot** requires data supplied by "
             "[the authoring host](HostInputs.md) or a [UI draw snapshot](UiSnapshots.md). "
             "These classes describe the export path. A direct node can still depend on a particular stage, "
             "stream, texture or supported master block.", "",
             "| Source | Types | Direct | Bounded | Snapshot | Unbound |", "|---|---:|---:|---:|---:|---:|"]
    for group in ("library", "context", "hidden"):
        names = [x for x in rows if x["origin"] == group]
        counts = Counter(x["support"] for x in names)
        lines.append(f"| {group} | {len(names)} | {counts['direct']} | {counts['bounded']} | "
                     f"{counts['snapshot']} | {counts['unbound']} |")
    lines += ["", f"Scanned {sum(sample['files'].values())} package graphs and subgraphs. "
              f"{len(sample['unparsed'])} were outside the object-stream format or unreadable. "
              f"Found {sample['subgraphReferences']} subgraph uses, {sample['resolvedInPackage']} distinct GUIDs resolved "
              f"inside this package and {sample['outsidePackage']} unavailable here.", "",
              "Untitled helpers and providers are outside that denominator. Observed instances include "
              + ", ".join(f"{k} ({v})" for k, v in sample["helperInstances"].items()) + ".", "",
              "Active target records across all graphs include "
              + ", ".join(f"{k.rsplit('.',1)[-1]} ({v})" for k, v in sample["targets"].items()) + ". "
              "A graph can declare several targets. The JSON report also counts nodes with an outgoing wire. "
              "A wire may feed an unused branch.", "",
              "Read [Shader Graph export and verification](ShaderGraph.md) for test commands, texture limits, "
              "scene inputs, stage restrictions and the distinction between numerical checks and source-editor parity.", "",
              "Slot columns combine declared IDs and observed serialized slot types. A dash means no statically resolved "
              "ports on that side. Large, per-instance signatures are marked variable and listed in the JSON report. "
              "Stage ‘port’ means the connected ports and material stage decide. A blank filter means no explicit "
              "subtarget filter was extracted, not universal pipeline support. Former names describe upstream metadata. "
              "The compiler consumes numeric outputs at connected master blocks. Texture and sampler references bind "
              "at consuming nodes. See [the exporter](README.md) for supported targets and limitations.", ""]
    extra = {
        "ExpressionNode": "[Inline expression](CustomFunctions.md#expression-providers)",
        "ExposureNode": "[Current or previous exposure](HostInputs.md#pipeline-buffers)",
        "HDSceneColorNode": "[Scene capture or supplied color pyramid](HostInputs.md#pipeline-buffers)",
        "UniversalSampleBufferNode": "[Normal, motion or scene capture](HostInputs.md#pipeline-buffers)",
    }
    lines += ["## Additional serialized types", "",
              "These occurrences are outside the library count and can include unused branches.", "",
              "| Type | Instances | Route |", "|---|---:|---|"]
    for name, count in sorted(sample["additionalInstanceTypes"].items()):
        lines.append(f"| `{name}` | {count} | {extra.get(name, 'unclassified')} |")
    lines.append("")
    for group in ("library", "context", "hidden"):
        lines += ["## " + group.capitalize(), "",
                  "| Menu | Serialized type | In | Out | Stage | Filter | Path | Route | Instances | Former names |",
                  "|---|---|---|---|---|---|---|---|---:|---|"]
        for row in rows:
            if row["origin"] != group:
                continue
            def limited(text):
                return text if len(text) < 155 else "variable"
            columns = [row["category"], "\x60"+row["type"]+"\x60", limited(row["inputs"]), limited(row["outputs"]),
                       row["stage"], ", ".join(row["pipeline"]), row["support"], row["route"], str(row["instances"]),
                       ", ".join(row["former"])]
            lines.append("| " + " | ".join(columns) + " |")
        lines += [""]
    return "\n".join(lines)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("package", type=Path, help="Local com.unity.shadergraph directory")
    parser.add_argument("json", type=Path)
    parser.add_argument("--markdown", type=Path)
    args = parser.parse_args()
    result = collect(args.package.resolve())
    args.json.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf8")
    doc = markdown(result)
    if args.markdown:
        args.markdown.write_text(doc, encoding="utf8")
    print("\n".join(doc.splitlines()[4:13]))
