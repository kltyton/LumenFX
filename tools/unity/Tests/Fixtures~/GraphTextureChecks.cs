// Copy beside Editor/*.cs in a disposable Unity project. Requires a graphics device.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    public static class GraphTextureChecks
    {
        public static void Run()
        {
            var shader = Shader.Find("Standard");
            if (shader == null) throw new InvalidOperationException("Standard shader unavailable");
            var material = new Material(shader);
            try { LumenFxShaderGraphCompiler.CheckTextureExport(material); }
            finally { UnityEngine.Object.DestroyImmediate(material); }
        }
    }

    internal static partial class LumenFxShaderGraphCompiler
    {
        private static Texture2D SkinMap(Color32 first, bool readable)
        {
            // Second pixel is padding and would be invalid if vertexCount were ignored.
            var texture = new Texture2D(2, 1, TextureFormat.RGBA32, false, true);
            texture.SetPixels32(new[] { first, new Color32(0, 0, 0, 0) });
            texture.Apply(false, !readable);
            return texture;
        }

        internal static void CheckTextureExport(Material material)
        {
            CompileContext Context() => new CompileContext(material, new MaterialPlan(), "probe", "tex",
                new HashSet<string>(), new List<ExportIssue>(), "texture", false, false);

            foreach (bool readableIds in new[] { true, false })
            foreach (bool readableWeights in new[] { true, false })
            foreach (string expected in new[] { "", "zero total weight", "weighted joint outside" })
            {
                var indices = SkinMap(new Color32(1, 255, 0, 255), readableIds);
                var weights = SkinMap(expected == "" ? new Color32(255, 0, 0, 0) :
                    expected == "zero total weight" ? default : new Color32(0, 0, 0, 255), readableWeights);
                try
                {
                    material.SetTexture("_MainTex", indices);
                    material.SetTexture("_BumpMap", weights);
                    var ctx = Context();
                    foreach (string sampler in new[] { "_MainTex", "_BumpMap" })
                    {
                        ctx.PropertiesById[sampler] = new Doc {
                            ["m_Type"] = "UnityEditor.ShaderGraph.Internal.Texture2DShaderProperty",
                            ["m_DefaultReferenceName"] = sampler
                        };
                        HostSampler(ctx, sampler, vertexData: true);
                    }
                    var skin = new Doc { ["joints"] = "_MainTex", ["weights"] = "_BumpMap", ["vertexCount"] = 1d };
                    try
                    {
                        ValidateSkinMaps(ctx, skin, 2);
                        if (expected != "") throw new InvalidOperationException("Did not reject " + expected);
                    }
                    catch (InvalidDataException ex) when (expected != "" && ex.Message.Contains(expected)) { }
                    if (ctx.Issues.Count != 0 || ctx.SkinMapsChecked != (expected == ""))
                        throw new InvalidOperationException("Unexpected map validation status");
                    Debug.Log($"LFX_SKIN ids={readableIds} weights={readableWeights} expected={expected}");
                }
                finally
                {
                    UnityEngine.Object.DestroyImmediate(indices);
                    UnityEngine.Object.DestroyImmediate(weights);
                }
            }

            foreach (bool linearData in new[] { true, false })
            {
                var texture = new Texture2DArray(2, 2, 1, TextureFormat.RGBA32, false, linearData);
                try
                {
                    texture.SetPixels(Enumerable.Repeat(new Color(0.1f, 0.2f, 0.3f), 4).ToArray(), 0);
                    texture.Apply(false);
                    var ctx = Context();
                    PackAtlas(ctx, texture, AtlasKind.Array);
                    var metadata = LumenFxJson.ReadDocuments(ctx.Plan.ExtraTextPayloads.Values.Single()).Single();
                    bool srgb = (bool)metadata["srgb"];
                    if (srgb != (!linearData && QualitySettings.activeColorSpace == ColorSpace.Linear))
                        throw new InvalidOperationException("Unexpected atlas transfer");
                    Debug.Log($"LFX_ATLAS data={linearData} srgb={srgb}");
                }
                finally { UnityEngine.Object.DestroyImmediate(texture); }
            }
        }
    }
}
