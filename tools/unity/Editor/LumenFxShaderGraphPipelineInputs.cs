#if UNITY_EDITOR
using System.Globalization;
using System.IO;
using System.Text;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static string ScreenExposure(CompileContext ctx, int mode)
        {
            var screen = HostObject(HostSnapshot(ctx), "screen");
            string key = mode >= 2 ? "previousExposure" : "currentExposure";
            float exposure = HostNumber(HostValue(screen, key), key);
            if (!(exposure > 0) || float.IsInfinity(1f / exposure))
                throw new InvalidDataException("Expected a positive screen." + key + " with a finite inverse.");
            float value = (mode & 1) == 0 ? exposure : 1f / exposure;
            return value < 1e-5f || value > 1e7f ? value.ToString("E8", CultureInfo.InvariantCulture) : Num(value);
        }

        private static Expr CompilePipelineInput(CompileContext ctx, Doc node, int port, string type)
        {
            if (type == "ExposureNode")
            {
                if (port != 0) throw new InvalidDataException("Invalid exposure output.");
                string value = ScreenExposure(ctx, HostEnum(node, "m_ExposureType", 3));
                return new Expr($"vec3({value})", 3);
            }
            if (ctx.InVertexStage || port != 2)
                throw new InvalidDataException("Pipeline buffer sampling requires fragment output 2.");
            ctx.AddHelper("screen_uv");
            string uv = Cast(Input(ctx, node, 0, new Expr("lfx_sg_screen_uv()", 2)), 2).Code;
            if (type == "UniversalSampleBufferNode")
            {
                int buffer = HostEnum(node, "m_BufferType", 2);
                if (buffer == 2) return CapturedBackground(ctx, uv, 4);
                var screen = HostObject(HostSnapshot(ctx), "screen");
                string key = buffer == 0 ? "normalWS" : "motion";
                string tex = HostSampler(ctx, HostString(HostValue(screen, key), key), "clamp", screenData: true);
                string sample = $"textureLod({tex},clamp({uv},vec2(0.0),vec2(1.0)),0.0)";
                if (buffer == 0)
                {
                    ctx.AddFunction("vec3 lfx_host_normal(vec3 n) { float d = dot(n,n); " +
                        "return d > 1e-12 ? n * inversesqrt(d) : vec3(0.0); }");
                    return new Expr($"lfx_host_normal({sample}.rgb * 2.0 - 1.0)", 3);
                }
                string scale = HostVector(screen, "motionScale", 2).Code;
                string bias = HostVector(screen, "motionBias", 2).Code;
                return new Expr($"({sample}.rg * {scale} + {bias})", 2);
            }

            // The game capture only has level zero. Never ignore a wired or nonzero LOD.
            string rgb;
            var levelSlot = FindSlot(ctx, node, 1);
            if (!HostConnected(ctx, node, 1) && (levelSlot == null || GetFloat(levelSlot, "m_Value") == 0))
                rgb = CapturedBackground(ctx, uv, 3).Code;
            else
            {
                var levels = HostList(HostObject(HostSnapshot(ctx), "screen"), "colorLevels", 12);
                string lod = InputWidth(ctx, node, 1, 1).Code;
                string name = "lfx_host_pyramid_" + ctx.FragmentFunctions.Count;
                var f = new StringBuilder("vec3 " + name + "(vec2 uv, float level) {\n");
                f.AppendLine("    vec3 lo = vec3(0.0);");
                for (int i = 0; i < levels.Count; ++i)
                {
                    string tex = HostSampler(ctx, HostString(levels[i], "colorLevels"), "clamp");
                    string sample = $"textureLod({tex},uv,0.0).rgb";
                    if (i == 0) f.AppendLine($"    lo = {sample};");
                    else
                    {
                        f.AppendLine($"    if (level <= {i}.0) return mix(lo,{sample},clamp(level-{i-1}.0,0.0,1.0));");
                        f.AppendLine($"    lo = {sample};");
                    }
                }
                ctx.AddFunction(f.AppendLine("    return lo;\n}").ToString());
                rgb = $"{name}({uv},{lod})";
            }
            return HostFlag(node, "m_Exposure", false) ? new Expr(rgb, 3)
                : new Expr($"({rgb} * {ScreenExposure(ctx, 1)})", 3);
        }

        private static Expr CapturedBackground(CompileContext ctx, string uv, int width)
        {
            if (ctx.Plan.Blend == "opaque")
                throw new InvalidDataException("Scene Color requires a transparent material with a captured background. Change the target Surface Type.");
            ctx.Plan.SceneColor = true;
            ctx.MaterialView |= 2;
            BindAttachmentUv(ctx);
            return new Expr($"lfx_material_scene_color(lfx_sg_attachment_uv({uv}))" + (width == 3 ? ".rgb" : ""), width);
        }

        private static void BindAttachmentUv(CompileContext ctx)
        {
            // Invert the exporter screen mapping exactly once, including the non-GL origin.
            ctx.AddFunction(@"vec2 lfx_sg_attachment_uv(vec2 p) {
    vec2 h=0.5*vec2(Geometry.w,CameraUp.w);
    return clamp(vec2(p.x,CameraRight.w>0.5?p.y:1.0-p.y),h,vec2(1.0)-h);
}");
        }
    }
}
#endif
