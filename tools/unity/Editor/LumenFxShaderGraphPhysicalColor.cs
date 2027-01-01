#if UNITY_EDITOR
using System.Collections.Generic;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // Linear normal-incidence reflectances in Shader Graph's serialized material order.
        private static readonly float[][] ConductorF0 = {
            new[] { .560f, .570f, .580f }, new[] { .972f, .960f, .915f },
            new[] { .913f, .921f, .925f }, new[] { 1f, .766f, .336f },
            new[] { .955f, .637f, .538f }, new[] { .550f, .556f, .554f },
            new[] { .660f, .609f, .526f }, new[] { .542f, .497f, .449f },
            new[] { .662f, .655f, .634f }, new[] { .672f, .637f, .585f }
        };

        private static Expr? EvaluatePhysicalColor(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            string Read(int id, int width = 1) => InputWidth(ctx, node, id, width).Code;
            switch (type)
            {
                case "MetalReflectanceNode":
                {
                    int index = GetInt(node, "m_Material");
                    if ((uint)index >= ConductorF0.Length)
                        return NodeError(ctx, node, slotId, "Unknown metal reflectance preset.");
                    return VecLiteral(ConductorF0[index]);
                }
                case "DielectricSpecularNode":
                {
                    if (!node.TryGetValue("m_Material", out var raw) || !(raw is Dictionary<string, object> preset))
                        return NodeError(ctx, node, slotId, "Missing dielectric material settings.");
                    switch (GetInt(preset, "type"))
                    {
                        case 0: return VecLiteral(.034f + .014f * GetFloat(preset, "range", .5f));
                        case 1: return VecLiteral(.030f);
                        case 2: return VecLiteral(.020f);
                        case 3: return VecLiteral(.018f);
                        case 4: return VecLiteral(.040f);
                        case 5:
                            float ior = GetFloat(preset, "indexOfRefraction", 1f);
                            if (!(ior > 0f) || float.IsInfinity(ior))
                                return NodeError(ctx, node, slotId, "Refractive index must be positive and finite.");
                            float ratio = (ior - 1f) / (ior + 1f);
                            return VecLiteral(ratio * ratio);
                        default: return NodeError(ctx, node, slotId, "Unknown dielectric material preset.");
                    }
                }
                case "BlackbodyNode":
                    // Evaluate in the shader. Temperature may itself be a map or an animated port.
                    ctx.AddFunction(@"vec3 lfx_sg_kelvin(float k) {
    if (k <= 0.0) return vec3(0.0);
    float slope = inversesqrt(k) / k;
    float logK = log(k);
    float green = k > 6500.0 ? 184.0 + 35200000.0 * slope : 100.04 * logK - 623.6;
    vec3 rgb = vec3(148.0 + 56100000.0 * slope, green, 194.18 * logK - 1448.6);
    return clamp(rgb / 255.0, 0.0, 1.0) * min(1.0, k * .001);
}");
                    return new Expr($"lfx_sg_kelvin({Read(0)})", 3);
                case "WhiteBalanceNode":
                    // CAT02 in linear RGB. Form the relative white directly in homogeneous xyY
                    // to avoid dividing by the white point's y coordinate twice.
                    ctx.AddFunction(@"vec3 lfx_sg_adapt_d65(vec3 rgb, float temperature, float tint) {
    float x = .31271 - temperature / (temperature < 0.0 ? 6.0 : 12.0);
    float y = x * (2.87 - 3.0*x) - .27509507 + tint / 12.0;
    vec3 chromaticity = vec3(x, y, 1.0 - x - y);
    vec3 cones = chromaticity * mat3(.7328,.4296,-.1624, -.7036,1.6975,.0061, .003,.0136,.9834);
    vec3 gain = vec3(.949237,1.03542,1.08728) * y / cones;
    vec3 adapted = gain * (rgb * mat3(.390405,.549941,.00892632, .0708416,.963172,.00135775, .0231082,.128021,.936245));
    return adapted * mat3(2.85847,-1.62879,-.024891, -.210182,1.15820,.000324281, -.041812,-.118169,1.06867);
}");
                    return new Expr($"lfx_sg_adapt_d65({Read(0, 3)}, {Read(1)}, {Read(2)})", 3);
                default: return EvaluateUi(ctx, node, slotId, type)
                    ?? EvaluateHostInputs(ctx, node, slotId, type)
                    ?? EvaluateAtlas(ctx, node, slotId, type);
            }
        }
    }
}
#endif
