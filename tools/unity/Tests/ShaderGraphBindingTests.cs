#if UNITY_EDITOR && LUMENFX_BINDING_FAILURES
// Compile with check_nodes.build(data, out, "ShaderGraphBindingTests.cs", ("LUMENFX_BINDING_FAILURES",)).
// This standalone probe only exercises malformed authoring data. Optional arguments
// name individual cases to rerun without invoking any graph or GPU acceptance suite.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using UnityEngine;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static CompileContext RejectionContext() =>
            new CompileContext(null, new MaterialPlan(), "qa", "qa", new HashSet<string>(),
                new List<ExportIssue>(), "binding", false, false)
            {
                HostData = LumenFxJson.ReadDocuments(@"{
                  ""version"":1, ""ui"":{""renderType"":""solid"", ""opacity"":0.75},
                  ""terrain"":{}, ""lighting"":{""bakedGI"":{""mode"":""lightmap""}},
                  ""virtualTextures"":{""map"":{""layers"":[""_Layer""]}}
                }")[0]
            };

        private static void RequireProblem(CompileContext ctx, string expected)
        {
            if (ctx.Issues.Count != 1 || !ctx.Issues[0].Message.Contains(expected))
                throw new Exception("Expected " + expected + ", received " + string.Join(", ", ctx.Issues.Select(x => x.Message)));
        }

        private static void RejectTarget(string expected, Action<CompileContext, Doc, Doc, Doc, Doc> corrupt)
        {
            const string urp = "UnityEditor.Rendering.Universal.ShaderGraph.";
            Doc Ref(string id) => new Doc { ["m_Id"] = id };
            var ctx = RejectionContext();
            var graph = new Doc { ["m_ActiveTargets"] = new List<object> { Ref("target") } };
            var target = ctx.ObjectsById["target"] = new Doc {
                ["m_Type"] = urp + "UniversalTarget", ["m_ActiveSubTarget"] = Ref("sub"),
                ["m_Datas"] = new List<object> { Ref("ui") }
            };
            var sub = ctx.ObjectsById["sub"] = new Doc { ["m_Type"] = urp + "UniversalUISubTarget" };
            var ui = ctx.ObjectsById["ui"] = new Doc {
                ["m_Type"] = "UnityEditor.Rendering.UITK.ShaderGraph.UIData", ["m_AutomaticOpacity"] = true
            };
            corrupt(ctx, graph, target, sub, ui);
            if (ResolveActiveTarget(ctx, graph, out _, out _, out _, out _, out _))
                throw new Exception("Accepted invalid target: " + expected);
            RequireProblem(ctx, expected);
        }

        private static void RejectHost(string type, int slot, string field, object invalid)
        {
            var ctx = RejectionContext();
            ctx.ObjectsById["pvt"] = new Doc {
                ["m_Type"] = "UnityEditor.ShaderGraph.ProceduralVirtualTextureNode",
                ["vtProperty"] = new Doc { ["m_OverrideReferenceName"] = "map" }
            };
            ctx.IncomingEdges[("result", 1)] = ("pvt", 0);
            var node = ctx.ObjectsById["result"] = new Doc {
                ["m_ObjectId"] = "result", ["m_Type"] = "UnityEditor.ShaderGraph." + type, [field] = invalid
            };
            CompileNodeSlot(ctx, node, slot);
            RequireProblem(ctx, field);
        }

        private static void RejectSkin(string expected, Action action)
        {
            try { action(); }
            catch (InvalidDataException ex) when (ex.Message.Contains(expected)) { return; }
            throw new Exception("Accepted invalid skin: " + expected);
        }

        private static int Main(string[] args)
        {
            var selected = new HashSet<string>(args);
            int run = 0, errors = 0;
            void Check(string name, Action test)
            {
                if (args.Length > 0 && !selected.Remove(name)) return;
                ++run;
                try { test(); Console.WriteLine("PASS " + name); }
                catch (Exception ex) { ++errors; Console.WriteLine("FAIL " + name + ": " + ex.Message); }
            }
            Check("hdrp-option", () => {
                const string flag = "#define SHADEROPTIONS_PRE_EXPOSITION ";
                if (HlslSource.ParsePreExposure("// " + flag + "0\n" + flag + "(1)") != flag + "1\n" ||
                    HlslSource.ParsePreExposure(flag + "0 /* linear */") != flag + "0\n")
                    throw new Exception("Unexpected HDRP pre-exposure setting");
                foreach (string text in new[] { "", flag + "2", flag + "1\n" + flag + "0", flag + "SOME_OPTION" })
                {
                    try { HlslSource.ParsePreExposure(text); }
                    catch (InvalidDataException) { continue; }
                    throw new Exception("Ambiguous or missing HDRP option accepted");
                }
            });
            Check("missing-target", () => RejectTarget("m_ActiveTargets", (c,g,t,s,d) => c.ObjectsById.Remove("target")));
            Check("bad-target-list", () => RejectTarget("m_ActiveTargets", (c,g,t,s,d) => g["m_ActiveTargets"] = "target"));
            Check("missing-subtarget", () => RejectTarget("m_ActiveSubTarget", (c,g,t,s,d) => c.ObjectsById.Remove("sub")));
            Check("empty-subtarget", () => RejectTarget("m_ActiveSubTarget", (c,g,t,s,d) => s["m_Type"] = ""));
            Check("terrain-urp", () => RejectTarget("UniversalTerrainLitSubTarget", (c,g,t,s,d) =>
                s["m_Type"] = "UnityEditor.Rendering.Universal.ShaderGraph.UniversalTerrainLitSubTarget"));
            Check("terrain-hdrp", () => RejectTarget("TerrainLitSubTarget", (c,g,t,s,d) => {
                t["m_Type"] = "UnityEditor.Rendering.HighDefinition.ShaderGraph.HDTarget";
                s["m_Type"] = "UnityEditor.Rendering.HighDefinition.ShaderGraph.TerrainLitSubTarget";
            }));
            Check("unrelated-lit", () => RejectTarget("OtherLitSubTarget", (c,g,t,s,d) => s["m_Type"] = "Sample.OtherLitSubTarget"));
            Check("missing-ui", () => RejectTarget("m_Datas", (c,g,t,s,d) => c.ObjectsById.Remove("ui")));
            Check("invalid-ui-list", () => RejectTarget("m_Datas", (c,g,t,s,d) => t["m_Datas"] = new List<object> { 1d }));
            Check("repeated-ui", () => RejectTarget("Duplicate UIData", (c,g,t,s,d) =>
                ((List<object>)t["m_Datas"]).Add(new Doc { ["m_Id"] = "ui" })));
            Check("string-opacity", () => RejectTarget("m_AutomaticOpacity", (c,g,t,s,d) => d["m_AutomaticOpacity"] = "false"));
            Check("null-opacity", () => RejectTarget("m_AutomaticOpacity", (c,g,t,s,d) => d["m_AutomaticOpacity"] = null));
            const string vt = "SampleVirtualTextureNode";
            foreach (string field in new[] { "m_TextureType", "m_LodCalculation", "m_AddressMode" })
            {
                bool terrain = field == "m_TextureType";
                void Reject(object bad) => RejectHost(terrain ? "TerrainTexture" : vt, terrain ? 2 : 11, field, bad);
                Check(field + "-fractional", () => Reject(0.49d));
                Check(field + "-text", () => Reject("1"));
                Check(field + "-range", () => Reject(terrain ? 5d : field == "m_LodCalculation" ? 4d : 2d));
            }
            Check("feedback-flag", () => RejectHost(vt, 11, "m_NoFeedback", 1d));
            Check("mip-flag", () => RejectHost(vt, 11, "m_EnableGlobalMipBias", "true"));
            Check("lightmap-flag", () => RejectHost("BakedGINode", 1, "m_ApplyScaling", 0d));
            Check("skin-dimensions", () => RejectSkin("dimensions", () => SkinMapCount(new Doc(), 4, 4, 8, 2)));
            Check("skin-count", () => RejectSkin("vertexCount", () =>
                SkinMapCount(new Doc { ["vertexCount"] = 5d }, 2, 2, 2, 2)));
            Check("skin-texels", () => RejectSkin("fewer texels", () =>
                ValidateSkinTexels(new Color32[1], new Color32[2], 2, 2)));
            Check("skin-zero", () => RejectSkin("texel 1 has zero total", () =>
                ValidateSkinTexels(null, new[] { new Color32(1,0,0,0), default }, 2, 2)));
            foreach (var channel in new[] { new Color32(1,0,0,0), new Color32(0,1,0,0), new Color32(0,0,1,0), new Color32(0,0,0,1) })
            {
                string lane = channel.r != 0 ? "r" : channel.g != 0 ? "g" : channel.b != 0 ? "b" : "a";
                Check("skin-joint-" + lane, () => RejectSkin("texel 1 references", () =>
                    ValidateSkinTexels(new[] { new Color32(0,255,255,255), channel },
                        new[] { new Color32(1,0,0,0), channel }, 2, 1)));
            }
            Console.WriteLine($"{run-errors}/{run} passed. Unknown selectors: {string.Join(" ", selected)}");
            return errors == 0 && run > 0 && selected.Count == 0 ? 0 : 1;
        }
    }
}
#endif
