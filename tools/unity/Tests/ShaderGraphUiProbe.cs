#if UNITY_EDITOR && LUMENFX_UI_TESTS
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // Real serialized graph evaluation and fragment emission. The test runner provides
        // the GPU textures in place of Unity's native AssetDatabase and Material APIs.
        private static void Main(string[] args)
        {
            var report = new List<object>();
            foreach (var test in LumenFxJson.ReadDocuments(File.ReadAllText(args[0], Encoding.UTF8)))
            {
                string path = GetString(test, "source");
                var ctx = new CompileContext(null, new MaterialPlan { Id = "ui", Blend = "alpha" }, "qa", "ui",
                    new HashSet<string>(), new List<ExportIssue>(), "ui", false, false)
                {
                    SourcePath = path, InVertexStage = GetBool(test, "vertex"),
                    HostTestSamplers = new Dictionary<string, string>()
                };
                foreach (string reference in new[] { "_Image", "_Gradient", "_Mask" })
                {
                    string slot = "Sampler" + ctx.HostTestSamplers.Count;
                    ctx.PropertiesById.Add("id" + reference, new Dictionary<string, object> {
                        ["m_Type"] = "UnityEditor.ShaderGraph.Internal.Texture2DShaderProperty",
                        ["m_OverrideReferenceName"] = reference, ["m_ObjectId"] = "id" + reference
                    });
                    ctx.HostTestSamplers.Add(reference, slot);
                    ctx.SamplerDeclarations.Add("uniform sampler2D " + slot + ";");
                }
                string fragment = "";
                int width = 4;
                var docs = LumenFxJson.ReadDocuments(File.ReadAllText(path, Encoding.UTF8));
                if (GetBool(test, "target"))
                {
                    var plan = CompileDocuments(ctx, docs, "ui", 0);
                    if (plan != null) fragment = plan.ExtraTextPayloads["assets/qa/shaders/effects/ui/ui.fsh"];
                }
                else
                {
                    IndexDocuments(ctx, docs);
                    Expr expr = CompileNodeSlot(ctx, ctx.ObjectsById["result"], GetInt(test, "port"));
                    width = expr.Width;
                    if (ctx.Issues.Count == 0 && !ctx.InVertexStage)
                    {
                        var alpha = width == 4 ? new Expr("(" + expr.Code + ").a", 1) : VecLiteral(1);
                        fragment = EmitFragmentShader(ctx, Cast(expr, 3), VecLiteral(0, 0, 0), alpha, VecLiteral(0), false, null);
                    }
                }
                var issues = new List<string>();
                foreach (var issue in ctx.Issues) issues.Add(issue.Message);
                report.Add(new Dictionary<string, object>
                {
                    ["name"] = GetString(test, "name"), ["width"] = width,
                    ["issues"] = issues, ["fragment"] = fragment, ["blend"] = ctx.Plan.Blend,
                    ["depth"] = ctx.Plan.DepthWrite, ["cull"] = ctx.Plan.Cull
                });
            }
            File.WriteAllText(args[1], LumenFxJson.Write(report), new UTF8Encoding(false));
        }
    }
}
#endif
