#if UNITY_EDITOR
using System;
using System.Collections.Generic;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // Shader Graph promotes scalars, then narrows vector inputs to the smallest connected width.
        private static int DynamicWidth(int a, int b) => a == 1 ? b : b == 1 ? a : Math.Min(a, b);

        private static Expr Predicate(string condition) => new Expr($"(({condition}) ? 1.0 : 0.0)", 1);

        private static Expr? EvaluateExtended(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            Expr In(int port) => Input(ctx, node, port);
            string V(int port, int width = 1) => InputWidth(ctx, node, port, width).Code;
            switch (type)
            {
                case "ConstantNode":
                {
                    double[] constants = { Math.PI, 2 * Math.PI, (1 + Math.Sqrt(5)) / 2, Math.E, Math.Sqrt(2) };
                    int index = GetInt(node, "m_constant");
                    if ((uint)index >= constants.Length) return NodeError(ctx, node, slotId, "Unknown mathematical constant.");
                    return VecLiteral((float)constants[index]);
                }
                case "DegreesToRadiansNode": return UnaryFn(ctx, node, 0, "radians");
                case "RadiansToDegreesNode": return UnaryFn(ctx, node, 0, "degrees");
                case "Arctangent2Node": return BinaryFn(ctx, node, 0, 1, "atan");
                case "HyperbolicCosineNode": return UnaryFn(ctx, node, 0, "cosh");
                case "HyperbolicSineNode": return UnaryFn(ctx, node, 0, "sinh");
                case "HyperbolicTangentNode": return UnaryFn(ctx, node, 0, "tanh");
                case "ReciprocalSquareRootNode": return UnaryFn(ctx, node, 0, "inversesqrt");
                case "ReflectionNode": return BinaryFn(ctx, node, 0, 1, "reflect");
                case "NoiseSineWaveNode":
                {
                    Expr x = In(0);
                    string range = V(1, 2);
                    // Deterministic lane-local hash. Noise seeds differ across render backends.
                    string hash = $"fract(sin(({x.Code}) * 41.371 + 13.917) * 6973.295)";
                    return new Expr($"(sin({x.Code}) + ({range}).x + (({range}).y - ({range}).x) * {hash})", x.Width);
                }
                case "DDXNode":
                case "DDYNode":
                case "DDXYNode":
                    if (ctx.InVertexStage) return NodeError(ctx, node, slotId, "Derivatives require a fragment output.");
                    return UnaryFn(ctx, node, 0, type == "DDXNode" ? "dFdx" : type == "DDYNode" ? "dFdy" : "fwidth");
                case "ProjectionNode":
                case "RejectionNode":
                case "SphereMaskNode":
                case "PosterizeNode":
                {
                    int w = DynamicWidth(In(0).Width, In(1).Width);
                    string a = V(0, w), b = V(1, w);
                    if (type == "SphereMaskNode")
                        return new Expr($"(1.0 - clamp((distance({a}, {b}) - {V(2)}) / max(1.0 - {V(3)}, 1e-6), 0.0, 1.0))", 1);
                    if (type == "PosterizeNode") return new Expr($"(floor(({a}) * ({b})) / ({b}))", w);
                    string projection = $"(({b}) * (dot({a}, {b}) / max(dot({b}, {b}), 1e-20)))";
                    return new Expr(type == "ProjectionNode" ? projection : $"(({a}) - {projection})", w);
                }
                case "RotateAboutAxisNode":
                {
                    ctx.AddFunction(@"vec3 lfx_sg_axis(vec3 p, vec3 a, float angle) {
    if (dot(a, a) < 1e-20) return p;
    a = normalize(a);
    float c = cos(angle);
    return c*p + (1.0-c)*a*dot(p,a) + sin(angle)*cross(a,p);
}");
                    string angle = GetInt(node, "m_Unit") == 1 ? $"radians({V(2)})" : V(2);
                    return new Expr($"lfx_sg_axis({V(0, 3)}, {V(1, 3)}, {angle})", 3);
                }
                case "RandomRangeNode":
                    return new Expr($"mix({V(1)}, {V(2)}, fract(sin(dot({V(0, 2)}, vec2(12.9898, 78.233))) * 43758.5453))", 1);
                case "SquareWaveNode":
                case "TriangleWaveNode":
                case "SawtoothWaveNode":
                {
                    Expr x = In(0);
                    if (type == "SquareWaveNode") return new Expr($"(1.0 - 2.0 * roundEven(fract({x.Code})))", x.Width);
                    string saw = $"(2.0 * (fract(({x.Code}) + 0.5) - 0.5))";
                    return new Expr(type == "TriangleWaveNode" ? $"(2.0 * abs({saw}) - 1.0)" : saw, x.Width);
                }
                case "IsNanNode": return Predicate($"isnan({V(0)})");
                case "IsInfiniteNode": return Predicate($"isinf({V(0)})");
                case "IsFrontFaceNode":
                    if (ctx.InVertexStage) return NodeError(ctx, node, slotId, "Face orientation requires a fragment output.");
                    return Predicate("gl_FrontFacing");
                case "AllNode":
                case "AnyNode":
                {
                    Expr x = In(0);
                    if (x.Width == 1) return Predicate($"({x.Code}) != 0.0");
                    string op = type == "AllNode" ? "all" : "any";
                    return Predicate($"{op}(notEqual({x.Code}, vec{x.Width}(0.0)))");
                }
                case "NotNode": return Predicate($"({V(0)}) == 0.0");
                case "OrNode": return Predicate($"({V(0)}) != 0.0 || ({V(1)}) != 0.0");
                case "AndNode": return Predicate($"({V(0)}) != 0.0 && ({V(1)}) != 0.0");
                case "NandNode": return Predicate($"({V(0)}) == 0.0 || ({V(1)}) == 0.0");
                case "AppendVectorNode":
                {
                    Expr a = In(0), b = In(1);
                    // Even a Color on A leaves one channel for B. Narrow A first, then fill the remaining lanes.
                    int left = Math.Min(a.Width, 3);
                    int right = Math.Min(b.Width, 4 - left);
                    return new Expr($"vec{left + right}({Cast(a, left).Code}, {Cast(b, right).Code})", left + right);
                }
                case "FlipNode":
                {
                    Expr x = In(0);
                    string[] lanes = { "Red", "Green", "Blue", "Alpha" };
                    float[] signs = new float[x.Width];
                    for (int i = 0; i < signs.Length; i++) signs[i] = GetBool(node, "m_" + lanes[i] + "Channel") ? -1f : 1f;
                    return new Expr($"(({x.Code}) * {VecLiteral(signs).Code})", x.Width);
                }
                default:
                    return EvaluateSpace(ctx, node, slotId, type) ?? EvaluateArtistic(ctx, node, slotId, type)
                        ?? EvaluateSampling(ctx, node, slotId, type) ?? EvaluateScene(ctx, node, slotId, type)
                        ?? EvaluatePhysicalColor(ctx, node, slotId, type);
            }
        }
    }
}
#endif
