#if UNITY_EDITOR
using System;
using System.Text;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static bool RegisterInterpolator(CompileContext ctx, Doc block, string descriptor)
        {
            if (!descriptor.StartsWith("VertexDescription.", StringComparison.Ordinal) || !descriptor.Contains("#"))
                return false;
            if (ctx.InterpolatorSources.ContainsKey(descriptor))
                NodeError(ctx, block, 0, "Duplicate custom interpolator descriptor.");
            else ctx.InterpolatorSources.Add(descriptor, block);
            return true;
        }

        private static Expr CompileInterpolator(CompileContext ctx, Doc node, int port)
        {
            int width = GetInt(node, "serializedType");
            string name = GetString(node, "customBlockNodeName");
            if (ctx.InVertexStage) return NodeError(ctx, node, port, "A custom interpolator is a fragment input.");
            string descriptor = "VertexDescription." + name + "#" + width;
            if (width < 1 || width > 4 || name.Length == 0 || !ctx.InterpolatorSources.TryGetValue(descriptor, out Doc block))
                return NodeError(ctx, node, port, "Missing matching numeric vertex block for " + descriptor);
            if (!ctx.InterpolatorSlots.TryGetValue(descriptor, out int index))
            {
                if (ctx.Interpolators.Count >= 8)
                    return NodeError(ctx, node, port, "Exceeded the eight custom interpolator budget.");
                var slots = ResolveRefList(ctx, block, "m_Slots");
                if (slots.Count != 1) return NodeError(ctx, block, 0, "Expected one vertex input.");
                ctx.InVertexStage = true;
                Expr value;
                try { value = InputWidth(ctx, block, GetInt(slots[0], "m_Id"), width); }
                finally { ctx.InVertexStage = false; }
                index = ctx.Interpolators.Count;
                ctx.Interpolators.Add(value);
                ctx.InterpolatorSlots.Add(descriptor, index);
            }
            return new Expr("lfxSgInterp" + index, width);
        }

        private static void AppendInterpolators(CompileContext ctx, StringBuilder shader, string direction)
        {
            for (int i = 0; i < ctx.Interpolators.Count; i++)
            {
                int width = ctx.Interpolators[i].Width;
                string type = width == 1 ? "float" : "vec" + width;
                shader.AppendLine($"{direction} {type} lfxSgInterp{i};");
            }
        }
    }
}
#endif
