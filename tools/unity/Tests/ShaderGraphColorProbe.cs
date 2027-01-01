#if UNITY_EDITOR && LUMENFX_COLOR_PROBE
using System;
using System.Collections.Generic;
using System.Globalization;
using UnityEngine;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static void VerifyColor(Expr actual, string name, params double[] expected)
        {
            if (actual.Width != expected.Length || !actual.Code.StartsWith("vec" + expected.Length + "("))
                throw new InvalidOperationException(name + " unexpected type: " + actual.Code);
            string[] values = actual.Code.Substring(5, actual.Code.Length - 6).Split(',');
            if (values.Length != expected.Length) throw new InvalidOperationException(name);
            for (int i = 0; i < expected.Length; i++)
            {
                double v = double.Parse(values[i], CultureInfo.InvariantCulture);
                if (!(Math.Abs(v - expected[i]) < 0.000002))
                    throw new InvalidOperationException(name + " mismatch: " + actual.Code);
            }
            Console.WriteLine("PASS " + name);
        }

        private static void Main()
        {
            // RGB values below include the toe of the transfer curve and a value above display white.
            // Reference outputs were read from 17.6.0 URP Unlit in a float render target.
            double[] decoded = { 0.00193498, 0.04582611, 0.33034378, 0.51 };
            double[] original = { 0.025, 0.237, 0.61, 0.51 };
            double[] bright = { 0.025, 0.237, 1.38, 0.51 };
            double[] encoded = { 0.1718441, 0.5240698, 1.1515225, 0.51 };
            foreach (bool linear in new[] { false, true })
            {
                var ctx = new CompileContext(null, new MaterialPlan(), "test", "color",
                    new HashSet<string>(), new List<ExportIssue>(), "color", false, false)
                    { WorkingColorSpace = linear ? ColorSpace.Linear : ColorSpace.Gamma };
                string space = ctx.WorkingColorSpace.ToString();
                var value = new Doc { ["r"] = 0.025, ["g"] = 0.237, ["b"] = 0.61, ["a"] = 0.51 };
                var slot = new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.ColorRGBAMaterialSlot",
                    ["m_Value"] = new Doc { ["x"] = 0.025, ["y"] = 0.237, ["z"] = 0.61, ["w"] = 0.51 } };
                VerifyColor(ReadSlotDefault(ctx, slot), space + " RGBA slot", linear ? decoded : original);
                slot["m_Type"] = "UnityEditor.ShaderGraph.ColorRGBMaterialSlot";
                VerifyColor(ReadSlotDefault(ctx, slot), space + " RGB slot",
                    (linear ? decoded : original)[0], (linear ? decoded : original)[1], (linear ? decoded : original)[2]);
                foreach (bool hdr in new[] { false, true })
                {
                    string label = space + (hdr ? " HDR" : " LDR");
                    value["b"] = hdr ? 1.38 : 0.61;
                    double[] expected = hdr ? (linear ? bright : encoded) : (linear ? decoded : original);
                    var node = new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.ColorNode", ["m_SGVersion"] = 1d,
                        ["m_Color"] = new Doc { ["color"] = value, ["mode"] = hdr ? 1d : 0d } };
                    VerifyColor(EvaluateNode(ctx, node, 0), label + " literal", expected);
                    var property = new Doc { ["m_Type"] = "UnityEditor.ShaderGraph.Internal.ColorShaderProperty",
                        ["m_ColorMode"] = hdr ? 1d : 0d, ["m_Value"] = value };
                    ctx.PropertiesById["tint"] = property;
                    var reference = new Doc { ["m_Property"] = new Doc { ["m_Id"] = "tint" } };
                    for (int version = 0; version <= 3; version++)
                    {
                        property["m_SGVersion"] = (double)version;
                        VerifyColor(EvaluateProperty(ctx, reference), label + " property " + version,
                            hdr && (version == 0 || version == 2) ? bright : expected);
                    }
                    value["b"] = 0.61;
                    node["m_SGVersion"] = 0d;
                    VerifyColor(EvaluateNode(ctx, node, 0), label + " legacy literal", linear ? decoded : original);
                }
            }
        }
    }
}
#endif
