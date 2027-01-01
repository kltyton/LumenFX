#if UNITY_EDITOR && LUMENFX_HLSL_TESTS
// Offline executable. Compile alongside Editor/*.cs with Unity's managed references, then
// run with the installed Editor/Data path and a new, empty scratch directory as arguments.
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static void CheckCustom(bool success, string note)
        {
            if (!success) throw new InvalidOperationException(note);
            Console.WriteLine("PASS " + note);
        }

        private static void RejectCustom(Action fn, string expected)
        {
            try { fn(); }
            catch (Exception e) when (e.Message.Contains(expected))
            {
                Console.WriteLine("PASS rejected " + expected);
                return;
            }
            throw new Exception("Expected rejection: " + expected);
        }

        private static Doc Slot(int id, string name, int width, bool output = false) => new Doc
        {
            ["m_Id"] = (double)id, ["m_Type"] = "UnityEditor.ShaderGraph.Vector" + width + "MaterialSlot",
            ["m_SlotType"] = output ? 1d : 0d, ["m_ShaderOutputName"] = name, ["m_Value"] = width == 1
                ? (object)0.625d : new Doc { ["x"] = 0.1d, ["y"] = 0.25d, ["z"] = 0.9d }
        };

        private static CompileContext Scene() => new CompileContext(null, new MaterialPlan(), "test", "demo",
            new HashSet<string>(), new List<ExportIssue>(), "offline", false, false) { SourcePath = "Assets/Tests.shadergraph" };

        private static string ComputeCustom(Doc node, string path)
        {
            var ctx = Scene();
            var a = CompileNodeSlot(ctx, node, 14);
            var b = CompileNodeSlot(ctx, node, 8);
            if (ctx.Issues.Count != 0) throw new Exception(string.Join("\n", ctx.Issues));
            CheckCustom(ctx.CustomFunctionCount == 1 && ctx.FragmentFunctions.Count == 1 && a.Width == 3 && b.Width == 1,
                "one linked function, both output widths " + path);
            string result = "#version 330\nout vec4 Color;\n" + ctx.FragmentFunctions[0] +
                "\nvoid main(){Color=vec4(" + a.Code + "," + b.Code + ");}\n";
            File.WriteAllText(path + ".frag", result, new UTF8Encoding(false));
            return result;
        }

        private static void TestTexture()
        {
            var inputs = new List<CustomPort>
            {
                new CustomPort { Name = "Tex", Kind = CustomKind.Texture, TexelSize = "0.125,0.25,8,4", ScaleTranslate = "1,1,0,0" },
                new CustomPort { Name = "S", Kind = CustomKind.Sampler },
                new CustomPort { Name = "UV", Width = 2, Value = "vec2(0.2)" }
            };
            var outputs = new List<CustomPort> { new CustomPort { Name = "Out", Width = 4 } };
            string expression = "Out = SAMPLE_TEXTURE2D(Tex.tex,Tex.samplerstate,UV) + Tex.SampleLevel(S,Tex.GetTransformedUV(UV),1)*Tex.texelSize.x;";
            string hlsl = CustomEntry(inputs, outputs, "Lookup", "float", true, new HlslSource("float").Body(expression, "Assets/T.shadergraph"));
            string glsl = HlslTools.Convert(hlsl, "tex", false, out string key);
            string function = LinkCustomProgram(glsl, key, inputs, outputs,
                (t, s) => s == t ? "Sampler0" : "Sampler1", out string call);
            CheckCustom(function.Contains("texture(") && function.Contains("textureLod(") &&
                call.Contains("Sampler0") && call.Contains("Sampler1"), "sampler pair mapping and texture metadata");
            File.WriteAllText("texture.frag", "#version 330\nuniform sampler2D Sampler0,Sampler1;\nout vec4 Color;\n" +
                function + "\nvoid main(){Color=" + call + ".v0;}\n", new UTF8Encoding(false));
            RejectCustom(() => HlslTools.Convert(hlsl, "tex", true, out _), "implicit LOD");
            string rogue = CustomEntry(inputs, outputs, "Lookup", "float", false,
                "Texture2D rogue; void Lookup_float(UnityTexture2D t, UnitySamplerState s, float2 uv, out float4 v) { v = rogue.Sample(s.samplerstate,uv); }");
            RejectCustom(() => HlslTools.Convert(rogue, "unbound", false, out _), "Unbound HLSL resource");
            inputs[0].Bare = inputs[1].Bare = true;
            string lod = CustomEntry(inputs, outputs, "Lookup", "half", true, "Out=Tex.SampleLevel(S,UV,2);");
            string explicitLod = HlslTools.Convert(lod, "tex", true, out key);
            string vertex = LinkCustomProgram(explicitLod, key, inputs, outputs, (t, s) => "Sampler0", out call);
            CheckCustom(vertex.Contains("textureLod("), "bare half SampleLevel vertex");
            File.WriteAllText("explicit.vert", "#version 330\nuniform sampler2D Sampler0;\n" +
                vertex + "\nvoid main(){gl_Position=" + call + ".v0;}\n", new UTF8Encoding(false));
        }

        private static void MatrixPorts(string directory)
        {
            Directory.CreateDirectory(directory);
            Directory.SetCurrentDirectory(directory);
            Directory.CreateDirectory("Assets");
            for (int n = 2; n <= 4; n++)
            {
                string type = "UnityEditor.ShaderGraph.Matrix" + n;
                var input = Slot(1, "M", n);
                var identity = Slot(2, "Identity", n);
                var output = Slot(4, "N", n, true);
                input["m_Type"] = identity["m_Type"] = output["m_Type"] = type + "MaterialSlot";
                var matrix = new Doc { ["m_Type"] = type + "Node", ["m_ObjectId"] = "m" };
                for (int r = 0; r < n; r++)
                {
                    var row = new Doc();
                    for (int c = 0; c < n; c++) row["xyzw"[c].ToString()] = 1d + r * n + c;
                    matrix["m_Row" + r] = row;
                }
                var node = new Doc
                {
                    ["m_Type"] = "UnityEditor.ShaderGraph.CustomFunctionNode", ["m_ObjectId"] = "op", ["m_SGVersion"] = 1d,
                    ["m_FunctionName"] = "Rotate", ["m_SourceType"] = 1d, ["m_Precision"] = n == 3 ? 2d : 1d,
                    ["m_Slots"] = new List<object> { input, identity, Slot(3, "Gain", 1), output, Slot(5, "Y", 1, true) },
                    ["m_FunctionBody"] = "N=mul(M,Identity)*Gain; N[0][1]+=4; Y=M[1][0];"
                };
                var ctx = Scene();
                ctx.ObjectsById["m"] = matrix;
                ctx.ObjectsById["op"] = node;
                ctx.IncomingEdges[("op", 1)] = ("m", 0);
                var split = new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.MatrixSplitNode", ["m_ObjectId"] = "s" };
                ctx.IncomingEdges[("s", 0)] = ("op", 4);
                var first = CompileNodeSlot(ctx, split, 1);
                var value = CompileNodeSlot(ctx, node, 4);
                var scalar = CompileNodeSlot(ctx, node, 5);
                if (ctx.Issues.Count != 0) throw new Exception(string.Join("\n", ctx.Issues));
                CheckCustom(ctx.CustomFunctionCount == 1 && first.Width == n && value.MatrixSize == n && scalar.Width == 1,
                    "typed row expansion " + n);
                string src = "#version 330\nout vec4 Color;\n" + ctx.FragmentFunctions[0] +
                    "\nvoid main(){mat" + n + " R=" + value.Code + ";Color=vec4((" + first.Code +
                    ").y,R[0][1],R[" + (n-1) + "][" + (n-1) + "]," + scalar.Code + ");}\n";
                File.WriteAllText($"matrix{n}.frag", src, new UTF8Encoding(false));

                input["m_Type"] = "UnityEditor.ShaderGraph.Matrix" + (n == 2 ? 3 : 2) + "MaterialSlot";
                RejectCustom(() => ReadCustomPort(ctx, node, input, false), "Expected mat");
            }
            var many = new List<CustomPort>();
            for (int i = 0; i < 7; i++) many.Add(new CustomPort { MatrixSize = 4, Name = "M" + i });
            var one = many.GetRange(0, 1);
            RejectCustom(() => CustomEntry(many, one, "Test", "float", true, ""), "after matrix expansion");
            RejectCustom(() => CustomEntry(one, many, "Test", "float", true, ""), "after matrix expansion");
        }

        private static void PipelineChecks(string output)
        {
            Directory.CreateDirectory(output);
            var reader = new HlslSource("float");
            RejectCustom(() => reader.Body("#if (X\n#endif", "bad"), "Unbalanced");
            RejectCustom(() => reader.Body("#elif X", "bad"), "Unexpected #elif");
            RejectCustom(() => reader.Body("#if X\\\n#include \"test\"\n#endif", "bad"), "condition token");
            RejectCustom(() => reader.Body("#if 0\nRWTexture2D<float> bad;\n#endif", "bad"), "RWTexture2D");
            RejectCustom(() => reader.Body("#if 1\ndiscard;\n#endif", "bad"), "discard");
            var host = Scene();
            host.CustomPipeline = "#define UNIVERSAL_PIPELINE_CORE_INCLUDED 1\n";
            host.HostData = LumenFxJson.ReadDocuments(@"{""lighting"":{""mainDirection"":[0,2,0],
                ""mainLightSnapshot"":{""color"":[0.2,0.4,0.8],""shadowAttenuation"":0.63,""distanceAttenuation"":0.9,
                ""worldToShadow"":[1,0,0,0.25, 0,1,0,0, 0,0,1,0, 0,0,0,1]}}}")[0];
            var node = new Doc {
                ["m_Type"] = "UnityEditor.ShaderGraph.CustomFunctionNode", ["m_ObjectId"] = "probe", ["m_SGVersion"] = 1d,
                ["m_FunctionName"] = "Probe", ["m_SourceType"] = 1d, ["m_Precision"] = 1d,
                ["m_Slots"] = new List<object> { Slot(2, "X", 1), Slot(8, "Out", 4, true) },
                ["m_FunctionBody"] = @"
#if defined(UNIVERSAL_PIPELINE_CORE_INCLUDED) && !defined(BUILTIN_PIPELINE_CORE_INCLUDED)
                    clip(X - 0.5);
                    float4 p = TransformWorldToShadowCoord(float3(X,0,0));
                    Light light = GetMainLight(p);
                    Out = float4(p.x, light.color.b, light.direction.y, light.shadowAttenuation);
#elif defined(BUILTIN_PIPELINE_CORE_INCLUDED)
                    Out = 0.5;
#else
                    Out = 0;
#endif"
            };
            var source = new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.Vector1Node", ["m_ObjectId"] = "x" };
            host.CompiledSlots[("x", 0, false)] = new Expr("gl_FragCoord.x * 0.25", 1);
            host.ObjectsById["x"] = source;
            host.IncomingEdges[("probe", 2)] = ("x", 0);
            var value = CompileNodeSlot(host, node, 8);
            CheckCustom(host.Issues.Count == 0 && value.Width == 4 && host.FragmentFunctions.Count == 1,
                "URP host capture and clip " + string.Join("\n", host.Issues));
            File.WriteAllText(Path.Combine(output, "clip.frag"), "#version 330\nout vec4 Color;\n" +
                host.FragmentFunctions[0] + "\nvoid main(){ Color=" + value.Code + "; }\n");
            host.InVertexStage = true;
            CompileNodeSlot(host, node, 8);
            CheckCustom(host.Issues.Exists(issue => issue.Message.Contains("clip is only allowed")), "vertex clip rejected");
            var light = HostObject(HostObject(host.HostData, "lighting"), "mainLightSnapshot");
            light["shadowAttenuation"] = 2.0;
            RejectCustom(() => CustomLightingPrelude(host, "GetMainLight"), "Invalid main light");
            var packed = LumenFxJson.ReadDocuments(@"{""m_Mode"":0,""m_NumColorKeys"":3,""m_NumAlphaKeys"":2,
                ""key0"":{""r"":1,""g"":0,""b"":0,""a"":0.25},""key1"":{""r"":0,""g"":1,""b"":0,""a"":1},
                ""key2"":{""r"":0,""g"":0,""b"":2},""ctime0"":0,""ctime1"":16384,""ctime2"":65535,""atime0"":0,""atime1"":65535}")[0];
            var ramp = ReadPackedGradient(packed);
            CheckCustom(ramp.Mode == 0 && ramp.Colors.Length == 3 && ramp.Alphas.Length == 2 &&
                ramp.Colors[1].time == 16384f / 65535 && ramp.Colors[2].color.b == 2 && ramp.Alphas[1].time == 1,
                "independent HDR color and alpha key arrays");
            packed["ctime2"] = 5d;
            RejectCustom(() => ReadPackedGradient(packed), "Unordered");
            packed["ctime2"] = 65536d;
            RejectCustom(() => ReadPackedGradient(packed), "ctime2");
            packed["m_NumAlphaKeys"] = 9d;
            RejectCustom(() => ReadPackedGradient(packed), "m_NumAlphaKeys");
        }

        private static int Main(string[] args)
        {
            if (args.Length < 2 || args.Length > 4 || Directory.Exists(args[1]))
                throw new ArgumentException("Expected Editor/Data, a new scratch directory, optionally material_fog.glsl or a graph and a function name");
            HlslTools.InstalledEditor = Path.GetFullPath(args[0]);
            if (args.Length == 3 && args[2] == "--pipeline")
            {
                PipelineChecks(args[1]);
                return 0;
            }
            if (args.Length == 3 && args[2] == "--matrices")
            {
                MatrixPorts(args[1]);
                return 0;
            }
            string fog = args.Length == 3 ? File.ReadAllText(args[2]) : null;
            if (args.Length == 4)
            {
                var ctx = Scene();
                ctx.SourcePath = Path.GetFileName(args[2]);
                Doc sample = null;
                foreach (var doc in LumenFxJson.ReadDocuments(File.ReadAllText(args[2])))
                {
                    ctx.ObjectsById[GetString(doc, "m_ObjectId")] = doc;
                    if (GetString(doc, "m_FunctionName") == args[3]) sample = doc;
                }
                if (sample == null) throw new InvalidDataException("Function not found: " + args[3]);
                var output = ResolveRefList(ctx, sample, "m_Slots").Find(s => GetInt(s, "m_SlotType") == 1);
                var value = CompileNodeSlot(ctx, sample, GetInt(output, "m_Id"));
                if (ctx.Issues.Count != 0) throw new InvalidOperationException(string.Join("\n", ctx.Issues));
                CheckCustom(ctx.FragmentFunctions.Count == 1 && value.Code.Contains("lfxCf"), "installed graph node " + args[3]);
                Directory.CreateDirectory(args[1]);
                File.WriteAllText(Path.Combine(args[1], "sample.frag"), "#version 330\nout vec4 Color;\n" + ctx.FragmentFunctions[0] +
                    "\nvoid main(){Color=" + Cast(value, 4).Code + ";}\n", new UTF8Encoding(false));
                return 0;
            }
            Directory.CreateDirectory(args[1]);
            Directory.SetCurrentDirectory(args[1]);
            Directory.CreateDirectory("Assets/Common");
            var node = new Doc
            {
                ["m_Type"] = "UnityEditor.ShaderGraph.CustomFunctionNode", ["m_ObjectId"] = "demo", ["m_SGVersion"] = 1d,
                ["m_FunctionName"] = "Shade", ["m_SourceType"] = 1d, ["m_Precision"] = 2d,
                ["m_Slots"] = new List<object> { Slot(5, "RGB", 3), Slot(14, "Tint", 3, true), Slot(2, "Gain", 1), Slot(8, "A", 1, true) },
                ["m_FunctionBody"] = "$precision3 baseColor=lerp(RGB,RGB.zyx,Gain); Tint=saturate(baseColor); A=dot(Tint,0.3333333);"
            };
            if (fog != null)
            {
                var ctx = Scene();
                var tint = CompileNodeSlot(ctx, node, 14);
                var alpha = CompileNodeSlot(ctx, node, 8);
                if (ctx.Issues.Count != 0) throw new InvalidOperationException(string.Join("\n", ctx.Issues));
                string full = EmitFragmentShader(ctx, tint, new Expr("vec3(0.0)", 3), alpha, new Expr("0.0", 1), false, null);
                CheckCustom(full.Contains(ctx.FragmentFunctions[0]) && full.Contains(tint.Code) && full.Contains(alpha.Code),
                    "production fragment path consumes both outputs and the wrapper");
                File.WriteAllText("material.frag", full.Replace("#moj_import <lumenfx:material_fog.glsl>", fog), new UTF8Encoding(false));
                return 0;
            }
            string original = ComputeCustom(node, "inline");
            CheckCustom(original.Contains("mix(") && original.Contains("dot(") && !original.Contains("$precision"), "String mode preserves HLSL operations");
            node["m_SourceType"] = 0d;
            node["m_FunctionSource"] = "Assets/Shade.hlsl";
            File.WriteAllText("Assets/Shade.hlsl",
                "#ifndef SHADE_INCLUDED\n#define SHADE_INCLUDED\n#include \"Common/Color.cginc\"\n" +
                "void Shade_half(half3 c,half g,out half3 o,out half a){o=Tinted(c,g);a=o.g;}\n" +
                "void Shade_float(float3 c,float g,out float3 o,out float a){o=Tinted(c,g);a=o.b;}\n#endif");
            File.WriteAllText("Assets/Common/Color.cginc", "#pragma once\n#include \"../Gain.hlsl\"\nfloat3 Tinted(float3 c,float g){return c*GainFn(g);}");
            File.WriteAllText("Assets/Gain.hlsl", "float GainFn(float x){return x*x;}");
            string file = ComputeCustom(node, "file");
            CheckCustom(file.Contains(".y") && file == ComputeCustom(node, "cached"), "nested includes and deterministic cache");
            File.WriteAllText("Assets/Gain.hlsl", "float GainFn(float x){return abs(x);}");
            string modified = ComputeCustom(node, "modified");
            CheckCustom(modified.Contains("abs(") && modified != file, "nested include invalidates cache");
            node["m_Precision"] = 1d;
            CheckCustom(ComputeCustom(node, "single").Contains(".z"), "float and half functions select distinct bodies");
            var graph = Scene();
            node["m_Precision"] = 0d;
            graph.ObjectsById.Add("root", new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.GraphData", ["m_GraphPrecision"] = 2d });
            CheckCustom(CustomPrecision(graph, node) == "half", "graph precision inheritance");
            TestTexture();

            var reader = new HlslSource("float");
            File.WriteAllText("Assets/cycle.hlsl", "#include \"cycle.hlsl\"");
            RejectCustom(() => reader.FileSource("Assets/cycle.hlsl"), "Cyclic HLSL");
            RejectCustom(() => reader.FileSource("Assets/../../outside.hlsl"), "escapes");
            RejectCustom(() => reader.Body("#include \"x.hlsl\"", "bad"), "File mode");
            RejectCustom(() => reader.Body("RWTexture2D<float> Out;", "bad"), "RWTexture2D");
            RejectCustom(() => reader.Body("discard;", "bad"), "discard");
            RejectCustom(() => reader.Body("#pragma target 5.0", "bad"), "pragma once");
            RejectCustom(() => reader.Body("float x = 0; /*", "bad"), "unterminated");
            RejectCustom(() => reader.Body("while(true){}", "bad"), "while");
            RejectCustom(() => reader.Body(new string('x', 262145), "big"), "oversized");
            node["m_SourceType"] = 1d;
            node["m_FunctionBody"] = "Tint = RGB;\nA = missing(Gain);";
            var bad = Scene();
            CompileNodeSlot(bad, node, 8);
            CheckCustom(bad.FragmentFunctions.Count == 0 && bad.Issues.Count == 1 &&
                bad.Issues[0].Message.Contains("Tests.shadergraph:2:") && bad.Issues[0].Message.Contains("slot 8"),
                "compiler error includes source line, graph and slot");
            Console.WriteLine(bad.Issues[0].Message);
            return 0;
        }
    }
}
#endif
