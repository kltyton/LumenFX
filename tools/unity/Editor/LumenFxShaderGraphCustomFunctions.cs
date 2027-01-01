#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using UnityEngine;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private sealed partial class CompileContext
        {
            public int CustomFunctionCount;
            public int CustomSourceChars;
            public readonly Dictionary<string, int> CustomPrecisions = new Dictionary<string, int>(StringComparer.Ordinal);
        }

        private enum CustomKind { Number, Texture, Sampler }

        private sealed class CustomPort
        {
            public int Id, Width, MatrixSize;
            public int Rows => Math.Max(MatrixSize, 1);
            public string RowType => MatrixSize == 0 ? Glsl : "vec" + MatrixSize;
            public string Name, Value, TextureProperty, TextureName, TexelSize, ScaleTranslate;
            public CustomKind Kind;
            public bool Bare;

            public string Glsl => MatrixSize != 0 ? "mat" + MatrixSize : Width == 1 ? "float" : "vec" + Width;

            public string Hlsl(string precision)
            {
                if (Kind == CustomKind.Texture) return Bare ? "Texture2D" : "UnityTexture2D";
                if (Kind == CustomKind.Sampler) return Bare ? "SamplerState" : "UnitySamplerState";
                if (MatrixSize != 0) return precision + MatrixSize + "x" + MatrixSize;
                return precision + (Width == 1 ? "" : Width.ToString());
            }
        }

        private static bool CustomSymbol(string symbol)
        {
            if (string.IsNullOrEmpty(symbol) || symbol.Length > 128 || symbol.StartsWith("Lfx", StringComparison.Ordinal))
                return false;
            for (int i = 0; i < symbol.Length; i++)
            {
                char c = symbol[i];
                if (c != '_' && !(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z') && !(i > 0 && c >= '0' && c <= '9'))
                    return false;
            }
            return true;
        }

        // Unity's ordering during Inherit propagation is Single < Graph < Half. Resolve Graph
        // only after walking all incoming edges, never by guessing from a filename suffix.
        private static int InheritedPrecision(CompileContext ctx, Dictionary<string, object> node, HashSet<string> seen)
        {
            string id = GetString(node, "m_ObjectId");
            if (ctx.CustomPrecisions.TryGetValue(id, out int result)) return result;
            if (seen.Count >= 128 || !seen.Add(id)) throw new InvalidDataException("Cyclic or excessively deep precision dependency: " + id);
            int precision = GetInt(node, "m_Precision");
            if (GetString(node, "m_Type").EndsWith(".PropertyNode", StringComparison.Ordinal) &&
                ctx.PropertiesById.TryGetValue(RefId(node, "m_Property"), out var prop)) precision = GetInt(prop, "m_Precision");
            switch (precision)
            {
                case 1: result = 0; break;
                case 2: result = 2; break;
                case 3: result = 1; break;
                case 0:
                    result = 3;
                    foreach (var slot in ResolveRefList(ctx, node, "m_Slots"))
                    {
                        if (GetInt(slot, "m_SlotType") != 0) continue;
                        int value = 1;
                        if (ctx.IncomingEdges.TryGetValue((id, GetInt(slot, "m_Id")), out var edge) &&
                            ctx.ObjectsById.TryGetValue(edge.NodeId, out var source))
                            value = InheritedPrecision(ctx, source, seen);
                        result = Math.Min(result, value);
                    }
                    if (result == 3) result = 1;
                    break;
                default: throw new InvalidDataException("Unknown Shader Graph precision " + precision);
            }
            seen.Remove(id);
            ctx.CustomPrecisions.Add(id, result);
            return result;
        }

        private static string CustomPrecision(CompileContext ctx, Dictionary<string, object> node)
        {
            int precision = InheritedPrecision(ctx, node, new HashSet<string>(StringComparer.Ordinal));
            if (precision == 1)
                foreach (var obj in ctx.ObjectsById.Values)
                    if (GetString(obj, "m_Type") == "UnityEditor.ShaderGraph.GraphData")
                    {
                        precision = GetInt(obj, "m_GraphPrecision");
                        break;
                    }
            return precision == 2 ? "half" : "float";
        }

        private static CustomPort ReadCustomPort(CompileContext ctx, Dictionary<string, object> node,
            Dictionary<string, object> slot, bool output, string binding = null)
        {
            var port = new CustomPort
            {
                Id = GetInt(slot, "m_Id"), Name = binding ?? GetString(slot, "m_ShaderOutputName"),
                Bare = GetBool(slot, "m_BareResource", GetInt(node, "m_SGVersion") == 0)
            };
            string type = GetString(slot, "m_Type");
            type = type.Substring(type.LastIndexOf('.') + 1);
            if (!CustomSymbol(port.Name)) throw new InvalidDataException("Invalid HLSL port name '" + port.Name + "' (slot " + port.Id + ")");
            if (slot.ContainsKey("m_StageCapability") && (GetInt(slot, "m_StageCapability") & (ctx.InVertexStage ? 1 : 2)) == 0)
                throw new InvalidDataException("Port " + port.Name + " is unavailable in this stage");
            switch (type)
            {
                case "BooleanMaterialSlot": case "Vector1MaterialSlot": port.Width = 1; break;
                case "Vector2MaterialSlot": case "UVMaterialSlot": port.Width = 2; break;
                case "Vector3MaterialSlot": case "ColorRGBMaterialSlot": case "NormalMaterialSlot":
                case "PositionMaterialSlot": case "ViewDirectionMaterialSlot": port.Width = 3; break;
                case "Vector4MaterialSlot": case "ColorRGBAMaterialSlot": port.Width = 4; break;
                case "Matrix2MaterialSlot": case "Matrix3MaterialSlot": case "Matrix4MaterialSlot":
                    port.MatrixSize = type[6] - '0';
                    break;
                case "Texture2DMaterialSlot": case "Texture2DInputMaterialSlot": port.Kind = CustomKind.Texture; break;
                case "SamplerStateMaterialSlot": port.Kind = CustomKind.Sampler; break;
                default: throw new InvalidDataException("Cannot bind " + type + " on " + port.Name + ". Expose numeric or Texture2D/SamplerState inputs.");
            }
            if (output)
            {
                if (port.Kind != CustomKind.Number) throw new InvalidDataException("Resource output " + port.Name + " cannot be bound to GLSL 330");
                return port;
            }
            if (port.Kind == CustomKind.Texture)
            {
                port.TextureProperty = PropertyIdOfInput(ctx, node, port.Id);
                if (string.IsNullOrEmpty(port.TextureProperty))
                    throw new InvalidDataException("Connect a Texture2D property to " + port.Name);
                port.TextureName = GetPropertyRefName(ctx, port.TextureProperty);
                var tex = ResolveMaterialTextureAsset(ctx, port.TextureProperty, port.TextureName);
                if (tex == null) throw new InvalidDataException("Texture2D is not assigned on " + port.Name);
                port.TexelSize = string.Join(", ", Num(1f / tex.width), Num(1f / tex.height), Num(tex.width), Num(tex.height));
                Vector2 scale = ctx.Material.GetTextureScale(port.TextureName), offset = ctx.Material.GetTextureOffset(port.TextureName);
                port.ScaleTranslate = string.Join(", ", Num(scale.x), Num(scale.y), Num(offset.x), Num(offset.y));
            }
            else if (port.Kind == CustomKind.Number)
            {
                if (port.MatrixSize != 0)
                {
                    if (!ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), port.Id)))
                        port.Value = port.Glsl + "(1.0)";
                    else
                    {
                        Expr source = Input(ctx, node, port.Id);
                        if (source.Code == null || source.MatrixSize != port.MatrixSize)
                            throw new InvalidDataException("Expected " + port.Glsl + " on " + port.Name);
                        port.Value = source.Code;
                    }
                }
                else if (type == "BooleanMaterialSlot" && !ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), port.Id)))
                    port.Value = GetBool(slot, "m_Value") ? "1.0" : "0.0";
                else
                {
                    Expr value = Input(ctx, node, port.Id);
                    if (value.Code == null || value.Width < 1 || value.Width > 4)
                        throw new InvalidDataException("Non-numeric input on " + port.Name);
                    port.Value = Cast(value, port.Width).Code;
                }
            }
            return port;
        }

        private static string BindCustomSampler(CompileContext ctx, Dictionary<string, object> node, CustomPort tex, CustomPort sampler)
        {
            Dictionary<string, object> settings = null;
            if (sampler.Kind == CustomKind.Sampler)
            {
                settings = ReadSamplerStateOverride(ctx, node, sampler.Id, ResolveMaterialTextureAsset(ctx, tex.TextureProperty, tex.TextureName));
                if (settings == null) throw new InvalidDataException("Connect a Sampler State node to " + sampler.Name);
            }
            else if (sampler != tex)
            {
                var stateSource = ResolveMaterialTextureAsset(ctx, sampler.TextureProperty, sampler.TextureName);
                if (stateSource == null) throw new InvalidDataException("Missing texture sampler on " + sampler.Name);
                settings = LumenFxMaterialBuilder.BuildSamplerSettings(stateSource);
            }
            return EnsureMaterialTextureSampler(ctx, tex.TextureProperty, tex.TextureName, settings);
        }

        private static string ExpressionBody(Dictionary<string, object> node, List<CustomPort> inputs,
            List<CustomPort> outputs)
        {
            var provider = ProviderData(node, "ExpressionProvider")
                ?? throw new InvalidDataException("Missing ExpressionProvider reference");
            string source = GetString(provider, "m_expression");
            if (string.IsNullOrWhiteSpace(source) || source.Length > 4096 ||
                source.IndexOfAny(new[] { ';', '{', '}', '#', '\\', '"', '\'', '\0' }) >= 0 ||
                source.Contains("//") || source.Contains("/*") || source.Contains("*/"))
                throw new InvalidDataException("Expected a single bounded HLSL expression without comments or directives");
            string type = GetString(provider, "m_type");
            bool Matches(CustomPort port) => port.Kind == CustomKind.Number && port.MatrixSize == 0
                && port.Hlsl("float") == type;
            if (outputs.Count != 1 || outputs[0].Id != 0 || !Matches(outputs[0]) || !inputs.TrueForAll(Matches))
                throw new InvalidDataException("Expression slots disagree with the declared float or vector type");
            return outputs[0].Name + " = (" + source + ");";
        }

        private static Expr CompileCustomFunction(CompileContext ctx, Dictionary<string, object> node, int slotId,
            bool expression = false)
        {
            string name = expression ? "ShaderGraphExpression" : GetString(node, "m_FunctionName");
            try
            {
                if (!CustomSymbol(name)) throw new InvalidDataException("Invalid HLSL function name");
                if (++ctx.CustomFunctionCount > 32) throw new InvalidDataException("Custom Function graph budget exceeded (32 calls)");
                string precision = CustomPrecision(ctx, node);
                var inputs = new List<CustomPort>();
                var outputs = new List<CustomPort>();
                var ids = new HashSet<int>();
                var names = new HashSet<string>(StringComparer.Ordinal);
                foreach (var slot in ResolveRefList(ctx, node, "m_Slots"))
                {
                    int direction = GetInt(slot, "m_SlotType");
                    if (direction != 0 && direction != 1) throw new InvalidDataException("Invalid port direction");
                    bool output = direction == 1;
                    CustomPort port = ReadCustomPort(ctx, node, slot, output,
                        expression && output ? "ExpressionResult" : null);
                    if (!ids.Add(port.Id) || !names.Add(port.Name)) throw new InvalidDataException("Duplicate Custom Function port " + port.Name);
                    (output ? outputs : inputs).Add(port);
                }
                if (inputs.Count > 24 || outputs.Count > 8 || !outputs.Exists(p => p.Id == slotId))
                    throw new InvalidDataException("Expected up to 24 inputs and 1–8 numeric outputs, including requested slot " + slotId);
                var reader = new HlslSource(precision);
                int mode = expression ? 1 : GetInt(node, "m_SourceType");
                string text;
                if (expression) text = reader.Body(ExpressionBody(node, inputs, outputs), ctx.SourcePath);
                else if (mode == 1) text = reader.Body(GetString(node, "m_FunctionBody"), ctx.SourcePath);
                else if (mode == 0) text = reader.FileSource(GetString(node, "m_FunctionSource"));
                else throw new InvalidDataException("Unknown Custom Function source type " + mode);
                if (reader.UsesClip && ctx.InVertexStage)
                    throw new InvalidDataException("clip is only allowed in fragment functions.");
                string hlsl = HlslSource.PipelineDefines(ctx, text) + CustomLightingPrelude(ctx, text)
                    + CustomEntry(inputs, outputs, name, precision, mode == 1, text);
                var fingerprint = new StringBuilder(reader.Dependencies);
                foreach (var p in inputs) fingerprint.Append("in ").Append(p.Id).Append(' ').Append(p.Name).Append(' ').AppendLine(p.Hlsl(precision));
                foreach (var p in outputs) fingerprint.Append("out ").Append(p.Id).Append(' ').Append(p.Name).Append(' ').AppendLine(p.Hlsl(precision));
                string glsl = HlslTools.Convert(hlsl, fingerprint.ToString(), ctx.InVertexStage, out string key);
                string function = LinkCustomProgram(glsl, key, inputs, outputs,
                    (t, s) => BindCustomSampler(ctx, node, t, s), out string call);
                if ((ctx.CustomSourceChars += function.Length) > 512 * 1024) throw new InvalidDataException("Custom Function GLSL graph budget exceeded");
                ctx.AddFunction(function);
                string id = GetString(node, "m_ObjectId");
                for (int i = 0; i < outputs.Count; i++)
                    ctx.CompiledSlots[(id, outputs[i].Id, ctx.InVertexStage)] = new Expr(call + ".v" + i, outputs[i].Width, outputs[i].MatrixSize);
                return ctx.CompiledSlots[(id, slotId, ctx.InVertexStage)];
            }
            catch (Exception ex) when (ex is IOException || ex is InvalidDataException || ex is UnauthorizedAccessException ||
                ex is ArgumentException || ex is InvalidOperationException || ex is NotSupportedException ||
                ex is TimeoutException || ex is System.ComponentModel.Win32Exception)
            {
                return NodeError(ctx, node, slotId, "Custom Function " + name + ": " + ex.Message);
            }
        }
    }
}
#endif
