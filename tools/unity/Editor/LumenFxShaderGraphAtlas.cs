#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using UnityEditor;
using UnityEngine;
using UnityEngine.Experimental.Rendering;
using UnityEngine.Rendering;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // Flatten mip levels into one readable 2D resource. The shader addresses the
        // source mip and layer explicitly so adjacent slices never bleed into a sample.
        private enum AtlasKind { Array, Volume, Cube }
        private sealed class Atlas
        {
            public readonly AtlasKind Kind;
            public readonly int Width, Height, Depth, Columns, Rows;
            public readonly int[] Offsets;
            public readonly string Slot;
            public Atlas(AtlasKind kind, int width, int height, int depth, int levels, string slot)
            {
                if (width < 1 || height < 1 || depth < 1 || levels < 1 || levels > 16)
                    throw new ArgumentException("Invalid texture dimensions or mip count.");
                Width = width; Height = height; Depth = depth; Kind = kind; Slot = slot;
                Offsets = new int[levels];
                long pixels = 0;
                for (int i = 0; i < levels; i++)
                {
                    Offsets[i] = (int)pixels;
                    pixels += checked((long)Math.Max(1, width >> i) * Math.Max(1, height >> i) * Layers(i));
                    if (pixels > 4096L * 4096)
                        throw new ArgumentException("Atlas exceeds 16,777,216 pixels including mips. Reduce resolution or layers.");
                }
                Columns = (int)Math.Ceiling(Math.Sqrt(pixels));
                Rows = (int)((pixels + Columns - 1) / Columns);
            }

            public int Layers(int mip) => Kind == AtlasKind.Volume ? Math.Max(1, Depth >> mip) : Depth;

            // EncodeToPNG writes Unity's last scanline first. Keep source address zero at file row zero.
            public int PngOffset(int texel) => (Rows - 1 - texel / Columns) * Columns + texel % Columns;
        }

        private sealed partial class CompileContext
        {
            public readonly Dictionary<Texture, Atlas> Atlases = new Dictionary<Texture, Atlas>();
        }

        private static Texture AtlasSource(CompileContext ctx, Dictionary<string, object> node)
        {
            int port = 1;
            var visited = new HashSet<string>();
            while (ctx.IncomingEdges.TryGetValue((GetString(node, "m_ObjectId"), port), out var edge))
            {
                if (!visited.Add(edge.NodeId)) throw new ArgumentException("Cyclic texture binding.");
                if (!ctx.ObjectsById.TryGetValue(edge.NodeId, out node)) return null;
                string type = GetString(node, "m_Type");
                if (type.EndsWith(".RedirectNodeData", StringComparison.Ordinal)) { port = 0; continue; }
                if (type.EndsWith(".PropertyNode", StringComparison.Ordinal))
                {
                    string key = RefId(node, "m_Property");
                    if (ctx.GraphInputs.TryGetValue(key, out var input))
                    {
                        node = input.Owner; port = input.Port;
                        continue;
                    }
                    string property = GetPropertyRefName(ctx, key);
                    return property.Length > 0 && ctx.Material.HasProperty(property) ? ctx.Material.GetTexture(property) : null;
                }
                if (TryHostTexture(ctx, node, edge.SlotId, out string hostId))
                {
                    string reference = GetPropertyRefName(ctx, hostId);
                    return reference.Length > 0 && ctx.Material.HasProperty(reference) ? ctx.Material.GetTexture(reference) : null;
                }
                if (type.EndsWith(".Texture2DArrayAssetNode", StringComparison.Ordinal) ||
                    type.EndsWith(".Texture3DAssetNode", StringComparison.Ordinal) ||
                    type.EndsWith(".CubemapAssetNode", StringComparison.Ordinal)) return AtlasAsset(node);
                return null;
            }
            return AtlasAsset(FindSlot(ctx, node, port));
        }

        private static Texture AtlasAsset(Dictionary<string, object> owner)
        {
            if (owner == null) return null;
            foreach (string name in new[] { "m_Texture", "m_TextureArray", "m_Cubemap" })
            {
                if (!owner.TryGetValue(name, out object raw) || !(raw is Dictionary<string, object> item)) continue;
                string guid = GetString(item, "m_Guid");
                string json = GetString(item, name == "m_Cubemap" ? "m_SerializedCubemap" : "m_SerializedTexture");
                if (string.IsNullOrEmpty(guid) && !string.IsNullOrEmpty(json))
                    foreach (var record in LumenFxJson.ReadDocuments(json))
                        foreach (var entry in record.Values)
                            if (entry is Dictionary<string, object> texture && texture.ContainsKey("guid"))
                                guid = GetString(texture, "guid");
                if (!string.IsNullOrEmpty(guid))
                    return AssetDatabase.LoadAssetAtPath<Texture>(AssetDatabase.GUIDToAssetPath(guid));
            }
            return null;
        }

        // Only raw RGBA8 has the same byte layout as Color32 on this path. A
        // converting request could silently quantize HDR values or decode sRGB.
        private static void ReadGpuAtlas(Texture texture, Atlas atlas, Color32[] pixels)
        {
            var format = texture.graphicsFormat;
            if (format != GraphicsFormat.R8G8B8A8_UNorm && format != GraphicsFormat.R8G8B8A8_SRGB)
                throw new ArgumentException("GPU atlas readback requires uncompressed RGBA8. Enable Read/Write or bake an RGBA8 source.");
            if (!SystemInfo.supportsAsyncGPUReadback)
                throw new ArgumentException("The editor device cannot read back this atlas. Enable Read/Write on the source.");

            // Queue the mip chain together. This is a synchronous editor export.
            // Wait only on this asset and leave the source import settings intact.
            var pending = new AsyncGPUReadbackRequest[atlas.Offsets.Length];
            for (int mip = 0; mip < pending.Length; mip++)
                pending[mip] = AsyncGPUReadback.Request(texture, mip);
            for (int mip = 0; mip < pending.Length; mip++)
            {
                var request = pending[mip];
                if (!request.done) request.WaitForCompletion();
                if (request.hasError || !request.done)
                    throw new InvalidOperationException($"GPU readback failed at mip {mip}. Enable Read/Write on the source.");
                int width = Math.Max(1, atlas.Width >> mip);
                int height = Math.Max(1, atlas.Height >> mip);
                int layers = atlas.Layers(mip);
                int count = checked(width * height * layers);
                // Some backends return one contiguous volume. Others expose a
                // layer per slice. Reject incomplete data and unexpected padding.
                if (request.width != width || request.height != height ||
                    (request.layerCount != layers && !(atlas.Kind == AtlasKind.Volume && request.layerCount == 1)) ||
                    (long)request.layerDataSize * request.layerCount != (long)count * 4)
                    throw new InvalidOperationException($"Unexpected GPU atlas dimensions at mip {mip}. Enable Read/Write on the source.");

                int address = atlas.Offsets[mip];
                for (int layer = 0; layer < request.layerCount; layer++)
                {
                    var values = request.GetData<Color32>(layer);
                    if (values.Length != count / request.layerCount)
                        throw new InvalidOperationException($"Incomplete GPU atlas at mip {mip}, layer {layer}.");
                    for (int i = 0; i < values.Length; i++)
                        pixels[atlas.PngOffset(address++)] = values[i];
                }
            }
        }

        private static void ReadCpuAtlas(Texture texture, Atlas atlas, Color32[] pixels)
        {
            for (int mip = 0; mip < atlas.Offsets.Length; mip++)
            {
                int address = atlas.Offsets[mip];
                int planes = texture is Texture3D ? 1 : atlas.Layers(mip);
                for (int layer = 0; layer < planes; layer++)
                {
                    Color[] values = texture is Texture3D v ? v.GetPixels(mip)
                        : texture is Texture2DArray a ? a.GetPixels(layer, mip)
                        : ((Cubemap)texture).GetPixels((CubemapFace)layer, mip);
                    int expected = Math.Max(1, atlas.Width >> mip) * Math.Max(1, atlas.Height >> mip) * (atlas.Layers(mip) / planes);
                    if (values.Length != expected) throw new ArgumentException("Unexpected source mip dimensions.");
                    foreach (Color value in values)
                    {
                        if (!(value.r >= 0 && value.r <= 1 && value.g >= 0 && value.g <= 1 &&
                              value.b >= 0 && value.b <= 1 && value.a >= 0 && value.a <= 1))
                            throw new ArgumentException("HDR, signed or non-finite texels require an explicit RGBA8 bake.");
                        pixels[atlas.PngOffset(address++)] = value;
                    }
                }
            }
        }

        private static Atlas PackAtlas(CompileContext ctx, Texture texture, AtlasKind kind)
        {
            if (ctx.Atlases.TryGetValue(texture, out var cached)) return cached;
            int depth = texture is Texture3D volume ? volume.depth : texture is Texture2DArray array ? array.depth : 6;
            string slot = "Sampler" + ctx.SamplerCounter;
            var atlas = new Atlas(kind, texture.width, texture.height, depth, texture.mipmapCount, slot);
            var pixels = new Color32[atlas.Columns * atlas.Rows];
            if (!texture.isReadable) ReadGpuAtlas(texture, atlas, pixels);
            else ReadCpuAtlas(texture, atlas, pixels);
            bool srgb = GraphicsFormatUtility.IsSRGBFormat(texture.graphicsFormat);
            var staging = new Texture2D(atlas.Columns, atlas.Rows, TextureFormat.RGBA32, false, !srgb) {
                name = texture.name + "_atlas", wrapMode = TextureWrapMode.Clamp, filterMode = FilterMode.Point
            };
            try
            {
                staging.SetPixels32(pixels);
                staging.Apply(false);
                if (!LumenFxMaterialBuilder.RegisterExportedTexture(ctx.Plan, ctx.Material, slot, staging,
                    ctx.Namespace, ctx.EffectName, ctx.UsedTexturePaths, ctx.ContextLabel, ctx.Issues,
                    isPrimary: ctx.SamplerCounter == 0, nameSuffix: "_atlas_" + slot, sampleInGamma: !LinearProject(ctx)))
                    throw new ArgumentException("Failed to encode the texture atlas.");
            }
            finally { UnityEngine.Object.DestroyImmediate(staging); }
            ctx.SamplerCounter++;
            ctx.SamplerDeclarations.Add("uniform sampler2D " + slot + ";");
            ctx.Atlases[texture] = atlas;
            return atlas;
        }

        private static Expr? EvaluateAtlas(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            AtlasKind kind;
            switch (type)
            {
                case "SampleTexture2DArrayNode": kind = AtlasKind.Array; break;
                case "SampleTexture3DNode": kind = AtlasKind.Volume; break;
                case "SampleCubemapNode":
                case "SampleRawCubemapNode": kind = AtlasKind.Cube; break;
                default: return null;
            }
            try
            {
                Texture source = AtlasSource(ctx, node);
                if ((kind == AtlasKind.Cube && !(source is Cubemap)) ||
                    (kind == AtlasKind.Volume && !(source is Texture3D)) ||
                    (kind == AtlasKind.Array && !(source is Texture2DArray)))
                    return NodeError(ctx, node, slotId, "Assign a static " + kind + " texture to port 1.");
                int samplerPort = type == "SampleCubemapNode" ? 5 : 3;
                var state = ReadSamplerStateOverride(ctx, node, samplerPort, null);
                if (state == null && ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), samplerPort)))
                    return NodeError(ctx, node, slotId, "Connect a Sampler State directly to the atlas sampler input.");
                var filter = source.filterMode;
                int x = (int)source.wrapModeU, y = (int)source.wrapModeV, z = (int)source.wrapModeW;
                if (state != null)
                {
                    filter = (string)state["min_mag_filter"] == "point" ? FilterMode.Point
                        : (string)state["mip_filter"] == "linear" ? FilterMode.Trilinear : FilterMode.Bilinear;
                    x = y = z = (string)state["address_x"] switch {
                        "clamp" => 1, "mirror" => 2, "mirror_once" => 3, _ => 0
                    };
                }
                if (kind == AtlasKind.Cube) x = y = 1;
                return AtlasSample(ctx, node, slotId, type, PackAtlas(ctx, source, kind), filter, x, y, z);
            }
            catch (Exception ex) when (ex is ArgumentException || ex is InvalidOperationException ||
                                       ex is UnityException || ex is FormatException || ex is OverflowException)
            {
                return NodeError(ctx, node, slotId, "Texture atlas conversion failed. " + ex.Message);
            }
        }

        private static Expr AtlasSample(CompileContext ctx, Dictionary<string, object> node, int port, string type,
            Atlas atlas, FilterMode filter, int x, int y, int z)
        {
            string V(int i, int n = 1) => InputWidth(ctx, node, i, n).Code;
            bool volume = atlas.Kind == AtlasKind.Volume;
            bool cube = atlas.Kind == AtlasKind.Cube;
            int mode = GetInt(node, "m_MipSamplingMode");
            string coord;
            string lod;
            if (cube)
            {
                ctx.AddFunction(@"vec3 lfx_sg_face(vec3 d) {
    vec3 a = abs(d);
    vec3 uvf;
    if (a.x >= max(a.y,a.z)) uvf = d.x >= 0.0 ? vec3(-d.z,-d.y,0) : vec3(d.z,-d.y,1);
    else if (a.y >= a.z) uvf = d.y >= 0.0 ? vec3(d.x,d.z,2) : vec3(d.x,-d.z,3);
    else uvf = d.z >= 0.0 ? vec3(d.x,-d.y,4) : vec3(-d.x,-d.y,5);
    return vec3(.5 + .5*uvf.xy/max(1e-20,max(max(a.x,a.y),a.z)),uvf.z);
}");
                string direction = type == "SampleCubemapNode" ? $"reflect(-({V(2, 3)}), {V(3, 3)})" : V(2, 3);
                coord = $"lfx_sg_face({direction})";
                lod = V(4);
            }
            else
            {
                string uv = V(2, volume ? 3 : 2);
                coord = volume ? uv : $"vec3({uv}, {V(8)})";
                if (mode == 1) lod = V(volume ? 4 : 10);
                else if (mode < 0 || mode > (volume ? 1 : 3) || ctx.InVertexStage)
                    return NodeError(ctx, node, port, "Select explicit LOD for this atlas sample or move it to a fragment output.");
                else if (atlas.Offsets.Length == 1) lod = "0.0";
                else
                {
                    string vec = volume ? "vec3" : "vec2";
                    string dims = volume ? $"vec3({atlas.Width},{atlas.Height},{atlas.Depth})" : $"vec2({atlas.Width},{atlas.Height})";
                    ctx.AddFunction($"float lfx_sg_tex_mip({vec} a, {vec} b) {{ return .5*log2(max(1e-12,max(dot(a,a),dot(b,b)))); }}");
                    string dx = mode == 2 ? V(11, 2) : $"dFdx({uv})";
                    string dy = mode == 2 ? V(12, 2) : $"dFdy({uv})";
                    lod = $"lfx_sg_tex_mip(({dx}) * {dims}, ({dy}) * {dims})";
                    if (mode == 3) lod += $" + ({V(9)})";
                }
            }
            string fn = AtlasFunctions(ctx, atlas, filter, x, y, z);
            string sample = $"{fn}({atlas.Slot}, {coord}, {lod})";
            if (port == 0) return new Expr(sample, 4);
            int channel = port - (volume ? 5 : 4);
            if (cube || (uint)channel > 3) return NodeError(ctx, node, port, "Unknown texture output channel.");
            return new Expr($"({sample})[{channel}]", 1);
        }

        private static string AtlasFunctions(CompileContext ctx, Atlas atlas, FilterMode filter, int x, int y, int z)
        {
            string fn = $"lfx_atlas_{atlas.Slot}_{(int)filter}_{x}{y}{z}";
            bool volume = atlas.Kind == AtlasKind.Volume;
            string depth = volume ? $"max(1, {atlas.Depth} >> level)" : atlas.Depth.ToString();
            string layer = volume ? $"lfx_atlas_index(p.z, n.z, {z})" : "clamp(p.z, 0, n.z-1)";
            int count = atlas.Offsets.Length;
            ctx.AddFunction(@"int lfx_atlas_index(int i, int n, int wrapMode) {
    if (wrapMode == 1) return clamp(i,0,n-1);
    if (wrapMode == 3) return min(n-1, i < 0 ? -1-i : i);
    int span = wrapMode == 2 ? 2*n : n;
    int r = i - int(floor(float(i)/float(span))) * span;
    return r < n ? r : span - 1 - r;
}");
            ctx.AddFunction($@"vec4 {fn}_fetch(sampler2D s, ivec3 p, ivec3 n, int base) {{
    ivec3 pos = ivec3(lfx_atlas_index(p.x,n.x,{x}),lfx_atlas_index(p.y,n.y,{y}),{layer});
    int address = base + (pos.z*n.y+pos.y)*n.x+pos.x;
    return texelFetch(s,ivec2(address % {atlas.Columns}, address / {atlas.Columns}),0);
}}");
            string sample;
            if (filter == FilterMode.Point)
            {
                sample = $"return {fn}_fetch(s, ivec3(floor(pos)), n, address);";
            }
            else
            {
                ctx.AddFunction($@"vec4 {fn}_slice(sampler2D s, ivec3 p, ivec3 n, int base, vec2 f) {{
    vec4 a = mix({fn}_fetch(s,p,n,base),{fn}_fetch(s,p+ivec3(1,0,0),n,base),f.x);
    vec4 b = mix({fn}_fetch(s,p+ivec3(0,1,0),n,base),{fn}_fetch(s,p+ivec3(1,1,0),n,base),f.x);
    return mix(a,b,f.y);
}}");
                sample = $@"pos -= vec3(.5,.5,{(volume ? ".5" : "0.0")});
    ivec3 p = ivec3(floor(pos));
    vec3 f = fract(pos);
    vec4 a = {fn}_slice(s,p,n,address,f.xy);";
                sample += volume ? $"\n    return mix(a,{fn}_slice(s,p+ivec3(0,0,1),n,address,f.xy),f.z);" : "\n    return a;";
            }
            ctx.AddFunction($@"vec4 {fn}_level(sampler2D s, vec3 uv, int level) {{
    const int starts[{count}] = int[{count}]({string.Join(",", atlas.Offsets)});
    int address = starts[level];
    ivec3 n = ivec3(max(ivec2(1),ivec2({atlas.Width},{atlas.Height}) >> level), {depth});
    vec3 pos = vec3(uv.xy * vec2(n.xy), {(volume ? "uv.z * float(n.z)" : "uv.z + .5")});
    {sample}
}}");
            string select = filter == FilterMode.Trilinear && count > 1
                ? $@"int lo = int(floor(lod));
    return mix({fn}_level(s,uv,lo), {fn}_level(s,uv,min(lo+1,{count-1})), fract(lod));"
                : $"return {fn}_level(s,uv,int(floor(lod+.5)));";
            ctx.AddFunction($@"vec4 {fn}(sampler2D s, vec3 uv, float bias) {{
    float lod = clamp(bias,0.0,{count-1}.0);
    {select}
}}");
            return fn;
        }
    }
}
#endif
