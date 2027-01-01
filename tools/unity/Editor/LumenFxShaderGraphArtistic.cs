#if UNITY_EDITOR
using System.Collections.Generic;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static Expr? EvaluateArtistic(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            string V(int port, int width = 1) => InputWidth(ctx, node, port, width).Code;
            switch (type)
            {
                case "ReplaceColorNode":
                case "ColorMaskNode":
                {
                    bool replace = type == "ReplaceColorNode";
                    string x = V(0, 3), target = V(1, 3), range = V(replace ? 3 : 2), fade = V(replace ? 5 : 4);
                    string weight = $"clamp((distance({x}, {target}) - {range}) / max(1e-5, {fade}), 0.0, 1.0)";
                    return replace ? new Expr($"mix({V(2, 3)}, {x}, {weight})", 3) : new Expr($"(1.0 - {weight})", 1);
                }
                case "ChannelMixerNode":
                {
                    if (!node.TryGetValue("m_ChannelMixer", out object raw) || !(raw is Dictionary<string, object> mixer))
                        return NodeError(ctx, node, slotId, "Missing channel mixer coefficients.");
                    string Axis(string key) => VecLiteral(VecComponent(mixer, key, "x"), VecComponent(mixer, key, "y"), VecComponent(mixer, key, "z")).Code;
                    return new Expr($"(({V(0, 3)}) * mat3({Axis("outRed")}, {Axis("outGreen")}, {Axis("outBlue")}))", 3);
                }
                case "BlendNode":
                {
                    int width = DynamicWidth(Input(ctx, node, 0).Width, Input(ctx, node, 1).Width);
                    int mode = GetInt(node, "m_BlendMode");
                    string operation = BlendOperation(mode);
                    if (operation == null) return NodeError(ctx, node, slotId, "Unknown blend equation.");
                    string function = "lfx_sg_blend_" + mode;
                    ctx.AddFunction($"float {function}(float x, float y) {{ return {operation}; }}");
                    if (width != 1)
                    {
                        string[] lanes = new string[width];
                        for (int i = 0; i < width; i++) lanes[i] = $"{function}(a[{i}], b[{i}])";
                        ctx.AddFunction($"vec{width} {function}(vec{width} a, vec{width} b) {{ return vec{width}({string.Join(", ", lanes)}); }}");
                    }
                    string a = V(0, width);
                    return new Expr($"mix({a}, {function}({a}, {V(1, width)}), {V(3)})", width);
                }
                case "FadeTransitionNode":
                    if (ctx.InVertexStage) return NodeError(ctx, node, slotId, "Fade Transition requires a fragment output.");
                    return new Expr($"clamp(({V(2)}) + ({V(3)}) * (({V(1)}) + ({V(2)}) - 1.0), 0.0, 1.0)", 1);
                case "NormalStrengthNode":
                {
                    string normal = V(0, 3), strength = V(1);
                    return new Expr($"vec3(({normal}).xy * ({strength}), mix(1.0, ({normal}).z, clamp({strength}, 0.0, 1.0)))", 3);
                }
                case "NormalUnpackNode":
                case "NormalReconstructZNode":
                {
                    string xy;
                    if (type == "NormalUnpackNode")
                    {
                        string p = V(0, 4);
                        if (GetInt(node, "m_NormalMapSpace") == 1) return new Expr($"(({p}).xyz * 2.0 - 1.0)", 3);
                        xy = $"(({p}).rg * vec2(({p}).a, 1.0) * 2.0 - 1.0)";
                    }
                    else xy = V(0, 2);
                    ctx.AddFunction("vec3 lfx_sg_unit_z(vec2 xy) { return vec3(xy, sqrt(max(0.0, 1.0 - dot(xy, xy)))); }");
                    return new Expr($"lfx_sg_unit_z({xy})", 3);
                }
                case "NormalBlendNode":
                {
                    string a = V(0, 3), b = V(1, 3);
                    if (GetInt(node, "m_BlendMode") == 0 && GetString(node, "m_Type") != "UnityEditor.ShaderGraph.BlendNormalRNM")
                        return new Expr($"normalize(vec3(({a}).xy + ({b}).xy, ({a}).z * ({b}).z))", 3);
                    ctx.AddFunction(@"vec3 lfx_sg_reorient(vec3 baseNormal, vec3 detail) {
    vec3 halfAxis = baseNormal + vec3(0, 0, 1);
    vec3 reflected = detail * vec3(-1,-1,1);
    return halfAxis * (dot(halfAxis, reflected) / max(halfAxis.z, 1e-6)) - reflected;
}");
                    return new Expr($"lfx_sg_reorient({a}, {b})", 3);
                }
                case "NormalFromHeightNode":
                {
                    if (ctx.InVertexStage) return NodeError(ctx, node, slotId, "Height gradients require a fragment output.");
                    string normal = EvaluateNormalKind(ctx, 2, 2).Code;
                    ctx.AddFunction(@"vec3 lfx_sg_height(vec3 pos, vec3 n, float h, float scale) {
    vec3 du = dFdx(pos), dv = dFdy(pos);
    vec3 up = cross(dv, n), vp = cross(n, du);
    float area = dot(up, du);
    vec3 gradient = (up*dFdx(h) + vp*dFdy(h)) * (sign(area) / max(abs(area),1e-12));
    return lfx_sg_safe_norm(n - scale*gradient, n);
}");
                    string bumped = $"lfx_sg_height({EvaluatePosition(ctx, 2).Code}, {normal}, {V(0)}, {V(2)})";
                    if (GetInt(node, "m_OutputSpace") == 1) return new Expr(bumped, 3);
                    ctx.NeedsFragmentBasis = true;
                    return new Expr($"lfx_sg_frag_world_to_tangent(lfx_sg_mc_to_unity_dir({bumped}))", 3);
                }
                case "EllipseNode":
                case "RectangleNode":
                case "RoundedRectangleNode":
                case "PolygonNode":
                case "RoundedPolygonNode":
                case "CheckerboardNode":
                {
                    if (ctx.InVertexStage) return NodeError(ctx, node, slotId, "Antialiasing uses derivatives. Connect to a fragment output.");
                    if (type == "CheckerboardNode")
                    {
                        ctx.AddFunction(@"vec3 lfx_sg_check(vec2 p, vec3 a, vec3 b) {
    vec2 footprint = max(fwidth(p), vec2(1e-5));
    vec2 lo = abs(fract(p - 0.5*footprint) - 0.5);
    vec2 hi = abs(fract(p + 0.5*footprint) - 0.5);
    vec2 avg = (hi - lo) / footprint;
    return mix(a, b, clamp(0.5 + 0.5*avg.x*avg.y, 0.0, 1.0));
}");
                        return new Expr($"lfx_sg_check(({V(0, 2)}) * ({V(3, 2)}), {V(1, 3)}, {V(2, 3)})", 3);
                    }
                    bool polygon = type == "PolygonNode", rounded = type == "RoundedPolygonNode";
                    int offset = polygon || type == "EllipseNode" ? 2 : 1;
                    string size = $"vec2({V(offset)}, {V(offset + 1)})";
                    string radius = type == "RoundedRectangleNode" ? V(3) : rounded ? V(4) : "0.0";
                    string sides = polygon ? V(1) : rounded ? V(3) : type == "EllipseNode" ? "0.0" : "-1.0";
                    ctx.AddFunction(@"float lfx_sg_shape(vec2 uv, vec2 size, float r, float sides) {
    vec2 p = (2.0*uv-1.0) / max(abs(size),vec2(1e-6));
    float d;
    r = clamp(r,0.0,1.0);
    if (sides < 0.0) {
        vec2 q = abs(p) - (1.0-r);
        d = length(max(q,vec2(0))) + min(max(q.x,q.y),0.0) - r;
    } else if (sides < 1.0) d = length(p) - 1.0;
    else {
        float halfArc = 3.14159265/max(sides,3.0);
        float theta = mod(atan(p.x,p.y+1e-12)+halfArc,2.0*halfArc)-halfArc;
        vec2 local = length(p)*vec2(cos(theta),abs(sin(theta)));
        float apothem = (1.0-r)*cos(halfArc);
        vec2 q = local-vec2(apothem,apothem*tan(halfArc));
        d = (q.y > 0.0 ? length(q) : q.x)-r;
    }
    return clamp(0.5-d/max(fwidth(d),1e-6),0.0,1.0);
}");
                    return new Expr($"lfx_sg_shape({V(0, 2)}, {size}, {radius}, {sides})", 1);
                }
                default: return null;
            }
        }

        // Scalar equations are reused per channel, including HDR and mixed scalar/vector inputs.
        private static string BlendOperation(int mode)
        {
            switch (mode)
            {
                case 0: return "1.0 - (1.0-y)/max(x,1e-12)";
                case 1: return "min(x,y)";
                case 2: return "abs(x-y)";
                case 3: return "x / max(1.0-y,1e-12)";
                case 4: return "x / (y + 1e-12)";
                case 5: return "x+y-2.0*x*y";
                case 6: return "y < 0.5 ? 2.0*x*y : 1.0-2.0*(1.0-x)*(1.0-y)";
                case 7: return "step(1.0,x+y)";
                case 8: return "max(x,y)";
                case 9: return "x+y-1.0";
                case 10: return "x+y";
                case 11: return "clamp(x+2.0*y-1.0,0.0,1.0)";
                case 12: return "2.0*x+y-1.0";
                case 13: return "x*y";
                case 14: return "1.0-abs(1.0-x-y)";
                case 15: return "x < 0.5 ? 2.0*x*y : 1.0-2.0*(1.0-x)*(1.0-y)";
                case 16: return "x < 0.5 ? min(2.0*x,y) : max(2.0*x-1.0,y)";
                case 17: return "x+y-x*y";
                case 18: return "x+(2.0*y-1.0)*(y < 0.5 ? x*(1.0-x) : sqrt(max(x,0.0))-x)";
                case 19: return "x-y";
                case 20: return "y < 0.5 ? 1.0-(1.0-x)/max(2.0*y,1e-12) : x/max(2.0-2.0*y,1e-12)";
                case 21: return "y";
                default: return null;
            }
        }
    }
}
#endif
