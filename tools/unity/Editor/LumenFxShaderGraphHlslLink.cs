#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // The bridge transports numeric ports as shader IO. Texture/sampler pairs are recovered
        // from SPIR-V after inlining, so different sampler states used by one texture stay distinct.
        private const string CustomPrelude = @"
#define SAMPLE_TEXTURE2D(T,S,U) (T).Sample((S),(U))
#define SAMPLE_TEXTURE2D_LOD(T,S,U,L) (T).SampleLevel((S),(U),(L))
#define SAMPLE_TEXTURE2D_BIAS(T,S,U,B) (T).SampleBias((S),(U),(B))
#define SAMPLE_TEXTURE2D_GRAD(T,S,U,X,Y) (T).SampleGrad((S),(U),(X),(Y))
struct UnitySamplerState { SamplerState samplerstate; };
struct UnityTexture2D {
    Texture2D<float4> tex;
    SamplerState samplerstate;
    float4 texelSize;
    float4 scaleTranslate;
    float2 GetTransformedUV(float2 uv) { return uv*scaleTranslate.xy + scaleTranslate.zw; }
    float4 Sample(SamplerState s, float2 uv) { return tex.Sample(s, uv); }
    float4 Sample(UnitySamplerState s, float2 uv) { return tex.Sample(s.samplerstate, uv); }
    float4 SampleLevel(SamplerState s, float2 uv, float lod) { return tex.SampleLevel(s, uv, lod); }
    float4 SampleLevel(UnitySamplerState s, float2 uv, float lod) { return tex.SampleLevel(s.samplerstate, uv, lod); }
    float4 SampleBias(SamplerState s, float2 uv, float bias) { return tex.SampleBias(s, uv, bias); }
    float4 SampleBias(UnitySamplerState s, float2 uv, float bias) { return tex.SampleBias(s.samplerstate, uv, bias); }
    float4 SampleGrad(SamplerState s, float2 uv, float2 dx, float2 dy) { return tex.SampleGrad(s, uv, dx, dy); }
    float4 SampleGrad(UnitySamplerState s, float2 uv, float2 dx, float2 dy) { return tex.SampleGrad(s.samplerstate, uv, dx, dy); }
};
";

        private static string CustomEntry(List<CustomPort> inputs, List<CustomPort> outputs,
            string name, string precision, bool inline, string text)
        {
            var src = new StringBuilder(CustomPrelude);
            var signature = new List<string>();
            var entry = new List<string>();
            var args = new List<string>();
            var initialize = new StringBuilder();
            var scatter = new StringBuilder();
            int inLocation = 0, outLocation = 0;
            for (int i = 0; i < inputs.Count; i++)
            {
                CustomPort p = inputs[i];
                string value = "LfxIn" + i;
                signature.Add(p.Hlsl(precision) + " " + p.Name);
                if (p.MatrixSize != 0)
                {
                    // Rows are ordinary numeric shader IO. Keep HLSL matrix packing out of the ABI.
                    var rows = new List<string>();
                    for (int r = 0; r < p.MatrixSize; r++, inLocation++)
                    {
                        string row = value + "Row" + r;
                        entry.Add($"[[vk::location({inLocation})]] float{p.MatrixSize} {row} : TEXCOORD{inLocation}");
                        rows.Add(row);
                    }
                    value = p.Hlsl("float") + "(" + string.Join(", ", rows) + ")";
                }
                else if (p.Kind == CustomKind.Number)
                {
                    entry.Add("[[vk::location(" + inLocation + ")]] " + p.Hlsl("float") + " " + value + " : TEXCOORD" + inLocation);
                    inLocation++;
                }
                else
                {
                    inLocation++;
                    src.Append("[[vk::binding(").Append(i).Append(",1)]] SamplerState LfxS").Append(i).AppendLine(";");
                    if (p.Kind == CustomKind.Texture)
                        src.Append("[[vk::binding(").Append(i).Append(",0)]] Texture2D<float4> LfxT").Append(i).AppendLine(";");
                    if (p.Bare) value = (p.Kind == CustomKind.Texture ? "LfxT" : "LfxS") + i;
                    else if (p.Kind == CustomKind.Texture)
                        initialize.Append("UnityTexture2D ").Append(value).Append(" = {LfxT").Append(i).Append(", LfxS").Append(i)
                            .Append(", float4(").Append(p.TexelSize).Append("), float4(").Append(p.ScaleTranslate).AppendLine(")};");
                    else initialize.Append("UnitySamplerState ").Append(value).Append(" = {LfxS").Append(i).AppendLine("};");
                }
                args.Add(value);
            }
            for (int i = 0; i < outputs.Count; i++)
            {
                CustomPort p = outputs[i];
                signature.Add("out " + p.Hlsl(precision) + " " + p.Name);
                string arg = "LfxOut" + i;
                if (p.MatrixSize != 0)
                    initialize.Append(p.Hlsl(precision)).Append(' ').Append(arg).AppendLine(";");
                for (int r = 0; r < p.Rows; r++, outLocation++)
                {
                    string row = p.MatrixSize == 0 ? arg : arg + "Row" + r;
                    string type = p.MatrixSize == 0 ? p.Hlsl("float") : "float" + p.MatrixSize;
                    entry.Add($"[[vk::location({outLocation})]] out {type} {row} : SV_Target{outLocation}");
                    if (p.MatrixSize != 0) scatter.AppendLine($"{row} = {arg}[{r}];");
                }
                args.Add(arg);
            }
            if (inLocation > 24 || outLocation > 8)
                throw new InvalidDataException("Custom Function exceeds 24 input or 8 output locations after matrix expansion");
            string function = name + "_" + precision;
            if (inline) src.Append("void ").Append(function).Append('(').Append(string.Join(", ", signature)).AppendLine(") {");
            src.AppendLine(text);
            if (inline) src.AppendLine("}");
            src.AppendLine("#line 1 \"LumenFX-ports.hlsl\"");
            src.Append("void LfxEntry(").Append(string.Join(", ", entry)).AppendLine(") {");
            src.Append(initialize).Append(function).Append('(').Append(string.Join(", ", args)).AppendLine(");");
            return src.Append(scatter).AppendLine("}").ToString().Replace("\r\n", "\n");
        }

        private static string LinkCustomProgram(string glsl, string key, List<CustomPort> inputs, List<CustomPort> outputs,
            Func<CustomPort, CustomPort, string> bind, out string call)
        {
            string name = "lfxCf" + key.Substring(0, 24);
            var declarations = new List<string>();
            var values = new List<string>();
            var locals = new List<string>();
            var allowed = new HashSet<string>(StringComparer.Ordinal) { "#version 330" };
            var pairs = new Dictionary<string, (CustomPort texture, CustomPort sampler)>(StringComparer.Ordinal);
            var parameters = new List<string>();
            int inLocation = 0, outLocation = 0;
            for (int i = 0; i < inputs.Count; i++)
            {
                var port = inputs[i];
                if (port.Kind == CustomKind.Number)
                {
                    string arg = port.MatrixSize == 0 ? "in_var_TEXCOORD" + inLocation : "lfxArg" + i;
                    declarations.Add(port.Glsl + " " + arg);
                    values.Add(port.Value);
                    for (int r = 0; r < port.Rows; r++)
                    {
                        string decl = port.RowType + " in_var_TEXCOORD" + (inLocation + r);
                        allowed.Add("in " + decl + ";");
                        parameters.Add(decl);
                        locals.Add(port.MatrixSize == 0 ? arg : $"transpose({arg})[{r}]");
                    }
                }
                else if (port.Kind == CustomKind.Texture)
                {
                    for (int j = 0; j < inputs.Count; j++)
                        if (inputs[j].Kind != CustomKind.Number)
                            pairs.Add("uniform sampler2D lfxT" + i + "S" + j + ";", (port, inputs[j]));
                }
                inLocation += port.Rows;
            }

            var fields = new StringBuilder("struct ").Append(name).AppendLine("Result {");
            var outputDecl = new List<string>();
            var outputVars = new List<string>();
            var assemble = new StringBuilder();
            for (int i = 0; i < outputs.Count; i++)
            {
                fields.Append("    ").Append(outputs[i].Glsl).Append(" v").Append(i).AppendLine(";");
                var port = outputs[i];
                for (int r = 0; r < port.Rows; r++, outLocation++)
                {
                    string variable = "out_var_SV_Target" + outLocation, decl = port.RowType + " " + variable;
                    outputDecl.Add("out " + decl);
                    outputVars.Add(variable);
                    allowed.Add("layout(location = " + outLocation + ") out " + decl + ";");
                }
                if (port.MatrixSize != 0)
                    assemble.AppendLine($"    result.v{i} = transpose(result.v{i});");
            }

            // Accept only the exact interface emitted by the installed compiler. Do not splice
            // user HLSL, user identifiers, global structs, extensions or arbitrary resource declarations.
            string body = null;
            using (var reader = new StringReader(glsl))
            {
                string text;
                while ((text = reader.ReadLine()) != null)
                {
                    string line = text.Trim();
                    if (line.Length == 0 || allowed.Remove(line)) continue;
                    if (line == "void main()")
                    {
                        body = reader.ReadToEnd().Trim();
                        break;
                    }
                    if (!pairs.TryGetValue(line, out var pair))
                        throw new InvalidDataException("Unsupported SPIRV-Cross GLSL declaration: " + line);
                    pairs.Remove(line);
                    string parameter = line.Substring("uniform ".Length, line.Length - "uniform ".Length - 1);
                    declarations.Add(parameter);
                    parameters.Add(parameter);
                    locals.Add(parameter.Substring("sampler2D ".Length));
                    values.Add(bind(pair.texture, pair.sampler));
                }
            }
            if (string.IsNullOrEmpty(body) || body[0] != '{' || body[body.Length - 1] != '}' || body.Contains("#") || body.Contains("gl_"))
                throw new InvalidDataException("Expected an isolated GLSL 330 body without built-in side effects");
            int nesting = 0;
            for (int i = 0; i < body.Length; i++)
            {
                if (body[i] == '{') nesting++;
                if (body[i] == '}') nesting--;
                if (nesting < 0 || (nesting == 0 && i < body.Length - 1)) throw new InvalidDataException("Unexpected extra GLSL scope");
            }
            if (nesting != 0) throw new InvalidDataException("Invalid GLSL scope");
            foreach (string variable in outputVars)
                if (!body.Contains(variable + " = ") && !body.Contains(variable + "."))
                    throw new InvalidDataException("No assignment generated for " + variable + ". Assign every output.");
            call = name + "(" + string.Join(", ", values) + ")";
            var invoke = new List<string>(locals);
            for (int i = 0; i < outputs.Count; i++)
                for (int r = 0; r < outputs[i].Rows; r++)
                    invoke.Add("result.v" + i + (outputs[i].MatrixSize == 0 ? "" : "[" + r + "]"));
            parameters.AddRange(outputDecl);
            fields.AppendLine("};");
            fields.Append("void ").Append(name).Append("Run(").Append(string.Join(", ", parameters)).AppendLine(")").AppendLine(body);
            fields.Append(name).Append("Result ").Append(name).Append('(').Append(string.Join(", ", declarations)).AppendLine(") {");
            fields.Append("    ").Append(name).AppendLine("Result result;");
            fields.Append("    ").Append(name).Append("Run(").Append(string.Join(", ", invoke)).AppendLine(");");
            return fields.Append(assemble).AppendLine("    return result;").AppendLine("}").ToString();
        }
    }
}
#endif
