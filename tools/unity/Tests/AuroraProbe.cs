#if UNITY_EDITOR && LUMENFX_HLSL_TESTS && LUMENFX_AURORA_PROBE
using System;
using System.Collections.Generic;
using System.IO;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // One texture-free URP target, no material overrides. Do not call Unity native APIs.
        private static int Main(string[] args)
        {
            if (args.Length != 3 || Directory.Exists(args[2]))
                throw new ArgumentException("Expected Editor/Data path, Aurora.shadergraph and a new output directory");
            HlslTools.InstalledEditor = Path.GetFullPath(args[0]);
            var settings = new ExportSettings { Namespace = "lfx_lab", EffectName = "sg_aurora", OutputFolder = args[2] };
            var ctx = new CompileContext(null, new MaterialPlan { Id = "aurora", RenderQueue = 3000 },
                settings.Namespace, settings.EffectName, new HashSet<string>(), new List<ExportIssue>(), "aurora", false, false)
                { SourcePath = args[1] };
            var material = CompileDocuments(ctx, LumenFxJson.ReadDocuments(File.ReadAllText(args[1])), "aurora", 0);
            if (material == null || ctx.CustomFunctionCount != 1 || material.SgUv4Mask != 1 ||
                material.Blend != "additive" || material.Textures.Count != 0)
                throw new InvalidDataException("Invalid Aurora material " + string.Join("\n", ctx.Issues));
            var plan = new LumenFxPlan();
            plan.Materials.Add(material.Id, material);
            foreach (string path in LumenFxExporter.Write(settings, plan)) Console.WriteLine(path);
            return 0;
        }
    }
}
#endif
