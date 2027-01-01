// Compile in the same Editor assembly as the exporter, in a disposable Unity project.
using System;
using System.Collections.Generic;
using System.Linq;
using UnityEngine;

namespace LumenFx.UnityExport
{
    public static class AtlasReadbackChecks
    {
        public static void Run()
        {
            var shader = Shader.Find("Standard");
            if (!shader) throw new InvalidOperationException("Standard shader unavailable");
            var material = new Material(shader);
            try { LumenFxShaderGraphCompiler.CheckAtlasReadback(material); }
            finally { UnityEngine.Object.DestroyImmediate(material); }
        }
    }

    internal static partial class LumenFxShaderGraphCompiler
    {
        internal static void CheckAtlasReadback(Material material)
        {
            CompileContext Context() => new CompileContext(material, new MaterialPlan(), "probe", "tex",
                new HashSet<string>(), new List<ExportIssue>(), "texture", false, false);

            Color[] Plane(int level, int layer, int count)
            {
                var values = new Color[count];
                for (int i = 0; i < values.Length; i++)
                    values[i] = new Color32((byte)(23 + 57 * level), (byte)(19 + 39 * layer),
                        (byte)(i * 11 + 17), (byte)(i * 7 + layer * 13 + level));
                return values;
            }

            void Check(Texture texture, AtlasKind kind, Action<bool> upload)
            {
                try
                {
                    upload(false);
                    var cpu = Context();
                    PackAtlas(cpu, texture, kind);
                    upload(true);
                    if (texture.isReadable) throw new InvalidOperationException("CPU copy still present");
                    var gpu = Context();
                    var atlas = PackAtlas(gpu, texture, kind);
                    if (!ReferenceEquals(PackAtlas(gpu, texture, kind), atlas) || gpu.SamplerCounter != 1 ||
                        cpu.Issues.Count != 0 || gpu.Issues.Count != 0 ||
                        !cpu.Plan.PngData.SequenceEqual(gpu.Plan.PngData) ||
                        cpu.Plan.ExtraTextPayloads.Values.Single() != gpu.Plan.ExtraTextPayloads.Values.Single())
                        throw new InvalidOperationException("GPU and CPU atlas differ for " + kind + " " + texture.graphicsFormat);
                    Debug.Log($"LFX_GPU_ATLAS {kind} {texture.graphicsFormat} mips={texture.mipmapCount}");
                }
                finally { UnityEngine.Object.DestroyImmediate(texture); }
            }

            foreach (bool linear in new[] { true, false })
            {
                var array = new Texture2DArray(8, 4, 3, TextureFormat.RGBA32, true, linear);
                for (int m = 0; m < array.mipmapCount; m++)
                    for (int z = 0; z < array.depth; z++)
                        array.SetPixels(Plane(m, z, Math.Max(1, 8 >> m) * Math.Max(1, 4 >> m)), z, m);
                Check(array, AtlasKind.Array, remove => array.Apply(false, remove));
            }

            var cube = new Cubemap(4, TextureFormat.RGBA32, true);
            for (int m = 0; m < cube.mipmapCount; m++)
                for (int f = 0; f < 6; f++)
                    cube.SetPixels(Plane(m, f, (4 >> m) * (4 >> m)), (CubemapFace)f, m);
            Check(cube, AtlasKind.Cube, remove => cube.Apply(false, remove));

            var volume = new Texture3D(8, 2, 4, TextureFormat.RGBA32, true);
            for (int m = 0; m < volume.mipmapCount; m++)
            {
                int count = Math.Max(1, 8 >> m) * Math.Max(1, 2 >> m);
                volume.SetPixels(Enumerable.Range(0, Math.Max(1, 4 >> m))
                    .SelectMany(z => Plane(m, z, count)).ToArray(), m);
            }
            Check(volume, AtlasKind.Volume, remove => volume.Apply(false, remove));

            var hdr = new Texture2DArray(2, 2, 1, TextureFormat.RGBAFloat, false, true);
            try
            {
                hdr.Apply(false, true);
                var ctx = Context();
                try
                {
                    PackAtlas(ctx, hdr, AtlasKind.Array);
                    throw new InvalidOperationException("Silently quantized an HDR array");
                }
                catch (ArgumentException ex) when (ex.Message.Contains("RGBA8")) { }
                if (ctx.SamplerCounter != 0 || ctx.Atlases.Count != 0)
                    throw new InvalidOperationException("Failed atlas polluted the sampler cache");
                Debug.Log("LFX_GPU_ATLAS HDR rejected");
            }
            finally { UnityEngine.Object.DestroyImmediate(hdr); }
        }
    }
}
