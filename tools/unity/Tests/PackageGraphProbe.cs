#if UNITY_EDITOR && LUMENFX_PACKAGE_PROBE
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static Doc Endpoint(string id, int port) => new Doc {
            ["m_Node"] = new Doc { ["m_Id"] = id }, ["m_SlotId"] = (double)port
        };

        // Node Reference samples often have preview islands but no Master Stack input.
        // Append a single test wire in memory. Never edit or retarget the package on disk.
        private static void RouteBranch(List<Doc> docs, Doc graph, string[] row)
        {
            var color = docs.Single(d => GetString(d, "m_SerializedDescriptor") == "SurfaceDescription.BaseColor");
            var edges = (List<object>)graph["m_Edges"];
            var origin = Endpoint(row[2], int.Parse(row[3]));
            if (row[4] == "matrix")
            {
                const string split = "probeMatrixRow";
                docs.Add(new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.MatrixSplitNode", ["m_ObjectId"] = split });
                edges.Add(new Doc { ["m_InputSlot"] = Endpoint(split, 0), ["m_OutputSlot"] = origin });
                origin = Endpoint(split, 1);
            }
            edges.Add(new Doc { ["m_InputSlot"] = Endpoint(GetString(color, "m_ObjectId"), 0), ["m_OutputSlot"] = origin });
        }

        // Standalone CLR host. Select the serialized pipeline target in memory, without touching GraphicsSettings.
        private static int Main(string[] args)
        {
            HlslTools.InstalledEditor = args[2];
            var dependencies = File.ReadAllLines(args[3]).Select(row => row.Split('\t'))
                .ToDictionary(row => row[0], row => row[1], StringComparer.OrdinalIgnoreCase);
            string targetType = (args.Length > 5 ? args[5] : "urp") switch
            {
                "urp" => "UnityEditor.Rendering.Universal.ShaderGraph.UniversalTarget",
                "builtin" => "UnityEditor.Rendering.BuiltIn.ShaderGraph.BuiltInTarget",
                "hdrp" => "UnityEditor.Rendering.HighDefinition.ShaderGraph.HDTarget",
                _ => throw new ArgumentException("Unknown render pipeline")
            };
            int failed = 0;
            foreach (string line in File.ReadLines(args[0]))
            {
                var row = line.Split('\t');
                string path = row[0];
                string name = row.Length == 1 ? Path.GetFileNameWithoutExtension(path) : row[1];
                var docs = LumenFxJson.ReadDocuments(File.ReadAllText(path));
                var graph = docs.Single(d => GetString(d, "m_Type") == "UnityEditor.ShaderGraph.GraphData");
                if (row.Length == 5) RouteBranch(docs, graph, row);
                var active = (List<object>)graph["m_ActiveTargets"];
                object chosen = active.Single(record => docs.Any(d =>
                    GetString(d, "m_ObjectId") == GetString((Doc)record, "m_Id") && GetString(d, "m_Type") == targetType));
                graph["m_ActiveTargets"] = new List<object> { chosen };
                var context = new CompileContext(null, new MaterialPlan { Id = "sample", RenderQueue = 3000 },
                    "lfx_lab", "sample", new HashSet<string>(), new List<ExportIssue>(), name, false, false)
                    { SourcePath = path, WorkingColorSpace = UnityEngine.ColorSpace.Gamma };
                context.ProbeSubgraphPath = guid => dependencies.TryGetValue(guid, out var source) ? source : null;
                if (args[4] != "-") context.HostSnapshotPath = args[4];
                var result = CompileDocuments(context, docs, "sample", 0);
                foreach (var issue in context.Issues) Console.WriteLine(issue);
                if (result == null || result.Textures.Count != 0)
                {
                    failed++;
                    Console.WriteLine("FAIL " + name);
                    continue;
                }
                foreach (var item in result.ExtraTextPayloads)
                    File.WriteAllText(Path.Combine(args[1], name + Path.GetExtension(item.Key)), item.Value);
                Console.WriteLine("PASS " + name + " dependencies=" + context.GraphSources.Count);
            }
            return failed == 0 ? 0 : 1;
        }
    }
}
#endif
