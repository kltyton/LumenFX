using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Materials.Cooked;

internal enum CookedDecalStageKind
{
    DBuffer = 0,
    Emissive = 1,
    AmbientOcclusion = 2
}

internal sealed record CookedDxilDecalStageOutput(
    CookedDecalStageKind Stage,
    string GlslBody,
    string[] Target0Exprs,
    string[] Target1Exprs,
    string[] Target2Exprs,
    bool WritesBaseColor,
    bool WritesNormal,
    bool WritesMaterial,
    bool WritesEmissive,
    bool WritesAmbientOcclusion,
    bool UsesSceneDepth,
    bool UsesPixelDepth,
    bool UsesViewUniform,
    bool UsesProjectionMatrix,
    IReadOnlyList<(string SamplerVar, string TextureObjectPath, MaterialTextureSamplerSource SamplerSource)> BoundTextures,
    string OutputProvenance);

/// <summary>
/// Lowers cooked UE5 DeferredDecal (TopLevel FDeferredDecal* / FMeshDecals*) DXIL pixel shaders
/// into LumenFX decal_material.glsl stage bodies (LFX_DECAL_STAGE 0/1/2).
/// </summary>
internal static partial class CookedDxilMaterialCompiler
{
    internal static CookedDxilDecalStageOutput CompileDecalStagePixelShader(
        CookedMaterialSpec spec,
        CookedMaterialShaderEntry ps,
        CookedDecalStageKind stage,
        CookedMaterialOverrides overrides,
        Func<string, int, string?> fallbackTextureResolver,
        Func<string, MaterialTextureSamplerSource, string> allocateSampler,
        Func<int, string?>? resolveMaterialCollectionUniform = null)
    {
        string resolvedDxilLlPath = CookedDxilDisassembler.EnsureDxilLlPath(ps.DxilLlPath);
        double[][] matCb = EvaluatePreshaderCb(spec, overrides);
        string[] lines = File.ReadAllLines(resolvedDxilLlPath);
        int mainStart = Array.FindIndex(lines, l => l.TrimStart().StartsWith("define void @", StringComparison.Ordinal));
        if (mainStart < 0)
            throw new ConversionException($"Cooked decal DXIL IR missing pixel entry function: {ps.DxilLlPath}");
        int mainEnd = Array.FindIndex(lines, mainStart + 1, l => l.Trim() == "}");
        if (mainEnd < 0) mainEnd = lines.Length;

        bool isDeferredDecal = ps.ShaderType.Contains("DeferredDecal", StringComparison.OrdinalIgnoreCase);

        // Parse CBuffer roles from DXIL metadata ($Globals / Decal root CB, View, Material, MaterialCollection<N>).
        int viewCbReg = -1;
        int matCbReg = string.IsNullOrWhiteSpace(ps.DetectedMaterialCb) ? -1 : ParseRegIndex(ps.DetectedMaterialCb);
        int decalCbReg = -1;
        var matCollectionCbRegs = new Dictionary<int, int>();
        for (int i = mainEnd + 1; i < lines.Length; i++)
        {
            Match cm = DxilCbMetaRegex().Match(lines[i]);
            if (!cm.Success) continue;
            string structName = cm.Groups[1].Value.Trim('"');
            int reg = int.Parse(cm.Groups[2].Value, CultureInfo.InvariantCulture);
            if (structName.EndsWith(".View", StringComparison.Ordinal) || structName == "View")
                viewCbReg = reg;
            else if (structName == "Material" || structName.EndsWith(".Material", StringComparison.Ordinal))
                matCbReg = reg;
            else if (TryParseMaterialCollectionIndex(structName, out int collIdx))
                matCollectionCbRegs[reg] = collIdx;
            else if (structName.Contains("$Globals", StringComparison.Ordinal) || structName.Contains("Decal", StringComparison.OrdinalIgnoreCase))
                decalCbReg = reg;
        }
        if (viewCbReg < 0) viewCbReg = isDeferredDecal ? 1 : 0;
        if (matCbReg < 0) matCbReg = isDeferredDecal ? 2 : 3;
        if (isDeferredDecal && decalCbReg < 0) decalCbReg = 0;

        int vtSlotCount = spec.Textures.Count(t => t.TextureTypeGroup == 5);
        int preshaderRowOffset = DetectPreshaderRowOffset(spec, lines, mainStart, mainEnd, matCbReg, vtSlotCount, 0, matCb.Length);

        var sigInputs = BuildInputSignatureMap(lines, mainStart, mainEnd, ps.Inputs);

        // Pass 1: collect resource handles, identify the SceneDepth sample (t0 feeding SvPositionToDecal),
        // and collect material Texture2D sample registers + structural usage signals for exact subset slot binding.
        var handles = new Dictionary<string, ResourceBind>(StringComparer.Ordinal);
        var resourceTypes = new Dictionary<string, string>(StringComparer.Ordinal);
        var sampleTexRegs = new List<int>();
        var sampleLineByReg = new Dictionary<int, int>();
        var sampleVarByReg = new Dictionary<int, string>();
        int sceneDepthReg = -1;

        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (TryParseCreateHandle(s, out string hVar, out ResourceBind bind))
            {
                handles[hVar] = bind;
                continue;
            }
            if (TryParseAnnotateHandle(s, out string aVar, out string srcH, out string resDesc))
            {
                if (handles.TryGetValue(srcH, out var b)) handles[aVar] = b;
                resourceTypes[aVar] = resDesc;
                continue;
            }
            if (TryParseSampleAny(s, out string smpVar, out string texH, out _, out _, out _, out _, out string? lodArg, out DxilSampleKind sampleKind, out _))
            {
                if (handles.TryGetValue(texH, out var tb) && tb.ClassId == 0)
                {
                    // In FDeferredDecal*, the very first sampleLevel(..., 0.0) on t0 reads SceneDepth for SvPositionToDecal unprojection.
                    bool isDeferredSceneDepth = isDeferredDecal && sceneDepthReg < 0 && tb.Reg == 0
                        && sampleKind == DxilSampleKind.Level && lodArg == "0.000000e+00";
                    if (isDeferredSceneDepth)
                    {
                        sceneDepthReg = tb.Reg;
                        continue;
                    }
                    if (!sampleTexRegs.Contains(tb.Reg))
                    {
                        sampleTexRegs.Add(tb.Reg);
                        sampleLineByReg[tb.Reg] = i;
                        sampleVarByReg[tb.Reg] = smpVar;
                    }
                }
            }
        }
        sampleTexRegs.Sort();

        // Map sampled material Texture2D registers to spec.Textures slots deterministically (preserving ascending UE declaration order).
        var orderedSlots = spec.Textures.Where(t => t.TextureTypeGroup == 0).OrderBy(t => t.Slot).ToList();
        int[] mappedSlotIndices = ResolveDecalTextureSlotMapping(
            spec, stage, lines, mainStart, mainEnd, matCbReg, handles, sampleTexRegs, sampleLineByReg, sampleVarByReg, orderedSlots);

        var boundTextures = new List<(string SamplerVar, string TextureObjectPath, MaterialTextureSamplerSource SamplerSource)>();
        var texRegToSampler = new Dictionary<int, string>();
        for (int idx = 0; idx < sampleTexRegs.Count; idx++)
        {
            int reg = sampleTexRegs[idx];
            int slotListIdx = idx < mappedSlotIndices.Length ? mappedSlotIndices[idx] : idx;
            CookedMaterialTextureSlot? slot = slotListIdx >= 0 && slotListIdx < orderedSlots.Count ? orderedSlots[slotListIdx] : null;
            string slotName = slot?.Name ?? $"Tex_{idx}";
            int texIndex = slot?.TextureIndex ?? idx;
            string? texPath = null;
            if (!string.IsNullOrWhiteSpace(slotName) && !string.Equals(slotName, "None", StringComparison.OrdinalIgnoreCase)
                && overrides.Textures.TryGetValue(slotName, out string? ov))
            {
                texPath = ov;
            }
            texPath ??= fallbackTextureResolver(slotName, texIndex);
            if (string.IsNullOrWhiteSpace(texPath))
            {
                throw new ConversionException(
                    $"Cooked decal {spec.Name} ({ps.VertexFactory}:{ps.ShaderType}) texture register t{reg} " +
                    $"(slot {slotListIdx}, param '{slotName}', texture_index={texIndex}) has no bound Texture2D");
            }
            MaterialTextureSamplerSource samplerSource = ParseCookedSamplerSource(slot?.SamplerSource);
            string samplerVar = allocateSampler(texPath, samplerSource);
            texRegToSampler[reg] = samplerVar;
            boundTextures.Add((samplerVar, texPath, samplerSource));
        }

        // Pass 2: lower straight-line instructions (and conditional discards) up to storeOutput.
        var cbLoads = new Dictionary<string, (int CbReg, int Row)>(StringComparer.Ordinal);
        var ssaExpr = new Dictionary<string, string>(StringComparer.Ordinal);
        var ssaType = new Dictionary<string, string>(StringComparer.Ordinal);
        var emittedLines = new List<(string? VarName, string Code)>();

        bool usesSceneDepth = true;
        bool usesPixelDepth = true;
        bool usesViewUniform = true;
        bool usesProjectionMatrix = false;
        bool usesCameraDistance = false;
        bool usesViewBasis = false;

        var invDeviceZVars = new HashSet<string>(StringComparer.Ordinal);
        var sceneDepthLinearExpr = new Dictionary<string, string>(StringComparer.Ordinal);
        var pixelDepthVars = new HashSet<string>(StringComparer.Ordinal);
        var svPosToWorldMatVars = new HashSet<string>(StringComparer.Ordinal);
        var svPosToDecalMatVars = new HashSet<string>(StringComparer.Ordinal);
        var decalBoundsCheckVars = new HashSet<string>(StringComparer.Ordinal);
        var homogeneousWorldDivComponents = new Dictionary<string, int>(StringComparer.Ordinal);
        var homogeneousDecalDivComponents = new Dictionary<string, int>(StringComparer.Ordinal);

        string?[] target0 = new string?[4];
        string?[] target1 = new string?[4];
        string?[] target2 = new string?[4];

        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (string.IsNullOrEmpty(s) || s.StartsWith(';')) continue;

            if (TryParseCreateHandle(s, out string chVar, out ResourceBind chBind))
            {
                handles[chVar] = chBind;
                continue;
            }
            if (TryParseAnnotateHandle(s, out string ahVar, out string ahSrc, out string ahDesc))
            {
                if (handles.TryGetValue(ahSrc, out var b)) handles[ahVar] = b;
                resourceTypes[ahVar] = ahDesc;
                continue;
            }
            if (TryParseCBufferLoad(s, out string cbVar, out string cbH, out int cbRow, out _))
            {
                if (handles.TryGetValue(cbH, out var b) && b.ClassId == 2)
                    cbLoads[cbVar] = (b.Reg, cbRow);
                continue;
            }
            if (TryParseLoadInput(s, out string inVar, out int sigId, out int colIdx, out bool isIntInput))
            {
                if (sigInputs.TryGetValue(sigId, out var sig))
                {
                    ssaExpr[inVar] = MapDecalShaderInput(sig, colIdx, isIntInput);
                    ssaType[inVar] = isIntInput ? "int" : "float";
                }
                continue;
            }
            if (TryParseExtractValue(s, out string evVar, out string aggType, out string aggVar, out int fieldIdx))
            {
                if (cbLoads.TryGetValue(aggVar, out var cbl))
                {
                    if (isDeferredDecal && cbl.CbReg == decalCbReg)
                    {
                        MapDeferredDecalCBufferExtract(
                            cbl.Row, fieldIdx, evVar, svPosToDecalMatVars,
                            out string dExpr, out string dType);
                        ssaExpr[evVar] = dExpr;
                        ssaType[evVar] = dType;
                        continue;
                    }
                    if (cbl.CbReg == viewCbReg && cbl.Row == 156 && fieldIdx == 2)
                    {
                        // View.PreExposure for emissive decal stage.
                        ssaExpr[evVar] = "DecalFadeParameters.z";
                        ssaType[evVar] = "float";
                        continue;
                    }
                    MapCBufferExtract(
                        cbl.CbReg, cbl.Row, fieldIdx, aggType, evVar,
                        matCb, matCbReg, viewCbReg, -1, -1, "",
                        matCollectionCbRegs, resolveMaterialCollectionUniform, spec.Name, ps.VertexFactory, ps.ShaderType,
                        invDeviceZVars, svPosToWorldMatVars,
                        ref usesViewUniform, ref usesProjectionMatrix, ref usesViewBasis,
                        out string mappedExpr, out string mappedType, preshaderRowOffset);
                    ssaExpr[evVar] = mappedExpr;
                    ssaType[evVar] = mappedType;
                    continue;
                }
                if (ssaExpr.TryGetValue(aggVar, out string? vecExpr))
                {
                    string swz = "xyzw"[fieldIdx].ToString();
                    bool isInt = aggType.Contains(".i32", StringComparison.Ordinal);
                    if (sceneDepthLinearExpr.TryGetValue(aggVar, out string? linearDepthExpr))
                    {
                        sceneDepthLinearExpr[evVar] = linearDepthExpr;
                        ssaExpr[evVar] = linearDepthExpr;
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__EYE_ADAPT__")
                    {
                        ssaExpr[evVar] = "1.0";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__DECAL_ORIENTATION__")
                    {
                        ssaExpr[evVar] = fieldIdx < 3 ? $"DecalOrientationValue.{"xzy"[fieldIdx]}" : "0.0";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__DECAL_RAW_DEPTH__")
                    {
                        ssaExpr[evVar] = "lfxDecalPhysicalDepth";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__STENCIL_ZERO__")
                    {
                        ssaExpr[evVar] = "0";
                        ssaType[evVar] = "int";
                    }
                    else
                    {
                        ssaExpr[evVar] = $"{vecExpr}.{swz}";
                        ssaType[evVar] = isInt ? "int" : "float";
                    }
                    continue;
                }
                ssaExpr[evVar] = aggType.Contains(".i32", StringComparison.Ordinal) ? "0" : "0.0";
                ssaType[evVar] = aggType.Contains(".i32", StringComparison.Ordinal) ? "int" : "float";
                continue;
            }
            if (TryParseSampleAny(s, out string smpVar, out string texH, out _, out string uArg, out string vArg, out _, out string? lodOrBiasArg, out DxilSampleKind sampleKind, out var gradArgs))
            {
                if (handles.TryGetValue(texH, out var tb) && tb.ClassId == 0 && texRegToSampler.TryGetValue(tb.Reg, out string? samplerName))
                {
                    string glName = GlVar(smpVar);
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string sampleExpr = FormatMaterialTextureSample(samplerName, u, v, sampleKind, lodOrBiasArg, gradArgs, ssaExpr);
                    emittedLines.Add((glName, $"vec4 {glName} = {sampleExpr};"));
                    ssaExpr[smpVar] = glName;
                    ssaType[smpVar] = "vec4";
                }
                else if (handles.TryGetValue(texH, out var depthBind) && depthBind.ClassId == 0 && depthBind.Reg == sceneDepthReg)
                {
                    // Raw scene device depth read by FDeferredDecal* for SvPositionToDecal / SvPositionToTranslatedWorld.
                    ssaExpr[smpVar] = "__DECAL_RAW_DEPTH__";
                    ssaType[smpVar] = "vec4";
                }
                else
                {
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string depthCall = (u == "0.0" && v == "0.0")
                        ? "lfx_scene_depth()"
                        : $"lfx_scene_depth_at(vec2({u}, {v}))";
                    string glName = GlVar(smpVar);
                    emittedLines.Add((glName, $"float {glName} = {depthCall};"));
                    sceneDepthLinearExpr[smpVar] = glName;
                    ssaExpr[smpVar] = $"vec4({glName})";
                    ssaType[smpVar] = "vec4";
                }
                continue;
            }
            if (TryParseRawBufferLoadWithIndex(s, out string rblVar, out string rblIndex))
            {
                // Index 0 is EyeAdaptation buffer (1.0); dynamic PrimitiveUB index (FMeshDecals*) reads ObjectOrientation.
                ssaExpr[rblVar] = rblIndex == "0" ? "__EYE_ADAPT__" : "__DECAL_ORIENTATION__";
                ssaType[rblVar] = "vec4";
                continue;
            }
            if (TryParseTextureLoad(s, out string tlVar))
            {
                ssaExpr[tlVar] = "__STENCIL_ZERO__";
                ssaType[tlVar] = "ivec4";
                continue;
            }
            if (TryParseDiscard(s, out string discCond))
            {
                // Skip the two redundant [-1, 1] box-clip discards on lfxDecalLocalPosition already executed by lfx_initialize_decal().
                if (!decalBoundsCheckVars.Contains(discCond))
                {
                    string cond = ResolveBool(discCond, ssaExpr);
                    emittedLines.Add((null, $"if ({cond}) discard;"));
                }
                continue;
            }
            Match so = DecalStoreOutputRegex().Match(s);
            if (so.Success)
            {
                int sigOut = int.Parse(so.Groups[1].Value, CultureInfo.InvariantCulture);
                int colOut = int.Parse(so.Groups[2].Value, CultureInfo.InvariantCulture);
                string valArg = so.Groups[3].Value.Trim();
                if (colOut is >= 0 and < 4)
                {
                    if (sigOut == 0) target0[colOut] = valArg;
                    else if (sigOut == 1) target1[colOut] = valArg;
                    else if (sigOut == 2) target2[colOut] = valArg;
                }
                continue;
            }
            if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                if (TryMatchDiscardDiamond(lines, i, mainEnd, out string condVar, out int resumeLine))
                {
                    if (!decalBoundsCheckVars.Contains(condVar))
                    {
                        string cond = ResolveBool(condVar, ssaExpr);
                        emittedLines.Add((null, $"if ({cond}) discard;"));
                    }
                    i = resumeLine - 1;
                    continue;
                }
                continue;
            }

            // Intercept SvPositionToDecal (CB0[1..4]) matrix propagation & homogeneous divide before generic ALU lowering.
            if (TryInterceptDecalLocalProjection(
                    s, svPosToDecalMatVars, homogeneousDecalDivComponents, decalBoundsCheckVars,
                    ssaExpr, ssaType))
            {
                continue;
            }

            // Intercept SVPositionToTranslatedWorld (View[44..47]) homogeneous divide for decal space -> lfxDecalWorldPosition.xzy * 100.0.
            if (TryInterceptDecalWorldProjection(
                    s, svPosToWorldMatVars, homogeneousWorldDivComponents, ssaExpr, ssaType))
            {
                continue;
            }

            if (TryTranslateAluOrDxOp(s, ssaExpr, ssaType, invDeviceZVars, sceneDepthLinearExpr, pixelDepthVars,
                    svPosToWorldMatVars, homogeneousWorldDivComponents,
                    ref usesCameraDistance, ref usesViewUniform, out string? outVar, out string? outGlslType, out string? outExpr,
                    out _, out _, out _))
            {
                if (outVar is not null && outExpr is not null && outGlslType is not null)
                {
                    if (ShouldEmitTemp(outExpr))
                    {
                        string glName = GlVar(outVar);
                        emittedLines.Add((glName, $"{outGlslType} {glName} = {outExpr};"));
                        ssaExpr[outVar] = glName;
                    }
                    else
                    {
                        ssaExpr[outVar] = outExpr;
                    }
                    ssaType[outVar] = outGlslType;
                }
            }
        }

        string[] ResolveTarget(string?[] raw)
        {
            var res = new string[4];
            for (int c = 0; c < 4; c++)
                res[c] = raw[c] is null ? "0.0" : ResolveFloat(raw[c]!, ssaExpr);
            return res;
        }

        string[] t0 = ResolveTarget(target0);
        string[] t1 = ResolveTarget(target1);
        string[] t2 = ResolveTarget(target2);

        bool hasT0Alpha = target0[3] is not null && !IsLiteralZero(t0[3]);
        bool hasT1Alpha = target1[3] is not null && !IsLiteralZero(t1[3]);
        bool hasT2Alpha = target2[3] is not null && !IsLiteralZero(t2[3]);

        bool writesBaseColor = stage == CookedDecalStageKind.DBuffer && hasT0Alpha;
        bool writesNormal = stage == CookedDecalStageKind.DBuffer && hasT1Alpha;
        bool writesMaterial = stage == CookedDecalStageKind.DBuffer && hasT2Alpha;
        bool writesEmissive = stage == CookedDecalStageKind.Emissive && hasT0Alpha
            && !(IsLiteralZero(t0[0]) && IsLiteralZero(t0[1]) && IsLiteralZero(t0[2]));
        bool writesAo = stage == CookedDecalStageKind.AmbientOcclusion && hasT0Alpha;

        var rootOutputs = new List<string>();
        if (stage == CookedDecalStageKind.DBuffer)
        {
            if (writesBaseColor) rootOutputs.AddRange(t0);
            if (writesNormal) rootOutputs.AddRange(t1);
            if (writesMaterial) rootOutputs.AddRange(t2);
        }
        else if (writesEmissive || writesAo)
        {
            rootOutputs.AddRange(t0);
        }

        // Dead-code-eliminate unused temporaries for this stage.
        var live = new HashSet<string>(StringComparer.Ordinal);
        foreach (string r in rootOutputs) CollectVars(r, live);
        foreach (var entry in emittedLines)
            if (entry.VarName is null) CollectVars(entry.Code, live);
        bool changed = true;
        while (changed)
        {
            changed = false;
            for (int idx = emittedLines.Count - 1; idx >= 0; idx--)
            {
                var (v, code) = emittedLines[idx];
                if (v is not null && live.Contains(v))
                {
                    int before = live.Count;
                    CollectVars(code, live);
                    if (live.Count != before) changed = true;
                }
            }
        }

        var glsl = new StringBuilder();
        if (usesViewBasis && (rootOutputs.Any(r => r.Contains("lfx_dx_cam_", StringComparison.Ordinal))
                || emittedLines.Any(e => (e.VarName is null || live.Contains(e.VarName)) && e.Code.Contains("lfx_dx_cam_", StringComparison.Ordinal))))
        {
            glsl.AppendLine("    vec3 lfx_dx_cam_r = normalize(CameraRight.xyz.xzy);");
            glsl.AppendLine("    vec3 lfx_dx_cam_u = normalize(CameraUp.xyz.xzy);");
            glsl.AppendLine("    vec3 lfx_dx_cam_f = normalize(-cross(CameraRight.xyz, CameraUp.xyz)).xzy;");
        }
        foreach (var (v, code) in emittedLines)
        {
            if (v is null || live.Contains(v))
                glsl.AppendLine("    " + code);
        }

        string provenance = $"{ps.VertexFactory}:{ps.ShaderType}(t0a={t0[3]},t1a={t1[3]},t2a={t2[3]})";
        return new CookedDxilDecalStageOutput(
            stage,
            glsl.ToString(),
            t0, t1, t2,
            writesBaseColor, writesNormal, writesMaterial, writesEmissive, writesAo,
            usesSceneDepth, usesPixelDepth, usesViewUniform, usesProjectionMatrix,
            boundTextures,
            provenance);
    }

    private static string MapDecalShaderInput(SigInput sig, int colIdx, bool isIntInput)
    {
        if (sig.Name.Equals("SV_Position", StringComparison.OrdinalIgnoreCase))
        {
            return colIdx switch
            {
                0 => "gl_FragCoord.x",
                1 => "(CameraRight.w > 0.5 ? ((1.0 / max(DecalViewport.y, 1.0e-6)) - gl_FragCoord.y) : gl_FragCoord.y)",
                2 => "lfxDecalPhysicalDepth",
                _ => "1.0"
            };
        }
        if (sig.Name.Equals("SV_IsFrontFace", StringComparison.OrdinalIgnoreCase))
            return isIntInput ? "(gl_FrontFacing ? 1 : 0)" : "(gl_FrontFacing ? 1.0 : 0.0)";
        if (sig.Name.Equals("TEXCOORD", StringComparison.OrdinalIgnoreCase))
        {
            // FMeshDecals* fallback inputs: TEXCOORD0 = DecalUV, TEXCOORD10/11 = tangent/normal basis.
            if (sig.Index == 0)
                return colIdx switch { 0 => "effectUV.x", 1 => "effectUV.y", 2 => "effectUV1.x", _ => "effectUV1.y" };
            if (sig.Index == 10)
                return colIdx switch { 0 => "1.0", 1 => "0.0", 2 => "0.0", _ => "0.0" };
            if (sig.Index == 11)
                return colIdx switch { 0 => "0.0", 1 => "0.0", 2 => "1.0", _ => "1.0" };
        }
        return isIntInput ? "0" : "0.0";
    }

    private static void MapDeferredDecalCBufferExtract(
        int row,
        int fieldIdx,
        string evVar,
        HashSet<string> svPosToDecalMatVars,
        out string mappedExpr,
        out string mappedType)
    {
        mappedType = "float";
        // CB0[1..4]: SvPositionToDecal 4x4 matrix
        if (row is >= 1 and <= 4)
        {
            svPosToDecalMatVars.Add(evVar);
            mappedExpr = "0.0";
            return;
        }
        // CB0[5..7]: DecalToWorld 3x3 basis in UE left-handed Z-up space (DecalLocalToWorld columns swizzled .xzy)
        if (row is >= 5 and <= 7 && fieldIdx < 3)
        {
            int col = row - 5;
            char swz = "xzy"[fieldIdx];
            mappedExpr = $"DecalLocalToWorld[{col}].{swz}";
            return;
        }
        // CB0[9]: DecalInverseScale.xyz
        if (row == 9)
        {
            mappedExpr = $"DecalInverseScale.{"xyzw"[fieldIdx]}";
            return;
        }
        // CB0[10]: DecalOrientation in UE Z-up space
        if (row == 10)
        {
            mappedExpr = fieldIdx < 3 ? $"DecalOrientationValue.{"xzy"[fieldIdx]}" : "0.0";
            return;
        }
        // CB0[11]: DecalParams (x = screenOpacity, y = lifetimeOpacity, z = preExposure, w = sign)
        if (row == 11)
        {
            mappedExpr = $"DecalFadeParameters.{"xyzw"[fieldIdx]}";
            return;
        }
        // CB0[12]: DecalColorParam (rgba)
        if (row == 12)
        {
            mappedExpr = $"DecalColorValue.{"xyzw"[fieldIdx]}";
            return;
        }
        mappedExpr = "0.0";
    }

    private static bool TryInterceptDecalLocalProjection(
        string line,
        HashSet<string> svPosToDecalMatVars,
        Dictionary<string, int> homogeneousDecalDivComponents,
        HashSet<string> decalBoundsCheckVars,
        Dictionary<string, string> ssaExpr,
        Dictionary<string, string> ssaType)
    {
        Match dt = DxTertiaryRegex().Match(line);
        if (dt.Success && int.Parse(dt.Groups[2].Value, CultureInfo.InvariantCulture) == 46)
        {
            string outVar = dt.Groups[1].Value;
            string fA = dt.Groups[3].Value, fB = dt.Groups[4].Value, fC = dt.Groups[5].Value;
            if (svPosToDecalMatVars.Contains(fA) || svPosToDecalMatVars.Contains(fB) || svPosToDecalMatVars.Contains(fC))
            {
                svPosToDecalMatVars.Add(outVar);
                ssaExpr[outVar] = "0.0";
                ssaType[outVar] = "float";
                return true;
            }
        }

        Match bin = BinaryOpRegex().Match(line);
        if (bin.Success)
        {
            string outVar = bin.Groups[1].Value;
            string op = bin.Groups[2].Value;
            string ty = bin.Groups[3].Value;
            string a = bin.Groups[4].Value;
            string b = bin.Groups[5].Value;

            if (op is "fmul" or "fadd" && (svPosToDecalMatVars.Contains(a) || svPosToDecalMatVars.Contains(b)))
            {
                svPosToDecalMatVars.Add(outVar);
                ssaExpr[outVar] = "0.0";
                ssaType[outVar] = "float";
                return true;
            }
            if (op == "fdiv" && ty == "float" && svPosToDecalMatVars.Contains(a) && svPosToDecalMatVars.Contains(b))
            {
                int compIdx = homogeneousDecalDivComponents.TryGetValue(b, out int prev) ? prev : 0;
                if (compIdx < 3)
                {
                    homogeneousDecalDivComponents[b] = compIdx + 1;
                    ssaExpr[outVar] = compIdx switch
                    {
                        0 => "lfxDecalLocalPosition.x",
                        1 => "lfxDecalLocalPosition.y",
                        _ => "lfxDecalLocalPosition.z"
                    };
                    ssaType[outVar] = "float";
                    decalBoundsCheckVars.Add(outVar);
                    return true;
                }
            }
            // Track the immediate [-1, 1] clip test (`x + 1.0 < 0` or `1.0 - x < 0` combined via `or`) so we skip the duplicate discard.
            if (op is "fadd" or "fsub" && ty == "float")
            {
                bool aLocal = decalBoundsCheckVars.Contains(a) && ssaExpr.TryGetValue(a, out var ea) && ea.StartsWith("lfxDecalLocalPosition.", StringComparison.Ordinal);
                bool bLocal = decalBoundsCheckVars.Contains(b) && ssaExpr.TryGetValue(b, out var eb) && eb.StartsWith("lfxDecalLocalPosition.", StringComparison.Ordinal);
                if ((aLocal && b == "1.000000e+00") || (bLocal && a == "1.000000e+00"))
                    decalBoundsCheckVars.Add(outVar);
            }
            if (op == "or" && ty == "i1" && decalBoundsCheckVars.Contains(a) && decalBoundsCheckVars.Contains(b))
                decalBoundsCheckVars.Add(outVar);
        }

        Match cmp = CmpRegex().Match(line);
        if (cmp.Success)
        {
            string outVar = cmp.Groups[1].Value;
            string a = cmp.Groups[4].Value;
            string b = cmp.Groups[5].Value;
            if (decalBoundsCheckVars.Contains(a) && b == "0.000000e+00")
                decalBoundsCheckVars.Add(outVar);
        }

        return false;
    }

    private static bool TryInterceptDecalWorldProjection(
        string line,
        HashSet<string> svPosToWorldMatVars,
        Dictionary<string, int> homogeneousWorldDivComponents,
        Dictionary<string, string> ssaExpr,
        Dictionary<string, string> ssaType)
    {
        Match bin = BinaryOpRegex().Match(line);
        if (bin.Success && bin.Groups[2].Value == "fdiv" && bin.Groups[3].Value == "float")
        {
            string outVar = bin.Groups[1].Value;
            string a = bin.Groups[4].Value;
            string b = bin.Groups[5].Value;
            if (svPosToWorldMatVars.Contains(a) && svPosToWorldMatVars.Contains(b))
            {
                int compIdx = homogeneousWorldDivComponents.TryGetValue(b, out int prev) ? prev : 0;
                if (compIdx < 3)
                {
                    homogeneousWorldDivComponents[b] = compIdx + 1;
                    ssaExpr[outVar] = compIdx switch
                    {
                        0 => "(lfxDecalWorldPosition.x * 100.0)",
                        1 => "(lfxDecalWorldPosition.z * 100.0)",
                        _ => "(lfxDecalWorldPosition.y * 100.0)"
                    };
                    ssaType[outVar] = "float";
                    return true;
                }
            }
        }
        return false;
    }

    /// <summary>
    /// Deterministically maps each sampled material Texture2D register in a decal stage back to its
    /// exact Material uniform-buffer slot index (preserving strict ascending declaration order).
    /// When a decal pass omits unused textures (e.g. DBuffer omits EmissiveMap; AO omits NormalMap &amp; EmissiveMap),
    /// monotone dynamic programming matches each register's DXIL usage window (normal-map unpack + nearby Material CB rows)
    /// against spec.PreshaderCbMap parameter names and spec.Textures slot names.
    /// </summary>
    private static int[] ResolveDecalTextureSlotMapping(
        CookedMaterialSpec spec,
        CookedDecalStageKind stage,
        string[] lines,
        int mainStart,
        int mainEnd,
        int matCbReg,
        Dictionary<string, ResourceBind> handles,
        List<int> sampleTexRegs,
        Dictionary<int, int> sampleLineByReg,
        Dictionary<int, string> sampleVarByReg,
        List<CookedMaterialTextureSlot> orderedSlots)
    {
        int m = sampleTexRegs.Count;
        int n = orderedSlots.Count;
        if (m == 0) return Array.Empty<int>();
        if (m >= n)
            return Enumerable.Range(0, m).ToArray();

        // Build row -> set of parameter name tokens from spec.PreshaderCbMap.
        var rowTokens = new Dictionary<int, HashSet<string>>();
        foreach (var (key, expr) in spec.PreshaderCbMap)
        {
            Match rk = RowKeyRegex().Match(key);
            if (!rk.Success) continue;
            int row = int.Parse(rk.Groups[1].Value, CultureInfo.InvariantCulture);
            if (!rowTokens.TryGetValue(row, out var set))
            {
                set = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                rowTokens[row] = set;
            }
            foreach (Match id in IdentifierRegex().Matches(expr))
                set.Add(id.Value);
        }

        // Score every (regIndex, slotIndex) pair from objective DXIL signals around each sample instruction.
        var scores = new int[m, n];
        for (int rIdx = 0; rIdx < m; rIdx++)
        {
            int reg = sampleTexRegs[rIdx];
            int lineIdx = sampleLineByReg[reg];
            string smpVar = sampleVarByReg[reg];

            // Inspect a local window around the texture sample for Material CB rows and tangent-normal unpack.
            bool looksLikeNormalUnpack = false;
            var nearbyParamTokens = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            int winStart = Math.Max(mainStart + 1, lineIdx - 14);
            int winEnd = Math.Min(mainEnd, lineIdx + 28);
            bool sawMul2 = false, sawSub1 = false, sawDot2 = false;
            for (int l = winStart; l < winEnd; l++)
            {
                string trimmed = lines[l].Trim();
                if (l > lineIdx && l <= lineIdx + 12)
                {
                    if (trimmed.Contains("2.000000e+00", StringComparison.Ordinal)) sawMul2 = true;
                    if (trimmed.Contains("-1.000000e+00", StringComparison.Ordinal)) sawSub1 = true;
                    if (trimmed.Contains("@dx.op.dot2.f32", StringComparison.Ordinal)) sawDot2 = true;
                }
                if (TryParseCBufferLoad(trimmed, out _, out string cbH, out int cbRow, out _)
                    && handles.TryGetValue(cbH, out var b) && b.ClassId == 2 && b.Reg == matCbReg
                    && rowTokens.TryGetValue(cbRow, out var toks))
                {
                    foreach (string tok in toks) nearbyParamTokens.Add(tok);
                }
            }
            if (sawMul2 && sawSub1 && sawDot2)
                looksLikeNormalUnpack = true;

            for (int sIdx = 0; sIdx < n; sIdx++)
            {
                string slotName = orderedSlots[sIdx].Name;
                int score = 0;

                // Signal 1: direct normal-map XY unpack (2*xy - 1, sqrt(1 - dot2))
                bool slotIsNormal = slotName.Contains("Normal", StringComparison.OrdinalIgnoreCase)
                    || slotName.EndsWith("_N", StringComparison.OrdinalIgnoreCase);
                if (looksLikeNormalUnpack && slotIsNormal) score += 100;
                else if (looksLikeNormalUnpack && !slotIsNormal) score -= 40;
                else if (!looksLikeNormalUnpack && slotIsNormal) score -= 30;

                // Signal 2: preshader Material CB parameter token overlap around the sample
                score += ScoreSlotAgainstParameterTokens(slotName, nearbyParamTokens);

                // Signal 3: stage exclusion priors (e.g. EmissiveMap is not used by DBuffer/AO; NormalMap not used by Emissive/AO)
                bool slotIsEmissive = slotName.Contains("Emissive", StringComparison.OrdinalIgnoreCase);
                if (stage == CookedDecalStageKind.DBuffer && slotIsEmissive) score -= 50;
                if (stage == CookedDecalStageKind.Emissive && slotIsNormal) score -= 50;
                if (stage == CookedDecalStageKind.AmbientOcclusion && (slotIsNormal || slotIsEmissive)) score -= 50;

                scores[rIdx, sIdx] = score;
            }
        }

        // Strict monotone DP: maximize total score over 0 <= map[0] < map[1] < ... < map[m-1] < n.
        const int NegInf = -1_000_000;
        var dp = new int[m, n];
        var choice = new int[m, n];
        for (int i = 0; i < m; i++)
            for (int j = 0; j < n; j++)
                dp[i, j] = NegInf;

        for (int j = 0; j <= n - m; j++)
        {
            dp[0, j] = scores[0, j];
            choice[0, j] = -1;
        }
        for (int i = 1; i < m; i++)
        {
            for (int j = i; j <= n - (m - i); j++)
            {
                int bestPrev = NegInf;
                int bestPrevIdx = -1;
                for (int k = i - 1; k < j; k++)
                {
                    if (dp[i - 1, k] > bestPrev)
                    {
                        bestPrev = dp[i - 1, k];
                        bestPrevIdx = k;
                    }
                }
                dp[i, j] = bestPrev + scores[i, j];
                choice[i, j] = bestPrevIdx;
            }
        }

        int bestEnd = m - 1;
        for (int j = m; j < n; j++)
        {
            if (dp[m - 1, j] > dp[m - 1, bestEnd])
                bestEnd = j;
        }

        var mapping = new int[m];
        int cur = bestEnd;
        for (int i = m - 1; i >= 0; i--)
        {
            mapping[i] = cur;
            cur = choice[i, cur];
        }
        return mapping;
    }

    private static int ScoreSlotAgainstParameterTokens(string slotName, HashSet<string> tokens)
    {
        if (tokens.Count == 0 || string.IsNullOrWhiteSpace(slotName)) return 0;
        int score = 0;
        string lowerSlot = slotName.ToLowerInvariant();
        foreach (string tok in tokens)
        {
            string lt = tok.ToLowerInvariant();
            if (lt.Length < 2) continue;
            if (lowerSlot.Contains("mask", StringComparison.Ordinal) && lt.Contains("mask", StringComparison.Ordinal))
                score += 35;
            if (lowerSlot.Contains("emissive", StringComparison.Ordinal) && lt.Contains("emissive", StringComparison.Ordinal))
                score += 35;
            if (lowerSlot.Contains("normal", StringComparison.Ordinal) && lt.Contains("normal", StringComparison.Ordinal))
                score += 35;
            if (lowerSlot.Contains("turbulence", StringComparison.Ordinal) && lt.Contains("turbulence", StringComparison.Ordinal))
                score += 35;
            if (lowerSlot.Contains("main", StringComparison.Ordinal) && lt.Contains("main", StringComparison.Ordinal))
                score += 30;
            if ((lowerSlot.Contains("basecolor", StringComparison.Ordinal) || lowerSlot.Contains("color", StringComparison.Ordinal))
                && (lt is "color" or "color_channel" or "basecolor" || lt.Contains("basecolor", StringComparison.Ordinal)))
                score += 35;
            if ((lowerSlot == "arm" || lowerSlot.Contains("orm", StringComparison.Ordinal) || lowerSlot.Contains("rough", StringComparison.Ordinal) || lowerSlot.Contains("metal", StringComparison.Ordinal))
                && (lt is "metallic" or "roughness" or "ao" || lt.Contains("roughness", StringComparison.Ordinal) || lt.Contains("metallic", StringComparison.Ordinal)))
                score += 35;
        }
        return score;
    }

    private static bool TryParseRawBufferLoadWithIndex(string s, out string varName, out string indexArg)
    {
        varName = indexArg = "";
        Match m = RawBufferLoadWithIndexRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        indexArg = m.Groups[2].Value.Trim();
        return true;
    }

    [GeneratedRegex(@"^call\s+void\s+@dx\.op\.storeOutput\.f32\(i32\s+5,\s*i32\s+(\d+),\s*i32\s+0,\s*i8\s+(\d+),\s*float\s+([^)]+)\)")]
    private static partial Regex DecalStoreOutputRegex();

    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.\w+\s+@dx\.op\.rawBufferLoad\.\w+\(i32\s+139,\s*%dx\.types\.Handle\s+%\d+,\s*i32\s+([^,]+),")]
    private static partial Regex RawBufferLoadWithIndexRegex();
}
