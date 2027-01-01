#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Text;
using UnityEngine;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // These values belong to the authoring host (scene, camera, renderer or ECS
        // buffers). Freeze them once per export, never once per shader stage or frame.
        private sealed partial class CompileContext
        {
            public Doc HostData;
            public string HostFailure;
#if LUMENFX_PACKAGE_PROBE
            public string HostSnapshotPath;
#endif
            public bool SkinMapsChecked;
#if LUMENFX_HOST_TESTS || LUMENFX_UI_TESTS
            public Dictionary<string, string> HostTestSamplers;
#endif
        }

        private static Doc HostSnapshot(CompileContext ctx)
        {
            if (ctx.HostData != null) return ctx.HostData;
            if (ctx.HostFailure != null) throw new InvalidDataException(ctx.HostFailure);
            string path = Path.ChangeExtension(ctx.RootGraphPath ?? ctx.SourcePath, ".lfxhost.json");
#if LUMENFX_PACKAGE_PROBE
            path = ctx.HostSnapshotPath ?? path;
#endif
            try
            {
                if (!File.Exists(path)) throw new InvalidDataException("Host snapshot missing. Supply a version 1 .lfxhost.json beside the root Shader Graph.");
                using var stream = File.OpenRead(path);
                if (stream.Length > 1048576) throw new InvalidDataException("Host snapshot exceeds 1 MiB.");
                using var reader = new StreamReader(stream, new UTF8Encoding(false, true));
                string text = reader.ReadToEnd().Trim();
                if (text.Length == 0 || text[0] != '{') throw new InvalidDataException("Expected one JSON object.");
                // Multi-document Shader Graph JSON permits several root objects. A
                // sidecar must contain exactly one and fit a bounded parser stack.
                int depth = 0;
                bool quoted = false;
                for (int i = 0; i < text.Length; ++i)
                {
                    char ch = text[i];
                    if (quoted && ch == '\\') { ++i; continue; }
                    if (ch == '"') { quoted = !quoted; continue; }
                    if (quoted) continue;
                    if ((ch == '{' || ch == '[') && ++depth > 32)
                        throw new InvalidDataException("Host snapshot exceeds 32 nested levels.");
                    if ((ch == '}' || ch == ']') && --depth == 0 && i != text.Length - 1)
                        throw new InvalidDataException("Unexpected data after host snapshot.");
                }
                if (depth != 0 || quoted) throw new InvalidDataException("Incomplete host snapshot.");
                var docs = LumenFxJson.ReadDocuments(text);
                if (docs.Count != 1 || !docs[0].TryGetValue("version", out var version) || !(version is double v) || v != 1)
                    throw new InvalidDataException("Expected numeric host snapshot version 1.");
                return ctx.HostData = docs[0];
            }
            catch (Exception e) when (e is InvalidDataException || e is IOException || e is FormatException ||
                e is ArgumentException || e is OverflowException || e is UnauthorizedAccessException || e is IndexOutOfRangeException)
            {
                ctx.HostFailure = path + ": " + e.Message;
                throw new InvalidDataException(ctx.HostFailure, e);
            }
        }

        private static object HostValue(Doc doc, string key) =>
            doc.TryGetValue(key, out var value) ? value : throw new InvalidDataException("Missing host field '" + key + "'.");
        private static Doc HostObject(Doc doc, string key) =>
            HostValue(doc, key) as Doc ?? throw new InvalidDataException("Expected host object '" + key + "'.");
        private static string HostString(object value, string key) =>
            value is string s && !string.IsNullOrWhiteSpace(s) ? s : throw new InvalidDataException("Expected a non-empty string for '" + key + "'.");
        private static List<object> HostList(Doc doc, string key, int max)
        {
            if (HostValue(doc, key) is List<object> values && values.Count > 0 && values.Count <= max) return values;
            throw new InvalidDataException($"Expected 1..{max} entries in '{key}'.");
        }
        private static float HostNumber(object value, string key)
        {
            if (value is double v && v >= -float.MaxValue && v <= float.MaxValue) return (float)v;
            throw new InvalidDataException("Expected a finite number for '" + key + "'.");
        }
        private static int HostIndex(object value, string key, int min, int max)
        {
            if (value is double v && v >= min && v <= max && v == Math.Truncate(v)) return (int)v;
            throw new InvalidDataException($"Expected an integer {min}..{max} for '{key}'.");
        }
        private static int HostEnum(Doc node, string key, int max) =>
            node.TryGetValue(key, out var value) ? HostIndex(value, key, 0, max) : 0;
        private static bool HostFlag(Doc node, string key, bool fallback)
        {
            if (!node.TryGetValue(key, out var value)) return fallback;
            if (value is bool flag) return flag;
            throw new InvalidDataException($"Expected a Boolean for '{key}'.");
        }
        private static float[] HostTuple(object value, string key, int width)
        {
            if (!(value is List<object> list) || list.Count != width)
                throw new InvalidDataException($"Expected {width} components for '{key}'.");
            var result = new float[width];
            for (int i = 0; i < width; ++i) result[i] = HostNumber(list[i], key);
            return result;
        }
        private static Expr HostScalar(Doc doc, string key) => VecLiteral(HostNumber(HostValue(doc, key), key));
        private static Expr HostVector(Doc doc, string key, int width) => VecLiteral(HostTuple(HostValue(doc, key), key, width));
        private static string HostPropertyId(CompileContext ctx, string reference)
        {
            if (string.IsNullOrWhiteSpace(reference)) throw new InvalidDataException("Missing material property reference.");
            string result = null;
            foreach (string id in ctx.PropertiesById.Keys)
            {
                if (ctx.GraphInputs.ContainsKey(id) || GetPropertyRefName(ctx, id) != reference) continue;
                if (result != null) throw new InvalidDataException("Ambiguous material reference '" + reference + "'.");
                result = id;
            }
            return result ?? throw new InvalidDataException("No root graph property for material reference '" + reference + "'.");
        }

        private static string HostTextureId(CompileContext ctx, string reference, string dimension)
        {
            string id = HostPropertyId(ctx, reference);
            string type = GetString(ctx.PropertiesById[id], "m_Type");
            if (!type.EndsWith("." + dimension + "ShaderProperty", StringComparison.Ordinal))
                throw new InvalidDataException($"Host binding '{reference}' must be a {dimension} material property.");
#if LUMENFX_HOST_TESTS || LUMENFX_UI_TESTS
            if (ctx.HostTestSamplers != null) return id;
#endif
            // The Available output may be the only edge used on a Terrain Texture.
            // Validate the assignment here, not only when a downstream sampler runs.
            if (ReferenceEquals(ctx.Material, null)) throw new InvalidDataException($"No material supplied for host property '{reference}'.");
            var texture = ctx.Material.HasProperty(reference) ? ctx.Material.GetTexture(reference) : null;
            bool assigned = dimension switch
            {
                "Cubemap" => texture is Cubemap,
                "Texture3D" => texture is Texture3D,
                _ => texture is Texture2D
            };
            if (!assigned) throw new InvalidDataException($"Assign a {dimension} asset to host property '{reference}'.");
            return id;
        }

        private static string HostSampler(CompileContext ctx, string reference, string address = null, bool vertexData = false, bool screenData = false)
        {
            string id = HostTextureId(ctx, reference, "Texture2D");
#if LUMENFX_HOST_TESTS || LUMENFX_UI_TESTS
            if (ctx.HostTestSamplers != null && ctx.HostTestSamplers.TryGetValue(reference, out var testSampler)) return testSampler;
#endif
            var texture = ResolveMaterialTextureAsset(ctx, id, reference);
            if (texture == null) throw new InvalidDataException($"No Texture2D assigned to '{reference}'.");
            if ((vertexData || screenData) && texture.isDataSRGB)
                throw new InvalidDataException($"Disable sRGB on {(vertexData ? "deformation" : "screen")} data texture '{reference}'.");
            var sampler = LumenFxMaterialBuilder.BuildSamplerSettings(texture);
            if (address != null) sampler["address_x"] = sampler["address_y"] = address;
            return EnsureMaterialTextureSampler(ctx, id, reference, sampler);
        }

        private static bool TryHostTexture(CompileContext ctx, Doc source, int slotId, out string propertyId)
        {
            propertyId = "";
            string name = GetString(source, "m_Type");
            try
            {
                if (name.EndsWith(".CustomTextureSelf", StringComparison.Ordinal))
                {
                    string key = slotId switch { 5 => "texture2D", 6 => "cubemap", 7 => "volume",
                        _ => throw new InvalidDataException("CRT Self expects output 5, 6 or 7.") };
                    Doc crt = HostObject(HostSnapshot(ctx), "crt");
                    propertyId = HostTextureId(ctx, HostString(HostValue(crt, key), key),
                        slotId == 5 ? "Texture2D" : slotId == 6 ? "Cubemap" : "Texture3D");
                    return true;
                }
                if (!name.EndsWith(".TerrainTexture", StringComparison.Ordinal) || slotId != 1) return false;
                string texture = TerrainBinding(ctx, source, 1, out _);
                if (texture == null) throw new InvalidDataException("Terrain texture is explicitly unavailable. Bind a material texture before sampling.");
                propertyId = HostTextureId(ctx, texture, "Texture2D");
                return true;
            }
            catch (InvalidDataException e)
            {
                NodeError(ctx, source, slotId, e.Message);
                return true;
            }
        }

        private static string TerrainBinding(CompileContext ctx, Doc node, int slot, out Expr value)
        {
            var terrain = HostObject(HostSnapshot(ctx), "terrain");
            int kind = HostEnum(node, "m_TextureType", 4);
            int index = 0;
            if (kind != 4 || slot > 2)
            {
                if (ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), 0)))
                {
                    if (!double.TryParse(InputWidth(ctx, node, 0, 1).Code, NumberStyles.Float, CultureInfo.InvariantCulture, out var literal))
                        throw new InvalidDataException("Terrain layer index must be constant. Bake dynamic layer selection.");
                    index = HostIndex(literal, "terrain index", 0, 255);
                }
                else
                {
                    var layerSlot = FindSlot(ctx, node, 0);
                    if (layerSlot != null && layerSlot.TryGetValue("m_Value", out var authored))
                        index = HostIndex(authored, "terrain index", 0, 255);
                }
            }
            value = default;
            if (kind == 3 && slot > 2)
            {
                // Unity defines these metadata outputs for control-mask textures.
                value = slot switch { 3 or 7 => VecLiteral(1), 4 => VecLiteral(0), 5 => VecLiteral(0.5f),
                    6 => VecLiteral(1,1,1), 8 => VecLiteral(0,0,0,0), 9 => VecLiteral(1,1,1,1),
                    _ => throw new InvalidDataException("Invalid terrain output.") };
                return null;
            }
            Doc layer = null;
            if (kind != 3 && (kind != 4 || slot > 2))
            {
                var layers = HostList(terrain, "layers", 256);
                if (index >= layers.Count || !(layers[index] is Doc boundLayer))
                    throw new InvalidDataException($"Missing terrain.layers[{index}].");
                layer = boundLayer;
            }
            if (slot > 2)
            {
                value = slot switch
                {
                    3 => HostScalar(layer, "normalScale"), 4 => HostScalar(layer, "metallic"),
                    5 => HostScalar(layer, "smoothness"), 6 => HostVector(layer, "colorTint", 3),
                    7 => HostScalar(layer, "opacityAsDensity"), 8 => HostVector(layer, "maskRemapOffset", 4),
                    9 => HostVector(layer, "maskRemapScale", 4),
                    _ => throw new InvalidDataException("Invalid terrain output.")
                };
                return null;
            }
            object raw;
            if (kind == 3)
            {
                var masks = HostList(terrain, "layerMasks", 64);
                if (index >= masks.Count) throw new InvalidDataException($"Missing terrain.layerMasks[{index}].");
                raw = masks[index];
            }
            else if (kind == 4) raw = HostValue(terrain, "holes");
            else raw = HostValue(layer, kind == 0 ? "diffuse" : kind == 1 ? "normal" : "mask");
            string reference = raw == null ? null : HostString(raw, "terrain texture");
            if (reference != null) HostTextureId(ctx, reference, "Texture2D");
            value = VecLiteral(reference == null ? 0 : 1);
            return reference;
        }

        private static bool HostConnected(CompileContext ctx, Doc node, int slot) =>
            ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), slot));

        private static string HostUv(CompileContext ctx, Doc node, int slot, int fallback)
        {
            if (HostConnected(ctx, node, slot)) return InputWidth(ctx, node, slot, 2).Code;
            var source = FindSlot(ctx, node, slot);
            int channel = source != null && source.TryGetValue("m_Channel", out var raw) ? HostIndex(raw, "UV channel", 0, 7) : fallback;
            return EvaluateUV(ctx, channel).Code + ".xy";
        }

        private static Expr HostBakedGi(CompileContext ctx, Doc node, Doc gi)
        {
            string mode = HostString(HostValue(gi, "mode"), "bakedGI.mode");
            if (mode == "sh")
            {
                // Unity's packed SH9 layout. Scaling and the constant term are
                // already folded into the seven vectors by the exporting renderer.
                var coefficients = HostList(gi, "coefficients", 7);
                if (coefficients.Count != 7) throw new InvalidDataException("Expected all seven packed SH vectors.");
                var c = coefficients.ConvertAll(raw => VecLiteral(HostTuple(raw, "SH vector", 4)).Code);
                string n = HostConnected(ctx, node, 0) ? InputWidth(ctx, node, 0, 3).Code : EvaluateNormalKind(ctx, 2, 2).Code;
                ctx.AddFunction("vec3 lfx_host_sh(vec3 n) {\n" +
                    "  vec4 a = vec4(n, 1.0), b = n.xyzz*n.yzzx;\n" +
                    $"  vec3 linearTerm = vec3(dot({c[0]},a),dot({c[1]},a),dot({c[2]},a));\n" +
                    $"  vec3 quadratic = vec3(dot({c[3]},b),dot({c[4]},b),dot({c[5]},b));\n" +
                    $"  return max(vec3(0.0),linearTerm + quadratic + {c[6]}.rgb*(n.x*n.x - n.y*n.y));\n}}");
                return new Expr($"lfx_host_sh(normalize({n}))", 3);
            }
            if (mode != "lightmap") throw new InvalidDataException("bakedGI.mode must be sh or lightmap.");
            bool applyScaling = HostFlag(node, "m_ApplyScaling", true);
            string Map(string name, int slot)
            {
                var data = HostObject(gi, name);
                var sampler = HostSampler(ctx, HostString(HostValue(data, "texture"), "texture"));
                string uv = HostUv(ctx, node, slot, slot - 2);
                if (applyScaling)
                {
                    string st = HostVector(data, "scaleOffset", 4).Code;
                    uv = $"(({uv})*{st}.xy + {st}.zw)";
                }
                string sample = ctx.InVertexStage ? $"textureLod({sampler},{uv},0.0)" : $"texture({sampler},{uv})";
                return sample + ".rgb";
            }
            string light = Map("static", 3);
            if (gi.ContainsKey("dynamic")) light = "(" + light + " + " + Map("dynamic", 4) + ")";
            return new Expr(light, 3);
        }

        private static Expr HostReflection(CompileContext ctx, Doc node)
        {
            var probe = HostObject(HostObject(HostSnapshot(ctx), "lighting"), "probe");
            var sampler = HostSampler(ctx, HostString(HostValue(probe, "texture"), "probe.texture"));
            string view = HostConnected(ctx, node, 0) ? InputWidth(ctx, node, 0, 3).Code : EvaluateViewDirection(ctx, 0).Code;
            string normal = HostConnected(ctx, node, 1) ? InputWidth(ctx, node, 1, 3).Code : EvaluateNormalKind(ctx, 2, 0).Code;
            var lod = InputWidth(ctx, node, 2, 1).Code;
            ctx.AddFunction("vec2 lfx_host_probe_uv(vec3 v, vec3 n) {\n" +
                "  vec3 r = reflect(-normalize(v),normalize(n));\n" +
                "  float u = dot(r.xz,r.xz) < 1e-12 ? 0.0 : atan(r.z,r.x);\n" +
                "  return vec2(0.5 + u*0.15915494309, 0.5 - asin(clamp(r.y,-1.0,1.0))*0.31830988618);\n}");
            return new Expr($"textureLod({sampler},lfx_host_probe_uv({view},{normal}),{lod}).rgb", 3);
        }

        private static int SkinMapCount(Doc data, int jointWidth, int jointHeight, int width, int height)
        {
            if (jointWidth != width || jointHeight != height || width <= 0 || height <= 0 || width > int.MaxValue / height)
                throw new InvalidDataException("Skin joints and weights need matching, non-empty texture dimensions.");
            int capacity = width * height;
            return data.TryGetValue("vertexCount", out var count)
                ? HostIndex(count, "deformation.skin.vertexCount", 1, capacity) : capacity;
        }

        private static void ValidateSkinTexels(Color32[] joints, Color32[] weights, int count, int boneCount)
        {
            if (weights.Length < count || (joints != null && joints.Length < count))
                throw new InvalidDataException("Skin lookup texture has fewer texels than requested.");
            for (int i = 0; i < count; ++i)
            {
                var w = weights[i];
                if ((w.r | w.g | w.b | w.a) == 0)
                    throw new InvalidDataException($"Skin texel {i} has zero total weight.");
                if (joints == null) continue;
                var j = joints[i];
                if ((w.r != 0 && j.r >= boneCount) || (w.g != 0 && j.g >= boneCount) ||
                    (w.b != 0 && j.b >= boneCount) || (w.a != 0 && j.a >= boneCount))
                    throw new InvalidDataException($"Skin texel {i} references a weighted joint outside the {boneCount}-matrix palette.");
            }
        }

        private static Color32[] SkinPixels(CompileContext ctx, string id, Texture2D texture)
        {
            if (texture.isReadable) return texture.GetPixels32();
            // HostSampler already encoded the base mip. Reuse that exact RGBA8 payload
            // instead of a second GPU readback or changing the source asset's importer.
            if (!ctx.TextureResourceByPropId.TryGetValue(id, out string resource))
                throw new InvalidDataException("Missing exported skin texture: " + texture.name);
            string path = "assets/" + resource.Replace(':', '/');
            byte[] png = ctx.Plan.PngData;
            if (path != ctx.Plan.TextureRelativePath && !ctx.Plan.ExtraTexturePayloads.TryGetValue(path, out png))
                throw new InvalidDataException("Missing exported skin PNG: " + resource);
            var copy = new Texture2D(2, 2, TextureFormat.RGBA32, false, true);
            try
            {
                if (png == null || !copy.LoadImage(png) || copy.width != texture.width || copy.height != texture.height)
                    throw new InvalidDataException("Invalid exported skin PNG: " + resource);
                return copy.GetPixels32();
            }
            finally
            {
                UnityEngine.Object.DestroyImmediate(copy);
            }
        }

        private static void ValidateSkinMaps(CompileContext ctx, Doc data, int boneCount)
        {
            if (ctx.SkinMapsChecked) return;
#if LUMENFX_HOST_TESTS || LUMENFX_UI_TESTS
            if (ctx.HostTestSamplers != null) return;
#endif
            string Id(string key) => HostPropertyId(ctx, HostString(HostValue(data, key), key));
            string jointsId = Id("joints"), weightsId = Id("weights");
            var joints = ctx.TextureAssetsByPropId[jointsId];
            var weights = ctx.TextureAssetsByPropId[weightsId];
            int count = SkinMapCount(data, joints.width, joints.height, weights.width, weights.height);
            try
            {
                var indices = SkinPixels(ctx, jointsId, joints);
                var influences = jointsId == weightsId ? indices : SkinPixels(ctx, weightsId, weights);
                ValidateSkinTexels(indices, influences, count, boneCount);
            }
            catch (UnityException ex)
            {
                throw new InvalidDataException("Cannot read skin lookup textures: " + ex.Message, ex);
            }
            ctx.SkinMapsChecked = true;
        }

        private static Expr HostDeformation(CompileContext ctx, Doc node, int slot, bool skin)
        {
            if (!ctx.InVertexStage) throw new InvalidDataException("Mesh deformation is vertex-only. Use a custom interpolator to pass it to a fragment.");
            var data = HostObject(HostObject(HostSnapshot(ctx), "deformation"), skin ? "skin" : "compute");
            int channel = HostIndex(HostValue(data, "uv"), "deformation.uv", 0, 7);
            string uv = EvaluateUV(ctx, channel).Code + ".xy";
            // A stable per-vertex lookup UV is part of the exported mesh. gl_VertexID
            // alone does not survive triangulation, indexing or mesh instancing.
            ctx.AddFunction("vec4 lfx_host_vertex_texel(sampler2D source, vec2 uv) {\n" +
                "  ivec2 size = textureSize(source,0);\n" +
                "  return texelFetch(source,clamp(ivec2(floor(uv*vec2(size))),ivec2(0),size-1),0);\n}");
            string Fetch(Doc doc, string field)
            {
                var sampler = HostSampler(ctx, HostString(HostValue(doc, field), field), vertexData: true);
                return $"lfx_host_vertex_texel({sampler},{uv})";
            }
            if (!skin)
            {
                var output = HostObject(data, slot == 0 ? "position" : slot == 1 ? "normal" : "tangent");
                string texture = Fetch(output, "texture");
                return new Expr($"({texture}.xyz*{HostVector(output,"scale",3).Code}+{HostVector(output,"bias",3).Code})", 3);
            }
            string indices = Fetch(data, "joints"), weights = Fetch(data, "weights");
            var transforms = HostList(data, "matrices", 256);
            ValidateSkinMaps(ctx, data, transforms.Count);
            var palette = new StringBuilder();
            foreach (object transform in transforms)
            {
                var row = HostTuple(transform, "row-major 3x4 joint matrix", 12);
                if (palette.Length != 0) palette.Append(",\n");
                palette.Append("mat4x3(");
                for (int col = 0; col < 4; ++col)
                {
                    if (col != 0) palette.Append(",");
                    palette.Append(VecLiteral(row[col],row[4+col],row[8+col]).Code);
                }
                palette.Append(")");
            }
            ctx.AddFunction("vec3 lfx_host_skin(vec4 v,vec4 ids,vec4 weights) {\n" +
                $"  const mat4x3 bones[{transforms.Count}] = mat4x3[{transforms.Count}](\n{palette});\n" +
                $"  ivec4 joints = clamp(ivec4(floor(ids*255.0+0.5)),ivec4(0),ivec4({transforms.Count-1}));\n" +
                "  weights /= max(dot(weights,vec4(1.0)),1e-8);\n" +
                "  return (bones[joints.x]*weights.x + bones[joints.y]*weights.y + bones[joints.z]*weights.z + bones[joints.w]*weights.w)*v;\n}");
            int input = slot - 3;
            string source = HostConnected(ctx,node,input) ? InputWidth(ctx,node,input,3).Code :
                input == 0 ? EvaluatePosition(ctx,0).Code : EvaluateNormalKind(ctx,input == 1 ? 2 : 0,0).Code;
            return new Expr($"lfx_host_skin(vec4({source},{(input==0 ? "1.0" : "0.0")}),{indices},{weights})", 3);
        }

        private static string HostVirtualTextureReference(CompileContext ctx, Doc node)
        {
            int port = 1;
            var visited = new HashSet<string>();
            while (ctx.IncomingEdges.TryGetValue((GetString(node, "m_ObjectId"), port), out var edge))
            {
                if (!visited.Add(edge.NodeId)) throw new InvalidDataException("Cyclic virtual texture binding.");
                if (!ctx.ObjectsById.TryGetValue(edge.NodeId, out node)) break;
                string type = GetString(node, "m_Type");
                if (type.EndsWith(".RedirectNodeData", StringComparison.Ordinal)) { port = 0; continue; }
                if (type.EndsWith(".ProceduralVirtualTextureNode", StringComparison.Ordinal) && edge.SlotId == 0)
                {
                    var vt = HostObject(node, "vtProperty");
                    return HostString(HostValue(vt, "m_OverrideReferenceName"), "vtProperty.m_OverrideReferenceName");
                }
                if (!type.EndsWith(".PropertyNode", StringComparison.Ordinal)) break;
                string key = RefId(node, "m_Property");
                if (ctx.GraphInputs.TryGetValue(key, out var input)) { node = input.Owner; port = input.Port; continue; }
                if (!ctx.PropertiesById.TryGetValue(key, out var prop) ||
                    !GetString(prop, "m_Type").EndsWith(".VirtualTextureShaderProperty", StringComparison.Ordinal)) break;
                return HostString(GetPropertyRefName(ctx,key), "Virtual Texture reference");
            }
            throw new InvalidDataException("Connect a Virtual Texture property or Procedural Virtual Texture to VT input 1.");
        }

        private static Expr HostVirtualTexture(CompileContext ctx, Doc node, int slot)
        {
            string name = HostVirtualTextureReference(ctx, node);
            var stack = HostObject(HostObject(HostSnapshot(ctx), "virtualTextures"), name);
            var layers = HostList(stack, "layers", 4);
            int layer = slot - 11;
            if (layer >= layers.Count) throw new InvalidDataException($"Missing virtualTextures.{name}.layers[{layer}].");
            int lod = HostEnum(node, "m_LodCalculation", 3);
            int address = HostEnum(node, "m_AddressMode", 1);
            bool noFeedback = HostFlag(node, "m_NoFeedback", false);
            bool useGlobalMipBias = HostFlag(node, "m_EnableGlobalMipBias", true);
            if (ctx.InVertexStage && (lod != 1 || !noFeedback))
                throw new InvalidDataException("Vertex VT sampling requires explicit LOD with automatic streaming disabled.");
            string sampler = HostSampler(ctx, HostString(layers[layer], "VT layer"), address == 0 ? "wrap" : "clamp");
            string uv = HostUv(ctx, node, 0, 0);
            // Explicit levels bypass Unity's global derivative multiplier.
            string bias = lod != 1 && useGlobalMipBias ? HostScalar(stack, "globalMipBias").Code : "0.0";
            string Param(int id, int width) => InputWidth(ctx,node,id,width).Code;
            return new Expr(lod switch
            {
                0 => $"texture({sampler},{uv},{bias})",
                1 => $"textureLod({sampler},{uv},{Param(2,1)})",
                2 => $"texture({sampler},{uv},{Param(3,1)}+{bias})",
                3 => $"textureGrad({sampler},{uv},({Param(4,2)})*exp2({bias}),({Param(5,2)})*exp2({bias}))",
                _ => throw new InvalidDataException("Unknown virtual texture LOD mode.")
            }, 4);
        }

        // URP probes with a constant lighting environment may supply a single captured shadow
        // transform and attenuation. Never synthesize a light or bind a scene texture implicitly.
        private static string CustomLightingPrelude(CompileContext ctx, string source)
        {
            if (!ctx.CustomPipeline.Contains("UNIVERSAL_PIPELINE_CORE_INCLUDED")
                || (!source.Contains("GetMainLight") && !source.Contains("TransformWorldToShadowCoord")))
                return "";
            string path = Path.ChangeExtension(ctx.RootGraphPath ?? ctx.SourcePath, ".lfxhost.json");
#if LUMENFX_PACKAGE_PROBE
            path = ctx.HostSnapshotPath ?? path;
#endif
            if (ctx.HostData == null && !File.Exists(path)) return "";
            Doc host = HostSnapshot(ctx);
            if (!host.TryGetValue("lighting", out var raw) || !(raw is Doc lighting) ||
                !lighting.TryGetValue("mainLightSnapshot", out var capture) || !(capture is Doc light)) return "";
            var d = HostTuple(HostValue(lighting, "mainDirection"), "mainDirection", 3);
            var color = HostTuple(HostValue(light, "color"), "color", 3);
            var transform = HostTuple(HostValue(light, "worldToShadow"), "worldToShadow", 16);
            float shadow = HostNumber(HostValue(light, "shadowAttenuation"), "shadowAttenuation");
            float distance = HostNumber(HostValue(light, "distanceAttenuation"), "distanceAttenuation");
            if (d[0] == 0 && d[1] == 0 && d[2] == 0 || shadow < 0 || shadow > 1 || distance < 0)
                throw new InvalidDataException("Invalid main light direction or attenuation.");
            string Values(float[] values) => string.Join(",", Array.ConvertAll(values, GradientNumber));
            return "struct Light { float3 direction; float3 color; float distanceAttenuation; float shadowAttenuation; };\n"
                + "float4 TransformWorldToShadowCoord(float3 p) { return mul(float4x4(" + Values(transform) + "),float4(p,1)); }\n"
                + "Light GetMainLight(float4 coord) { Light l; l.direction=normalize(float3(" + Values(d) + "));"
                + "l.color=float3(" + Values(color) + ");l.shadowAttenuation=" + GradientNumber(shadow)
                + ";l.distanceAttenuation=" + GradientNumber(distance) + ";return l;}\n"
                + "Light GetMainLight() { return GetMainLight(float4(0,0,0,1)); }\n";
        }

        private static Expr? EvaluateHostInputs(CompileContext ctx, Doc node, int slotId, string type)
        {
            Doc Data(string name) => HostObject(HostSnapshot(ctx), name);
            try
            {
                switch (type)
                {
                    case "CustomTextureSize" when slotId >= 0 && slotId < 3:
                    {
                        var size = HostList(Data("crt"), "size", 3);
                        if (size.Count != 3) throw new InvalidDataException("crt.size requires width, height and depth.");
                        return VecLiteral(HostIndex(size[slotId], "crt.size", 1, 16777216));
                    }
                    case "CustomTextureSlice" when slotId == 3 || slotId == 4:
                    {
                        var crt = Data("crt");
                        if (slotId == 3) return VecLiteral(HostIndex(HostValue(crt,"cubeFace"), "cubeFace", 0, 5));
                        var size = HostList(crt, "size", 3);
                        if (size.Count != 3) throw new InvalidDataException("crt.size requires width, height and depth.");
                        return VecLiteral(HostIndex(HostValue(crt,"slice"), "slice", 0, HostIndex(size[2],"depth",1,16777216)-1));
                    }
                    case "TerrainPropertiesNode" when slotId >= 0 && slotId < 3:
                    {
                        var terrain = Data("terrain");
                        return slotId == 2 ? VecLiteral(HostList(terrain, "layers", 256).Count) :
                            HostScalar(terrain, slotId == 0 ? "maxLocalHeight" : "basemapDistance");
                    }
                    case "TerrainTexture" when slotId >= 2 && slotId <= 9:
                        TerrainBinding(ctx, node, slotId, out var value);
                        return value;
                    case "AmbientNode" when slotId >= 0 && slotId < 3:
                        return HostVector(Data("lighting"), slotId == 0 ? "sky" : slotId == 1 ? "equator" : "ground", 3);
                    case "MainLightDirectionNode" when slotId == 0:
                    {
                        var v = HostTuple(HostValue(Data("lighting"),"mainDirection"),"mainDirection",3);
                        double length = Math.Sqrt((double)v[0]*v[0]+(double)v[1]*v[1]+(double)v[2]*v[2]);
                        if (length <= 1e-12) throw new InvalidDataException("lighting.mainDirection must be nonzero.");
                        return VecLiteral((float)(v[0]/length),(float)(v[1]/length),(float)(v[2]/length));
                    }
                    case "BakedGAbstractMaterialNode" when slotId == 1:
                    case "LightProbeNode" when slotId == 1:
                    case "BakedGINode" when slotId == 1:
                        return HostBakedGi(ctx, node, HostObject(Data("lighting"), "bakedGI"));
                    case "ExposureNode":
                    case "HDSceneColorNode":
                    case "UniversalSampleBufferNode":
                        return CompilePipelineInput(ctx, node, slotId, type);
                    case "ReflectionProbeNode" when slotId == 3:
                        return HostReflection(ctx, node);
                    case "EyeIndexNode" when slotId == 0:
                        return VecLiteral(HostIndex(HostValue(HostSnapshot(ctx), "eyeIndex"), "eyeIndex", 0, 1));
                    case "ComputeDeformNode" when slotId >= 0 && slotId <= 2:
                        return HostDeformation(ctx, node, slotId, false);
                    case "LinearBlendSkinningNode" when slotId >= 3 && slotId <= 5:
                        return HostDeformation(ctx, node, slotId, true);
                    case "SampleVirtualTextureNode" when slotId >= 11 && slotId <= 14:
                        return HostVirtualTexture(ctx, node, slotId);
                    case "CustomTextureSelf":
                    case "ProceduralVirtualTextureNode":
                    case "TerrainTexture" when slotId == 1:
                        throw new InvalidDataException("Texture resources require a matching sampling node before numeric use.");
                    default: return null;
                }
            }
            catch (InvalidDataException e)
            {
                return NodeError(ctx, node, slotId, e.Message);
            }
        }
    }
}
#endif
