#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // A snapshot describes ONE draw. It never guesses which of several panel draws a
        // material belonged to, or silently substitutes the editor's preview defaults.
        private sealed partial class CompileContext
        {
            public bool UiTarget;
            public Expr UiCoverage;
        }

        private static Dictionary<string, object> UiSnapshot(CompileContext ctx)
        {
            if (!HostSnapshot(ctx).TryGetValue("ui", out var raw) || !(raw is Dictionary<string, object> ui))
                throw new InvalidDataException("Expected a ui object in the graph's .lfxhost.json snapshot.");
            return ui;
        }

        private static string UiText(Dictionary<string, object> ui, string field) =>
            HostString(HostValue(ui, field), "ui." + field);

        private static bool UiFlag(Dictionary<string, object> ui, string field, bool required = false)
        {
            if (!ui.TryGetValue(field, out object raw) && !required) return false;
            if (raw is bool value) return value;
            throw new InvalidDataException("ui." + field + " must be a Boolean.");
        }

        private static float UiScalar(Dictionary<string, object> ui, string field, float? fallback = null,
            float min = -float.MaxValue, float max = float.MaxValue)
        {
            if (!ui.TryGetValue(field, out var raw) && fallback.HasValue) return fallback.Value;
            float value = HostNumber(raw, "ui." + field);
            if (value < min || value > max) throw new InvalidDataException("ui." + field + " is out of range.");
            return value;
        }

        private static Expr UiVector(Dictionary<string, object> ui, string field, int width = 4) =>
            HostVector(ui, field, width);

        private static int UiKind(Dictionary<string, object> ui)
        {
            switch (UiText(ui, "renderType"))
            {
                case "solid": return 0;
                case "texture": return 1;
                case "sdfText": return 2;
                case "bitmapText": return 3;
                case "gradient": return 4;
                default: throw new InvalidDataException("Unknown ui.renderType. Use solid, texture, sdfText, bitmapText or gradient.");
            }
        }

        private static Expr UiUV(CompileContext ctx, Dictionary<string, object> ui, bool layout = false)
        {
            string channel = layout ? "layoutChannel" : "textureChannel";
            int index = ui.TryGetValue(channel, out object raw) ? HostIndex(raw, "ui." + channel, 0, 7) : 0;
            string stream = EvaluateUV(ctx, index).Code;
            string transform = UiVector(ui, layout ? "layout" : "uv").Code;
            return new Expr($"(({stream}).xy * ({transform}).xy + ({transform}).zw)", 2);
        }

        private static string UiTexture(CompileContext ctx, Dictionary<string, object> ui,
            string field = "texture", Dictionary<string, object> sampleNode = null)
        {
            string reference = UiText(ui, field);
            if (sampleNode == null || !UiWired(ctx, sampleNode, 5)) return HostSampler(ctx, reference);
            string id = HostTextureId(ctx, reference, "Texture2D");
            var sampler = ReadSamplerStateOverride(ctx, sampleNode, 5, null);
            if (sampler == null) throw new InvalidDataException("Sample Element Texture expects a Sampler State on port 5.");
#if LUMENFX_UI_TESTS
            if (ctx.HostTestSamplers != null && ctx.HostTestSamplers.TryGetValue(reference, out var slot)) return slot;
#endif
            if (ReferenceEquals(ResolveMaterialTextureAsset(ctx, id, reference), null))
                throw new InvalidDataException("Missing UI Texture2D " + reference);
            return EnsureMaterialTextureSampler(ctx, id, reference, sampler);
        }

        private static bool UiWired(CompileContext ctx, Dictionary<string, object> node, int port) =>
            node != null && ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), port));

        private static bool PrepareUiTarget(CompileContext ctx, Dictionary<string, object> target)
        {
            try
            {
                var ui = UiSnapshot(ctx);
                UiKind(ui);
                bool automatic = true;
                if (!ReadTargetRecords(ctx, target, "m_Datas", out var settings)) return false;
                bool found = false;
                foreach (var data in settings)
                {
                    if (GetString(data, "m_Type") != "UnityEditor.Rendering.UITK.ShaderGraph.UIData") continue;
                    if (found) throw new InvalidDataException("Duplicate UIData entries in m_Datas.");
                    found = true;
                    automatic = HostFlag(data, "m_AutomaticOpacity", true);
                }
                float opacity = automatic ? UiScalar(ui, "opacity", min: 0, max: 1) : 1;
                string coverage = Num(opacity);
                if (ui.ContainsKey("clipTexture"))
                {
                    string mask = UiTexture(ctx, ui, "clipTexture");
                    coverage += $" * texture({mask}, {UiUV(ctx, ui, true).Code}).a";
                }
                ctx.UiCoverage = new Expr(coverage, 1);
                ctx.UiTarget = true;
                return true;
            }
            catch (InvalidDataException ex)
            {
                ctx.Issues.Add(new ExportIssue(ctx.ContextLabel, "UI Toolkit target: " + ex.Message));
                return false;
            }
        }

        private static string UiColor(CompileContext ctx, Dictionary<string, object> ui, string sample, bool standardTexture)
        {
            bool gamma = UiFlag(ui, "forcedGamma", true) && !(standardTexture && UiFlag(ui, "skipGammaConversion"));
            bool premultiplied = standardTexture && UiFlag(ui, "premultiplied");
            if (!gamma && !premultiplied) return sample;
            ctx.AddHelper("colorspace");
            ctx.AddFunction(@"vec4 lfx_sg_ui_color(vec4 c, bool gamma, bool premul) {
    if (gamma) c.rgb = lfx_sg_linear_to_srgb(c.rgb);
    if (premul && c.a > 0.001) c.rgb /= c.a;
    return c;
}");
            return $"lfx_sg_ui_color({sample}, {(gamma ? "true" : "false")}, {(premultiplied ? "true" : "false")})";
        }

        private static Expr UiSample(CompileContext ctx, Dictionary<string, object> ui, Dictionary<string, object> node, int port)
        {
            int count = node.TryGetValue("m_SampleCount", out var n) ? HostIndex(n, "m_SampleCount", 1, 32) : 4;
            int index = port >= 2004 ? port - 2000 : port >= 10 && port <= 13 ? port - 10 : -1;
            if (index < 0 || index >= count)
                throw new InvalidDataException("Invalid Sample Element Texture output or sample count (1..32).");
            int mode = node.TryGetValue("m_MipSamplingMode", out var m) ? HostIndex(m, "m_MipSamplingMode", 0, 1) : 0;
            if (ctx.InVertexStage && mode != 1) throw new InvalidDataException("Vertex element sampling requires explicit LOD.");
            string sampler = UiTexture(ctx, ui, sampleNode: node);
            string uv = InputWidth(ctx, node, index < 4 ? index : 1000 + index, 2).Code;
            string value = mode == 0 ? $"texture({sampler}, {uv})"
                : $"textureLod({sampler}, {uv}, {InputWidth(ctx, node, 4, 1).Code})";
            return new Expr(UiColor(ctx, ui, value, false), 4);
        }

        // Glyph parameters are expressed in atlas texels after resolving TextCore styles.
        // Composite in premultiplied space, then return straight RGBA like a graph input.
        private static Expr UiSdf(CompileContext ctx, Dictionary<string, object> ui, string sampler, string uv, string tint)
        {
            string scale = Num(UiScalar(ui, "sdfScale", min: .000001f));
            string dilate = Num(UiScalar(ui, "dilateTexels", 0));
            string sharpness = Num(UiScalar(ui, "sharpness", 0, -.999f));
            float width = UiScalar(ui, "outlineWidth", 0, 0);
            string outline = width > 0 ? UiVector(ui, "outlineColor").Code : "vec4(0.0)";
            bool shadow = ui.ContainsKey("underlayColor") || ui.ContainsKey("underlayOffset") || ui.ContainsKey("underlaySoftness");
            string underlay = shadow ? UiVector(ui, "underlayColor").Code : "vec4(0.0)";
            string offset = shadow ? UiVector(ui, "underlayOffset", 2).Code : "vec2(0.0)";
            string softness = Num(UiScalar(ui, "underlaySoftness", 0, 0));
            ctx.AddFunction(@"vec4 lfx_sg_ui_glyph(sampler2D atlas, vec2 uv, vec4 tint, float scale,
    float dilate, float sharpness, float border, vec4 stroke, vec4 shadow, vec2 offset, float softness) {
    vec2 size = vec2(textureSize(atlas, 0));
    float pixel = max(size.y * fwidth(uv.y) / (1.0 + sharpness), 0.000001);
    float d = (texture(atlas, uv).a - 0.5) * scale + dilate;
    float face = clamp(0.5 + 2.0 * (d - border) / pixel, 0.0, 1.0);
    float edge = clamp(0.5 + 2.0 * (d + border) / pixel, 0.0, 1.0);
    float a = tint.a * face;
    float b = stroke.a * max(0.0, edge - face);
    vec4 sum = vec4(tint.rgb * a + stroke.rgb * b, a + b);
    if (shadow.a > 0.0) {
        float sd = (texture(atlas, uv - offset / size).a - 0.5) * scale + dilate;
        float c = shadow.a * clamp(0.5 + 2.0 * sd / (pixel + softness), 0.0, 1.0);
        sum += vec4(shadow.rgb, 1.0) * (c * (1.0 - sum.a));
    }
    return vec4(sum.a > 0.000001 ? sum.rgb / sum.a : vec3(0.0), sum.a);
}");
            return new Expr($"lfx_sg_ui_glyph({sampler}, {uv}, {tint}, {scale}, {dilate}, {sharpness}, " +
                $"{Num(width)}, {outline}, {underlay}, {offset}, {softness})", 4);
        }

        private static Expr UiDefault(CompileContext ctx, Dictionary<string, object> ui, int kind,
            Dictionary<string, object> node = null)
        {
            // A direct Default node for a different draw kind has the documented inactive white value.
            if (kind != UiKind(ui)) return VecLiteral(1, 1, 1, 1);
            int tintPort = kind == 1 ? 1 : 0;
            string tint = kind >= 1 && kind <= 3 && UiWired(ctx, node, tintPort)
                ? InputWidth(ctx, node, tintPort, 4).Code : UiVector(ui, "tint").Code;
            if (kind == 0) return new Expr(tint, 4);
            string uv = kind == 1 && UiWired(ctx, node, 0) ? InputWidth(ctx, node, 0, 2).Code : UiUV(ctx, ui).Code;
            string sampler = UiTexture(ctx, ui, kind == 4 ? "gradientTexture" : "texture");
            if (kind == 2) return UiSdf(ctx, ui, sampler, uv, tint);
            string sample = $"texture({sampler}, {uv})";
            if (kind == 3) return new Expr($"vec4(({tint}).rgb, ({tint}).a * {sample}.a)", 4);
            return new Expr($"(({tint}) * {UiColor(ctx, ui, sample, kind == 1)})", 4);
        }

        private static Expr? EvaluateUi(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            void Require(int first, int last, bool fragment = false)
            {
                if (slotId < first || slotId > last) throw new InvalidDataException("Invalid UI node output port.");
                if (fragment && ctx.InVertexStage) throw new InvalidDataException("This UI node requires a fragment stage.");
            }
            Expr Default(int kind, int port)
            {
                Require(port, port, true);
                return UiDefault(ctx, UiSnapshot(ctx), kind, node);
            }

            try
            {
                switch (type)
                {
                    case "ElementLayoutUV": Require(0, 0); return UiUV(ctx, UiSnapshot(ctx), true);
                    case "ElementTextureUVNode": Require(0, 0); return UiUV(ctx, UiSnapshot(ctx));
                    case "ElementOpacityNode": Require(0, 0); return VecLiteral(UiScalar(UiSnapshot(ctx), "opacity", min: 0, max: 1));
                    case "ElementTintNode": Require(0, 0); return UiVector(UiSnapshot(ctx), "tint");
                    case "IsForcedGammaNode": Require(0, 0); return VecLiteral(UiFlag(UiSnapshot(ctx), "forcedGamma", true) ? 1 : 0);
                    case "ElementTextureUVSize":
                    {
                        Require(0, 3);
                        string size = $"float(textureSize({UiTexture(ctx, UiSnapshot(ctx))}, 0).{(slotId % 2 == 0 ? "x" : "y")})";
                        return new Expr(slotId < 2 ? size : $"(1.0 / {size})", 1);
                    }
                    case "RenderTypeNode":
                        Require(0, 4);
                        return VecLiteral(slotId == UiKind(UiSnapshot(ctx)) ? 1 : 0);
                    case "RenderTypeBranchNode":
                    {
                        Require(5, 6, true);
                        var ui = UiSnapshot(ctx);
                        int kind = UiKind(ui);
                        Expr color = UiWired(ctx, node, kind) ? InputWidth(ctx, node, kind, 4) : UiDefault(ctx, ui, kind);
                        return slotId == 5 ? Cast(color, 3) : new Expr($"({color.Code}).a", 1);
                    }
                    case "DefaultSolidNode": return Default(0, 0);
                    case "DefaultTextureNode": return Default(1, 2);
                    case "DefaultSDFTextNode": return Default(2, 1);
                    case "DefaultBitmapTextNode": return Default(3, 1);
                    case "DefaultGradientNode": return Default(4, 0);
                    case "SampleElementTextureNode": return UiSample(ctx, UiSnapshot(ctx), node, slotId);
                    default: return null;
                }
            }
            catch (InvalidDataException ex)
            {
                return NodeError(ctx, node, slotId, ex.Message);
            }
        }
    }
}
#endif
