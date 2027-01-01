#if UNITY_EDITOR && LUMENFX_NODE_PROBE
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // Offline probe: compile the same serialized slots, edges, helpers and stage code as an export.
        private static void Main(string[] args)
        {
            var report = new List<object>();
            foreach (var test in LumenFxJson.ReadDocuments(File.ReadAllText(args[0], Encoding.UTF8)))
            {
                var ctx = new CompileContext(null, new MaterialPlan { Blend = GetBool(test, "transparent") ? "alpha" : "opaque" }, "test", "graph",
                    new HashSet<string>(), new List<ExportIssue>(), "numeric", false, false)
                {
                    SourcePath = "probe.shadergraph",
                    InVertexStage = GetBool(test, "vertex")
                };
                if (test.TryGetValue("subgraphs", out var raw) && raw is Dictionary<string, object> files)
                    ctx.ProbeSubgraphPath = id => GetString(files, id);
                foreach (Dictionary<string, object> obj in (List<object>)test["nodes"])
                {
                    ctx.ObjectsById.Add(GetString(obj, "m_ObjectId"), obj);
                    if (GetString(obj, "m_Type") == "UnityEditor.ShaderGraph.BlockNode")
                        RegisterInterpolator(ctx, obj, GetString(obj, "m_SerializedDescriptor"));
                }
                foreach (Dictionary<string, object> edge in (List<object>)test["edges"])
                    ctx.IncomingEdges.Add((GetString(edge, "to"), GetInt(edge, "port")), (GetString(edge, "from"), GetInt(edge, "output")));
                var node = ctx.ObjectsById["result"];
                int port = GetInt(test, "port");
                // Texture operations use an actual GL sampler supplied by the Python driver.
                Expr expr = GetBool(test, "texture")
                    ? TextureOperation(ctx, node, GetString(test, "kind"), "probeTexture", 1, port)
                    : CompileNodeSlot(ctx, node, port);
                var issues = new List<string>();
                foreach (var issue in ctx.Issues) issues.Add(issue.Message);
                var sb = new StringBuilder();
                AppendCoordinateHelpers(sb, false);
                AppendUsedHelpers(sb, ctx.InVertexStage ? ctx.VertexHelpers : ctx.FragmentHelpers);
                foreach (string function in ctx.InVertexStage ? ctx.VertexFunctions : ctx.FragmentFunctions)
                    sb.AppendLine(function);
                report.Add(new Dictionary<string, object>
                {
                    { "name", GetString(test, "name") }, { "width", expr.Width }, { "issues", issues },
                    { "scene", ctx.Plan.SceneColor }, { "depth", ctx.Plan.SceneDepth }, { "projection", ctx.Plan.DepthProjection },
                    { "view", ctx.MaterialView },
                    { "code", expr.Code }, { "functions", sb.ToString() },
                    { "interpolatorVertex", ctx.Interpolators.Count != 0 && issues.Count == 0
                        ? EmitVertexShader(ctx, null, null, null) : "" },
                    { "fragment", expr.Width > 0 && !ctx.InVertexStage && issues.Count == 0
                        ? EmitFragmentShader(ctx, Cast(expr, 3), VecLiteral(0,0,0), VecLiteral(1), VecLiteral(0), false, null) : "" }
                });
            }
            File.WriteAllText(args[1], LumenFxJson.Write(report), new UTF8Encoding(false));
        }
    }
}
#endif
