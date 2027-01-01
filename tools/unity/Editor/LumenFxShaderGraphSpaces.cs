#if UNITY_EDITOR
using System;
using System.Collections.Generic;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static Expr Matrix(string code, int size) => new Expr(code, 0, size);

        private static Expr MatrixLiteral(Dictionary<string, object> source, int size, bool packed)
        {
            var rows = new string[size];
            for (int i = 0; i < size; i++)
            {
                var values = new float[size];
                for (int j = 0; j < size; j++)
                {
                    values[j] = packed
                        ? VecComponent(source, "m_Value", $"e{i}{j}", VecComponent(source, "m_Value", $"m{i}{j}"))
                        : VecComponent(source, "m_Row" + i, "xyzw"[j].ToString());
                }
                rows[i] = VecLiteral(values).Code;
            }
            return Matrix($"transpose(mat{size}({string.Join(", ", rows)}))", size);
        }

        private static Expr Multiply(CompileContext ctx, Dictionary<string, object> node, int slotId)
        {
            Expr a = Input(ctx, node, 0), b = Input(ctx, node, 1);
            if (a.MatrixSize == 0 && b.MatrixSize == 0) return Binary(ctx, node, 0, 1, "*");
            if (a.MatrixSize != 0 && b.MatrixSize != 0)
            {
                int size = Math.Min(a.MatrixSize, b.MatrixSize);
                return Matrix($"(mat{size}({a.Code}) * mat{size}({b.Code}))", size);
            }
            int n = Math.Max(a.MatrixSize, b.MatrixSize);
            Expr vec = a.MatrixSize == 0 ? a : b;
            if (vec.Width < 1 || vec.Width > 4)
                return NodeError(ctx, node, slotId, "Multiply requires a matrix or numeric vector.");
            string v = Cast(vec, n).Code;
            return new Expr(a.MatrixSize == 0 ? $"(({v}) * ({b.Code}))" : $"(({a.Code}) * ({v}))", n);
        }

        private static Expr? EvaluateSpace(CompileContext ctx, Dictionary<string, object> node, int slotId, string type)
        {
            switch (type)
            {
                case "ObjectNode":
                {
                    if (slotId == 0) return new Expr($"({ModelMatrix(ctx)})[3].xyz", 3);
                    if (slotId == 1)
                    {
                        ctx.AddFunction(@"vec3 lfx_sg_scale(mat3 frame) {
    return vec3(length(frame[0]),length(frame[1]),length(frame[2]));
}");
                        return new Expr($"lfx_sg_scale({SpaceBasis(ctx, 0)})", 3);
                    }
                    return NodeError(ctx, node, slotId, "World bounds require a renderer AABB. Only position and scale are available.");
                }
                case "TransformationMatrixNode":
                {
                    int index = GetInt(node, "m_MatrixType");
                    if (!node.ContainsKey("m_MatrixType") && node.ContainsKey("m_matrix"))
                        return NodeError(ctx, node, slotId, "Re-save the legacy matrix with the current Shader Graph package.");
                    if ((uint)index >= 8) return NodeError(ctx, node, slotId, "Invalid matrix type.");
                    int frame = index / 2;
                    if (!ctx.InVertexStage)
                    {
                        ctx.FragmentNeedsModelView |= frame == 1 || frame == 3;
                        ctx.FragmentNeedsProjection |= frame >= 2;
                    }
                    const string view = "(ModelViewMat * mat4(1,0,0,0,0,1,0,0,0,0,-1,0,0,0,0,1))";
                    string matrix = frame == 0 ? ModelMatrix(ctx) : frame == 1 ? view
                        : frame == 2 ? "ProjMat" : $"(ProjMat * {view})";
                    if ((index & 1) != 0)
                    {
                        ctx.AddFunction(@"mat4 lfx_sg_inverse4(mat4 m) {
    return abs(determinant(m)) > 1e-20 ? inverse(m) : mat4(0.0);
}");
                        matrix = $"lfx_sg_inverse4({matrix})";
                    }
                    return Matrix(matrix, 4);
                }
                case "Matrix2Node":
                case "Matrix3Node":
                case "Matrix4Node":
                    return MatrixLiteral(node, type[6] - '0', false);
                case "MatrixConstructionNode":
                {
                    if (slotId < 4 || slotId > 6) return NodeError(ctx, node, slotId, "Expected a 2x2, 3x3 or 4x4 output.");
                    int n = 8 - slotId;
                    var lanes = new string[n];
                    for (int i = 0; i < n; i++) lanes[i] = Cast(InputWidth(ctx, node, i, 4), n).Code;
                    string m = $"mat{n}({string.Join(", ", lanes)})";
                    return Matrix(GetInt(node, "m_Axis") == 0 ? $"transpose({m})" : m, n);
                }
                case "MatrixDeterminantNode":
                case "MatrixTransposeNode":
                case "MatrixSplitNode":
                {
                    Expr input = Input(ctx, node, 0);
                    int n = input.MatrixSize;
                    if (n == 0) return NodeError(ctx, node, slotId, "Connect a matrix to the input.");
                    if (type == "MatrixTransposeNode") return Matrix($"transpose({input.Code})", n);
                    if (type == "MatrixDeterminantNode") return new Expr($"determinant({input.Code})", 1);
                    if (slotId < 1 || slotId > n) return new Expr($"vec{n}(0.0)", n);
                    string m = GetInt(node, "m_Axis") == 0 ? $"transpose({input.Code})" : input.Code;
                    return new Expr($"({m})[{slotId - 1}]", n);
                }
                case "TransformNode":
                {
                    int from = GetConversionMode(node, "from", "m_From"), to = GetConversionMode(node, "to", "m_To");
                    int mode = GetInt(node, "m_ConversionType");
                    if (from < 0 || from > 4 || to < 0 || to > 4 || mode < 0 || mode > 2)
                        return NodeError(ctx, node, slotId, "Unsupported coordinate space. Use Object, View, World, Tangent or Absolute World.");
                    string x = InputWidth(ctx, node, 0, 3).Code;
                    if (from == to) return new Expr(x, 3);
                    // Express both frames relative to the exact same surface point.  This also
                    // keeps per-instance origins and camera-relative translations out of normals.
                    string linear = $"(lfx_sg_inv({SpaceBasis(ctx, to)}) * {SpaceBasis(ctx, from)})";
                    ctx.AddFunction(@"mat3 lfx_sg_inv(mat3 m) {
    return abs(determinant(m)) > 1e-12 ? inverse(m) : transpose(m);
}");
                    if (mode == 0)
                        return new Expr($"({EvaluatePosition(ctx, to).Code} + {linear} * (({x}) - ({EvaluatePosition(ctx, from).Code})))", 3);
                    if (mode == 2) linear = $"transpose(lfx_sg_inv({linear}))";
                    string result = $"({linear} * ({x}))";
                    return new Expr(GetBool(node, "m_Normalize", true) ? $"lfx_sg_safe_norm({result}, vec3(0.0))" : result, 3);
                }
                case "ViewVectorNode":
                {
                    int space = GetInt(node, "m_Space");
                    if (space == 1) return new Expr($"(-{EvaluatePosition(ctx, 1).Code})", 3);
                    string p = ctx.InVertexStage ? "lfxVertexMaterialPosition" : "effectPosition";
                    if (space == 0)
                    {
                        ctx.NeedsVertexBasis = true;
                        if (!ctx.InVertexStage) ctx.NeedsFragmentObjBasis = true;
                        return new Expr(ctx.InVertexStage ? $"lfx_sg_mc_dir_to_object(-{p})" : $"lfx_sg_frag_mc_dir_to_object(-{p})", 3);
                    }
                    if (space == 3)
                    {
                        SpaceBasis(ctx, space);
                        return new Expr(ctx.InVertexStage ? $"lfx_sg_world_to_tangent(-{p})" : $"lfx_sg_frag_world_to_tangent(-{p})", 3);
                    }
                    return new Expr($"lfx_sg_mc_to_unity_dir(-{p})", 3);
                }
                case "VertexIDNode":
                case "InstanceIDNode":
                    if (!ctx.InVertexStage)
                        return NodeError(ctx, node, slotId, "Draw-local vertex/instance IDs require a vertex output. Use a particle attribute in fragments.");
                    return new Expr(type == "VertexIDNode" ? "float(gl_VertexID)" : "float(gl_InstanceID)", 1);
                default: return null;
            }
        }

        // Reconstruct the original camera-relative transform at the displaced surface point.
        private static string ModelMatrix(CompileContext ctx)
        {
            ctx.AddFunction(@"mat4 lfx_sg_model(mat3 basisMC, vec3 worldPosition, vec3 localPosition) {
    mat3 linear = mat3(1,0,0,0,1,0,0,0,-1) * basisMC;
    mat4 model = mat4(linear);
    model[3] = vec4(worldPosition - linear * localPosition, 1.0);
    return model;
}");
            return $"lfx_sg_model({SpaceBasis(ctx, 0)}, {EvaluatePosition(ctx, 2).Code}, {EvaluatePosition(ctx, 0).Code})";
        }

        // Columns carry source-space axes in the renderer's camera-relative frame.
        private static string SpaceBasis(CompileContext ctx, int space)
        {
            if (space == 0)
            {
                ctx.NeedsVertexBasis = true;
                if (ctx.InVertexStage)
                    return "mat3(lfx_sg_object_dir_to_mc(vec3(1,0,0)),lfx_sg_object_dir_to_mc(vec3(0,1,0)),lfx_sg_object_dir_to_mc(vec3(0,0,1)))";
                ctx.NeedsFragmentObjBasis = true;
                return "mat3(lfxSgObjXMC, lfxSgObjYMC, lfxSgObjZMC)";
            }
            if (space == 1)
            {
                if (!ctx.InVertexStage) ctx.FragmentNeedsModelView = true;
                return "lfx_sg_inv(mat3(ModelViewMat))";
            }
            if (space == 3)
            {
                ctx.NeedsVertexBasis = true;
                if (ctx.InVertexStage)
                    return "mat3(lfxVertexMaterialTangent.xzy, lfxVertexMaterialBinormal.xzy, lfxVertexMaterialNormal.xzy)";
                ctx.NeedsFragmentNormal = ctx.NeedsFragmentBasis = true;
                return "mat3(lfx_sg_frag_world_mc_tangent(), lfx_sg_frag_world_mc_bitangent(), lfx_sg_frag_world_mc_normal())";
            }
            return "mat3(1,0,0,0,1,0,0,0,-1)";
        }
    }
}
#endif
