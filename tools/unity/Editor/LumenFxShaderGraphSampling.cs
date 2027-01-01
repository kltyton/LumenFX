#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using UnityEditor;
using UnityEngine;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static string TextureAssetId(CompileContext ctx, Dictionary<string, object> owner)
        {
            string id = GetString(owner, "m_ObjectId");
            if (ctx.TextureAssetsByPropId.ContainsKey(id)) return id;
            if (!owner.TryGetValue("m_Texture", out object raw) || !(raw is Dictionary<string, object> data)) return "";
            string guid = GetString(data, "m_Guid");
            string json = GetString(data, "m_SerializedTexture");
            if (string.IsNullOrEmpty(guid) && !string.IsNullOrEmpty(json))
            {
                try
                {
                    foreach (var doc in LumenFxJson.ReadDocuments(json))
                        if (doc.TryGetValue("texture", out object entry) && entry is Dictionary<string, object> texture)
                            guid = GetString(texture, "guid");
                }
                catch (Exception e)
                {
                    NodeError(ctx, owner, 0, "Invalid Texture2D asset reference: " + e.Message);
                    return "";
                }
            }
            if (string.IsNullOrEmpty(guid)) return "";
            Texture2D asset = AssetDatabase.LoadAssetAtPath<Texture2D>(AssetDatabase.GUIDToAssetPath(guid));
            if (asset == null)
            {
                NodeError(ctx, owner, 0, "Texture2D asset is unavailable. Assign a texture property or re-link the GUID.");
                return "";
            }
            ctx.TextureAssetsByPropId[id] = asset;
            ctx.TextureTexelSizes[id] = new Vector2(asset.width, asset.height);
            return id;
        }

        private static Expr? EvaluateSampling(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            switch (type)
            {
                case "SplitTextureTransformNode":
                {
                    string key = PropertyIdOfInput(ctx, node, 0);
                    if (key.Length == 0) return NodeError(ctx, node, slotId, "Connect a Texture2D property.");
                    string name = GetPropertyRefName(ctx, key);
                    if (name.Length == 0) return slotId == 1 ? VecLiteral(1, 1) : VecLiteral(0, 0);
                    if (!ctx.Material.HasProperty(name)) return NodeError(ctx, node, slotId, "Missing Texture2D property " + name);
                    Vector2 v = slotId == 1 ? ctx.Material.GetTextureScale(name) : ctx.Material.GetTextureOffset(name);
                    return VecLiteral(v.x, v.y);
                }
                case "CalculateLevelOfDetailTexture2DNode":
                case "GatherTexture2DNode":
                case "TriplanarNode":
                case "NormalFromTextureNode":
                case "ParallaxMappingNode":
                case "ParallaxOcclusionMappingNode":
                {
                    if (ctx.InVertexStage && type != "GatherTexture2DNode")
                        return NodeError(ctx, node, slotId, "Texture gradients require a fragment output.");
                    bool pom = type == "ParallaxOcclusionMappingNode";
                    int texturePort = type == "NormalFromTextureNode" ? 0 : pom ? 2 : 1;
                    string id = PropertyIdOfInput(ctx, node, texturePort);
                    if (id.Length == 0) return NodeError(ctx, node, slotId, $"Connect a Texture2D to input {texturePort}.");
                    string reference = GetPropertyRefName(ctx, id);
                    Texture2D texture = ResolveMaterialTextureAsset(ctx, id, reference);
                    if (texture == null) return NodeError(ctx, node, slotId, "Assign a valid Texture2D in this material.");
                    int samplerPort = pom || type == "CalculateLevelOfDetailTexture2DNode" || type == "GatherTexture2DNode" ? 3 : 2;
                    string sampler = EnsureMaterialTextureSampler(ctx, id, reference, ReadSamplerStateOverride(ctx, node, samplerPort, texture));
                    return TextureOperation(ctx, node, type, sampler, texture.mipmapCount, slotId);
                }
                case "SwitchNode":
                {
                    string key = GetBool(node, "m_useProperty") ? "m_casesFromUpstreamEnumProperty" : "m_cases";
                    if (!node.TryGetValue(key, out object raw) || !(raw is List<object> cases) || cases.Count > 26)
                        return NodeError(ctx, node, slotId, "Switch requires at most 26 serialized cases.");
                    Expr fallback = Input(ctx, node, 1);
                    int width = fallback.Width;
                    var values = new List<Expr>();
                    for (int i = 0; i < cases.Count; i++)
                    {
                        Expr value = Input(ctx, node, i + 3);
                        width = DynamicWidth(width, value.Width);
                        values.Add(value);
                    }
                    string predicate = InputWidth(ctx, node, 0, 1).Code;
                    if (GetBool(node, "m_floorPredicate", true)) predicate = $"floor({predicate})";
                    string code = Cast(fallback, width).Code;
                    string[] operators = { "==", "!=", "<", "<=", ">", ">=" };
                    for (int i = cases.Count - 1; i >= 0; i--)
                    {
                        if (!(cases[i] is Dictionary<string, object> entry)) return NodeError(ctx, node, slotId, "Invalid case.");
                        int comparison = GetInt(entry, "comparisonType");
                        if ((uint)comparison >= operators.Length) return NodeError(ctx, node, slotId, "Invalid comparison.");
                        code = $"(({predicate}) {operators[comparison]} {Num(GetFloat(entry, "threshold"))} ? {Cast(values[i], width).Code} : {code})";
                    }
                    return new Expr(code, width);
                }
                case "KeywordNode":
                case "DropdownNode":
                {
                    bool keyword = type == "KeywordNode";
                    if (!ctx.ObjectsById.TryGetValue(RefId(node, keyword ? "m_Keyword" : "m_Dropdown"), out var selector))
                        return NodeError(ctx, node, slotId, "Missing blackboard selector.");
                    int selected = GetInt(selector, "m_Value");
                    string name = GetString(selector, "m_OverrideReferenceName");
                    if (name.Length == 0) name = GetString(selector, "m_DefaultReferenceName");
                    bool material = keyword && !ReferenceEquals(ctx.Material, null) && name.Length != 0;
                    if (keyword && GetInt(selector, "m_KeywordType") == 0)
                        return Input(ctx, node, (material ? ctx.Material.IsKeywordEnabled(name) : selected != 0) ? 1 : 2);
                    if (!selector.TryGetValue("m_Entries", out object raw) || !(raw is List<object> entries))
                        return NodeError(ctx, node, slotId, "Missing selector entries.");
                    if (material)
                    {
                        if (ctx.Material.HasProperty(name)) selected = (int)ctx.Material.GetFloat(name);
                        for (int i = 0; i < entries.Count; i++)
                        {
                            if (!(entries[i] is Dictionary<string, object> item)) continue;
                            string suffix = GetString(item, "referenceName");
                            if (suffix.Length != 0 && ctx.Material.IsKeywordEnabled(name + "_" + suffix)) { selected = i; break; }
                        }
                    }
                    if ((uint)selected >= entries.Count || !(entries[selected] is Dictionary<string, object> entry))
                        return NodeError(ctx, node, slotId, "Invalid blackboard selection.");
                    return Input(ctx, node, GetInt(entry, "id"));
                }
                default: return null;
            }
        }

        private static Expr TextureOperation(CompileContext ctx, Dictionary<string, object> node, string type, string sampler, int mipCount, int slotId = 0)
        {
            string V(int port, int width = 1) => InputWidth(ctx, node, port, width).Code;
            if (type == "GatherTexture2DNode")
            {
                // GLSL 3.30 lacks textureGather. Read red at four texel centres so the
                // sampler's address mode still applies at the boundary (including wrap).
                ctx.AddFunction(@"vec4 lfx_sg_gather(sampler2D s, vec2 uv, vec2 offset) {
    vec2 size = vec2(textureSize(s, 0));
    vec2 start = floor(uv * size - 0.5) + trunc(offset) + 0.5;
    return vec4(textureLod(s,(start+vec2(0,1))/size,0.0).r,
                textureLod(s,(start+vec2(1,1))/size,0.0).r,
                textureLod(s,(start+vec2(1,0))/size,0.0).r,
                textureLod(s,start/size,0.0).r);
}");
                string call = $"lfx_sg_gather({sampler},{V(2, 2)},{V(4, 2)})";
                if (slotId == 0) return new Expr(call, 4);
                if (slotId >= 5 && slotId <= 8) return new Expr(call + "." + "rgba"[slotId-5], 1);
                return NodeError(ctx, node, slotId, "Gather outputs use slots 0 and 5 to 8.");
            }
            if (type == "CalculateLevelOfDetailTexture2DNode")
            {
                ctx.AddFunction(@"float lfx_sg_lod(sampler2D s, vec2 uv) {
    vec2 p = uv*vec2(textureSize(s,0));
    vec2 u = dFdx(p), v = dFdy(p);
    return 0.5*log2(max(1e-20,max(dot(u,u),dot(v,v))));
}");
                string lod = $"lfx_sg_lod({sampler}, {V(2, 2)})";
                return new Expr(GetBool(node, "m_Clamp", true) ? $"clamp({lod},0.0,{Num(Math.Max(0, mipCount - 1))})" : lod, 1);
            }
            if (type == "NormalFromTextureNode")
            {
                ctx.AddFunction(@"vec3 lfx_sg_tex_normal(sampler2D s, vec2 uv, float offset, float strength) {
    float d = pow(clamp(offset,0.0,1.0),3.0)*0.1;
    float h = texture(s, uv).r;
    vec2 dh = vec2(h-texture(s,uv+vec2(d,0)).r,h-texture(s,uv+vec2(0,d)).r);
    return normalize(vec3(dh*strength,1));
}");
                return new Expr($"lfx_sg_tex_normal({sampler}, {V(1, 2)}, {V(3)}, {V(4)})", 3);
            }
            if (type == "ParallaxOcclusionMappingNode")
            {
                int channel = GetInt(node, "m_Channel");
                if (channel < 0 || channel > 3 || (uint)slotId > 1)
                    return NodeError(ctx, node, slotId, "Expected RGBA height with depth offset or UV output.");
                // Intersect a tangent-space eye ray with the height field. Interpolate the
                // signed residual across the first crossing to remove full-step popping.
                ctx.AddFunction(@"vec3 lfx_sg_pom(sampler2D heightMap, int channel, vec3 eye, vec2 uv,
                      float centimeters, float steps, float lod, float threshold,
                      vec2 tile, vec2 offset, vec2 size) {
    vec2 start = uv * tile + offset;
    float z = max(abs(eye.z), 0.025);
    float span = max(centimeters,0.0) * 0.01 * clamp(1.0 + threshold - lod, 0.0, 1.0);
    if (span == 0.0) return vec3(start,0.0);
    vec2 ray = -eye.xy * (span/z) * tile / max(abs(size),vec2(0.0001));
    int n = int(clamp(steps,1.0,128.0));
    float prev = 1.0-clamp(textureLod(heightMap,start,lod)[channel],0.0,1.0);
    float depth = 0.0;
    for(int i=1; i<=n && prev>0.0; ++i) {
        float next = float(i)/float(n);
        float gap = 1.0-next-clamp(textureLod(heightMap,start+ray*next,lod)[channel],0.0,1.0);
        depth = mix(depth,next,gap <= 0.0 ? prev/max(prev-gap,1e-8) : 1.0);
        prev = gap;
    }
    return vec3(start + ray*depth, depth*span/z);
}");
                string call = $"lfx_sg_pom({sampler},{channel},{EvaluateViewDirection(ctx, 3).Code},{V(6, 2)},"
                    + $"{V(4)},{V(5)},{V(7)},{V(8)},{V(10, 2)},{V(11, 2)},{V(12, 2)})";
                return slotId == 0 ? new Expr(call + ".z", 1) : new Expr(call + ".xy", 2);
            }
            if (type == "ParallaxMappingNode")
            {
                int channel = node.ContainsKey("m_Channel") ? GetInt(node, "m_Channel") : 1;
                if (channel < 0 || channel > 3) return NodeError(ctx, node, 0, "Use an RGBA height channel.");
                string uv = V(4, 2), view = EvaluateViewDirection(ctx, 3).Code;
                return new Expr($"(({uv}) + (texture({sampler}, {uv})[{channel}] - 0.5) * ({V(3)}) * 0.01 * ({view}).xy / (({view}).z + 0.42))", 2);
            }
            if (GetInt(node, "m_TextureType") != 0)
                return NodeError(ctx, node, 0, "Triplanar supports color here. Export normal projections explicitly with Normal Blend.");
            ctx.AddFunction(@"vec4 lfx_sg_triplanar(sampler2D s, vec3 p, vec3 n, float blend) {
    vec3 weights = pow(max(abs(n),vec3(1e-8)), vec3(clamp(blend,0.0,64.0)));
    weights /= max(dot(weights, vec3(1.0)),1e-20);
    return texture(s,p.zy)*weights.x + texture(s,p.xz)*weights.y + texture(s,p.xy)*weights.z;
}");
            return new Expr($"lfx_sg_triplanar({sampler}, ({V(3, 3)}) * ({V(5)}), {V(4, 3)}, {V(6)})", 4);
        }
    }
}
#endif
