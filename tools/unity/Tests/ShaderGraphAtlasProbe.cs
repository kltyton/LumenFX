#if UNITY_EDITOR && LUMENFX_ATLAS_PROBE
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using UnityEngine;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static void Main(string[] args)
        {
            var report = new List<object>();
            foreach (var test in LumenFxJson.ReadDocuments(File.ReadAllText(args[0], Encoding.UTF8)))
            {
                var ctx = new CompileContext(null, new MaterialPlan(), "test", "atlas", new HashSet<string>(),
                    new List<ExportIssue>(), "atlas", false, false);
                var node = (Dictionary<string, object>)test["node"];
                var kind = (AtlasKind)GetInt(test, "atlas");
                var atlas = new Atlas(kind, 2, 2, kind == AtlasKind.Cube ? 6 : 2, 2, "Sampler0");
                ctx.SamplerDeclarations.Add("uniform sampler2D Sampler0;");
                int wrap = GetInt(test, "wrap");
                Expr sample = AtlasSample(ctx, node, GetInt(test, "port"), GetString(test, "kind"), atlas,
                    (FilterMode)GetInt(test, "filter"), wrap, wrap, wrap);
                if (ctx.Issues.Count > 0) throw new Exception(ctx.Issues[0].Message);
                var fragment = EmitFragmentShader(ctx, Cast(sample, 3), VecLiteral(0,0,0),
                    VecLiteral(1), VecLiteral(0), false, null);
                var permutation = new List<int>();
                for (int i = 0; i < atlas.Columns * atlas.Rows; i++) permutation.Add(atlas.PngOffset(i));
                report.Add(new Dictionary<string, object> {
                    {"width", atlas.Columns}, {"height", atlas.Rows}, {"fragment", fragment}, {"indices", permutation}
                });
            }
            try { new Atlas(AtlasKind.Volume, 4096, 4096, 2, 1, "Sampler1"); throw new Exception("Missing budget rejection"); }
            catch (ArgumentException) {}
            File.WriteAllText(args[1], LumenFxJson.Write(report), new UTF8Encoding(false));
        }
    }
}
#endif
