using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Materials.Cooked;

internal sealed record CookedMaterialOverrides(
    IReadOnlyDictionary<string, double> Scalars,
    IReadOnlyDictionary<string, double[]> Vectors,
    IReadOnlyDictionary<string, string> Textures);

internal sealed record CookedDxilMaterialOutput(
    string GlslBody,
    string EmissionExpr,
    string OpacityExpr,
    bool UsesDynamicParam0,
    bool UsesDynamicParam1,
    bool UsesDynamicParam2,
    bool UsesDynamicParam3,
    bool UsesSceneDepth,
    bool UsesPixelDepth,
    bool UsesSceneColor,
    bool UsesViewUniform,
    bool UsesProjectionMatrix,
    bool UsesCameraDistance,
    IReadOnlyList<(string SamplerVar, string TextureObjectPath, MaterialTextureSamplerSource SamplerSource)> BoundTextures,
    bool IsDistortionPass = false,
    bool HasDiscard = false,
    string OutputProvenance = "",
    bool UsesPerVertexAmbient = false,
    bool UsesPerVertexDirectional = false,
    bool UsesPerPixelTlvAmbient = false,
    bool UsesPerPixelTlvDirectional = false,
    bool ModulateFogSquared = false,
    int MaterialViewFlags = 0,
    bool UsesPerlinGradientLut = false,
    bool IsZeroBasePass = false,
    bool IsZeroDistortion = false)
{
    internal string TranslucencyVolumeMode => UsesPerPixelTlvAmbient
        ? "pixel"
        : UsesPerVertexDirectional
            ? "vertex_directional"
            : UsesPerVertexAmbient ? "vertex_non_directional" : "none";
}

/// <summary>Deterministically lowers a selected cooked material DXIL pixel shader + preshader CB map to LumenFX GLSL.</summary>
internal static partial class CookedDxilMaterialCompiler
{
    private readonly record struct ResourceBind(int ClassId, int Reg, int Space); // 0=SRV, 1=UAV, 2=CBV, 3=Sampler
    private readonly record struct SigInput(string Name, int Index, int Reg);
    private readonly record struct LoopPhi(string Var, string GlslType, string InitVal, string NextVal);
    private readonly record struct ExitPhi(string Var, string GlslType, string BypassVal, string LoopVal);
    private readonly record struct LiveOutVar(string Var, string GlslType);
    private sealed record CountedLoopRegion(
        string? GuardCond,
        bool GuardTrueEntersLoop,
        string BodyLabel,
        int BodyInstStart,
        int BodyInstEnd,
        string BackCond,
        bool BackTrueExitsLoop,
        string ExitBlockLabel,
        int ExitInstStart,
        IReadOnlyList<LoopPhi> LoopPhis,
        IReadOnlyList<ExitPhi> ExitPhis,
        IReadOnlyList<LiveOutVar> LiveOutVars,
        bool HasDiscard);
    private sealed record VirtualTextureSampleRegion(
        string LogicalUVar,
        string LogicalVVar,
        int PhysTexReg,
        string PhysSampleVar,
        IReadOnlyList<(string PhiVar, int ComponentIndex)> OutputPhis,
        IReadOnlyList<(string PhiVar, string GlslType)> MidPhis,
        string OutBlockLabel,
        int OutInstStart);

    internal static CookedDxilMaterialOutput CompilePixelShader(
        CookedMaterialSpec spec,
        CookedMaterialShaderEntry ps,
        MaterialVertexFactory vertexFactory,
        string blendMode,
        CookedMaterialOverrides overrides,
        Func<string, int, string?> fallbackTextureResolver,
        Func<string, MaterialTextureSamplerSource, bool, string> allocateSampler,
        CookedMaterialShaderEntry? companionMaskPs = null,
        Func<int, string?>? resolveMaterialCollectionUniform = null)
    {
        string resolvedDxilLlPath = CookedDxilDisassembler.EnsureDxilLlPath(ps.DxilLlPath);

        double[][] matCb = EvaluatePreshaderCb(spec, overrides);
        string[] lines = File.ReadAllLines(resolvedDxilLlPath);
        int mainStart = Array.FindIndex(lines, l => l.TrimStart().StartsWith("define void @", StringComparison.Ordinal));
        if (mainStart < 0)
            throw new ConversionException($"Cooked material DXIL IR missing pixel entry function: {ps.DxilLlPath}");
        int mainEnd = Array.FindIndex(lines, mainStart + 1, l => l.Trim() == "}");
        if (mainEnd < 0) mainEnd = lines.Length;

        // Parse DXIL metadata to detect CBuffer roles generically (View, Primitive, DistortionPass, Niagara*VF, Material, MaterialCollection<N>).
        int viewCbReg = 0;
        int primitiveCbReg = -1;
        int distortionPassCbReg = -1;
        int vfCbReg = -1;
        string vfCbKind = "";
        int matCbReg = string.IsNullOrWhiteSpace(ps.DetectedMaterialCb) ? -1 : ParseRegIndex(ps.DetectedMaterialCb);
        var matCollectionCbRegs = new Dictionary<int, int>();
        for (int i = mainEnd + 1; i < lines.Length; i++)
        {
            Match cm = DxilCbMetaRegex().Match(lines[i]);
            if (!cm.Success) continue;
            string structName = cm.Groups[1].Value;
            int reg = int.Parse(cm.Groups[2].Value, CultureInfo.InvariantCulture);
            if (structName.EndsWith(".View", StringComparison.Ordinal) || structName == "View")
                viewCbReg = reg;
            else if (structName.EndsWith(".Primitive", StringComparison.Ordinal) || structName == "Primitive")
                primitiveCbReg = reg;
            else if (structName.Contains("DistortionPass", StringComparison.Ordinal))
                distortionPassCbReg = reg;
            else if (structName == "Material" || structName.EndsWith(".Material", StringComparison.Ordinal))
                matCbReg = reg;
            else if (TryParseMaterialCollectionIndex(structName, out int collIdx))
                matCollectionCbRegs[reg] = collIdx;
            else if (structName.Contains("NiagaraSpriteVF", StringComparison.Ordinal))
            {
                vfCbReg = reg;
                vfCbKind = "Sprite";
            }
            else if (structName.Contains("NiagaraMeshVF", StringComparison.Ordinal))
            {
                vfCbReg = reg;
                vfCbKind = "Mesh";
            }
            else if (structName.Contains("NiagaraRibbonVF", StringComparison.Ordinal))
            {
                vfCbReg = reg;
                vfCbKind = "Ribbon";
            }
        }
        if (matCbReg < 0) matCbReg = 4;

        bool isDistortionPass = ps.ShaderType.Contains("Distortion", StringComparison.OrdinalIgnoreCase);

        var sigInputs = BuildInputSignatureMap(lines, mainStart, mainEnd, ps.Inputs);

        // First pass: scan handles, conditional-discard diamonds, material-body counted loops, texture registers, and the epilogue/AVSM boundary.
        var handles = new Dictionary<string, ResourceBind>(StringComparer.Ordinal);
        var resourceTypes = new Dictionary<string, string>(StringComparer.Ordinal);
        var cubeSrvRegs = CollectCubeSrvRegisters(lines, mainEnd, ps);
        var sampleTexRegs = new List<int>();
        var sampleCubeRegs = new List<int>();
        var vtTexRegs = new List<int>();
        var sceneColorTexRegs = new HashSet<int>();
        var perlinGradientTexRegs = new HashSet<int>();
        var discardDiamondRanges = new Dictionary<int, (string CondVar, int ResumeLine)>();
        var countedLoopRanges = new Dictionary<int, CountedLoopRegion>();
        var vtSampleRanges = new Dictionary<int, VirtualTextureSampleRegion>();
        var vtPageUvs = new Dictionary<string, (string U, string V)>(StringComparer.Ordinal);
        string currentScanBlock = "%0";
        int stopLine = mainEnd;

        void ScanTextureSample(string stmt, int lineIdx, int scanLimit)
        {
            if (!TryParseSampleAny(stmt, out string smpVar, out string texH, out _, out _, out _, out _, out string? lodArg, out DxilSampleKind sampleKind, out _))
                return;
            if (!handles.TryGetValue(texH, out var tb) || tb.ClassId != 0)
                return;
            if (cubeSrvRegs.Contains(tb.Reg))
            {
                if (!sampleCubeRegs.Contains(tb.Reg))
                    sampleCubeRegs.Add(tb.Reg);
                return;
            }
            if (!isDistortionPass && blendMode is not ("BLEND_Opaque" or "BLEND_Masked")
                && IsSceneColorDecodedSample(lines, lineIdx, scanLimit, smpVar))
            {
                sceneColorTexRegs.Add(tb.Reg);
                return;
            }
            if (sampleKind == DxilSampleKind.Level && lodArg == "0.000000e+00"
                && IsPerlinGradientNoiseSample(lines, lineIdx, scanLimit, smpVar))
            {
                perlinGradientTexRegs.Add(tb.Reg);
                return;
            }
            bool isSceneDepthSample = blendMode is not ("BLEND_Opaque" or "BLEND_Masked")
                && sampleKind == DxilSampleKind.Level && lodArg == "0.000000e+00";
            if (!isSceneDepthSample && !sceneColorTexRegs.Contains(tb.Reg) && !perlinGradientTexRegs.Contains(tb.Reg)
                && !vtTexRegs.Contains(tb.Reg) && !sampleTexRegs.Contains(tb.Reg))
                sampleTexRegs.Add(tb.Reg);
        }

        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal))
            {
                string rest = s["; <label>:".Length..].TrimStart();
                int sp = rest.IndexOfAny(new[] { ' ', '\t', ';' });
                currentScanBlock = "%" + (sp > 0 ? rest[..sp] : rest);
                continue;
            }
            if (TryParseCreateHandle(s, out string hVar, out ResourceBind bind))
            {
                handles[hVar] = bind;
                continue;
            }
            if (TryParseAnnotateHandle(s, out string aVar, out string srcH, out string resDesc))
            {
                if (handles.TryGetValue(srcH, out var b))
                {
                    handles[aVar] = b;
                    if (b.ClassId == 0 && IsCubeResourceDescription(resDesc))
                        cubeSrvRegs.Add(b.Reg);
                }
                resourceTypes[aVar] = resDesc;
                continue;
            }
            // Detect CB2[85] (volumetric fog) in BasePass or DistortionPass[60] (AVSM) in DistortionPass.
            if (TryParseCBufferLoad(s, out _, out string cbH, out int cbRow, out _))
            {
                if (handles.TryGetValue(cbH, out var b) && b.ClassId == 2)
                {
                    if (!isDistortionPass && b.Reg == 2 && cbRow == 85)
                    {
                        stopLine = i;
                        break;
                    }
                    if (isDistortionPass && b.Reg == distortionPassCbReg && cbRow == 60)
                    {
                        stopLine = i;
                        break;
                    }
                }
            }
            if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                // Check for a conditional-discard diamond: `br i1 %c, label %D, label %N` where %D is `{ discard(true); br label %N; }`.
                if (TryMatchDiscardDiamond(lines, i, mainEnd, out string condVar, out int resumeLine))
                {
                    discardDiamondRanges[i] = (condVar, resumeLine);
                    i = resumeLine - 1;
                    continue;
                }
                // Check for a material-body counted loop (guarded or unguarded, e.g. radial blur, simplex noise, or dead engine plane loop) before the engine epilogue.
                if (!isDistortionPass && TryMatchCountedLoopRegion(lines, i, mainEnd, currentScanBlock, out CountedLoopRegion? loopRegion) && loopRegion is not null)
                {
                    countedLoopRanges[i] = loopRegion;
                    bool isDeadEngineLoop = loopRegion.GuardCond is null
                        && loopRegion.LiveOutVars.Count == 0
                        && loopRegion.ExitPhis.Count == 0
                        && !loopRegion.HasDiscard;
                    if (!isDeadEngineLoop)
                    {
                        for (int li = loopRegion.BodyInstStart; li < loopRegion.BodyInstEnd; li++)
                        {
                            string ls = lines[li].Trim();
                            if (TryParseCreateHandle(ls, out string lhVar, out ResourceBind lbind))
                                handles[lhVar] = lbind;
                            else if (TryParseAnnotateHandle(ls, out string laVar, out string lsrcH, out string lresDesc))
                            {
                                if (handles.TryGetValue(lsrcH, out var lb))
                                {
                                    handles[laVar] = lb;
                                    if (lb.ClassId == 0 && IsCubeResourceDescription(lresDesc))
                                        cubeSrvRegs.Add(lb.Reg);
                                }
                                resourceTypes[laVar] = lresDesc;
                            }
                            else
                            {
                                ScanTextureSample(ls, li, loopRegion.BodyInstEnd);
                            }
                        }
                    }
                    currentScanBlock = loopRegion.ExitBlockLabel;
                    i = loopRegion.ExitInstStart - 1;
                    continue;
                }
                // Check for a UE5 Virtual Texture page-table + physical-texture lookup pair before the engine epilogue.
                if (!isDistortionPass && TryMatchVirtualTextureSampleRegion(lines, mainStart, i, mainEnd, currentScanBlock, handles, vtPageUvs, out VirtualTextureSampleRegion? vtRegion) && vtRegion is not null)
                {
                    vtSampleRanges[i] = vtRegion;
                    if (!vtTexRegs.Contains(vtRegion.PhysTexReg))
                        vtTexRegs.Add(vtRegion.PhysTexReg);
                    currentScanBlock = vtRegion.OutBlockLabel;
                    i = vtRegion.OutInstStart - 1;
                    continue;
                }
                stopLine = i;
                break;
            }
            ScanTextureSample(s, i, mainEnd);
        }
        sampleTexRegs.RemoveAll(r => sceneColorTexRegs.Contains(r) || perlinGradientTexRegs.Contains(r) || vtTexRegs.Contains(r));

        // Bind material Texture2D (group 0), TextureCube (group 1), and VirtualTexture (group 5) registers independently to avoid cross-shape aliasing.
        sampleTexRegs.Sort();
        sampleCubeRegs.Sort();
        vtTexRegs.Sort();
        var ordered2DSlots = spec.Textures.Where(t => t.TextureTypeGroup == 0).OrderBy(t => t.Slot).ToList();
        var orderedCubeSlots = spec.Textures.Where(t => t.TextureTypeGroup == 1).OrderBy(t => t.Slot).ToList();
        var orderedVtSlots = spec.Textures.Where(t => t.TextureTypeGroup == 5).OrderBy(t => t.Slot).ToList();
        if (sampleTexRegs.Count == 0 && ordered2DSlots.Count > 0)
        {
            foreach (JObject r in ps.Resources.OfType<JObject>())
            {
                if (r.Value<string>("type") == "texture" && r.Value<string>("dim") == "2d" && r.Value<string>("format") == "f32")
                {
                    int reg = ParseRegIndex(r.Value<string>("bind") ?? "t0");
                    if (!(isDistortionPass && reg == 0)
                        && !cubeSrvRegs.Contains(reg)
                        && !sceneColorTexRegs.Contains(reg)
                        && !perlinGradientTexRegs.Contains(reg)
                        && !vtTexRegs.Contains(reg))
                        sampleTexRegs.Add(reg);
                }
            }
            sampleTexRegs.Sort();
        }

        var boundTextures = new List<(string SamplerVar, string TextureObjectPath, MaterialTextureSamplerSource SamplerSource)>();
        var texRegToSampler = new Dictionary<int, string>();
        var boundCubeRegs = new HashSet<int>();
        var basePassUsed2DSlots = new HashSet<int>();
        var basePass2DSlotByReg = new Dictionary<int, CookedMaterialTextureSlot>();

        void BindMaterialTextureGroup(
            IReadOnlyList<int> regs,
            IReadOnlyList<CookedMaterialTextureSlot> orderedSlots,
            bool isCube,
            bool isVt = false)
        {
            if (regs.Count == 0) return;
            string expectedDim = isCube ? "cube" : "2d";
            string kindLabel = isCube ? "TextureCube" : "Texture2D";
            var explicitSlotByReg = BuildExplicitTextureSlotMap(ps, orderedSlots, expectedDim);
            for (int idx = 0; idx < regs.Count; idx++)
            {
                int reg = regs[idx];
                CookedMaterialTextureSlot? slot = explicitSlotByReg.TryGetValue(reg, out var explicitSlot)
                    ? explicitSlot
                    : (idx < orderedSlots.Count ? orderedSlots[idx] : null);
                string slotName = slot?.Name ?? $"Tex_{idx}";
                int texIndex = slot?.TextureIndex ?? idx;
                string? texPath = ResolveCookedTexturePath(slot?.ScopedName ?? slotName, texIndex, overrides, fallbackTextureResolver);
                if (string.IsNullOrWhiteSpace(texPath))
                {
                    throw new ConversionException(
                        $"Cooked material {spec.Name} ({ps.VertexFactory}:{ps.ShaderType}) texture register t{reg} " +
                        $"(slot {slot?.Slot ?? idx}, param '{slotName}', texture_index={texIndex}) has no bound {kindLabel}");
                }

                MaterialTextureSamplerSource samplerSource = ParseCookedSamplerSource(slot?.SamplerSource);
                string samplerVar = allocateSampler(texPath, samplerSource, isCube);
                texRegToSampler[reg] = samplerVar;
                if (isCube) boundCubeRegs.Add(reg);
                else if (slot is not null && !isVt)
                {
                    basePassUsed2DSlots.Add(slot.Slot);
                    basePass2DSlotByReg[reg] = slot;
                }
                boundTextures.Add((samplerVar, texPath, samplerSource));
            }
        }

        // Only single-level, wrapped, explicitly exported volume atlases are eligible here.
        // Keep the independent Texture3D group out of the sequential Texture2D register map.
        var volumeAtlases = new Dictionary<int, JObject>();
        if (ps.BindingInfo?["volume_atlases"] is JObject atlases)
        {
            var slots = spec.Textures.Where(t => t.TextureTypeGroup == 4).ToDictionary(t => t.Slot);
            foreach (var entry in atlases.Properties())
            {
                if (!TryParseTextureRegisterKey(entry.Name, out int reg) || entry.Value is not JObject atlas
                        || !sampleTexRegs.Remove(reg) || !slots.TryGetValue(atlas.Value<int?>("slot") ?? -1, out var slot)
                        || !handles.Any(h => h.Value.ClassId == 0 && h.Value.Reg == reg
                            && resourceTypes.GetValueOrDefault(h.Key)?.StartsWith("Texture3D", StringComparison.Ordinal) == true))
                    throw new ConversionException($"Invalid cooked volume binding {entry.Name} in {spec.Name}");
                string? path = ResolveCookedTexturePath(slot.ScopedName ?? slot.Name, slot.TextureIndex,
                    overrides, fallbackTextureResolver);
                if (string.IsNullOrWhiteSpace(path))
                    throw new ConversionException($"Cooked volume {spec.Name} has no source for t{reg}");
                var source = ParseCookedSamplerSource(slot.SamplerSource);
                string sampler = allocateSampler(path, source, false);
                boundTextures.Add((sampler, path, source));
                texRegToSampler.Add(reg, sampler);
                volumeAtlases.Add(reg, atlas);
            }
        }
        BindMaterialTextureGroup(sampleTexRegs, ordered2DSlots, isCube: false);
        BindMaterialTextureGroup(sampleCubeRegs, orderedCubeSlots, isCube: true);
        if (vtTexRegs.Count > 0)
            BindMaterialTextureGroup(vtTexRegs, orderedVtSlots.Count > 0 ? orderedVtSlots : ordered2DSlots, isCube: false, isVt: true);

        int preshaderRowOffset = DetectPreshaderRowOffset(spec, lines, mainStart, mainEnd, matCbReg, orderedVtSlots.Count, vtTexRegs.Count, matCb.Length);

        // Pass 2: lower instructions from mainStart + 1 up to stopLine (flattening conditional-discard diamonds and counted loops).
        var cbLoads = new Dictionary<string, (int CbReg, int Row)>(StringComparer.Ordinal);
        var ssaExpr = new Dictionary<string, string>(StringComparer.Ordinal);
        var ssaType = new Dictionary<string, string>(StringComparer.Ordinal);
        var emittedLines = new List<(string? VarName, string Code)>();
        var compoundDefs = new Dictionary<int, HashSet<string>>();

        bool usesDynamic0 = false, usesDynamic1 = false, usesDynamic2 = false, usesDynamic3 = false;
        bool usesSceneDepth = false, usesPixelDepth = false, usesSceneColor = false;
        bool usesViewUniform = false, usesProjectionMatrix = false, usesCameraDistance = false;
        bool usesTangentBasis = false, usesViewBasis = false, usesWorldToClip = false;
        bool usesPerVertexAmbient = false, usesPerVertexDirectional = false;
        bool usesPerPixelTlvAmbient = false, usesPerPixelTlvDirectional = false;
        bool hasDiscard = false;
        bool usesPerlinGradientLut = false;

        var invDeviceZVars = new HashSet<string>(StringComparer.Ordinal);
        var sceneDepthLinearExpr = new Dictionary<string, string>(StringComparer.Ordinal);
        var pixelDepthVars = new HashSet<string>(StringComparer.Ordinal);
        var svPosToWorldMatVars = new HashSet<string>(StringComparer.Ordinal);
        var homogeneousWorldDivComponents = new Dictionary<string, int>(StringComparer.Ordinal);
        var gpuScenePrimitiveOffset = new Dictionary<string, int>(StringComparer.Ordinal);
        var gpuScenePrimitiveMulVars = new HashSet<string>(StringComparer.Ordinal);

        void LowerSingleStatement(string s, List<(string? VarName, string Code)> destEmitted)
        {
            if (string.IsNullOrEmpty(s) || s.StartsWith(';')) return;

            if (TryParseCreateHandle(s, out string chVar, out ResourceBind chBind))
            {
                handles[chVar] = chBind;
                return;
            }
            if (TryParseAnnotateHandle(s, out string ahVar, out string ahSrc, out string ahDesc))
            {
                if (handles.TryGetValue(ahSrc, out var b)) handles[ahVar] = b;
                resourceTypes[ahVar] = ahDesc;
                return;
            }
            if (TryParseCBufferLoad(s, out string cbVar, out string cbH, out int cbRow, out _))
            {
                if (handles.TryGetValue(cbH, out var b) && b.ClassId == 2)
                    cbLoads[cbVar] = (b.Reg, cbRow);
                return;
            }

            // LoadInput mapped generically by active UE5 VertexFactory interpolator layout.
            if (TryParseLoadInput(s, out string inVar, out int sigId, out int rowIdx, out int colIdx, out bool isIntInput))
            {
                if (sigInputs.TryGetValue(sigId, out var sig))
                {
                    string mapped = MapVertexFactoryInput(
                        vertexFactory, sig, colIdx, inVar, isIntInput,
                        pixelDepthVars,
                        ref usesDynamic0, ref usesDynamic1, ref usesDynamic2, ref usesDynamic3,
                        ref usesPixelDepth, ref usesViewUniform, ref usesTangentBasis,
                        ref usesPerVertexAmbient, ref usesPerVertexDirectional,
                        rowIdx);
                    ssaExpr[inVar] = mapped;
                    ssaType[inVar] = isIntInput ? "int" : "float";
                }
                return;
            }

            // extractvalue
            if (TryParseExtractValue(s, out string evVar, out string aggType, out string aggVar, out int fieldIdx))
            {
                if (cbLoads.TryGetValue(aggVar, out var cbl))
                {
                    MapCBufferExtract(
                        cbl.CbReg, cbl.Row, fieldIdx, aggType, evVar,
                        matCb, matCbReg, viewCbReg, primitiveCbReg, distortionPassCbReg, vfCbReg, vfCbKind,
                        matCollectionCbRegs, resolveMaterialCollectionUniform, spec.Name, ps.VertexFactory, ps.ShaderType,
                        invDeviceZVars, svPosToWorldMatVars,
                        ref usesViewUniform, ref usesProjectionMatrix, ref usesViewBasis, ref usesWorldToClip,
                        out string mappedExpr, out string mappedType, preshaderRowOffset);
                    ssaExpr[evVar] = mappedExpr;
                    ssaType[evVar] = mappedType;
                    return;
                }
                if (ssaExpr.TryGetValue(aggVar, out string? vecExpr))
                {
                    string swz = "xyzw"[fieldIdx].ToString();
                    bool isInt = aggType.Contains(".i32");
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
                    else if (vecExpr == "__PRIM_WORLD_TILE__")
                    {
                        ssaExpr[evVar] = "0.0";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__PRIM_WORLD_OFFSET__")
                    {
                        ssaExpr[evVar] = fieldIdx < 3 ? $"effectParticleCenter.{"xyz"[fieldIdx]}" : "0.0";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr is "__PRIM_W2L_ROW0__" or "__PRIM_W2L_ROW1__" or "__PRIM_W2L_ROW2__")
                    {
                        int w2lRow = vecExpr[^3] - '0';
                        ssaExpr[evVar] = fieldIdx < 3
                            ? (fieldIdx == w2lRow ? "1.0" : "0.0")
                            : $"(-effectParticleCenter.{"xyz"[w2lRow]})";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__PRIM_LOCAL_BOUNDS_MIN__")
                    {
                        ssaExpr[evVar] = fieldIdx < 3 ? "-50.0" : "0.0";
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__PRIM_LOCAL_BOUNDS_MAX__")
                    {
                        ssaExpr[evVar] = fieldIdx < 3 ? "50.0" : "0.0";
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
                    return;
                }
                ssaExpr[evVar] = aggType.Contains(".i32") ? "0" : "0.0";
                ssaType[evVar] = aggType.Contains(".i32") ? "int" : "float";
                return;
            }

            // sample / sampleBias / sampleLevel / sampleGrad
            if (TryParseSampleAny(s, out string smpVar, out string texH, out _, out string uArg, out string vArg, out string wArg, out string? lodOrBiasArg, out DxilSampleKind sampleKind, out var gradArgs))
            {
                if (handles.TryGetValue(texH, out var tb) && tb.ClassId == 0 && sceneColorTexRegs.Contains(tb.Reg))
                {
                    usesSceneColor = true;
                    usesViewUniform = true;
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string glName = GlVar(smpVar);
                    destEmitted.Add((glName, $"vec4 {glName} = lfx_raw_scene_color(vec2({u}, {v}));"));
                    ssaExpr[smpVar] = glName;
                    ssaType[smpVar] = "vec4";
                }
                else if (handles.TryGetValue(texH, out var tbPerlin) && tbPerlin.ClassId == 0 && perlinGradientTexRegs.Contains(tbPerlin.Reg))
                {
                    usesPerlinGradientLut = true;
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string glName = GlVar(smpVar);
                    destEmitted.Add((glName, $"vec4 {glName} = lfx_perlin_gradient_lut(vec2({u}, {v}));"));
                    ssaExpr[smpVar] = glName;
                    ssaType[smpVar] = "vec4";
                }
                else if (handles.TryGetValue(texH, out var tbMat) && tbMat.ClassId == 0 && texRegToSampler.TryGetValue(tbMat.Reg, out string? samplerName))
                {
                    string glName = GlVar(smpVar);
                    bool isCube = boundCubeRegs.Contains(tbMat.Reg);
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    if (volumeAtlases.TryGetValue(tbMat.Reg, out var atlas))
                    {
                        destEmitted.Add((glName, VolumeAtlasSample(atlas, glName, samplerName, u, v,
                            ResolveFloat(wArg, ssaExpr), sampleKind)));
                        ssaExpr[smpVar] = glName;
                        ssaType[smpVar] = "vec4";
                        return;
                    }
                    string? w = isCube ? ResolveFloat(wArg, ssaExpr) : null;
                    string sampleExpr = FormatMaterialTextureSample(samplerName, u, v, sampleKind, lodOrBiasArg, gradArgs, ssaExpr, w, isCube);
                    // A cooked linear G16 plane can be stored in the two UNORM8 channels
                    // of an LFTR surface. Recombine after filtering, before any swizzle.
                    if (ps.BindingInfo?["packed_g16"]?[$"t{tbMat.Reg}"]?.Value<string>() == "rg_msb_first")
                    {
                        if (isCube) throw new ConversionException("Packed G16 requires a linear 2D texture");
                        sampleExpr = $"vec4(dot(({sampleExpr}).rg, vec2(256.0, 1.0) / 257.0), 0.0, 0.0, 1.0)";
                    }
                    destEmitted.Add((glName, $"vec4 {glName} = {sampleExpr};"));
                    ssaExpr[smpVar] = glName;
                    ssaType[smpVar] = "vec4";
                }
                else
                {
                    // Non-material 2D sample with LOD 0.0 -> engine SceneDepth sample at (u, v).
                    usesSceneDepth = true;
                    usesPixelDepth = true;
                    usesViewUniform = true;
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string depthCall = (u == "0.0" && v == "0.0")
                        ? "lfx_scene_depth()"
                        : $"lfx_scene_depth_at(vec2({u}, {v}))";
                    string glName = GlVar(smpVar);
                    destEmitted.Add((glName, $"float {glName} = {depthCall};"));
                    sceneDepthLinearExpr[smpVar] = glName;
                    ssaExpr[smpVar] = $"vec4({glName})";
                    ssaType[smpVar] = "vec4";
                }
                return;
            }

            // rawBufferLoad (EyeAdaptation index 0 -> 1.0; GPUScene PrimitiveData slots +1/+5..+7/+18/+19/+26/+27)
            if (TryParseRawBufferLoadWithIndex(s, out string rblVar, out string rblIndex))
            {
                if (gpuScenePrimitiveOffset.TryGetValue(rblIndex, out int primSlot))
                {
                    ssaExpr[rblVar] = primSlot switch
                    {
                        1 or 18 => "__PRIM_WORLD_TILE__",
                        5 => "__PRIM_W2L_ROW0__",
                        6 => "__PRIM_W2L_ROW1__",
                        7 => "__PRIM_W2L_ROW2__",
                        19 => "__PRIM_WORLD_OFFSET__",
                        26 => "__PRIM_LOCAL_BOUNDS_MIN__",
                        27 => "__PRIM_LOCAL_BOUNDS_MAX__",
                        _ => "__EYE_ADAPT__"
                    };
                }
                else
                {
                    ssaExpr[rblVar] = "__EYE_ADAPT__";
                }
                ssaType[rblVar] = "vec4";
                return;
            }

            // textureLoad (CustomStencil Texture2D<2xU32> -> 0)
            if (TryParseTextureLoad(s, out string tlVar))
            {
                ssaExpr[tlVar] = "__STENCIL_ZERO__";
                ssaType[tlVar] = "ivec4";
                return;
            }

            // discard
            if (TryParseDiscard(s, out string discCond))
            {
                string cond = ResolveBool(discCond, ssaExpr);
                destEmitted.Add((null, $"if ({cond}) discard;"));
                hasDiscard = true;
                return;
            }

            // Binary/Unary/Tertiary/Dot DXIL ops & LLVM ALU
            if (TryTranslateAluOrDxOp(s, ssaExpr, ssaType, invDeviceZVars, sceneDepthLinearExpr, pixelDepthVars,
                    svPosToWorldMatVars, homogeneousWorldDivComponents,
                    ref usesCameraDistance, ref usesViewUniform, out string? outVar, out string? outGlslType, out string? outExpr,
                    out string? outOp, out string? opA, out string? opB))
            {
                if (outVar is not null && outGlslType == "int" && outOp == "mul" && (opB == "44" || opA == "44"))
                    gpuScenePrimitiveMulVars.Add(outVar);
                else if (outVar is not null && outGlslType == "int" && outOp is "add" or "or")
                {
                    if (opA is not null && gpuScenePrimitiveMulVars.Contains(opA) && int.TryParse(opB, CultureInfo.InvariantCulture, out int offB))
                        gpuScenePrimitiveOffset[outVar] = offB;
                    else if (opB is not null && gpuScenePrimitiveMulVars.Contains(opB) && int.TryParse(opA, CultureInfo.InvariantCulture, out int offA))
                        gpuScenePrimitiveOffset[outVar] = offA;
                }
                if (outVar is not null && outExpr is not null && outGlslType is not null)
                {
                    if (ShouldEmitTemp(outExpr))
                    {
                        string glName = GlVar(outVar);
                        destEmitted.Add((glName, $"{outGlslType} {glName} = {outExpr};"));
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

        for (int i = mainStart + 1; i < stopLine; i++)
        {
            if (discardDiamondRanges.TryGetValue(i, out var diamond))
            {
                string cond = ResolveBool(diamond.CondVar, ssaExpr);
                emittedLines.Add((null, $"if ({cond}) discard;"));
                hasDiscard = true;
                i = diamond.ResumeLine - 1;
                continue;
            }
            if (countedLoopRanges.TryGetValue(i, out var loop))
            {
                bool isDeadEngineLoop = loop.GuardCond is null
                    && loop.LiveOutVars.Count == 0
                    && loop.ExitPhis.Count == 0
                    && !loop.HasDiscard;
                if (isDeadEngineLoop)
                {
                    i = loop.ExitInstStart - 1;
                    continue;
                }

                var loopCode = new StringBuilder();
                var exitDefs = new HashSet<string>(StringComparer.Ordinal);
                int declCount = 0;
                foreach (var ep in loop.ExitPhis)
                {
                    string epGl = GlVar(ep.Var);
                    string bypassExpr = ep.GlslType == "int" ? ResolveInt(ep.BypassVal, ssaExpr) : ResolveFloat(ep.BypassVal, ssaExpr);
                    if (declCount++ > 0) loopCode.Append("    ");
                    loopCode.AppendLine($"{ep.GlslType} {epGl} = {bypassExpr};");
                    exitDefs.Add(epGl);
                }
                foreach (var lo in loop.LiveOutVars)
                {
                    string loGl = "lfx_dx_out_" + lo.Var.TrimStart('%');
                    string zeroLit = lo.GlslType == "int" ? "0" : (lo.GlslType == "bool" ? "false" : "0.0");
                    if (declCount++ > 0) loopCode.Append("    ");
                    loopCode.AppendLine($"{lo.GlslType} {loGl} = {zeroLit};");
                    exitDefs.Add(loGl);
                }

                bool hasGuard = !string.IsNullOrEmpty(loop.GuardCond);
                string indent = hasGuard ? "        " : "    ";
                string innerIndent = hasGuard ? "            " : "        ";
                if (hasGuard)
                {
                    string guardExpr = ResolveBool(loop.GuardCond!, ssaExpr);
                    string enterCond = loop.GuardTrueEntersLoop ? guardExpr : $"!({guardExpr})";
                    if (declCount > 0) loopCode.Append("    ");
                    loopCode.AppendLine($"if ({enterCond}) {{");
                }
                for (int pi = 0; pi < loop.LoopPhis.Count; pi++)
                {
                    var lp = loop.LoopPhis[pi];
                    string lpGl = GlVar(lp.Var);
                    string initExpr = lp.GlslType == "int" ? ResolveInt(lp.InitVal, ssaExpr) : ResolveFloat(lp.InitVal, ssaExpr);
                    if (!hasGuard && declCount == 0 && pi == 0)
                        loopCode.AppendLine($"{lp.GlslType} {lpGl} = {initExpr};");
                    else
                        loopCode.AppendLine($"{indent}{lp.GlslType} {lpGl} = {initExpr};");
                    ssaExpr[lp.Var] = lpGl;
                    ssaType[lp.Var] = lp.GlslType;
                }
                loopCode.AppendLine($"{indent}for (int lfx_dx_iter_{loop.BodyLabel} = 0; lfx_dx_iter_{loop.BodyLabel} < 256; lfx_dx_iter_{loop.BodyLabel}++) {{");
                var bodyEmitted = new List<(string? VarName, string Code)>();
                for (int li = loop.BodyInstStart; li < loop.BodyInstEnd; li++)
                    LowerSingleStatement(lines[li].Trim(), bodyEmitted);
                foreach (var (_, bCode) in bodyEmitted)
                    loopCode.AppendLine($"{innerIndent}{bCode}");
                foreach (var ep in loop.ExitPhis)
                {
                    string epGl = GlVar(ep.Var);
                    string loopValExpr = ep.GlslType == "int" ? ResolveInt(ep.LoopVal, ssaExpr) : ResolveFloat(ep.LoopVal, ssaExpr);
                    loopCode.AppendLine($"{innerIndent}{epGl} = {loopValExpr};");
                }
                foreach (var lo in loop.LiveOutVars)
                {
                    string loGl = "lfx_dx_out_" + lo.Var.TrimStart('%');
                    string loExpr = lo.GlslType == "int"
                        ? ResolveInt(lo.Var, ssaExpr)
                        : (lo.GlslType == "bool" ? ResolveBool(lo.Var, ssaExpr) : ResolveFloat(lo.Var, ssaExpr));
                    loopCode.AppendLine($"{innerIndent}{loGl} = {loExpr};");
                }
                string backExpr = ResolveBool(loop.BackCond, ssaExpr);
                string exitCond = loop.BackTrueExitsLoop ? backExpr : $"!({backExpr})";
                loopCode.AppendLine($"{innerIndent}if ({exitCond}) break;");
                var nextTmps = new List<(string LpGl, string TmpName)>();
                for (int pi = 0; pi < loop.LoopPhis.Count; pi++)
                {
                    var lp = loop.LoopPhis[pi];
                    string lpGl = GlVar(lp.Var);
                    string nextTmp = $"lfx_dx_next_{loop.BodyLabel}_{pi}";
                    string nextExpr = lp.GlslType == "int" ? ResolveInt(lp.NextVal, ssaExpr) : ResolveFloat(lp.NextVal, ssaExpr);
                    loopCode.AppendLine($"{innerIndent}{lp.GlslType} {nextTmp} = {nextExpr};");
                    nextTmps.Add((lpGl, nextTmp));
                }
                foreach (var (lpGl, nextTmp) in nextTmps)
                    loopCode.AppendLine($"{innerIndent}{lpGl} = {nextTmp};");
                loopCode.AppendLine($"{indent}}}");
                if (hasGuard)
                    loopCode.Append("    }");

                int compoundIdx = emittedLines.Count;
                emittedLines.Add((loop.HasDiscard ? null : "__LFX_COMPOUND__", loopCode.ToString().TrimEnd()));
                if (!loop.HasDiscard)
                    compoundDefs[compoundIdx] = exitDefs;

                foreach (var ep in loop.ExitPhis)
                {
                    ssaExpr[ep.Var] = GlVar(ep.Var);
                    ssaType[ep.Var] = ep.GlslType;
                }
                foreach (var lo in loop.LiveOutVars)
                {
                    ssaExpr[lo.Var] = "lfx_dx_out_" + lo.Var.TrimStart('%');
                    ssaType[lo.Var] = lo.GlslType;
                }
                i = loop.ExitInstStart - 1;
                continue;
            }
            if (vtSampleRanges.TryGetValue(i, out var vt))
            {
                EmitVirtualSample(vt, "lfx_dx_vt_", texRegToSampler, ssaExpr, ssaType, emittedLines, ps.BindingInfo);
                i = vt.OutInstStart - 1;
                continue;
            }

            LowerSingleStatement(lines[i].Trim(), emittedLines);
        }

        // Determine shader outputs strictly from actual dx.op.storeOutput targets (FDistortionMeshPS vs TBasePassPS*).
        var glsl = new StringBuilder();
        string emissionExpr;
        string opacityExpr;
        string outputProvenance;
        bool modulateFogSquared = false;
        bool isZeroBasePass = false;
        bool isZeroDistortion = false;
        var rootOutputs = new List<string>();
        var maskDiscardLines = new List<string>();

        if (isDistortionPass)
        {
            string[] distOut = ExtractDistortionOutputs(lines, mainStart, stopLine, mainEnd, ssaExpr);
            string posX = ResolveFloat(distOut[0], ssaExpr);
            string posY = ResolveFloat(distOut[1], ssaExpr);
            string negX = ResolveFloat(distOut[2], ssaExpr);
            string negY = ResolveFloat(distOut[3], ssaExpr);
            isZeroDistortion = IsConstantZeroGlslExpr(posX)
                && IsConstantZeroGlslExpr(posY)
                && IsConstantZeroGlslExpr(negX)
                && IsConstantZeroGlslExpr(negY);

            emittedLines.Add(("lfx_distort_offset", $"vec2 lfx_distort_offset = (vec2({posX}, {posY}) - vec2({negX}, {negY})) * 0.25;"));
            rootOutputs.Add("lfx_distort_offset");

            usesSceneColor = true;
            usesViewUniform = true;
            usesProjectionMatrix = true;
            hasDiscard = true;

            emissionExpr = "vec3(0.0)";
            opacityExpr = "0.0";
            outputProvenance = $"Distortion(pos=({distOut[0]},{distOut[1]}),neg=({distOut[2]},{distOut[3]}))";
        }
        else
        {
            // If an intermediate branch (e.g., forward light-grid loop) precedes the normal post-lighting merge block,
            // lower the straight-line ALU inside that block (per-vertex or per-pixel translucency lighting, diffuse*light, emissive clamp)
            // while skipping internal engine volumetric-fog texture lookups.
            int normalPreMergeStartLine = LowerNormalPreMergeBlock(
                lines, mainStart, stopLine, mainEnd,
                matCb, matCbReg, preshaderRowOffset, viewCbReg, distortionPassCbReg, vfCbReg, vfCbKind,
                matCollectionCbRegs, resolveMaterialCollectionUniform,
                spec.Name, ps.VertexFactory, ps.ShaderType,
                handles, resourceTypes, cbLoads, ssaExpr, ssaType, emittedLines,
                invDeviceZVars, sceneDepthLinearExpr, pixelDepthVars,
                svPosToWorldMatVars, homogeneousWorldDivComponents,
                usesPerVertexAmbient || usesPerVertexDirectional,
                ref usesCameraDistance, ref usesViewUniform, ref usesProjectionMatrix, ref usesViewBasis,
                ref usesPerPixelTlvAmbient, ref usesPerPixelTlvDirectional);

            BasePassOutputs bpOut = ExtractBasePassOutputs(lines, mainStart, stopLine, normalPreMergeStartLine, mainEnd, viewCbReg, handles, ssaExpr, blendMode);
            modulateFogSquared = bpOut.ModulateFogSquared;
            string rExpr = bpOut.R;
            string gExpr = bpOut.G;
            string bExpr = bpOut.B;
            rootOutputs.Add(rExpr);
            rootOutputs.Add(gExpr);
            rootOutputs.Add(bExpr);

            emissionExpr = $"max(vec3({rExpr}, {gExpr}, {bExpr}), vec3(0.0))";
            if (blendMode is "BLEND_Opaque" or "BLEND_Masked" && bpOut.HasDeferredBaseColor
                && !(IsLiteralZero(bpOut.BaseColorR!) && IsLiteralZero(bpOut.BaseColorG!) && IsLiteralZero(bpOut.BaseColorB!)))
            {
                rootOutputs.Add(bpOut.BaseColorR!);
                rootOutputs.Add(bpOut.BaseColorG!);
                rootOutputs.Add(bpOut.BaseColorB!);
                usesTangentBasis = true;
                emissionExpr = $"({emissionExpr} + max(vec3({bpOut.BaseColorR}, {bpOut.BaseColorG}, {bpOut.BaseColorB}), vec3(0.0)) * (0.45 + 0.55 * max(dot(lfx_dx_surf_n, normalize(vec3(0.3, 0.25, 0.92))), 0.0)))";
                // Deferred lighting reads the geometric normal even when no imported SSA value does.
                rootOutputs.Add(emissionExpr);
            }

            if (blendMode is "BLEND_Opaque" or "BLEND_Masked")
            {
                opacityExpr = "1.0";
            }
            else if (blendMode == "BLEND_Additive")
            {
                // UE5 BLEND_Additive premultiplies opacity into SV_Target0.rgb and writes SV_Target0.a = 0.0 for ONE/ONE hardware blend;
                // LumenFX "additive" uses SRC_ALPHA/ONE, so literal 0.0 alpha maps to opacity = 1.0 to preserve exact ONE/ONE semantics.
                if (bpOut.HasDynamicAlpha)
                {
                    string aExpr = bpOut.A;
                    rootOutputs.Add(aExpr);
                    opacityExpr = $"clamp({aExpr}, 0.0, 1.0)";
                }
                else
                {
                    opacityExpr = "1.0";
                }
            }
            else
            {
                string aExpr = bpOut.A;
                rootOutputs.Add(aExpr);
                opacityExpr = $"clamp({aExpr}, 0.0, 1.0)";
                isZeroBasePass = IsConstantZeroGlslExpr(rExpr)
                    && IsConstantZeroGlslExpr(gExpr)
                    && IsConstantZeroGlslExpr(bExpr)
                    && IsConstantZeroGlslExpr(aExpr);
            }

            outputProvenance = bpOut.Provenance;

            // For BLEND_Masked compiled with EarlyZ-only material masking (disc=0 in BasePass), lower discard conditions from a companion mask/depth pass.
            if (blendMode == "BLEND_Masked" && !hasDiscard && companionMaskPs is not null && CookedDxilDisassembler.PathExists(companionMaskPs.DxilLlPath))
            {
                var basePass2DFingerprints = BuildBasePass2DSlotFingerprints(
                    lines, mainStart, stopLine, matCbReg, sigInputs, basePass2DSlotByReg);
                var maskSlice = CompileMaskDiscardSlice(
                    spec, companionMaskPs, vertexFactory, matCb, preshaderRowOffset, overrides,
                    fallbackTextureResolver, allocateSampler, resolveMaterialCollectionUniform,
                    boundTextures, basePassUsed2DSlots, basePass2DFingerprints,
                    ref usesDynamic0, ref usesDynamic1, ref usesDynamic2, ref usesDynamic3,
                    ref usesSceneDepth, ref usesPixelDepth, ref usesViewUniform, ref usesProjectionMatrix,
                    ref usesCameraDistance, ref usesTangentBasis, ref usesViewBasis);
                if (maskSlice.Count > 0)
                {
                    maskDiscardLines.AddRange(maskSlice);
                    hasDiscard = true;
                    outputProvenance += $"+MaskClip({companionMaskPs.ShaderType})";
                }
            }
        }

        // Dead-code-eliminate unused emitted temporaries (always retain discard statements and output dependencies).
        var live = new HashSet<string>(StringComparer.Ordinal);
        foreach (string r in rootOutputs) CollectVars(r, live);
        foreach (var entry in emittedLines)
            if (entry.VarName is null) CollectVars(entry.Code, live);
        bool IsEmittedLive(int idx)
        {
            string? v = emittedLines[idx].VarName;
            if (v is null) return true;
            if (compoundDefs.TryGetValue(idx, out var defsSet))
            {
                foreach (string d in defsSet)
                    if (live.Contains(d)) return true;
                return false;
            }
            return live.Contains(v);
        }
        bool changed = true;
        while (changed)
        {
            changed = false;
            for (int idx = emittedLines.Count - 1; idx >= 0; idx--)
            {
                if (emittedLines[idx].VarName is not null && IsEmittedLive(idx))
                {
                    int before = live.Count;
                    CollectVars(emittedLines[idx].Code, live);
                    if (live.Count != before) changed = true;
                }
            }
        }

        bool LiveContainsToken(string token) =>
            rootOutputs.Any(r => r.Contains(token, StringComparison.Ordinal))
            || emittedLines.Where((_, idx) => IsEmittedLive(idx)).Any(e => e.Code.Contains(token, StringComparison.Ordinal))
            || maskDiscardLines.Any(l => l.Contains(token, StringComparison.Ordinal));

        // Emit standard UE5 basis helpers if referenced by any live expression (including companion mask clip lines).
        bool liveUsesTangent = usesTangentBasis && (live.Contains("lfx_dx_surf_t") || live.Contains("lfx_dx_surf_n") || live.Contains("lfx_dx_surf_sign")
            || LiveContainsToken("lfx_dx_surf_"));
        bool liveUsesViewBasis = usesViewBasis && LiveContainsToken("lfx_dx_cam_");
        bool liveUsesWorldToClip = usesWorldToClip && LiveContainsToken("lfx_dx_w2c");
        int liveMaterialViewFlags = 0;
        if (usesSceneColor || LiveContainsToken("MaterialCamera.y") || LiveContainsToken("MaterialCamera.z"))
            liveMaterialViewFlags |= 2;
        if (liveUsesWorldToClip)
            liveMaterialViewFlags |= 32;
        if (LiveContainsToken("MaterialCamera.w"))
            liveMaterialViewFlags |= 256;

        if (liveUsesViewBasis)
        {
            usesViewUniform = true;
            glsl.AppendLine("    vec3 lfx_dx_cam_r = normalize(CameraRight.xyz.xzy);");
            glsl.AppendLine("    vec3 lfx_dx_cam_u = normalize(CameraUp.xyz.xzy);");
            glsl.AppendLine("    vec3 lfx_dx_cam_f = normalize(-cross(CameraRight.xyz, CameraUp.xyz)).xzy;");
        }
        if (liveUsesWorldToClip)
        {
            usesViewUniform = true;
            usesProjectionMatrix = true;
            glsl.AppendLine("    mat4 lfx_dx_w2c = mat4(1.0, 0.0, 0.0, 0.0, 0.0, (CameraRight.w > 0.5 ? 1.0 : -1.0), 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0) * ProjMat * mat4(0.01, 0.0, 0.0, 0.0, 0.0, 0.01, 0.0, 0.0, 0.0, 0.0, -0.01, 0.0, 0.0, 0.0, 0.0, 1.0) * MaterialWorldToView;");
        }
        if (liveUsesTangent)
        {
            usesViewUniform = true;
            // Derive surface normal and tangent basis in UE left-handed Z-up space (.xzy, det = -1).
            // In Minecraft 26.2, OpenGL uses bottom-up window Y and Vulkan uses positive viewport height with OpenGL +Y-up
            // clip space and VK_FRONT_FACE_CLOCKWISE, so dFdy increases upward (+CameraUp) on BOTH backends. Negating dFdy
            // converts screen-space derivatives to DX/UE top-down (+X right, +Y down) uniformly across Vulkan and OpenGL.
            //
            // UE5 TangentToWorld[2] / SV_IsFrontFace sign contract (Mesh & Nanite vs Sprite & Ribbon):
            // - TEXCOORD11.xyz (lfx_dx_surf_n) is TangentToWorld[2], the outward front-face geometric normal.
            // - Two-sided UE5 DXIL shaders read SV_IsFrontFace (gl_FrontFacing ? 1 : 0) and apply TwoSidedSign themselves.
            // - Smooth vertex effectNormal already carries outward front-face orientation on both front and back faces, so
            //   it MUST NOT be multiplied by lfx_dx_face_sign (which would double-flip two-sided DXIL materials).
            // - By contrast, cross(dPdx, -dPdy) always faces the camera on both sides, so the dFdx/dFdy fallback (and
            //   Sprite/Ribbon path) multiplies by lfx_dx_face_sign to restore outward front-face orientation.
            glsl.AppendLine("    float lfx_dx_face_sign = gl_FrontFacing ? 1.0 : -1.0;");
            glsl.AppendLine("    vec3 lfx_dx_cam_r_basis = normalize(CameraRight.xyz.xzy);");
            glsl.AppendLine("    vec3 lfx_dx_cam_u_basis = normalize(CameraUp.xyz.xzy);");
            glsl.AppendLine("    vec3 lfx_dx_cam_to = normalize(cross(CameraRight.xyz, CameraUp.xyz)).xzy;");
            glsl.AppendLine("    vec3 lfx_dx_dpdx = dFdx(effectPosition).xzy;");
            glsl.AppendLine("    vec3 lfx_dx_dpdy = -dFdy(effectPosition).xzy;");
            glsl.AppendLine("    vec3 lfx_dx_geo_n = cross(lfx_dx_dpdx, lfx_dx_dpdy);");
            glsl.AppendLine("    float lfx_dx_geo_len = length(lfx_dx_geo_n);");
            bool usesMeshVertexBasis = vertexFactory is MaterialVertexFactory.Mesh or MaterialVertexFactory.Nanite;
            if (usesMeshVertexBasis)
            {
                glsl.AppendLine("    float lfx_dx_vtx_n_len = length(effectNormal);");
                glsl.AppendLine("    vec3 lfx_dx_surf_n = lfx_dx_vtx_n_len > 1.0e-6 ? (effectNormal / lfx_dx_vtx_n_len) : ((lfx_dx_geo_len > 1.0e-8 ? (lfx_dx_geo_n / lfx_dx_geo_len) : lfx_dx_cam_to) * lfx_dx_face_sign);");
            }
            else
            {
                glsl.AppendLine("    vec3 lfx_dx_surf_n = (lfx_dx_geo_len > 1.0e-8 ? (lfx_dx_geo_n / lfx_dx_geo_len) : lfx_dx_cam_to) * lfx_dx_face_sign;");
            }
            glsl.AppendLine("    vec2 lfx_dx_duv1 = dFdx(effectUV);");
            glsl.AppendLine("    vec2 lfx_dx_duv2 = -dFdy(effectUV);");
            glsl.AppendLine("    float lfx_dx_det = lfx_dx_duv1.x * lfx_dx_duv2.y - lfx_dx_duv1.y * lfx_dx_duv2.x;");
            glsl.AppendLine("    vec3 lfx_dx_fallback_ref = abs(dot(lfx_dx_surf_n, lfx_dx_cam_r_basis)) < 0.99 ? lfx_dx_cam_r_basis : lfx_dx_cam_u_basis;");
            glsl.AppendLine("    vec3 lfx_dx_fallback_t = normalize(lfx_dx_fallback_ref - lfx_dx_surf_n * dot(lfx_dx_surf_n, lfx_dx_fallback_ref));");
            glsl.AppendLine("    bool lfx_dx_has_uv_t = abs(lfx_dx_det) > 1.0e-8;");
            glsl.AppendLine("    vec3 lfx_dx_raw_t = lfx_dx_has_uv_t ? ((lfx_dx_dpdx * lfx_dx_duv2.y - lfx_dx_dpdy * lfx_dx_duv1.y) / lfx_dx_det) : lfx_dx_fallback_t;");
            glsl.AppendLine("    vec3 lfx_dx_ortho_t = lfx_dx_raw_t - lfx_dx_surf_n * dot(lfx_dx_surf_n, lfx_dx_raw_t);");
            glsl.AppendLine("    float lfx_dx_ortho_len = length(lfx_dx_ortho_t);");
            glsl.AppendLine("    bool lfx_dx_valid_t = lfx_dx_has_uv_t && lfx_dx_ortho_len > 1.0e-6;");
            if (usesMeshVertexBasis)
            {
                glsl.AppendLine("    vec3 lfx_dx_vtx_t_ortho = effectTangent.xyz - lfx_dx_surf_n * dot(lfx_dx_surf_n, effectTangent.xyz);");
                glsl.AppendLine("    float lfx_dx_vtx_t_len = length(lfx_dx_vtx_t_ortho);");
                glsl.AppendLine("    bool lfx_dx_has_vtx_t = lfx_dx_vtx_n_len > 1.0e-6 && lfx_dx_vtx_t_len > 1.0e-6;");
                glsl.AppendLine("    vec3 lfx_dx_surf_t = lfx_dx_has_vtx_t ? (lfx_dx_vtx_t_ortho / lfx_dx_vtx_t_len) : (lfx_dx_valid_t ? (lfx_dx_ortho_t / lfx_dx_ortho_len) : lfx_dx_fallback_t);");
                glsl.AppendLine("    float lfx_dx_surf_sign = lfx_dx_has_vtx_t ? (effectTangent.w < 0.0 ? -1.0 : 1.0) : (lfx_dx_valid_t ? (lfx_dx_face_sign * (lfx_dx_det < 0.0 ? -1.0 : 1.0)) : 1.0);");
            }
            else
            {
                glsl.AppendLine("    vec3 lfx_dx_surf_t = lfx_dx_valid_t ? (lfx_dx_ortho_t / lfx_dx_ortho_len) : lfx_dx_fallback_t;");
                glsl.AppendLine("    float lfx_dx_surf_sign = lfx_dx_valid_t ? (lfx_dx_face_sign * (lfx_dx_det < 0.0 ? -1.0 : 1.0)) : 1.0;");
            }
        }

        bool liveReferencesTlvAmbient = rootOutputs.Any(r => r.Contains("lfx_dx_tlv_ambient", StringComparison.Ordinal))
            || emittedLines.Any(e => (e.VarName is null || live.Contains(e.VarName)) && e.Code.Contains("lfx_dx_tlv_ambient", StringComparison.Ordinal));
        bool liveReferencesTlvDirection = rootOutputs.Any(r => r.Contains("lfx_dx_tlv_direction", StringComparison.Ordinal))
            || emittedLines.Any(e => (e.VarName is null || live.Contains(e.VarName)) && e.Code.Contains("lfx_dx_tlv_direction", StringComparison.Ordinal));

        bool liveUsesPerVertexAmbient = usesPerVertexAmbient && liveReferencesTlvAmbient;
        bool liveUsesPerVertexDirectional = usesPerVertexDirectional && liveReferencesTlvDirection;
        bool liveUsesPerPixelTlvAmbient = !liveUsesPerVertexAmbient && !liveUsesPerVertexDirectional
            && usesPerPixelTlvAmbient && (liveReferencesTlvAmbient || liveReferencesTlvDirection);
        bool liveUsesPerPixelTlvDirectional = liveUsesPerPixelTlvAmbient
            && usesPerPixelTlvDirectional && liveReferencesTlvDirection;

        if (liveUsesPerPixelTlvAmbient)
        {
            string directionalArg = liveUsesPerPixelTlvDirectional ? "true" : "false";
            glsl.AppendLine("#if LFX_TRANSLUCENCY_LIGHTING && !LFX_PARTICLE_MOTION");
            glsl.AppendLine("    vec3 lfx_dx_tlv_ambient;");
            glsl.AppendLine("    vec3 lfx_dx_tlv_direction;");
            glsl.AppendLine("#if LFX_TLV_VERTEX > 0");
            glsl.AppendLine("    lfx_dx_tlv_ambient = lfxTlvAmbient;");
            glsl.AppendLine("#if LFX_TLV_VERTEX == 2");
            glsl.AppendLine("    lfx_dx_tlv_direction = lfxTlvDirection;");
            glsl.AppendLine("#else");
            glsl.AppendLine("    lfx_dx_tlv_direction = vec3(0.0);");
            glsl.AppendLine("#endif");
            glsl.AppendLine("#else");
            glsl.AppendLine($"    lfx_tlv_coefficients(effectPosition, lfx_tlv_pixel_offset(vec3(0.0)), {directionalArg}, lfx_dx_tlv_ambient, lfx_dx_tlv_direction);");
            glsl.AppendLine("#endif");
            glsl.AppendLine("#else");
            // Neutral unity irradiance fallback when TLV lighting is disabled (1 / (0.282095 * pi) = 1.12837917).
            glsl.AppendLine("    vec3 lfx_dx_tlv_ambient = vec3(1.12837917);");
            glsl.AppendLine("    vec3 lfx_dx_tlv_direction = vec3(0.0);");
            glsl.AppendLine("#endif");
        }
        else if (liveUsesPerVertexAmbient || liveUsesPerVertexDirectional)
        {
            glsl.AppendLine("#if LFX_TRANSLUCENCY_LIGHTING && LFX_TLV_VERTEX > 0 && !LFX_PARTICLE_MOTION");
            glsl.AppendLine("    vec3 lfx_dx_tlv_ambient = lfxTlvAmbient;");
            glsl.AppendLine("#if LFX_TLV_VERTEX == 2");
            glsl.AppendLine("    vec3 lfx_dx_tlv_direction = lfxTlvDirection;");
            glsl.AppendLine("#else");
            glsl.AppendLine("    vec3 lfx_dx_tlv_direction = vec3(0.0);");
            glsl.AppendLine("#endif");
            glsl.AppendLine("#else");
            // Neutral unity irradiance fallback when TLV lighting is disabled (1 / (0.282095 * pi) = 1.12837917).
            glsl.AppendLine("    vec3 lfx_dx_tlv_ambient = vec3(1.12837917);");
            glsl.AppendLine("    vec3 lfx_dx_tlv_direction = vec3(0.0);");
            glsl.AppendLine("#endif");
        }

        foreach (string maskLine in maskDiscardLines)
            glsl.AppendLine("    " + maskLine);

        for (int idx = 0; idx < emittedLines.Count; idx++)
        {
            if (IsEmittedLive(idx))
                glsl.AppendLine("    " + emittedLines[idx].Code);
        }

        bool liveUsesPerlinGradientLut = usesPerlinGradientLut && LiveContainsToken("lfx_perlin_gradient_lut");
        return new CookedDxilMaterialOutput(
            glsl.ToString(),
            emissionExpr,
            opacityExpr,
            usesDynamic0,
            usesDynamic1,
            usesDynamic2,
            usesDynamic3,
            usesSceneDepth,
            usesPixelDepth,
            usesSceneColor,
            usesViewUniform,
            usesProjectionMatrix,
            usesCameraDistance,
            boundTextures,
            isDistortionPass,
            hasDiscard,
            outputProvenance,
            liveUsesPerVertexAmbient,
            liveUsesPerVertexDirectional,
            liveUsesPerPixelTlvAmbient,
            liveUsesPerPixelTlvDirectional,
            modulateFogSquared,
            liveMaterialViewFlags,
            liveUsesPerlinGradientLut,
            isZeroBasePass,
            isZeroDistortion);
    }

    private const string EpilogueSkipSentinel = "__EPILOGUE_SKIP__";

    private static int LowerNormalPreMergeBlock(
        string[] lines,
        int mainStart,
        int stopLine,
        int mainEnd,
        double[][] matCb,
        int matCbReg,
        int preshaderRowOffset,
        int viewCbReg,
        int distortionPassCbReg,
        int vfCbReg,
        string vfCbKind,
        IReadOnlyDictionary<int, int> matCollectionCbRegs,
        Func<int, string?>? resolveMaterialCollectionUniform,
        string materialName,
        string vertexFactoryName,
        string shaderTypeName,
        Dictionary<string, ResourceBind> handles,
        Dictionary<string, string> resourceTypes,
        Dictionary<string, (int CbReg, int Row)> cbLoads,
        Dictionary<string, string> ssaExpr,
        Dictionary<string, string> ssaType,
        List<(string? VarName, string Code)> emittedLines,
        HashSet<string> invDeviceZVars,
        Dictionary<string, string> sceneDepthLinearExpr,
        HashSet<string> pixelDepthVars,
        HashSet<string> svPosToWorldMatVars,
        Dictionary<string, int> homogeneousWorldDivComponents,
        bool usesPerVertexTlv,
        ref bool usesCameraDistance,
        ref bool usesViewUniform,
        ref bool usesProjectionMatrix,
        ref bool usesViewBasis,
        ref bool usesPerPixelTlvAmbient,
        ref bool usesPerPixelTlvDirectional)
    {
        if (stopLine >= mainEnd) return -1;

        // Locate the normalPreMergeBlock (the block containing the View[161] debug-viewmode branch).
        var scanHandles = new Dictionary<string, ResourceBind>(handles, StringComparer.Ordinal);
        int curBlockStart = -1;
        int targetBlockStart = -1;
        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal))
            {
                curBlockStart = i;
                continue;
            }
            if (TryParseCreateHandle(s, out string chVar, out ResourceBind chBind))
                scanHandles[chVar] = chBind;
            else if (TryParseAnnotateHandle(s, out string ahVar, out string ahSrc, out _))
            {
                if (scanHandles.TryGetValue(ahSrc, out var bindVal)) scanHandles[ahVar] = bindVal;
            }
            if (TryParseCBufferLoad(s, out _, out string cbH, out int cbRow, out _)
                && scanHandles.TryGetValue(cbH, out var cbb) && cbb.ClassId == 2 && cbb.Reg == viewCbReg && cbRow == 161)
            {
                for (int j = i + 1; j < Math.Min(mainEnd, i + 6); j++)
                {
                    if (CondBranchRegex().Match(lines[j].Trim()).Success)
                    {
                        targetBlockStart = curBlockStart;
                        break;
                    }
                }
                if (targetBlockStart >= 0) break;
            }
        }

        if (targetBlockStart < stopLine) return -1;

        var skippedVars = new HashSet<string>(StringComparer.Ordinal);
        bool sawTlvViewCb = false;
        int tlvTexture3dSampleCount = 0;
        bool ReferencesSkipped(string line)
        {
            foreach (Match m in SsaRefRegex().Matches(line))
            {
                if (skippedVars.Contains(m.Value)) return true;
            }
            return false;
        }

        for (int i = targetBlockStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (string.IsNullOrEmpty(s)) continue;
            if (s.StartsWith("; <label>:", StringComparison.Ordinal)
                || s.StartsWith("br ", StringComparison.Ordinal)
                || s.StartsWith("ret ", StringComparison.Ordinal))
            {
                break;
            }
            if (s.StartsWith(';')) continue;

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
                {
                    cbLoads[cbVar] = (b.Reg, cbRow);
                    // UE5 View.TranslucencyLightingVolumeMin[0..1] (rows 171..172) and InvSize[0..1] (rows 173..174).
                    if (b.Reg == viewCbReg && cbRow is >= 171 and <= 174)
                        sawTlvViewCb = true;
                }
                continue;
            }

            // Phis entering normalPreMergeBlock come either from a skipped forward-light-grid loop (pre-loop arm = 0.0)
            // or from a skipped deferred DBuffer-decal branch (bypass arm = already-lowered pre-stopLine BaseColor/Normal/etc.).
            Match pm = PhiFloatRegex().Match(s);
            if (pm.Success)
            {
                string phiVar = pm.Groups[1].Value;
                string resolvedPhi = "0.0";
                foreach (Match pair in PhiIncomingWithPredRegex().Matches(pm.Groups[2].Value))
                {
                    string val = pair.Groups[1].Value.Trim();
                    if (val.StartsWith('%') && ssaExpr.TryGetValue(val, out string? preExpr) && preExpr != EpilogueSkipSentinel)
                    {
                        resolvedPhi = preExpr;
                        break;
                    }
                }
                ssaExpr[phiVar] = resolvedPhi;
                ssaType[phiVar] = "float";
                continue;
            }

            // Bind UE5 per-pixel TranslucencyLightingVolume Texture3D samples (AmbientInner/Outer, optional DirectionalInner/Outer)
            // directly to LumenFX's lfx_tlv_coefficients() output; skip unrelated engine volumetric-fog/atlas lookups.
            if (TryParseSampleAny(s, out string smpVar, out string texH, out _, out _, out _, out _, out _, out _, out _))
            {
                if (!usesPerVertexTlv && sawTlvViewCb
                    && resourceTypes.TryGetValue(texH, out string? resDesc)
                    && resDesc.StartsWith("Texture3D", StringComparison.OrdinalIgnoreCase))
                {
                    if (tlvTexture3dSampleCount < 2)
                    {
                        usesPerPixelTlvAmbient = true;
                        ssaExpr[smpVar] = "__TLV_AMBIENT__";
                        ssaType[smpVar] = "vec4";
                        tlvTexture3dSampleCount++;
                        continue;
                    }
                    if (tlvTexture3dSampleCount < 4)
                    {
                        usesPerPixelTlvDirectional = true;
                        ssaExpr[smpVar] = "__TLV_DIRECTION__";
                        ssaType[smpVar] = "vec4";
                        tlvTexture3dSampleCount++;
                        continue;
                    }
                }
                skippedVars.Add(smpVar);
                ssaExpr[smpVar] = EpilogueSkipSentinel;
                continue;
            }
            if (TryParseRawBufferLoad(s, out string rblVar))
            {
                skippedVars.Add(rblVar);
                ssaExpr[rblVar] = EpilogueSkipSentinel;
                continue;
            }
            if (TryParseTextureLoad(s, out string tlVar))
            {
                skippedVars.Add(tlVar);
                ssaExpr[tlVar] = EpilogueSkipSentinel;
                continue;
            }

            if (TryParseExtractValue(s, out string evVar, out string aggType, out string aggVar, out int fieldIdx))
            {
                if (skippedVars.Contains(aggVar))
                {
                    skippedVars.Add(evVar);
                    ssaExpr[evVar] = EpilogueSkipSentinel;
                    continue;
                }
                if (cbLoads.TryGetValue(aggVar, out var cbl))
                {
                    MapCBufferExtract(
                        cbl.CbReg, cbl.Row, fieldIdx, aggType, evVar,
                        matCb, matCbReg, viewCbReg, distortionPassCbReg, vfCbReg, vfCbKind,
                        matCollectionCbRegs, resolveMaterialCollectionUniform, materialName, vertexFactoryName, shaderTypeName,
                        invDeviceZVars, svPosToWorldMatVars,
                        ref usesViewUniform, ref usesProjectionMatrix, ref usesViewBasis,
                        out string mappedExpr, out string mappedType, preshaderRowOffset);
                    ssaExpr[evVar] = mappedExpr;
                    ssaType[evVar] = mappedType;
                    continue;
                }
                if (ssaExpr.TryGetValue(aggVar, out string? vecExpr) && vecExpr != EpilogueSkipSentinel)
                {
                    if (vecExpr == "__TLV_AMBIENT__")
                    {
                        ssaExpr[evVar] = fieldIdx < 3 ? $"lfx_dx_tlv_ambient.{"xyz"[fieldIdx]}" : "1.0";
                        ssaType[evVar] = "float";
                        continue;
                    }
                    if (vecExpr == "__TLV_DIRECTION__")
                    {
                        ssaExpr[evVar] = fieldIdx < 3 ? $"lfx_dx_tlv_direction.{"xyz"[fieldIdx]}" : "1.0";
                        ssaType[evVar] = "float";
                        continue;
                    }
                    string swz = "xyzw"[fieldIdx].ToString();
                    bool isInt = aggType.Contains(".i32");
                    ssaExpr[evVar] = $"{vecExpr}.{swz}";
                    ssaType[evVar] = isInt ? "int" : "float";
                    continue;
                }
                skippedVars.Add(evVar);
                ssaExpr[evVar] = EpilogueSkipSentinel;
                continue;
            }

            Match defM = SsaDefRegex().Match(s);
            if (defM.Success && ReferencesSkipped(defM.Groups[2].Value))
            {
                string defVar = defM.Groups[1].Value;
                skippedVars.Add(defVar);
                ssaExpr[defVar] = EpilogueSkipSentinel;
                continue;
            }

            if (TryTranslateAluOrDxOp(s, ssaExpr, ssaType, invDeviceZVars, sceneDepthLinearExpr, pixelDepthVars,
                    svPosToWorldMatVars, homogeneousWorldDivComponents,
                    ref usesCameraDistance, ref usesViewUniform, out string? outVar, out string? outGlslType, out string? outExpr,
                    out _, out _, out _))
            {
                if (outVar is not null && outExpr is not null && outGlslType is not null)
                {
                    if (outGlslType == "float")
                        outExpr = SimplifyEpilogueFloatExpr(outExpr);
                    if (outGlslType == "float" && (outExpr.StartsWith("(0.0 * ", StringComparison.Ordinal) || outExpr.EndsWith(" * 0.0)", StringComparison.Ordinal)))
                    {
                        ssaExpr[outVar] = "0.0";
                    }
                    else if (ShouldEmitTemp(outExpr))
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
        return targetBlockStart;
    }

    private static string SimplifyEpilogueFloatExpr(string expr)
    {
        if (expr.Length < 5 || expr[0] != '(' || expr[^1] != ')')
            return expr;
        string inner = expr[1..^1];
        if (inner.StartsWith("0.0 + ", StringComparison.Ordinal))
            return inner["0.0 + ".Length..];
        if (inner.EndsWith(" + 0.0", StringComparison.Ordinal))
            return inner[..^" + 0.0".Length];
        if (inner.EndsWith(" - 0.0", StringComparison.Ordinal))
            return inner[..^" - 0.0".Length];
        // Collapse identical cascade lerp deltas: lerp(v, v, w) => (v - v) * w + v => v.
        int subIdx = inner.IndexOf(" - ", StringComparison.Ordinal);
        if (subIdx > 0 && inner.IndexOf(" - ", subIdx + 3, StringComparison.Ordinal) < 0)
        {
            string lhs = inner[..subIdx];
            string rhs = inner[(subIdx + 3)..];
            if (string.Equals(lhs, rhs, StringComparison.Ordinal))
                return "0.0";
        }
        return expr;
    }

    private readonly record struct BasePassOutputs(
        string R, string G, string B, string A,
        bool HasDynamicAlpha,
        string Provenance,
        string? BaseColorR = null, string? BaseColorG = null, string? BaseColorB = null,
        bool ModulateFogSquared = false)
    {
        public bool HasDeferredBaseColor => BaseColorR is not null && BaseColorG is not null && BaseColorB is not null;
    }

    private static BasePassOutputs ExtractBasePassOutputs(
        string[] lines,
        int mainStart,
        int stopLine,
        int normalPreMergeStartLine,
        int mainEnd,
        int viewCbReg,
        Dictionary<string, ResourceBind> handles,
        Dictionary<string, string> ssaExpr,
        string blendMode)
    {
        var defs = new Dictionary<string, (int Line, string Block, string Rhs)>(StringComparer.Ordinal);
        var stored = new string?[4];
        var storedGbufferC = new string?[4];
        string curBlock = "%0";
        string? normalPreMergeBlock = null;
        string? debugMergeBlock = null;
        var localHandles = new Dictionary<string, ResourceBind>(handles, StringComparer.Ordinal);

        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal))
            {
                string rest = s["; <label>:".Length..].TrimStart();
                int sp = rest.IndexOfAny(new[] { ' ', '\t', ';' });
                curBlock = "%" + (sp > 0 ? rest[..sp] : rest);
                continue;
            }
            if (TryParseCreateHandle(s, out string chVar, out ResourceBind chBind))
                localHandles[chVar] = chBind;
            else if (TryParseAnnotateHandle(s, out string ahVar, out string ahSrc, out _))
            {
                if (localHandles.TryGetValue(ahSrc, out var bindVal)) localHandles[ahVar] = bindVal;
            }
            if (TryParseCBufferLoad(s, out _, out string cbH, out int cbRow, out _)
                && localHandles.TryGetValue(cbH, out var cbb) && cbb.ClassId == 2 && cbb.Reg == viewCbReg && cbRow == 161)
            {
                for (int j = i + 1; j < Math.Min(mainEnd, i + 6); j++)
                {
                    Match bm = CondBranchRegex().Match(lines[j].Trim());
                    if (bm.Success)
                    {
                        normalPreMergeBlock = curBlock;
                        debugMergeBlock = "%" + bm.Groups[3].Value;
                        break;
                    }
                }
            }
            Match dm = SsaDefRegex().Match(s);
            if (dm.Success)
                defs[dm.Groups[1].Value] = (i, curBlock, dm.Groups[2].Value.Trim());

            Match sm = StoreOutputRegex().Match(s);
            if (sm.Success)
            {
                int col = int.Parse(sm.Groups[1].Value, CultureInfo.InvariantCulture);
                if (col is >= 0 and < 4)
                    stored[col] = sm.Groups[2].Value.Trim();
            }
            Match sm3 = StoreOutputTarget3Regex().Match(s);
            if (sm3.Success)
            {
                int col = int.Parse(sm3.Groups[1].Value, CultureInfo.InvariantCulture);
                if (col is >= 0 and < 4)
                    storedGbufferC[col] = sm3.Groups[2].Value.Trim();
            }
        }

        static bool IsZeroExpr(string? expr) =>
            string.IsNullOrWhiteSpace(expr) || expr == "0.0" || expr == "-0.0" || expr == "(0.0)";

        string? ResolveToPreEpilogue(string? tok, int depth = 0, bool crossedDebugPhi = false)
        {
            if (string.IsNullOrWhiteSpace(tok) || depth > 18) return null;
            tok = tok.Trim();
            if (!tok.StartsWith('%')) return null;
            if (ssaExpr.TryGetValue(tok, out string? lowered))
            {
                if (lowered == EpilogueSkipSentinel) return null;
                if (!IsZeroExpr(lowered)) return lowered;
                // If LowerNormalPreMergeBlock folded an epilogue phi to 0.0 because its %0 operand lay after stopLine,
                // allow falling through to defs[] so phi / saturate unwrapping can recover the %0 expression.
                if (!defs.TryGetValue(tok, out var zeroDef) || zeroDef.Line < stopLine)
                    return null;
            }
            if (!defs.TryGetValue(tok, out var def)) return null;
            // Skip SSA values defined inside an intermediate branched region (e.g. optional ForwardLightGrid loop)
            // between stopLine and normalPreMergeBlock, which evaluate to 0.0 when no local lights execute.
            // Keep values defined in entry block %0 (e.g. GBuffer BaseColor saturate before the first epilogue branch).
            if (normalPreMergeStartLine > stopLine && def.Line >= stopLine && def.Line < normalPreMergeStartLine
                && !string.Equals(def.Block, "%0", StringComparison.Ordinal))
                return null;
            string rhs = def.Rhs;

            // Unwrap FMax(x, 0.0) / FMax(0.0, x) and FMin(x, MaxHalfFloat)
            Match dxBin = DxBinaryRegex().Match(tok + " = " + rhs);
            if (dxBin.Success)
            {
                int opCode = int.Parse(dxBin.Groups[2].Value, CultureInfo.InvariantCulture);
                string argA = dxBin.Groups[3].Value.Trim();
                string argB = dxBin.Groups[4].Value.Trim();
                if (opCode is 35 or 36) // FMax or FMin
                {
                    return ResolveToPreEpilogue(argA, depth + 1, crossedDebugPhi)
                        ?? ResolveToPreEpilogue(argB, depth + 1, crossedDebugPhi);
                }
            }

            // Unwrap Saturate(x)
            Match dxUn = DxUnaryRegex().Match(tok + " = " + rhs);
            if (dxUn.Success && int.Parse(dxUn.Groups[2].Value, CultureInfo.InvariantCulture) == 7)
                return ResolveToPreEpilogue(dxUn.Groups[3].Value.Trim(), depth + 1, crossedDebugPhi);

            // Unwrap phi float [ val, %pred ], ... selecting the non-debug normal rendering branch!
            Match pm = PhiFloatRegex().Match(tok + " = " + rhs);
            if (pm.Success)
            {
                bool isDebugMerge = !string.IsNullOrEmpty(debugMergeBlock)
                    && string.Equals(def.Block, debugMergeBlock, StringComparison.Ordinal);
                var pairs = new List<(string Val, string Pred)>();
                foreach (Match pair in PhiIncomingWithPredRegex().Matches(pm.Groups[2].Value))
                    pairs.Add((pair.Groups[1].Value.Trim(), pair.Groups[2].Value.Trim()));

                if (!string.IsNullOrEmpty(normalPreMergeBlock))
                {
                    foreach (var (val, pred) in pairs)
                    {
                        if (string.Equals(pred, normalPreMergeBlock, StringComparison.Ordinal))
                            return ResolveToPreEpilogue(val, depth + 1, crossedDebugPhi || isDebugMerge);
                    }
                }
                for (int k = pairs.Count - 1; k >= 0; k--)
                {
                    string? r = ResolveToPreEpilogue(pairs[k].Val, depth + 1, crossedDebugPhi || isDebugMerge);
                    if (r is not null) return r;
                }
                return null;
            }

            // Unwrap epilogue fmul/fadd wrappers (PreExposure, FogTransmittance, FogInscatter, alpha override),
            // while preserving additive combination of lit diffuse + emissive inside debugMergeBlock.
            Match bin = BinaryOpRegex().Match(tok + " = " + rhs);
            if (bin.Success && bin.Groups[3].Value == "float" && bin.Groups[2].Value is "fmul" or "fadd")
            {
                string op = bin.Groups[2].Value;
                string opA = bin.Groups[4].Value.Trim();
                string opB = bin.Groups[5].Value.Trim();
                if (!crossedDebugPhi && !string.IsNullOrEmpty(debugMergeBlock) && string.Equals(def.Block, debugMergeBlock, StringComparison.Ordinal))
                {
                    bool aInMerge = defs.TryGetValue(opA, out var defA) && string.Equals(defA.Block, debugMergeBlock, StringComparison.Ordinal);
                    bool bInMerge = defs.TryGetValue(opB, out var defB) && string.Equals(defB.Block, debugMergeBlock, StringComparison.Ordinal);
                    if (aInMerge && !bInMerge) return ResolveToPreEpilogue(opA, depth + 1, false);
                    if (bInMerge && !aInMerge) return ResolveToPreEpilogue(opB, depth + 1, false);
                }
                string? ra = ResolveToPreEpilogue(opA, depth + 1, crossedDebugPhi);
                string? rb = ResolveToPreEpilogue(opB, depth + 1, crossedDebugPhi);
                if (ra is not null && rb is null) return ra;
                if (rb is not null && ra is null) return rb;
                if (ra is not null && rb is not null)
                {
                    if (op == "fadd" && !string.Equals(ra, rb, StringComparison.Ordinal))
                        return $"({ra} + {rb})";
                    return ParseRegIndex(ra) >= ParseRegIndex(rb) ? ra : rb;
                }
                return null;
            }

            return null;
        }

        string ResolveFinalChannel(int col, out bool isDynamic)
        {
            string? raw = stored[col];
            if (string.IsNullOrWhiteSpace(raw))
            {
                isDynamic = false;
                return "0.0";
            }
            string? pre = ResolveToPreEpilogue(raw);
            if (pre is not null)
            {
                isDynamic = true;
                return pre;
            }
            // Literal constant stored directly (or resolved through normal phi arm to a literal constant).
            string? lit = ResolveConstantThroughNormalPhi(raw, defs, normalPreMergeBlock);
            isDynamic = false;
            return lit is not null ? ResolveFloat(lit, ssaExpr) : "0.0";
        }

        string r = ResolveFinalChannel(0, out bool rDyn);
        string g = ResolveFinalChannel(1, out bool gDyn);
        string b = ResolveFinalChannel(2, out bool bDyn);
        string a = ResolveFinalChannel(3, out bool aDyn);

        // UE's modulate epilogue multiplies the destination by 1 + fogT² * (material - 1).
        // The generic additive/lighting unwrap loses the signed subtraction and the neutral
        // white term. Recognize the whole chain, including the shared squared fog operand.
        string? ModulateSource(string? output, out string? fogSquare)
        {
            fogSquare = null;
            bool Binary(string? id, string opcode, out string left, out string right)
            {
                left = right = "";
                if (id is null || !defs.TryGetValue(id, out var op)) return false;
                Match m = BinaryOpRegex().Match(id + " = " + op.Rhs);
                if (!m.Success || m.Groups[2].Value != opcode || m.Groups[3].Value != "float") return false;
                left = m.Groups[4].Value.Trim();
                right = m.Groups[5].Value.Trim();
                return true;
            }
            bool AddConstant(string id, string expected, out string value)
            {
                value = "";
                if (Binary(id, "fadd", out string l, out string r))
                {
                    if (!l.StartsWith('%') && ResolveFloat(l, ssaExpr) == expected) value = r;
                    if (!r.StartsWith('%') && ResolveFloat(r, ssaExpr) == expected) value = l;
                    return value.StartsWith('%');
                }
                // Handle LLVM IR canonicalization where `x + (-1.0)` is emitted as `fsub float %x, 1.0`.
                if (expected == "-1.0" && Binary(id, "fsub", out string sl, out string sr))
                {
                    if (sl.StartsWith('%') && !sr.StartsWith('%') && ResolveFloat(sr, ssaExpr) == "1.0")
                    {
                        value = sl;
                        return true;
                    }
                }
                return false;
            }
            if (output is null || !defs.TryGetValue(output, out var def)) return null;
            var limit = DxBinaryRegex().Match(output + " = " + def.Rhs);
            if (limit.Success && limit.Groups[2].Value == "36") output = limit.Groups[3].Value.Trim();
            if (!AddConstant(output, "1.0", out string scaled)
                || !Binary(scaled, "fmul", out string factor, out string delta)) return null;
            if (!AddConstant(delta, "-1.0", out string source))
            {
                (factor, delta) = (delta, factor);
                if (!AddConstant(delta, "-1.0", out source)) return null;
            }
            if (!Binary(factor, "fmul", out string fogA, out string fogB) || fogA != fogB
                || !defs.TryGetValue(source, out var merge) || !merge.Rhs.StartsWith("phi float", StringComparison.Ordinal)
                || merge.Block != debugMergeBlock) return null;
            fogSquare = factor;
            return ResolveToPreEpilogue(source);
        }

        bool modulateFog = false;
        if (blendMode is "BLEND_Modulate" or "BLEND_ColoredTransmittanceOnly")
        {
            string? tr = ModulateSource(stored[0], out string? redFog);
            string? tg = ModulateSource(stored[1], out string? greenFog);
            string? tb = ModulateSource(stored[2], out string? blueFog);
            if (redFog != null || greenFog != null || blueFog != null)
            {
                if (tr == null || tg == null || tb == null || redFog != greenFog || greenFog != blueFog)
                    throw new ConversionException("Incomplete cooked modulate transmission or inconsistent fog inputs.");
                (r, g, b) = (tr, tg, tb);
                modulateFog = true;
            }
        }

        if (!rDyn && !gDyn && !bDyn && stored[0] is null && stored[1] is null && stored[2] is null)
            throw new ConversionException($"Cooked material DXIL BasePass PS has no SV_Target0 storeOutput instructions (blend={blendMode})");

        string? bcR = null, bcG = null, bcB = null;
        if (blendMode is "BLEND_Opaque" or "BLEND_Masked"
            && (storedGbufferC[0] is not null || storedGbufferC[1] is not null || storedGbufferC[2] is not null))
        {
            string ResolveGbufferChannel(int col)
            {
                string? raw = storedGbufferC[col];
                if (string.IsNullOrWhiteSpace(raw)) return "0.0";
                string? pre = ResolveToPreEpilogue(raw);
                if (pre is not null) return pre;
                string? lit = ResolveConstantThroughNormalPhi(raw, defs, normalPreMergeBlock);
                return lit is not null ? ResolveFloat(lit, ssaExpr) : "0.0";
            }
            bcR = ResolveGbufferChannel(0);
            bcG = ResolveGbufferChannel(1);
            bcB = ResolveGbufferChannel(2);
        }

        string prov = $"SV_Target0(r={r},g={g},b={b},a={a},normalBlk={normalPreMergeBlock ?? "direct"})";
        if (bcR is not null)
            prov += $"+GBufferC(r={bcR},g={bcG},b={bcB})";
        return new BasePassOutputs(r, g, b, a, aDyn, prov, bcR, bcG, bcB, modulateFog);
    }

    private static string? ResolveConstantThroughNormalPhi(
        string tok,
        Dictionary<string, (int Line, string Block, string Rhs)> defs,
        string? normalPreMergeBlock,
        int depth = 0)
    {
        if (depth > 10) return null;
        tok = tok.Trim();
        if (!tok.StartsWith('%')) return tok;
        if (!defs.TryGetValue(tok, out var def)) return null;
        Match pm = PhiFloatRegex().Match(tok + " = " + def.Rhs);
        if (pm.Success)
        {
            var pairs = new List<(string Val, string Pred)>();
            foreach (Match pair in PhiIncomingWithPredRegex().Matches(pm.Groups[2].Value))
                pairs.Add((pair.Groups[1].Value.Trim(), pair.Groups[2].Value.Trim()));
            if (!string.IsNullOrEmpty(normalPreMergeBlock))
            {
                foreach (var (val, pred) in pairs)
                    if (string.Equals(pred, normalPreMergeBlock, StringComparison.Ordinal))
                        return ResolveConstantThroughNormalPhi(val, defs, normalPreMergeBlock, depth + 1);
            }
            if (pairs.Count > 0)
                return ResolveConstantThroughNormalPhi(pairs[^1].Val, defs, normalPreMergeBlock, depth + 1);
        }
        return null;
    }

    private sealed record TextureSampleFingerprint(HashSet<int> MatCbRows, bool UsesScreenPos);

    private static int DetectPreshaderRowOffset(
        CookedMaterialSpec spec,
        string[] lines,
        int mainStart,
        int mainEnd,
        int matCbReg,
        int vtSlotCount,
        int vtTexRegCount,
        int matCbLength)
    {
        if (spec.PreshaderRowOffset > 0)
            return spec.PreshaderRowOffset;
        if (vtSlotCount <= 0 && vtTexRegCount <= 0)
            return 0;

        var matHandles = new HashSet<string>(StringComparer.Ordinal);
        int maxI32Row = -1;
        int minF32Row = int.MaxValue;
        int maxF32Row = -1;
        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (TryParseCreateHandle(s, out string hVar, out ResourceBind bind))
            {
                if (bind.ClassId == 2 && bind.Reg == matCbReg)
                    matHandles.Add(hVar);
                continue;
            }
            if (TryParseAnnotateHandle(s, out string aVar, out string srcH, out _))
            {
                if (matHandles.Contains(srcH))
                    matHandles.Add(aVar);
                continue;
            }
            if (TryParseCBufferLoad(s, out _, out string cbH, out int cbRow, out string ty) && matHandles.Contains(cbH))
            {
                if (ty == "i32")
                {
                    if (cbRow > maxI32Row) maxI32Row = cbRow;
                }
                else if (ty == "f32")
                {
                    if (cbRow < minF32Row) minF32Row = cbRow;
                    if (cbRow > maxF32Row) maxF32Row = cbRow;
                }
            }
        }

        // In UE5 FMaterialUniformExpressionSet::CreateBufferStruct, VTPackedPageTableUniform (2 uint4 per VTStack)
        // and VTPackedUniform (1 uint4 per VT texture) sit at rows [0..offset-1] ahead of PreshaderBuffer (float4[]).
        if (maxI32Row >= 0 && (minF32Row == int.MaxValue || minF32Row > maxI32Row))
            return maxI32Row + 1;
        if (vtSlotCount > 0 && maxF32Row >= matCbLength)
            return vtSlotCount * 3;
        return 0;
    }

    private static Dictionary<int, TextureSampleFingerprint> CollectTextureSampleFingerprints(
        string[] lines,
        int mainStart,
        int stopLine,
        int matCbReg,
        IReadOnlyDictionary<int, SigInput> sigInputs)
    {
        var handles = new Dictionary<string, ResourceBind>(StringComparer.Ordinal);
        var cbRowsByVar = new Dictionary<string, HashSet<int>>(StringComparer.Ordinal);
        var screenPosVars = new HashSet<string>(StringComparer.Ordinal);
        var result = new Dictionary<int, TextureSampleFingerprint>();

        for (int i = mainStart + 1; i < stopLine; i++)
        {
            string s = lines[i].Trim();
            if (string.IsNullOrEmpty(s) || s.StartsWith(';')) continue;
            if (TryParseCreateHandle(s, out string hVar, out ResourceBind bind)) { handles[hVar] = bind; continue; }
            if (TryParseAnnotateHandle(s, out string aVar, out string srcH, out _))
            {
                if (handles.TryGetValue(srcH, out var b)) handles[aVar] = b;
                continue;
            }
            if (TryParseCBufferLoad(s, out string cbVar, out string cbH, out int cbRow, out _))
            {
                if (handles.TryGetValue(cbH, out var b) && b.ClassId == 2 && b.Reg == matCbReg)
                    cbRowsByVar[cbVar] = new HashSet<int> { cbRow };
                continue;
            }
            if (TryParseLoadInput(s, out string inVar, out int sigId, out _, out _, out _))
            {
                if (sigInputs.TryGetValue(sigId, out var sig) && sig.Name == "SV_Position")
                    screenPosVars.Add(inVar);
                continue;
            }
            if (TryParseSampleAny(s, out _, out string texH, out _, out string uArg, out string vArg, out _, out _, out _, out _))
            {
                if (handles.TryGetValue(texH, out var tb) && tb.ClassId == 0)
                {
                    if (!result.TryGetValue(tb.Reg, out var fp))
                        result[tb.Reg] = fp = new TextureSampleFingerprint(new HashSet<int>(), false);
                    bool usesScreen = fp.UsesScreenPos || screenPosVars.Contains(uArg) || screenPosVars.Contains(vArg);
                    if (cbRowsByVar.TryGetValue(uArg, out var uRows)) fp.MatCbRows.UnionWith(uRows);
                    if (cbRowsByVar.TryGetValue(vArg, out var vRows)) fp.MatCbRows.UnionWith(vRows);
                    result[tb.Reg] = new TextureSampleFingerprint(fp.MatCbRows, usesScreen);
                }
                continue;
            }

            Match defM = SsaDefRegex().Match(s);
            if (!defM.Success) continue;
            string outVar = defM.Groups[1].Value;
            string rhs = defM.Groups[2].Value;
            HashSet<int>? mergedRows = null;
            bool isScreen = false;
            foreach (Match refM in SsaRefRegex().Matches(rhs))
            {
                string r = refM.Value;
                if (screenPosVars.Contains(r)) isScreen = true;
                if (cbRowsByVar.TryGetValue(r, out var rRows))
                {
                    mergedRows ??= new HashSet<int>();
                    mergedRows.UnionWith(rRows);
                }
            }
            if (isScreen) screenPosVars.Add(outVar);
            if (mergedRows is not null) cbRowsByVar[outVar] = mergedRows;
        }
        return result;
    }

    private static List<(CookedMaterialTextureSlot Slot, TextureSampleFingerprint Fingerprint)> BuildBasePass2DSlotFingerprints(
        string[] lines,
        int mainStart,
        int stopLine,
        int matCbReg,
        IReadOnlyDictionary<int, SigInput> sigInputs,
        IReadOnlyDictionary<int, CookedMaterialTextureSlot> basePass2DSlotByReg)
    {
        var list = new List<(CookedMaterialTextureSlot, TextureSampleFingerprint)>();
        if (basePass2DSlotByReg.Count == 0) return list;
        var byReg = CollectTextureSampleFingerprints(lines, mainStart, stopLine, matCbReg, sigInputs);
        foreach (var (reg, slot) in basePass2DSlotByReg)
        {
            if (byReg.TryGetValue(reg, out var fp))
                list.Add((slot, fp));
        }
        return list;
    }

    private static List<string> CompileMaskDiscardSlice(
        CookedMaterialSpec spec,
        CookedMaterialShaderEntry maskPs,
        MaterialVertexFactory vertexFactory,
        double[][] matCb,
        int preshaderRowOffset,
        CookedMaterialOverrides overrides,
        Func<string, int, string?> fallbackTextureResolver,
        Func<string, MaterialTextureSamplerSource, bool, string> allocateSampler,
        Func<int, string?>? resolveMaterialCollectionUniform,
        List<(string SamplerVar, string TextureObjectPath, MaterialTextureSamplerSource SamplerSource)> boundTextures,
        IReadOnlySet<int> basePassUsed2DSlots,
        IReadOnlyList<(CookedMaterialTextureSlot Slot, TextureSampleFingerprint Fingerprint)> basePass2DFingerprints,
        ref bool usesDynamic0, ref bool usesDynamic1, ref bool usesDynamic2, ref bool usesDynamic3,
        ref bool usesSceneDepth, ref bool usesPixelDepth, ref bool usesViewUniform, ref bool usesProjectionMatrix,
        ref bool usesCameraDistance, ref bool usesTangentBasis, ref bool usesViewBasis)
    {
        string[] lines = File.ReadAllLines(CookedDxilDisassembler.EnsureDxilLlPath(maskPs.DxilLlPath));
        int mainStart = Array.FindIndex(lines, l => l.TrimStart().StartsWith("define void @", StringComparison.Ordinal));
        if (mainStart < 0) return new List<string>();
        int mainEnd = Array.FindIndex(lines, mainStart + 1, l => l.Trim() == "}");
        if (mainEnd < 0) mainEnd = lines.Length;

        int viewCbReg = 0, distortionPassCbReg = -1, vfCbReg = -1;
        string vfCbKind = "";
        int matCbReg = string.IsNullOrWhiteSpace(maskPs.DetectedMaterialCb) ? -1 : ParseRegIndex(maskPs.DetectedMaterialCb);
        var matCollectionCbRegs = new Dictionary<int, int>();
        for (int i = mainEnd + 1; i < lines.Length; i++)
        {
            Match cm = DxilCbMetaRegex().Match(lines[i]);
            if (!cm.Success) continue;
            string structName = cm.Groups[1].Value;
            int reg = int.Parse(cm.Groups[2].Value, CultureInfo.InvariantCulture);
            if (structName.EndsWith(".View", StringComparison.Ordinal) || structName == "View") viewCbReg = reg;
            else if (structName.Contains("DistortionPass", StringComparison.Ordinal)) distortionPassCbReg = reg;
            else if (structName == "Material" || structName.EndsWith(".Material", StringComparison.Ordinal)) matCbReg = reg;
            else if (TryParseMaterialCollectionIndex(structName, out int collIdx)) matCollectionCbRegs[reg] = collIdx;
            else if (structName.Contains("NiagaraSpriteVF", StringComparison.Ordinal)) { vfCbReg = reg; vfCbKind = "Sprite"; }
            else if (structName.Contains("NiagaraMeshVF", StringComparison.Ordinal)) { vfCbReg = reg; vfCbKind = "Mesh"; }
            else if (structName.Contains("NiagaraRibbonVF", StringComparison.Ordinal)) { vfCbReg = reg; vfCbKind = "Ribbon"; }
        }
        if (matCbReg < 0) matCbReg = 3;

        var sigInputs = BuildInputSignatureMap(lines, mainStart, mainEnd, maskPs.Inputs);

        var handles = new Dictionary<string, ResourceBind>(StringComparer.Ordinal);
        var cubeSrvRegs = CollectCubeSrvRegisters(lines, mainEnd, maskPs);
        var sampleTexRegs = new List<int>();
        var sampleCubeRegs = new List<int>();
        var discardDiamondRanges = new Dictionary<int, (string CondVar, int ResumeLine)>();
        var maskVirtualSamples = new Dictionary<int, VirtualTextureSampleRegion>();
        var pageUvs = new Dictionary<string, (string U, string V)>(StringComparer.Ordinal);
        string scanBlock = "%0";
        int stopLine = mainEnd;

        for (int i = mainStart + 1; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal))
            {
                string label = s["; <label>:".Length..].TrimStart();
                int split = label.IndexOfAny(new[] { ' ', '\t', ';' });
                scanBlock = "%" + (split > 0 ? label[..split] : label);
                continue;
            }
            if (TryParseCreateHandle(s, out string hVar, out ResourceBind bind)) { handles[hVar] = bind; continue; }
            if (TryParseAnnotateHandle(s, out string aVar, out string srcH, out string resDesc))
            {
                if (handles.TryGetValue(srcH, out var b))
                {
                    handles[aVar] = b;
                    if (b.ClassId == 0 && IsCubeResourceDescription(resDesc))
                        cubeSrvRegs.Add(b.Reg);
                }
                continue;
            }
            if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                if (TryMatchDiscardDiamond(lines, i, mainEnd, out string condVar, out int resumeLine))
                {
                    discardDiamondRanges[i] = (condVar, resumeLine);
                    i = resumeLine - 1;
                    continue;
                }
                // Early-Z may fetch the albedo alpha from a compacted subset of the base-pass VT slots.
                if (TryMatchVirtualTextureSampleRegion(lines, mainStart, i, mainEnd, scanBlock, handles,
                        pageUvs, out var sample) && sample is not null)
                {
                    maskVirtualSamples[i] = sample;
                    scanBlock = sample.OutBlockLabel;
                    i = sample.OutInstStart - 1;
                    continue;
                }
                stopLine = i;
                break;
            }
            if (TryParseSampleAny(s, out _, out string texH, out _, out _, out _, out _, out _, out _, out _))
            {
                if (handles.TryGetValue(texH, out var tb) && tb.ClassId == 0)
                {
                    if (cubeSrvRegs.Contains(tb.Reg))
                    {
                        if (!sampleCubeRegs.Contains(tb.Reg)) sampleCubeRegs.Add(tb.Reg);
                    }
                    else if (!sampleTexRegs.Contains(tb.Reg))
                    {
                        sampleTexRegs.Add(tb.Reg);
                    }
                }
            }
        }

        sampleTexRegs.Sort();
        sampleCubeRegs.Sort();
        var ordered2DSlots = spec.Textures.Where(t => t.TextureTypeGroup == 0).OrderBy(t => t.Slot).ToList();
        var explicit2DSlotByReg = BuildExplicitTextureSlotMap(maskPs, ordered2DSlots, "2d");
        foreach (var vt in maskVirtualSamples.Values) explicit2DSlotByReg.Remove(vt.PhysTexReg);
        var claimed2DSlots = new HashSet<int>(explicit2DSlotByReg.Values.Select(s => s.Slot));

        // When companion mask passes omit SRV names and share textures with BasePass (e.g. MaskTex + DitherTemporalAA),
        // match each unnamed 2D texture register by its structural UV fingerprint (SV_Position screen-space or Material CB rows).
        if (basePass2DFingerprints.Count > 0 && sampleTexRegs.Any(r => !explicit2DSlotByReg.ContainsKey(r)))
        {
            var maskFingerprints = CollectTextureSampleFingerprints(lines, mainStart, stopLine, matCbReg, sigInputs);
            foreach (int reg in sampleTexRegs)
            {
                if (explicit2DSlotByReg.ContainsKey(reg) || !maskFingerprints.TryGetValue(reg, out var mfp))
                    continue;

                if (mfp.UsesScreenPos)
                {
                    var screenMatches = basePass2DFingerprints
                        .Where(bp => bp.Fingerprint.UsesScreenPos
                            && !claimed2DSlots.Contains(bp.Slot.Slot)
                            && (mfp.MatCbRows.Count == 0 ? bp.Fingerprint.MatCbRows.Count == 0 : true))
                        .ToList();
                    if (screenMatches.Count == 0)
                    {
                        screenMatches = basePass2DFingerprints
                            .Where(bp => bp.Fingerprint.UsesScreenPos && !claimed2DSlots.Contains(bp.Slot.Slot))
                            .ToList();
                    }
                    if (screenMatches.Count == 1)
                    {
                        explicit2DSlotByReg[reg] = screenMatches[0].Slot;
                        claimed2DSlots.Add(screenMatches[0].Slot.Slot);
                        continue;
                    }
                }

                if (mfp.MatCbRows.Count > 0)
                {
                    int bestOverlap = 0;
                    CookedMaterialTextureSlot? bestSlot = null;
                    bool tied = false;
                    foreach (var (slot, bfp) in basePass2DFingerprints)
                    {
                        if (claimed2DSlots.Contains(slot.Slot) || bfp.UsesScreenPos != mfp.UsesScreenPos) continue;
                        int overlap = mfp.MatCbRows.Count(r => bfp.MatCbRows.Contains(r));
                        if (overlap > bestOverlap)
                        {
                            bestOverlap = overlap;
                            bestSlot = slot;
                            tied = false;
                        }
                        else if (overlap == bestOverlap && overlap > 0)
                        {
                            tied = true;
                        }
                    }
                    if (bestSlot is not null && bestOverlap > 0 && !tied)
                    {
                        explicit2DSlotByReg[reg] = bestSlot;
                        claimed2DSlots.Add(bestSlot.Slot);
                    }
                }
            }
        }

        var fallback2DSlots = ordered2DSlots.Where(s => !claimed2DSlots.Contains(s.Slot)).ToList();
        int unmatched2DCount = sampleTexRegs.Count(r => !explicit2DSlotByReg.ContainsKey(r));
        if (unmatched2DCount > 0 && unmatched2DCount < fallback2DSlots.Count)
        {
            static bool IsShadingOnlySlot(CookedMaterialTextureSlot slot)
            {
                string n = slot.Name ?? "";
                return n.Equals("NMR", StringComparison.OrdinalIgnoreCase)
                    || n.Equals("ARM", StringComparison.OrdinalIgnoreCase)
                    || n.Equals("ORM", StringComparison.OrdinalIgnoreCase)
                    || n.Contains("Normal", StringComparison.OrdinalIgnoreCase)
                    || n.Contains("Roughness", StringComparison.OrdinalIgnoreCase)
                    || n.Contains("Metallic", StringComparison.OrdinalIgnoreCase);
            }
            var maskCandidateSlots = fallback2DSlots.Where(s => !IsShadingOnlySlot(s)).ToList();
            if (maskCandidateSlots.Count == unmatched2DCount)
            {
                fallback2DSlots = maskCandidateSlots;
            }
            else if (basePassUsed2DSlots.Count > 0)
            {
                // Companion EarlyZ/shadow/hit-proxy passes strip BasePass-only shading textures; when unnamed 2D
                // registers compact, bind the slots unused by BasePass when their counts match cleanly.
                var basePassUnused = maskCandidateSlots.Where(s => !basePassUsed2DSlots.Contains(s.Slot)).ToList();
                if (basePassUnused.Count == unmatched2DCount)
                    fallback2DSlots = basePassUnused;
            }
        }

        var texRegToSampler = new Dictionary<int, string>();
        var boundCubeRegs = new HashSet<int>();
        if (maskVirtualSamples.Count != 0)
        {
            var vtSlots = spec.Textures.Where(slot => slot.TextureTypeGroup == 5).ToList();
            var vtByReg = BuildExplicitTextureSlotMap(maskPs, vtSlots);
            foreach (int reg in maskVirtualSamples.Values.Select(sample => sample.PhysTexReg).Distinct())
            {
                var slot = vtByReg.GetValueOrDefault(reg) ?? (vtSlots.Count == 1 ? vtSlots[0] : null);
                if (slot is null)
                    throw new ConversionException($"Cooked mask {spec.Name} needs the physical VT slot for t{reg}");
                string? path = ResolveCookedTexturePath(slot.ScopedName ?? slot.Name, slot.TextureIndex, overrides, fallbackTextureResolver);
                if (string.IsNullOrWhiteSpace(path))
                    throw new ConversionException($"Cooked mask {spec.Name} has no VT source for t{reg}");
                var source = ParseCookedSamplerSource(slot.SamplerSource);
                string sampler = allocateSampler(path, source, false);
                texRegToSampler[reg] = sampler;
                if (!boundTextures.Any(bt => bt.SamplerVar == sampler))
                    boundTextures.Add((sampler, path, source));
            }
        }
        int fallbackIdx = 0;
        for (int idx = 0; idx < sampleTexRegs.Count; idx++)
        {
            int reg = sampleTexRegs[idx];
            CookedMaterialTextureSlot? slot = explicit2DSlotByReg.TryGetValue(reg, out var explicitSlot)
                ? explicitSlot
                : (fallbackIdx < fallback2DSlots.Count ? fallback2DSlots[fallbackIdx++] : null);
            string slotName = slot?.Name ?? $"Tex_{idx}";
            int texIndex = slot?.TextureIndex ?? idx;
            string? texPath = ResolveCookedTexturePath(slot?.ScopedName ?? slotName, texIndex, overrides, fallbackTextureResolver);
            if (string.IsNullOrWhiteSpace(texPath)) continue;

            MaterialTextureSamplerSource samplerSource = ParseCookedSamplerSource(slot?.SamplerSource);
            string samplerVar = allocateSampler(texPath, samplerSource, false);
            texRegToSampler[reg] = samplerVar;
            if (!boundTextures.Any(bt => bt.SamplerVar == samplerVar))
                boundTextures.Add((samplerVar, texPath, samplerSource));
        }

        if (sampleCubeRegs.Count > 0)
        {
            var orderedCubeSlots = spec.Textures.Where(t => t.TextureTypeGroup == 1).OrderBy(t => t.Slot).ToList();
            var explicitCubeSlotByReg = BuildExplicitTextureSlotMap(maskPs, orderedCubeSlots, "cube");
            for (int idx = 0; idx < sampleCubeRegs.Count; idx++)
            {
                int reg = sampleCubeRegs[idx];
                CookedMaterialTextureSlot? slot = explicitCubeSlotByReg.TryGetValue(reg, out var explicitSlot)
                    ? explicitSlot
                    : (idx < orderedCubeSlots.Count ? orderedCubeSlots[idx] : null);
                string slotName = slot?.Name ?? $"Cube_{idx}";
                int texIndex = slot?.TextureIndex ?? idx;
                string? texPath = ResolveCookedTexturePath(slot?.ScopedName ?? slotName, texIndex, overrides, fallbackTextureResolver);
                if (string.IsNullOrWhiteSpace(texPath)) continue;

                MaterialTextureSamplerSource samplerSource = ParseCookedSamplerSource(slot?.SamplerSource);
                string samplerVar = allocateSampler(texPath, samplerSource, true);
                texRegToSampler[reg] = samplerVar;
                boundCubeRegs.Add(reg);
                if (!boundTextures.Any(bt => bt.SamplerVar == samplerVar))
                    boundTextures.Add((samplerVar, texPath, samplerSource));
            }
        }

        var cbLoads = new Dictionary<string, (int CbReg, int Row)>(StringComparer.Ordinal);
        var ssaExpr = new Dictionary<string, string>(StringComparer.Ordinal);
        var ssaType = new Dictionary<string, string>(StringComparer.Ordinal);
        var emitted = new List<(string? VarName, string Code)>();
        var invDeviceZVars = new HashSet<string>(StringComparer.Ordinal);
        var sceneDepthLinearExpr = new Dictionary<string, string>(StringComparer.Ordinal);
        var pixelDepthVars = new HashSet<string>(StringComparer.Ordinal);
        var svPosToWorldMatVars = new HashSet<string>(StringComparer.Ordinal);
        var homogeneousWorldDivComponents = new Dictionary<string, int>(StringComparer.Ordinal);
        var gpuScenePrimitiveOffset = new Dictionary<string, int>(StringComparer.Ordinal);
        var gpuScenePrimitiveMulVars = new HashSet<string>(StringComparer.Ordinal);
        bool foundAnyDiscard = false;

        static string MaskVar(string ssa) => "lfx_dxm_" + ssa.TrimStart('%');

        for (int i = mainStart + 1; i < stopLine; i++)
        {
            if (discardDiamondRanges.TryGetValue(i, out var diamond))
            {
                emitted.Add((null, $"if ({ResolveBool(diamond.CondVar, ssaExpr)}) discard;"));
                foundAnyDiscard = true;
                i = diamond.ResumeLine - 1;
                continue;
            }
            if (maskVirtualSamples.TryGetValue(i, out var sample))
            {
                EmitVirtualSample(sample, "lfx_dxm_vt_", texRegToSampler, ssaExpr, ssaType, emitted, maskPs.BindingInfo);
                i = sample.OutInstStart - 1;
                continue;
            }
            string s = lines[i].Trim();
            if (string.IsNullOrEmpty(s) || s.StartsWith(';')) continue;
            if (TryParseCreateHandle(s, out string chVar, out ResourceBind chBind)) { handles[chVar] = chBind; continue; }
            if (TryParseAnnotateHandle(s, out string ahVar, out string ahSrc, out _))
            {
                if (handles.TryGetValue(ahSrc, out var b)) handles[ahVar] = b;
                continue;
            }
            if (TryParseCBufferLoad(s, out string cbVar, out string cbH, out int cbRow, out _))
            {
                if (handles.TryGetValue(cbH, out var b) && b.ClassId == 2) cbLoads[cbVar] = (b.Reg, cbRow);
                continue;
            }
            if (TryParseLoadInput(s, out string inVar, out int sigId, out int rowIdx, out int colIdx, out bool isIntInput))
            {
                if (sigInputs.TryGetValue(sigId, out var sig))
                {
                    bool dummyAmbient = false, dummyDir = false;
                    ssaExpr[inVar] = MapVertexFactoryInput(
                        vertexFactory, sig, colIdx, inVar, isIntInput, pixelDepthVars,
                        ref usesDynamic0, ref usesDynamic1, ref usesDynamic2, ref usesDynamic3,
                        ref usesPixelDepth, ref usesViewUniform, ref usesTangentBasis,
                        ref dummyAmbient, ref dummyDir, rowIdx);
                    ssaType[inVar] = isIntInput ? "int" : "float";
                }
                continue;
            }
            if (TryParseExtractValue(s, out string evVar, out string aggType, out string aggVar, out int fieldIdx))
            {
                if (cbLoads.TryGetValue(aggVar, out var cbl))
                {
                    MapCBufferExtract(
                        cbl.CbReg, cbl.Row, fieldIdx, aggType, evVar,
                        matCb, matCbReg, viewCbReg, distortionPassCbReg, vfCbReg, vfCbKind,
                        matCollectionCbRegs, resolveMaterialCollectionUniform, spec.Name, maskPs.VertexFactory, maskPs.ShaderType,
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
                    bool isInt = aggType.Contains(".i32");
                    if (sceneDepthLinearExpr.TryGetValue(aggVar, out string? linearDepthExpr))
                    {
                        sceneDepthLinearExpr[evVar] = linearDepthExpr;
                        ssaExpr[evVar] = linearDepthExpr;
                        ssaType[evVar] = "float";
                    }
                    else if (vecExpr == "__EYE_ADAPT__") { ssaExpr[evVar] = "1.0"; ssaType[evVar] = "float"; }
                    else if (vecExpr == "__STENCIL_ZERO__") { ssaExpr[evVar] = "0"; ssaType[evVar] = "int"; }
                    else { ssaExpr[evVar] = $"{vecExpr}.{swz}"; ssaType[evVar] = isInt ? "int" : "float"; }
                    continue;
                }
                ssaExpr[evVar] = aggType.Contains(".i32") ? "0" : "0.0";
                ssaType[evVar] = aggType.Contains(".i32") ? "int" : "float";
                continue;
            }
            if (TryParseSampleAny(s, out string smpVar, out string texH, out _, out string uArg, out string vArg, out string wArg, out string? lodOrBiasArg, out DxilSampleKind sampleKind, out var gradArgs))
            {
                if (handles.TryGetValue(texH, out var tb) && tb.ClassId == 0 && texRegToSampler.TryGetValue(tb.Reg, out string? samplerName))
                {
                    string glName = MaskVar(smpVar);
                    bool isCube = boundCubeRegs.Contains(tb.Reg);
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string? w = isCube ? ResolveFloat(wArg, ssaExpr) : null;
                    string sampleExpr = FormatMaterialTextureSample(samplerName, u, v, sampleKind, lodOrBiasArg, gradArgs, ssaExpr, w, isCube);
                    emitted.Add((glName, $"vec4 {glName} = {sampleExpr};"));
                    ssaExpr[smpVar] = glName;
                    ssaType[smpVar] = "vec4";
                }
                else
                {
                    usesSceneDepth = true; usesPixelDepth = true; usesViewUniform = true;
                    string u = ResolveFloat(uArg, ssaExpr);
                    string v = ResolveFloat(vArg, ssaExpr);
                    string glName = MaskVar(smpVar);
                    string depthCall = (u == "0.0" && v == "0.0") ? "lfx_scene_depth()" : $"lfx_scene_depth_at(vec2({u}, {v}))";
                    emitted.Add((glName, $"float {glName} = {depthCall};"));
                    sceneDepthLinearExpr[smpVar] = glName;
                    ssaExpr[smpVar] = $"vec4({glName})";
                    ssaType[smpVar] = "vec4";
                }
                continue;
            }
            if (TryParseRawBufferLoad(s, out string rblVar)) { ssaExpr[rblVar] = "__EYE_ADAPT__"; ssaType[rblVar] = "vec4"; continue; }
            if (TryParseTextureLoad(s, out string tlVar)) { ssaExpr[tlVar] = "__STENCIL_ZERO__"; ssaType[tlVar] = "ivec4"; continue; }
            if (TryParseDiscard(s, out string discCond))
            {
                emitted.Add((null, $"if ({ResolveBool(discCond, ssaExpr)}) discard;"));
                foundAnyDiscard = true;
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
                        string glName = MaskVar(outVar);
                        emitted.Add((glName, $"{outGlslType} {glName} = {outExpr};"));
                        ssaExpr[outVar] = glName;
                    }
                    else ssaExpr[outVar] = outExpr;
                    ssaType[outVar] = outGlslType;
                }
            }
        }

        if (!foundAnyDiscard) return new List<string>();

        var live = new HashSet<string>(StringComparer.Ordinal);
        foreach (var entry in emitted)
            if (entry.VarName is null) CollectVars(entry.Code, live);
        bool changed = true;
        while (changed)
        {
            changed = false;
            for (int idx = emitted.Count - 1; idx >= 0; idx--)
            {
                var (v, code) = emitted[idx];
                if (v is not null && live.Contains(v))
                {
                    int before = live.Count;
                    CollectVars(code, live);
                    if (live.Count != before) changed = true;
                }
            }
        }

        var result = new List<string>();
        foreach (var (v, code) in emitted)
        {
            if (v is null || live.Contains(v))
                result.Add(code);
        }
        return result;
    }

    private static Dictionary<int, SigInput> BuildInputSignatureMap(string[] lines, int mainStart, int mainEnd, JArray metadataInputs)
    {
        // @dx.op.loadInput indexes by 0-based DXIL Input Signature element ID (sigId) defined in !dx.entryPoints
        // metadata, which differs from both the hardware register and the register-sorted header comment table
        // whenever multiple semantics share a register (e.g. PRIMITIVE_ID + SV_IsFrontFace).
        var sigInputs = new Dictionary<int, SigInput>();
        ParseInputSignatureFromDxilMetadata(lines, mainEnd, sigInputs);
        if (sigInputs.Count > 0)
            return sigInputs;
        ParseInputSignatureFromHeader(lines, mainStart, sigInputs);
        if (sigInputs.Count > 0)
            return sigInputs;
        int nextId = 0;
        foreach (JObject inp in metadataInputs.OfType<JObject>())
        {
            int id = inp.Value<int?>("id") ?? inp.Value<int?>("sig_id") ?? nextId;
            sigInputs[id] = new SigInput(
                inp.Value<string>("name") ?? "",
                inp.Value<int?>("index") ?? 0,
                inp.Value<int>("reg"));
            nextId++;
        }
        return sigInputs;
    }

    private static void ParseInputSignatureFromDxilMetadata(string[] lines, int mainEnd, Dictionary<int, SigInput> sigInputs)
    {
        int entryPointId = -1;
        var metaNodes = new Dictionary<int, string>();
        for (int i = mainEnd + 1; i < lines.Length; i++)
        {
            string s = lines[i].Trim();
            if (entryPointId < 0)
            {
                Match epMatch = DxilEntryPointsRegex().Match(s);
                if (epMatch.Success)
                {
                    entryPointId = int.Parse(epMatch.Groups[1].Value, CultureInfo.InvariantCulture);
                    continue;
                }
            }
            Match nodeMatch = DxilMetaNodeRegex().Match(s);
            if (nodeMatch.Success)
            {
                int id = int.Parse(nodeMatch.Groups[1].Value, CultureInfo.InvariantCulture);
                metaNodes[id] = nodeMatch.Groups[2].Value;
            }
        }
        if (entryPointId < 0 || !metaNodes.TryGetValue(entryPointId, out string? epBody))
            return;

        // !ep = !{void ()* @MainPS, !"MainPS", !<signatures>, !<resources>, !<props>}
        Match sigTupleRef = DxilMetaRefRegex().Match(epBody);
        if (!sigTupleRef.Success) return;
        int sigTupleId = int.Parse(sigTupleRef.Groups[1].Value, CultureInfo.InvariantCulture);
        if (!metaNodes.TryGetValue(sigTupleId, out string? sigTupleBody)) return;

        // !signatures = !{!<inputSigList>, !<outputSigList>, ...}
        string trimmedSigTuple = sigTupleBody.TrimStart();
        if (trimmedSigTuple.StartsWith("null", StringComparison.Ordinal)) return;
        Match inSigRef = DxilMetaRefRegex().Match(trimmedSigTuple);
        if (!inSigRef.Success) return;
        int inSigListId = int.Parse(inSigRef.Groups[1].Value, CultureInfo.InvariantCulture);
        if (!metaNodes.TryGetValue(inSigListId, out string? inSigListBody)) return;

        foreach (Match elemRef in DxilMetaRefRegex().Matches(inSigListBody))
        {
            int elemNodeId = int.Parse(elemRef.Groups[1].Value, CultureInfo.InvariantCulture);
            if (!metaNodes.TryGetValue(elemNodeId, out string? elemBody)) continue;
            Match elemMatch = DxilSigElementRegex().Match(elemBody.Trim());
            if (!elemMatch.Success) continue;

            int sigId = int.Parse(elemMatch.Groups[1].Value, CultureInfo.InvariantCulture);
            string name = elemMatch.Groups[2].Value;
            int idxNodeId = int.Parse(elemMatch.Groups[3].Value, CultureInfo.InvariantCulture);
            int reg = int.Parse(elemMatch.Groups[4].Value, CultureInfo.InvariantCulture);
            int semanticIndex = 0;
            if (metaNodes.TryGetValue(idxNodeId, out string? idxBody))
            {
                Match idxMatch = DxilFirstI32Regex().Match(idxBody);
                if (idxMatch.Success)
                    semanticIndex = int.Parse(idxMatch.Groups[1].Value, CultureInfo.InvariantCulture);
            }
            sigInputs[sigId] = new SigInput(name, semanticIndex, reg);
        }
    }

    private static void ParseInputSignatureFromHeader(string[] lines, int mainStart, Dictionary<int, SigInput> sigInputs)
    {
        bool inSig = false;
        int sigId = 0;
        for (int i = 0; i < mainStart; i++)
        {
            string s = lines[i].Trim();
            if (s.StartsWith("; Input signature:", StringComparison.Ordinal))
            {
                inSig = true;
                continue;
            }
            if (!inSig) continue;
            if (s.StartsWith("; Output signature:", StringComparison.Ordinal)) break;
            Match m = HeaderSigRowRegex().Match(s);
            if (!m.Success) continue;
            string name = m.Groups[1].Value;
            int index = int.Parse(m.Groups[2].Value, CultureInfo.InvariantCulture);
            int reg = int.TryParse(m.Groups[3].Value, NumberStyles.Integer, CultureInfo.InvariantCulture, out int parsedReg)
                ? parsedReg : -1;
            sigInputs[sigId++] = new SigInput(name, index, reg);
        }
    }

    private static bool TryParseMaterialCollectionIndex(string structName, out int index)
    {
        index = -1;
        string leaf = structName.Contains('.') ? structName.Split('.').Last() : structName;
        if (!leaf.StartsWith("MaterialCollection", StringComparison.Ordinal)) return false;
        return int.TryParse(leaf["MaterialCollection".Length..], NumberStyles.Integer, CultureInfo.InvariantCulture, out index);
    }

    private static bool TryMatchDiscardDiamond(string[] lines, int brLine, int mainEnd, out string condVar, out int resumeLine)
    {
        condVar = "";
        resumeLine = brLine;
        Match m = CondBranchRegex().Match(lines[brLine].Trim());
        if (!m.Success) return false;
        condVar = m.Groups[1].Value;
        string trueLabel = m.Groups[2].Value;
        string falseLabel = m.Groups[3].Value;

        // Scan forward up to 8 lines to verify block `%trueLabel` contains ONLY `discard(true)` + `br label %falseLabel`.
        int pos = brLine + 1;
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{trueLabel}", StringComparison.Ordinal))
            return false;
        pos++;
        if (pos >= mainEnd || !lines[pos].Trim().StartsWith("call void @dx.op.discard(i32 82, i1 true)", StringComparison.Ordinal))
            return false;
        pos++;
        if (pos >= mainEnd || lines[pos].Trim() != $"br label %{falseLabel}")
            return false;
        pos++;
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{falseLabel}", StringComparison.Ordinal))
            return false;
        resumeLine = pos + 1;
        return true;
    }

    private static bool IsSceneColorDecodedSample(string[] lines, int sampleLine, int scanLimit, string smpVar)
    {
        var extVars = new HashSet<string>(StringComparer.Ordinal);
        var logVars = new HashSet<string>(StringComparer.Ordinal);
        var mul4Vars = new HashSet<string>(StringComparer.Ordinal);
        var expVars = new HashSet<string>(StringComparer.Ordinal);
        var mul10Vars = new HashSet<string>(StringComparer.Ordinal);
        bool sawOneOverPreExposure = false;
        int end = Math.Min(scanLimit, sampleLine + 40);
        for (int i = sampleLine + 1; i < end; i++)
        {
            string s = lines[i].Trim();
            if (string.IsNullOrEmpty(s) || s.StartsWith(';')) continue;
            if (s.StartsWith("br ", StringComparison.Ordinal) || s.StartsWith("ret ", StringComparison.Ordinal)) break;
            if (TryParseCBufferLoad(s, out _, out _, out int cbRow, out _) && cbRow == 156)
            {
                sawOneOverPreExposure = true;
                continue;
            }
            if (TryParseExtractValue(s, out string evVar, out _, out string aggVar, out int fieldIdx)
                && aggVar == smpVar && fieldIdx is >= 0 and <= 2)
            {
                extVars.Add(evVar);
                continue;
            }
            Match un = DxUnaryRegex().Match(s);
            if (un.Success)
            {
                string dst = un.Groups[1].Value;
                int opcode = int.Parse(un.Groups[2].Value, CultureInfo.InvariantCulture);
                string arg = un.Groups[3].Value.Trim();
                if (opcode == 23 && extVars.Contains(arg)) logVars.Add(dst);
                else if (opcode == 21 && mul4Vars.Contains(arg)) expVars.Add(dst);
                continue;
            }
            Match bin = BinaryOpRegex().Match(s);
            if (bin.Success && bin.Groups[2].Value == "fmul" && bin.Groups[3].Value == "float")
            {
                string dst = bin.Groups[1].Value;
                string a = bin.Groups[4].Value.Trim();
                string b = bin.Groups[5].Value.Trim();
                if ((logVars.Contains(a) && b == "4.000000e+00") || (logVars.Contains(b) && a == "4.000000e+00"))
                    mul4Vars.Add(dst);
                else if ((expVars.Contains(a) && b == "1.000000e+01") || (expVars.Contains(b) && a == "1.000000e+01"))
                    mul10Vars.Add(dst);
            }
        }
        return mul10Vars.Count >= 3 || (expVars.Count >= 3 && sawOneOverPreExposure);
    }

    private static bool IsPerlinGradientNoiseSample(string[] lines, int sampleLine, int scanLimit, string smpVar)
    {
        var extVars = new HashSet<string>(StringComparer.Ordinal);
        var mul2Vars = new HashSet<string>(StringComparer.Ordinal);
        int sub1Count = 0;
        int end = Math.Min(scanLimit, sampleLine + 18);
        for (int i = sampleLine + 1; i < end; i++)
        {
            string s = lines[i].Trim();
            if (string.IsNullOrEmpty(s) || s.StartsWith(';')) continue;
            if (s.StartsWith("br ", StringComparison.Ordinal) || s.StartsWith("ret ", StringComparison.Ordinal)) break;
            if (TryParseExtractValue(s, out string evVar, out _, out string aggVar, out int fieldIdx)
                && aggVar == smpVar && fieldIdx is >= 0 and <= 2)
            {
                extVars.Add(evVar);
                continue;
            }
            Match bin = BinaryOpRegex().Match(s);
            if (!bin.Success || bin.Groups[3].Value != "float") continue;
            string dst = bin.Groups[1].Value;
            string op = bin.Groups[2].Value;
            string a = bin.Groups[4].Value.Trim();
            string b = bin.Groups[5].Value.Trim();
            if (op == "fmul" && ((extVars.Contains(a) && b == "2.000000e+00") || (extVars.Contains(b) && a == "2.000000e+00")))
                mul2Vars.Add(dst);
            else if ((op == "fadd" && ((mul2Vars.Contains(a) && b == "-1.000000e+00") || (mul2Vars.Contains(b) && a == "-1.000000e+00")))
                || (op == "fsub" && mul2Vars.Contains(a) && b == "1.000000e+00"))
                sub1Count++;
        }
        return extVars.Count >= 3 && sub1Count >= 3;
    }

    private static bool TryMatchCountedLoopRegion(
        string[] lines,
        int brLine,
        int mainEnd,
        string currentBlockLabel,
        out CountedLoopRegion? region)
    {
        region = null;
        string brTrim = lines[brLine].Trim();
        string? guardCond = null;
        bool guardTrueEntersLoop = true;
        string preheaderLabel;
        string bodyLabel;
        string? guardedExitLabel = null;

        int pos = brLine + 1;
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd) return false;

        Match bm = CondBranchRegex().Match(brTrim);
        if (bm.Success)
        {
            guardCond = bm.Groups[1].Value;
            string trueLabel = bm.Groups[2].Value;
            string falseLabel = bm.Groups[3].Value;

            string firstLine = lines[pos].TrimStart();
            string enterLabel;
            if (firstLine.StartsWith($"; <label>:{trueLabel}", StringComparison.Ordinal))
            {
                guardTrueEntersLoop = true;
                enterLabel = trueLabel;
                guardedExitLabel = falseLabel;
            }
            else if (firstLine.StartsWith($"; <label>:{falseLabel}", StringComparison.Ordinal))
            {
                guardTrueEntersLoop = false;
                enterLabel = falseLabel;
                guardedExitLabel = trueLabel;
            }
            else
            {
                return false;
            }

            // Optional empty preheader block containing only `br label %bodyLabel`.
            pos++;
            while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
            if (pos >= mainEnd) return false;
            Match preBr = UncondBranchRegex().Match(lines[pos].Trim());
            if (preBr.Success)
            {
                preheaderLabel = "%" + enterLabel;
                bodyLabel = preBr.Groups[1].Value;
                pos++;
                while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
                if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{bodyLabel}", StringComparison.Ordinal))
                    return false;
                pos++;
            }
            else
            {
                preheaderLabel = currentBlockLabel;
                bodyLabel = enterLabel;
            }
        }
        else
        {
            // Unguarded counted loop entry: `br label %bodyLabel` directly followed by `; <label>:bodyLabel`.
            Match um = UncondBranchRegex().Match(brTrim);
            if (!um.Success) return false;
            preheaderLabel = currentBlockLabel;
            bodyLabel = um.Groups[1].Value;
            if (!lines[pos].TrimStart().StartsWith($"; <label>:{bodyLabel}", StringComparison.Ordinal))
                return false;
            pos++;
        }

        string bodyBlockRef = "%" + bodyLabel;
        var loopPhis = new List<LoopPhi>();
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (string.IsNullOrEmpty(s)) { pos++; continue; }
            Match pm = PhiScalarRegex().Match(s);
            if (!pm.Success) break;
            string phiVar = pm.Groups[1].Value;
            string glslType = pm.Groups[2].Value == "i32" ? "int" : "float";
            string? initVal = null, nextVal = null;
            foreach (Match pair in PhiIncomingWithPredRegex().Matches(pm.Groups[3].Value))
            {
                string val = pair.Groups[1].Value.Trim();
                string pred = pair.Groups[2].Value.Trim();
                if (pred == preheaderLabel) initVal = val;
                else if (pred == bodyBlockRef) nextVal = val;
            }
            if (initVal is null || nextVal is null) return false;
            loopPhis.Add(new LoopPhi(phiVar, glslType, initVal, nextVal));
            pos++;
        }
        if (loopPhis.Count == 0) return false;

        int bodyInstStart = pos;
        int bodyInstEnd = -1;
        string backCond = "";
        bool backTrueExitsLoop = false;
        string latchOrExitLabel = "";
        bool hasDiscard = false;

        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal) || s.StartsWith("ret ", StringComparison.Ordinal))
                return false;
            if (s.Contains("@dx.op.discard", StringComparison.Ordinal))
                hasDiscard = true;
            if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                Match backM = CondBranchRegex().Match(s);
                if (!backM.Success) return false;
                backCond = backM.Groups[1].Value;
                string bt = backM.Groups[2].Value;
                string bf = backM.Groups[3].Value;
                if (bt == bodyLabel)
                {
                    backTrueExitsLoop = false;
                    latchOrExitLabel = bf;
                }
                else if (bf == bodyLabel)
                {
                    backTrueExitsLoop = true;
                    latchOrExitLabel = bt;
                }
                else
                {
                    return false;
                }
                bodyInstEnd = pos;
                pos++;
                break;
            }
            pos++;
        }
        if (bodyInstEnd < 0) return false;

        string exitLabel = guardedExitLabel ?? latchOrExitLabel;

        // Optional empty latch block containing only `br label %exitLabel`.
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd) return false;
        string latchBlockRef;
        if (latchOrExitLabel != exitLabel)
        {
            if (!lines[pos].TrimStart().StartsWith($"; <label>:{latchOrExitLabel}", StringComparison.Ordinal))
                return false;
            pos++;
            while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
            if (pos >= mainEnd) return false;
            Match latchBr = UncondBranchRegex().Match(lines[pos].Trim());
            if (!latchBr.Success || latchBr.Groups[1].Value != exitLabel)
                return false;
            latchBlockRef = "%" + latchOrExitLabel;
            pos++;
            while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        }
        else
        {
            latchBlockRef = bodyBlockRef;
        }

        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{exitLabel}", StringComparison.Ordinal))
            return false;
        pos++;

        var exitPhis = new List<ExitPhi>();
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (string.IsNullOrEmpty(s)) { pos++; continue; }
            Match pm = PhiScalarRegex().Match(s);
            if (!pm.Success) break;
            if (guardCond is null) return false;
            string phiVar = pm.Groups[1].Value;
            string glslType = pm.Groups[2].Value == "i32" ? "int" : "float";
            string? bypassVal = null, loopVal = null;
            foreach (Match pair in PhiIncomingWithPredRegex().Matches(pm.Groups[3].Value))
            {
                string val = pair.Groups[1].Value.Trim();
                string pred = pair.Groups[2].Value.Trim();
                if (pred == currentBlockLabel) bypassVal = val;
                else if (pred == latchBlockRef) loopVal = val;
            }
            if (bypassVal is null || loopVal is null) return false;
            exitPhis.Add(new ExitPhi(phiVar, glslType, bypassVal, loopVal));
            pos++;
        }

        // For unguarded loops, collect loop-defined scalar SSA variables directly referenced after the loop.
        var liveOutVars = new List<LiveOutVar>();
        if (guardCond is null)
        {
            var definedInLoop = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (var lp in loopPhis)
                definedInLoop[lp.Var] = lp.GlslType;
            for (int li = bodyInstStart; li < bodyInstEnd; li++)
            {
                string ls = lines[li].Trim();
                Match dm = SsaDefRegex().Match(ls);
                if (!dm.Success) continue;
                string v = dm.Groups[1].Value;
                string rhs = dm.Groups[2].Value;
                if (rhs.StartsWith("getelementptr", StringComparison.Ordinal)
                    || rhs.Contains("%dx.types.Handle", StringComparison.Ordinal)
                    || rhs.Contains("%dx.types.CBufRet", StringComparison.Ordinal)
                    || rhs.Contains("%dx.types.ResRet", StringComparison.Ordinal))
                    continue;
                string ty = rhs.StartsWith("fcmp", StringComparison.Ordinal) || rhs.StartsWith("icmp", StringComparison.Ordinal)
                    ? "bool"
                    : (rhs.Contains(" i32 ", StringComparison.Ordinal) && !rhs.StartsWith("uitofp", StringComparison.Ordinal) && !rhs.StartsWith("sitofp", StringComparison.Ordinal)
                        ? "int"
                        : "float");
                definedInLoop[v] = ty;
            }

            var seenOut = new HashSet<string>(StringComparer.Ordinal);
            for (int ai = pos; ai < mainEnd; ai++)
            {
                string s = lines[ai].Trim();
                if (string.IsNullOrEmpty(s) || s.StartsWith(';')) continue;
                int eq = s.IndexOf('=');
                string rhs = eq >= 0 ? s[(eq + 1)..] : s;
                foreach (Match rm in SsaRefRegex().Matches(rhs))
                {
                    string tok = rm.Value;
                    if (definedInLoop.TryGetValue(tok, out string? ty) && seenOut.Add(tok))
                        liveOutVars.Add(new LiveOutVar(tok, ty));
                }
            }
        }

        region = new CountedLoopRegion(
            guardCond,
            guardTrueEntersLoop,
            bodyLabel,
            bodyInstStart,
            bodyInstEnd,
            backCond,
            backTrueExitsLoop,
            "%" + exitLabel,
            pos,
            loopPhis,
            exitPhis,
            liveOutVars,
            hasDiscard);
        return true;
    }

    private static void EmitVirtualSample(VirtualTextureSampleRegion vt, string prefix,
        Dictionary<int, string> bindings, Dictionary<string, string> expr, Dictionary<string, string> types,
        List<(string? VarName, string Code)> emitted, JObject? bindingInfo)
    {
        foreach (var (midVar, midType) in vt.MidPhis)
        {
            expr[midVar] = midType == "int" ? "0" : "0.0";
            types[midVar] = midType;
        }
        string name = prefix + vt.PhysSampleVar.TrimStart('%');
        if (bindings.TryGetValue(vt.PhysTexReg, out var sampler))
        {
            string u = ResolveFloat(vt.LogicalUVar, expr);
            string v = ResolveFloat(vt.LogicalVVar, expr);
            string uv = $"vec2({u}, {v})";
            // Logical UDIM coordinates include the integral tile offsets. Preserve
            // them when mapping an explicitly exported multi-tile VT to one image.
            if (bindingInfo?["udim_atlases"]?[$"t{vt.PhysTexReg}"] is JObject grid)
            {
                int columns = grid.Value<int>("columns"), rows = grid.Value<int>("rows");
                if (columns < 1 || rows < 1)
                    throw new ConversionException($"Invalid UDIM grid for t{vt.PhysTexReg}");
                uv = $"({uv} / vec2({columns}.0, {rows}.0))";
            }
            emitted.Add((name, $"vec4 {name} = texture({sampler}, {uv});"));
        }
        foreach (var (phiVar, component) in vt.OutputPhis)
        {
            char swizzle = "xyzw"[Math.Clamp(component, 0, 3)];
            expr[phiVar] = sampler is null ? "0.5" : $"{name}.{swizzle}";
            types[phiVar] = "float";
        }
    }

    private static bool TryMatchVirtualTextureSampleRegion(
        string[] lines,
        int mainStart,
        int brLine,
        int mainEnd,
        string currentBlockLabel,
        IReadOnlyDictionary<string, ResourceBind> handles,
        Dictionary<string, (string U, string V)> pageUvs,
        out VirtualTextureSampleRegion? region)
    {
        region = null;
        // Diamond 1: `br i1 %c1, label %ptBlk, label %midBlk` where `%ptBlk` loads a Texture2D<4xU32> VT page table.
        Match bm1 = CondBranchRegex().Match(lines[brLine].Trim());
        if (!bm1.Success) return false;
        string ptLabel = bm1.Groups[2].Value;
        string midLabel = bm1.Groups[3].Value;

        // UE may share a page-table lookup across material layers. Only reuse the UV of
        // a verified page-table channel, never the most recently sampled VT (unrelated
        // stacks may be evaluated between two layers of the same stack).
        var test = CmpRegex().Match(lines[brLine - 1].Trim());
        if (test.Success && test.Groups[1].Value == bm1.Groups[1].Value
            && test.Groups[2].Value == "icmp" && test.Groups[3].Value == "ugt"
            && test.Groups[4].Value == "i32" && test.Groups[6].Value == "15"
            && pageUvs.TryGetValue(test.Groups[5].Value.Trim(), out var uv))
        {
            return TryMatchPhysicalLayer(lines, brLine + 1, mainEnd, handles, ptLabel, midLabel,
                uv.U, uv.V, [], out region, test.Groups[5].Value.Trim());
        }

        int pos = brLine + 1;
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{ptLabel}", StringComparison.Ordinal))
            return false;
        pos++;

        bool sawPageTableU32 = false;
        var pageHandles = new HashSet<string>(StringComparer.Ordinal);
        var pageSamples = new HashSet<string>(StringComparer.Ordinal);
        var pageChannels = new HashSet<string>(StringComparer.Ordinal);
        var ptMulOperands = new Dictionary<string, (string A, string B)>(StringComparer.Ordinal);
        string? derivUProduct = null;
        string? derivVProduct = null;
        int ptEnd = -1;
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal) || s.StartsWith("ret ", StringComparison.Ordinal))
                return false;
            if (s.Contains("Texture2D<4xU32>", StringComparison.Ordinal))
                sawPageTableU32 = true;
            if (TryParseAnnotateHandle(s, out var handle, out _, out var type)
                && type.StartsWith("Texture2D<4xU32>", StringComparison.Ordinal))
                pageHandles.Add(handle);
            if (TryParseTextureLoad(s, out var load) && s.Contains("@dx.op.textureLoad.i32", StringComparison.Ordinal)
                && pageHandles.Any(h => s.Contains($"%dx.types.Handle {h},", StringComparison.Ordinal)))
                pageSamples.Add(load);
            if (TryParseExtractValue(s, out var channel, out _, out var source, out var index)
                && index < 4 && pageSamples.Contains(source))
                pageChannels.Add(channel);
            Match mulM = BinaryOpRegex().Match(s);
            if (mulM.Success && mulM.Groups[2].Value == "fmul" && mulM.Groups[3].Value == "float")
                ptMulOperands[mulM.Groups[1].Value] = (mulM.Groups[4].Value.Trim(), mulM.Groups[5].Value.Trim());
            Match unM = DxUnaryRegex().Match(s);
            if (unM.Success && int.Parse(unM.Groups[2].Value, CultureInfo.InvariantCulture) is 83 or 84 or 85 or 86)
            {
                string prod = unM.Groups[3].Value.Trim();
                if (ptMulOperands.ContainsKey(prod))
                {
                    if (derivUProduct is null) derivUProduct = prod;
                    else if (derivVProduct is null && prod != derivUProduct) derivVProduct = prod;
                }
            }
            if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                Match end1 = UncondBranchRegex().Match(s);
                if (!end1.Success || end1.Groups[1].Value != midLabel) return false;
                ptEnd = pos;
                pos++;
                break;
            }
            pos++;
        }
        if (!sawPageTableU32 || ptEnd < 0 || derivUProduct is null || derivVProduct is null)
            return false;

        // Identify bitcast i32->float variables defined before Diamond 1 (UE5 VTPageTableUniform scale factors).
        var bitcastVars = new HashSet<string>(StringComparer.Ordinal);
        for (int bi = mainStart + 1; bi < brLine; bi++)
        {
            string bs = lines[bi].Trim();
            if (bs.Contains("= bitcast i32 ", StringComparison.Ordinal))
            {
                int eq = bs.IndexOf('=');
                if (eq > 0) bitcastVars.Add(bs[..eq].Trim());
            }
        }
        (string uA, string uB) = ptMulOperands[derivUProduct];
        (string vA, string vB) = ptMulOperands[derivVProduct];
        string logicalU = bitcastVars.Contains(uA) && !bitcastVars.Contains(uB) ? uB
            : (bitcastVars.Contains(uB) && !bitcastVars.Contains(uA) ? uA : uB);
        string logicalV = bitcastVars.Contains(vA) && !bitcastVars.Contains(vB) ? vB
            : (bitcastVars.Contains(vB) && !bitcastVars.Contains(vA) ? vA : vB);

        // `%midBlk`: collect phis and scan straight-line to Diamond 2 (`br i1 %c2, label %physBlk, label %outBlk`).
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{midLabel}", StringComparison.Ordinal))
            return false;
        pos++;

        var midPhis = new List<(string PhiVar, string GlslType)>();
        var layerPages = new List<string>();
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (string.IsNullOrEmpty(s)) { pos++; continue; }
            Match pm = PhiScalarRegex().Match(s);
            if (!pm.Success) break;
            midPhis.Add((pm.Groups[1].Value, pm.Groups[2].Value == "i32" ? "int" : "float"));
            if (pm.Groups[2].Value == "i32")
            {
                var inputs = PhiIncomingWithPredRegex().Matches(pm.Groups[3].Value);
                if (inputs.Count == 2 && inputs.Any(p => p.Groups[2].Value.Trim() == "%" + ptLabel
                        && pageChannels.Contains(p.Groups[1].Value.Trim()))
                    && inputs.Any(p => p.Groups[2].Value.Trim() == currentBlockLabel && p.Groups[1].Value.Trim() == "0"))
                    layerPages.Add(pm.Groups[1].Value);
            }
            pos++;
        }

        string? physLabel = null;
        string? outLabel = null;
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (s.StartsWith("; <label>:", StringComparison.Ordinal) || s.StartsWith("ret ", StringComparison.Ordinal))
                return false;
            if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                Match bm2 = CondBranchRegex().Match(s);
                if (!bm2.Success) return false;
                physLabel = bm2.Groups[2].Value;
                outLabel = bm2.Groups[3].Value;
                pos++;
                break;
            }
            pos++;
        }
        if (physLabel is null || outLabel is null) return false;

        if (!TryMatchPhysicalLayer(lines, pos, mainEnd, handles, physLabel, outLabel, logicalU, logicalV,
                midPhis, out region))
            return false;
        foreach (var page in layerPages) pageUvs[page] = (logicalU, logicalV);
        return true;
    }

    private static bool TryMatchPhysicalLayer(
        string[] lines, int pos, int mainEnd, IReadOnlyDictionary<string, ResourceBind> handles,
        string physLabel, string outLabel, string logicalU, string logicalV,
        IReadOnlyList<(string PhiVar, string GlslType)> midPhis, out VirtualTextureSampleRegion? region,
        string? sharedPage = null)
    {
        region = null;
        // `%physBlk`: find the physical Texture2D<4xF32> sample + component extracts, ending with `br label %outBlk`.
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{physLabel}", StringComparison.Ordinal))
            return false;
        pos++;

        var localHandles = new Dictionary<string, ResourceBind>(handles, StringComparer.Ordinal);
        int physTexReg = -1;
        string? physSmpVar = null;
        var extractedComps = new Dictionary<string, int>(StringComparer.Ordinal);
        bool closedPhys = false;
        bool mipBits = false, tileBits = false;
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (sharedPage is not null)
            {
                var bits = BinaryOpRegex().Match(s);
                if (bits.Success && bits.Groups[3].Value == "i32" && bits.Groups[4].Value.Trim() == sharedPage)
                {
                    mipBits |= bits.Groups[2].Value == "and" && bits.Groups[5].Value == "15";
                    tileBits |= bits.Groups[2].Value == "lshr" && bits.Groups[5].Value == "4";
                }
            }
            if (s.StartsWith("; <label>:", StringComparison.Ordinal) || s.StartsWith("ret ", StringComparison.Ordinal))
                return false;
            if (TryParseAnnotateHandle(s, out string ahVar, out string ahSrc, out _))
            {
                if (localHandles.TryGetValue(ahSrc, out var b)) localHandles[ahVar] = b;
            }
            else if (TryParseSampleAny(s, out string smpVar, out string texH, out _, out _, out _, out _, out _, out _, out _))
            {
                if (localHandles.TryGetValue(texH, out var tb) && tb.ClassId == 0)
                {
                    physTexReg = tb.Reg;
                    physSmpVar = smpVar;
                }
            }
            else if (TryParseExtractValue(s, out string evVar, out _, out string aggVar, out int fieldIdx) && aggVar == physSmpVar)
            {
                extractedComps[evVar] = fieldIdx;
            }
            else if (s.StartsWith("br ", StringComparison.Ordinal))
            {
                Match end2 = UncondBranchRegex().Match(s);
                if (!end2.Success || end2.Groups[1].Value != outLabel) return false;
                closedPhys = true;
                pos++;
                break;
            }
            pos++;
        }
        if (!closedPhys || physTexReg < 0 || physSmpVar is null || extractedComps.Count == 0)
            return false;
        if (sharedPage is not null && !(mipBits && tileBits)) return false;

        // `%outBlk`: collect float phis merging `[ %extVar, %physBlk ], [ %fallback, %midBlk ]`.
        while (pos < mainEnd && string.IsNullOrWhiteSpace(lines[pos])) pos++;
        if (pos >= mainEnd || !lines[pos].TrimStart().StartsWith($"; <label>:{outLabel}", StringComparison.Ordinal))
            return false;
        pos++;

        string physBlockRef = "%" + physLabel;
        var outputPhis = new List<(string PhiVar, int ComponentIndex)>();
        while (pos < mainEnd)
        {
            string s = lines[pos].Trim();
            if (string.IsNullOrEmpty(s)) { pos++; continue; }
            Match pm = PhiFloatRegex().Match(s);
            if (!pm.Success) break;
            string phiVar = pm.Groups[1].Value;
            int? matchedComp = null;
            foreach (Match pair in PhiIncomingWithPredRegex().Matches(pm.Groups[2].Value))
            {
                string val = pair.Groups[1].Value.Trim();
                string pred = pair.Groups[2].Value.Trim();
                if (pred == physBlockRef && extractedComps.TryGetValue(val, out int comp))
                    matchedComp = comp;
            }
            if (matchedComp is null) return false;
            outputPhis.Add((phiVar, matchedComp.Value));
            pos++;
        }
        if (outputPhis.Count == 0) return false;

        region = new VirtualTextureSampleRegion(
            logicalU,
            logicalV,
            physTexReg,
            physSmpVar,
            outputPhis,
            midPhis,
            "%" + outLabel,
            pos);
        return true;
    }

    private static bool IsConstantZeroGlslExpr(string? expr)
    {
        if (string.IsNullOrWhiteSpace(expr)) return true;
        return TryEvalConstantGlslExpr(expr.Trim(), out double val) && Math.Abs(val) <= 1.0e-7;
    }

    private static bool TryEvalConstantGlslExpr(string s, out double val)
    {
        val = 0.0;
        s = s.Trim();
        if (string.IsNullOrEmpty(s)) return false;

        while (s.StartsWith('(') && s.EndsWith(')') && HasMatchingOuterParens(s))
            s = s[1..^1].Trim();

        if (double.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out val))
            return true;

        if ((s.StartsWith("max(", StringComparison.Ordinal) || s.StartsWith("min(", StringComparison.Ordinal))
            && s.EndsWith(')') && HasMatchingCallParen(s, 3))
        {
            bool isMax = s.StartsWith("max(", StringComparison.Ordinal);
            var args = SplitTopLevelArgs(s[4..^1]);
            if (args.Count == 2 && TryEvalConstantGlslExpr(args[0], out double a) && TryEvalConstantGlslExpr(args[1], out double b))
            {
                val = isMax ? Math.Max(a, b) : Math.Min(a, b);
                return true;
            }
            return false;
        }
        if (s.StartsWith("clamp(", StringComparison.Ordinal) && s.EndsWith(')') && HasMatchingCallParen(s, 5))
        {
            var args = SplitTopLevelArgs(s[6..^1]);
            if (args.Count == 3
                && TryEvalConstantGlslExpr(args[0], out double x)
                && TryEvalConstantGlslExpr(args[1], out double lo)
                && TryEvalConstantGlslExpr(args[2], out double hi))
            {
                val = Math.Clamp(x, lo, hi);
                return true;
            }
            return false;
        }

        // Top-level binary + / - (right-to-left outside parens, skipping scientific notation e+ / e-).
        int depth = 0;
        for (int i = s.Length - 1; i > 0; i--)
        {
            char c = s[i];
            if (c == ')') depth++;
            else if (c == '(') depth--;
            else if (depth == 0 && (c == '+' || c == '-'))
            {
                char prev = s[i - 1];
                if (prev is 'e' or 'E' or '+' or '-' or '*' or '/' or '(') continue;
                if (TryEvalConstantGlslExpr(s[..i], out double l) && TryEvalConstantGlslExpr(s[(i + 1)..], out double r))
                {
                    val = c == '+' ? l + r : l - r;
                    return true;
                }
                return false;
            }
        }
        // Top-level binary * / /
        depth = 0;
        for (int i = s.Length - 1; i > 0; i--)
        {
            char c = s[i];
            if (c == ')') depth++;
            else if (c == '(') depth--;
            else if (depth == 0 && (c == '*' || c == '/'))
            {
                if (TryEvalConstantGlslExpr(s[..i], out double l) && TryEvalConstantGlslExpr(s[(i + 1)..], out double r))
                {
                    if (c == '/' && Math.Abs(r) <= 1.0e-30) return false;
                    val = c == '*' ? l * r : l / r;
                    return true;
                }
                return false;
            }
        }
        return false;
    }

    private static bool HasMatchingOuterParens(string s)
    {
        int depth = 0;
        for (int i = 0; i < s.Length; i++)
        {
            if (s[i] == '(') depth++;
            else if (s[i] == ')')
            {
                depth--;
                if (depth == 0 && i < s.Length - 1) return false;
            }
        }
        return depth == 0;
    }

    private static bool HasMatchingCallParen(string s, int openIdx)
    {
        int depth = 0;
        for (int i = openIdx; i < s.Length; i++)
        {
            if (s[i] == '(') depth++;
            else if (s[i] == ')')
            {
                depth--;
                if (depth == 0) return i == s.Length - 1;
            }
        }
        return false;
    }

    private static string[] ExtractDistortionOutputs(
        string[] lines,
        int mainStart,
        int stopLine,
        int mainEnd,
        Dictionary<string, string> ssaExpr)
    {
        // Build map of phi definitions in the epilogue (stopLine .. mainEnd) so we can resolve final SV_Target0.xyzw
        // back to the pre-AVSM straight-line SSA values (also handles non-AVSM shaders where stopLine == mainEnd).
        var phis = new Dictionary<string, List<string>>(StringComparer.Ordinal);
        var stored = new string?[4];
        var storedGbufferC = new string?[4];
        int scanStart = stopLine < mainEnd ? stopLine : mainStart;
        for (int i = scanStart; i < mainEnd; i++)
        {
            string s = lines[i].Trim();
            Match pm = PhiFloatRegex().Match(s);
            if (pm.Success)
            {
                string dst = pm.Groups[1].Value;
                var incoming = new List<string>();
                foreach (Match pair in PhiIncomingRegex().Matches(pm.Groups[2].Value))
                    incoming.Add(pair.Groups[1].Value.Trim());
                phis[dst] = incoming;
                continue;
            }
            Match sm = StoreOutputRegex().Match(s);
            if (sm.Success)
            {
                int col = int.Parse(sm.Groups[1].Value, CultureInfo.InvariantCulture);
                if (col is >= 0 and < 4)
                    stored[col] = sm.Groups[2].Value.Trim();
            }
            Match sm3 = StoreOutputTarget3Regex().Match(s);
            if (sm3.Success)
            {
                int col = int.Parse(sm3.Groups[1].Value, CultureInfo.InvariantCulture);
                if (col is >= 0 and < 4)
                    storedGbufferC[col] = sm3.Groups[2].Value.Trim();
            }
        }

        string ResolvePreAvsm(string? tok, int depth = 0)
        {
            if (string.IsNullOrWhiteSpace(tok) || depth > 8) return "0.0";
            if (!tok.StartsWith('%')) return tok;
            if (ssaExpr.ContainsKey(tok)) return tok;
            if (phis.TryGetValue(tok, out var incoming))
            {
                foreach (string cand in incoming)
                {
                    if (ssaExpr.ContainsKey(cand)) return cand;
                }
                foreach (string cand in incoming)
                {
                    string r = ResolvePreAvsm(cand, depth + 1);
                    if (r != "0.0") return r;
                }
            }
            return "0.0";
        }

        return new[]
        {
            ResolvePreAvsm(stored[0]),
            ResolvePreAvsm(stored[1]),
            ResolvePreAvsm(stored[2]),
            ResolvePreAvsm(stored[3])
        };
    }

    private static string MapVertexFactoryInput(
        MaterialVertexFactory vf,
        SigInput sig,
        int colIdx,
        string inVar,
        bool isIntInput,
        HashSet<string> pixelDepthVars,
        ref bool usesDynamic0,
        ref bool usesDynamic1,
        ref bool usesDynamic2,
        ref bool usesDynamic3,
        ref bool usesPixelDepth,
        ref bool usesViewUniform,
        ref bool usesTangentBasis,
        ref bool usesPerVertexAmbient,
        ref bool usesPerVertexDirectional,
        int rowIdx = 0)
    {
        string swz = "xyzw"[colIdx].ToString();

        // System-value inputs common to all vertex factories.
        if (sig.Name == "SV_Position")
        {
            usesPixelDepth = true;
            usesViewUniform = true;
            return colIdx switch
            {
                0 => "gl_FragCoord.x",
                1 => "(CameraRight.w > 0.5 ? (1.0 / max(CameraUp.w, 1.0e-6) - gl_FragCoord.y) : gl_FragCoord.y)",
                2 => "gl_FragCoord.z",
                _ => RecordPixelDepth(inVar, pixelDepthVars)
            };
        }
        if (sig.Name == "SV_IsFrontFace")
            return isIntInput ? "(gl_FrontFacing ? 1 : 0)" : "(gl_FrontFacing ? 1.0 : 0.0)";

        // Tangent basis interpolants common to Mesh, Sprite, Ribbon, Local VFs.
        // For FNiagaraSpriteVertexFactory, UE5 packs SubImageLerp into TangentToWorld0.w (TEXCOORD10.w).
        if (sig.Name is "TEXCOORD10_centroid" or "TEXCOORD10" || (sig.Name == "TEXCOORD" && sig.Index == 10))
        {
            if (colIdx < 3)
            {
                usesTangentBasis = true;
                return $"lfx_dx_surf_t.{swz}";
            }
            return vf == MaterialVertexFactory.Sprite ? "effectSubImageLerp" : "0.0";
        }
        if (sig.Name is "TEXCOORD11_centroid" or "TEXCOORD11" || (sig.Name == "TEXCOORD" && sig.Index == 11))
        {
            usesTangentBasis = true;
            return colIdx < 3 ? $"lfx_dx_surf_n.{swz}" : "lfx_dx_surf_sign";
        }

        // TranslucentBasePass per-vertex volumetric lighting interpolants (TLM_VolumetricPerVertexNonDirectional / Directional).
        if (sig.Name is "TEXCOORD12_centroid" or "TEXCOORD12" || (sig.Name == "TEXCOORD" && sig.Index == 12))
        {
            if (colIdx < 3)
            {
                usesPerVertexAmbient = true;
                return $"lfx_dx_tlv_ambient.{swz}";
            }
            return "0.0";
        }
        if (sig.Name is "TEXCOORD13_centroid" or "TEXCOORD13" || (sig.Name == "TEXCOORD" && sig.Index == 13))
        {
            if (colIdx < 3)
            {
                usesPerVertexDirectional = true;
                return $"lfx_dx_tlv_direction.{swz}";
            }
            return "0.0";
        }

        // Particle SubUV flipbook coordinates (xy = frame 0 UV, zw = frame 1 UV).
        if (sig.Name == "PARTICLE_SUBUVS")
        {
            if (vf == MaterialVertexFactory.Sprite)
            {
                return colIdx switch
                {
                    0 => "effectUV.x",
                    1 => "effectUV.y",
                    2 => "effectNextUV.x",
                    _ => "effectNextUV.y"
                };
            }
            return colIdx < 2 ? $"effectUV.{swz}" : $"effectUV1.{"xy"[colIdx - 2]}";
        }

        // Dynamic parameter semantics shared by Sprite and Ribbon VFs.
        if (sig.Name == "PARTICLE_DYNAMIC_PARAM")
        {
            return sig.Index switch
            {
                0 => MarkFlag(ref usesDynamic0, $"effectCustom.{swz}"),
                1 => MarkFlag(ref usesDynamic1, $"effectCustom1.{swz}"),
                2 => MarkFlag(ref usesDynamic2, $"effectCustom2.{swz}"),
                3 => MarkFlag(ref usesDynamic3, $"effectCustom3.{swz}"),
                _ => "0.0"
            };
        }

        if (vf is MaterialVertexFactory.Mesh or MaterialVertexFactory.Nanite)
        {
            if (sig.Name == "PARTICLE_WORLD_TO_LOCAL")
            {
                if (colIdx < 3)
                    return rowIdx == colIdx ? "1.0" : "0.0";
                return rowIdx is >= 0 and < 3 ? $"(-effectParticleCenter.{"xyz"[rowIdx]})" : "0.0";
            }
            if (sig.Name == "TEXCOORD" && sig.Index == 9 && colIdx < 3)
            {
                return colIdx switch
                {
                    0 => "(effectPosition.x * 100.0)",
                    1 => "(effectPosition.z * 100.0)",
                    _ => "(effectPosition.y * 100.0)"
                };
            }
            return (sig.Name, sig.Index) switch
            {
                ("TEXCOORD", 0) => $"effectMeshUV01.{swz}",
                ("TEXCOORD", 1) => $"effectMeshUV23.{swz}",
                ("TEXCOORD", 2) => $"effectMeshUV45.{swz}",
                ("TEXCOORD", 3) => $"effectMeshUV67.{swz}",
                ("COLOR", 0) => $"effectVertexColor.{swz}",
                ("COLOR", 1) => $"effectColor.{swz}",
                ("COLOR", 2) => MarkFlag(ref usesDynamic0, $"effectCustom.{swz}"),
                ("COLOR", 3) => MarkFlag(ref usesDynamic1, $"effectCustom1.{swz}"),
                ("COLOR", 4) => MarkFlag(ref usesDynamic2, $"effectCustom2.{swz}"),
                ("COLOR", 5) => MarkFlag(ref usesDynamic3, $"effectCustom3.{swz}"),
                ("PARTICLE_VELOCITY", 0) => $"effectMeshVelocity.{swz}",
                _ => "0.0"
            };
        }

        if (vf == MaterialVertexFactory.Ribbon)
        {
            return (sig.Name, sig.Index) switch
            {
                ("TEXCOORD", 2) => $"effectColor.{swz}",
                ("TEXCOORD", 3) => colIdx < 2 ? $"effectUV.{swz}" : $"effectUV1.{"xy"[colIdx - 2]}",
                _ => "0.0"
            };
        }

        // Default: FNiagaraSpriteVertexFactory
        return (sig.Name, sig.Index) switch
        {
            ("TEXCOORD", 0) => $"effectColor.{swz}",
            ("TEXCOORD", 1) => colIdx < 2 ? $"effectUV.{swz}" : $"effectUV1.{"xy"[colIdx - 2]}",
            ("PARTICLE_VELOCITY", 0) => $"effectSpriteVelocity.{swz}",
            _ => "0.0"
        };
    }

    private static void MapCBufferExtract(
        int cbReg,
        int row,
        int fieldIdx,
        string aggType,
        string evVar,
        double[][] matCb,
        int matCbReg,
        int viewCbReg,
        int distortionPassCbReg,
        int vfCbReg,
        string vfCbKind,
        IReadOnlyDictionary<int, int> matCollectionCbRegs,
        Func<int, string?>? resolveMaterialCollectionUniform,
        string materialName,
        string vertexFactoryName,
        string shaderTypeName,
        HashSet<string> invDeviceZVars,
        HashSet<string> svPosToWorldMatVars,
        ref bool usesViewUniform,
        ref bool usesProjectionMatrix,
        ref bool usesViewBasis,
        out string mappedExpr,
        out string mappedType,
        int preshaderRowOffset = 0)
    {
        bool ignoredWorldToClip = false;
        MapCBufferExtract(
            cbReg, row, fieldIdx, aggType, evVar,
            matCb, matCbReg, viewCbReg, -1, distortionPassCbReg, vfCbReg, vfCbKind,
            matCollectionCbRegs, resolveMaterialCollectionUniform, materialName, vertexFactoryName, shaderTypeName,
            invDeviceZVars, svPosToWorldMatVars,
            ref usesViewUniform, ref usesProjectionMatrix, ref usesViewBasis, ref ignoredWorldToClip,
            out mappedExpr, out mappedType, preshaderRowOffset);
    }

    private static void MapCBufferExtract(
        int cbReg,
        int row,
        int fieldIdx,
        string aggType,
        string evVar,
        double[][] matCb,
        int matCbReg,
        int viewCbReg,
        int primitiveCbReg,
        int distortionPassCbReg,
        int vfCbReg,
        string vfCbKind,
        IReadOnlyDictionary<int, int> matCollectionCbRegs,
        Func<int, string?>? resolveMaterialCollectionUniform,
        string materialName,
        string vertexFactoryName,
        string shaderTypeName,
        HashSet<string> invDeviceZVars,
        HashSet<string> svPosToWorldMatVars,
        ref bool usesViewUniform,
        ref bool usesProjectionMatrix,
        ref bool usesViewBasis,
        ref bool usesWorldToClip,
        out string mappedExpr,
        out string mappedType,
        int preshaderRowOffset = 0)
    {
        if (cbReg == matCbReg)
        {
            int pRow = row - preshaderRowOffset;
            double val = pRow >= 0 && pRow < matCb.Length ? matCb[pRow][fieldIdx] : 0d;
            mappedExpr = FormatFloat(val);
            mappedType = "float";
            return;
        }

        if (primitiveCbReg >= 0 && cbReg == primitiveCbReg)
        {
            // Primitive.ObjectWorldPositionHigh (row 23, tile = 0 in camera-relative space) & Low (row 24, cm offset).
            if (row == 23 && fieldIdx < 3)
            {
                mappedExpr = "0.0";
                mappedType = "float";
                return;
            }
            if (row == 24 && fieldIdx < 3)
            {
                mappedExpr = $"effectParticleCenter.{"xyz"[fieldIdx]}";
                mappedType = "float";
                return;
            }
        }

        if (matCollectionCbRegs.TryGetValue(cbReg, out int collIdx))
        {
            string? collUniform = resolveMaterialCollectionUniform?.Invoke(collIdx);
            if (string.IsNullOrWhiteSpace(collUniform))
            {
                throw new ConversionException(
                    $"Cooked material {materialName} ({vertexFactoryName}:{shaderTypeName}) reads MaterialCollection{collIdx}[{row}].{"xyzw"[fieldIdx]} " +
                    $"but the referenced MaterialParameterCollection asset is missing from the source library / catalog");
            }
            mappedExpr = $"{collUniform}.Vectors[{row}].{"xyzw"[fieldIdx]}";
            mappedType = "float";
            return;
        }

        if (cbReg == vfCbReg)
        {
            if ((vfCbKind == "Sprite" && row == 11 && fieldIdx is 0 or 2)
                || (vfCbKind == "Mesh" && row == 25 && fieldIdx == 2)
                || (vfCbKind == "Ribbon" && aggType.Contains(".i32", StringComparison.Ordinal)
                    && ((row == 6 && fieldIdx == 0) || (row == 5 && fieldIdx == 1))))
            {
                mappedExpr = "int(effectDynamicValid)";
                mappedType = "int";
                return;
            }
        }
        else if (vfCbReg < 0 && cbReg == 3 && row == 11 && fieldIdx is 0 or 2)
        {
            mappedExpr = "int(effectDynamicValid)";
            mappedType = "int";
            return;
        }

        if (cbReg == distortionPassCbReg && row == 12)
        {
            usesProjectionMatrix = true;
            usesViewUniform = true;
            mappedType = "float";
            mappedExpr = fieldIdx switch
            {
                0 => "ProjMat[0][0]",
                1 => "(ProjMat[1][1] / max(abs(ProjMat[0][0]), 1.0e-4))",
                // Normalize UE5 DistortionParams.zw to resolution-independent physical screen-space scale
                // (equivalent to 5.5% of 1080p reference height, aspect-matched for X/Y and valid for internal depth checks).
                2 => "(59.4 * (ProjMat[1][1] / max(abs(ProjMat[0][0]), 1.0e-4)))",
                _ => "59.4"
            };
            return;
        }

        if (cbReg == viewCbReg)
        {
            // View.TranslatedWorldToClip (rows 4..7; HLSL row r maps to GLSL column r of lfx_dx_w2c).
            if (row is >= 4 and <= 7)
            {
                usesWorldToClip = true;
                mappedExpr = $"lfx_dx_w2c[{row - 4}][{fieldIdx}]";
                mappedType = "float";
                return;
            }
            // View.TranslatedWorldToView (rows 12..14; column-major vectors for ViewNormal.x/y/z).
            if (row is >= 12 and <= 14 && fieldIdx < 3)
            {
                usesViewBasis = true;
                usesViewUniform = true;
                string axis = "xyz"[row - 12].ToString();
                mappedExpr = fieldIdx switch
                {
                    0 => $"lfx_dx_cam_r.{axis}",
                    1 => $"lfx_dx_cam_u.{axis}",
                    _ => $"lfx_dx_cam_f.{axis}"
                };
                mappedType = "float";
                return;
            }
            // View.ViewToClip[3][3] (ortho vs perspective check)
            if (row == 31 && fieldIdx == 3)
            {
                usesProjectionMatrix = true;
                mappedExpr = "ProjMat[3][3]";
                mappedType = "float";
                return;
            }
            // View.SVPositionToTranslatedWorld (rows 44..47)
            if (row is >= 44 and <= 47)
            {
                svPosToWorldMatVars.Add(evVar);
                mappedExpr = "0.0";
                mappedType = "float";
                return;
            }
            // View.InvDeviceZToWorldZTransform
            if (row == 78)
            {
                invDeviceZVars.Add(evVar);
                mappedExpr = "0.0";
                mappedType = "float";
                return;
            }
            // View.ScreenPositionScaleBias = (0.5, -0.5, 0.5, 0.5)
            if (row == 79)
            {
                mappedExpr = fieldIdx == 1 ? "-0.5" : "0.5";
                mappedType = "float";
                return;
            }
            // View.ViewSizeAndInvSize (149) and View.BufferSizeAndInvSize (152)
            if (row is 149 or 152)
            {
                usesViewUniform = true;
                mappedExpr = fieldIdx switch
                {
                    0 => "(1.0 / max(Geometry.w, 1.0e-6))",
                    1 => "(1.0 / max(CameraUp.w, 1.0e-6))",
                    2 => "Geometry.w",
                    _ => "CameraUp.w"
                };
                mappedType = "float";
                return;
            }
            // View.BufferBilinearUVMinMax. The host's scene copy spans the
            // viewport, with valid taps from the first to the last texel centre.
            if (row == 153)
            {
                usesViewUniform = true;
                mappedExpr = fieldIdx switch
                {
                    0 => "(0.5 * Geometry.w)",
                    1 => "(0.5 * CameraUp.w)",
                    2 => "(1.0 - 0.5 * Geometry.w)",
                    _ => "(1.0 - 0.5 * CameraUp.w)"
                };
                mappedType = "float";
                return;
            }
            // View.PreExposure (156.z) and View.OneOverPreExposure (156.w)
            if (row == 156 && fieldIdx is 2 or 3)
            {
                mappedExpr = fieldIdx == 2 ? "MaterialCamera.y" : "MaterialCamera.z";
                mappedType = "float";
                return;
            }
            // View.DiffuseOverrideParameter (157), View.SpecularOverrideParameter (158), View.NormalOverrideParameter (159):
            // UE5 neutral default is float4(0, 0, 0, 1) so Value * Override.w + Override.xyz preserves material outputs verbatim.
            if (row is 157 or 158 or 159)
            {
                mappedExpr = fieldIdx == 3 ? "1.0" : "0.0";
                mappedType = "float";
                return;
            }
            // View.RoughnessOverrideParameter (.xy = add 0.0, mul 1.0) and AmbientOcclusionOverrideParameter (.zw = add 0.0, mul 1.0).
            if (row == 160)
            {
                mappedExpr = fieldIdx is 1 or 3 ? "1.0" : "0.0";
                mappedType = "float";
                return;
            }
            // View.TwoSidedSign: UE5 FViewUniformShaderParameters row 162, component w (+1.0 for normal forward rendering).
            if (row == 162 && fieldIdx == 3)
            {
                mappedExpr = "1.0";
                mappedType = "float";
                return;
            }
            // View.GameTime
            if (row == 163 && fieldIdx == 2)
            {
                mappedExpr = "EffectClock.x";
                mappedType = "float";
                return;
            }
            // View.MaterialTextureMipBias (UE5 FViewUniformShaderParameters neutral default is 0.0)
            if (row == 164 && fieldIdx == 3)
            {
                mappedExpr = "0.0";
                mappedType = "float";
                return;
            }
            // View.StateFrameIndexMod8 (row 166, component z, integer)
            if (row == 166 && fieldIdx == 2)
            {
                mappedExpr = "(int(MaterialCamera.w) & 7)";
                mappedType = "int";
                return;
            }
        }

        mappedExpr = aggType.Contains(".i32") ? "0" : "0.0";
        mappedType = aggType.Contains(".i32") ? "int" : "float";
    }

    private static string MarkFlag(ref bool flag, string expr)
    {
        flag = true;
        return expr;
    }

    private static string RecordPixelDepth(string varName, HashSet<string> pixelDepthVars)
    {
        pixelDepthVars.Add(varName);
        return "lfx_pixel_depth()";
    }

    private static bool IsLiteralZero(string expression) =>
        Regex.IsMatch(expression.Trim(), @"^\(?\s*-?0(?:\.0*)?(?:[eE][+-]?0+)?\s*\)?$");

    private static bool TryTranslateAluOrDxOp(
        string line,
        Dictionary<string, string> ssaExpr,
        Dictionary<string, string> ssaType,
        HashSet<string> invDeviceZVars,
        Dictionary<string, string> sceneDepthLinearExpr,
        HashSet<string> pixelDepthVars,
        HashSet<string> svPosToWorldMatVars,
        Dictionary<string, int> homogeneousWorldDivComponents,
        ref bool usesCameraDistance,
        ref bool usesViewUniform,
        out string? outVar,
        out string? outType,
        out string? outExpr,
        out string? outOp,
        out string? opA,
        out string? opB)
    {
        outVar = outType = outExpr = outOp = opA = opB = null;

        // Standard binary float/int ops: %dst = fadd/fsub/fmul/fdiv/and/or/xor/add/sub/shl/lshr/ashr ...
        Match bin = BinaryOpRegex().Match(line);
        if (bin.Success)
        {
            outVar = bin.Groups[1].Value;
            string op = bin.Groups[2].Value;
            string ty = bin.Groups[3].Value;
            string a = bin.Groups[4].Value;
            string b = bin.Groups[5].Value;
            opA = a; opB = b; outOp = op;

            // Propagate SVPositionToTranslatedWorld matrix provenance strictly from cb0[44..47].
            if (op is "fmul" or "fadd" && (svPosToWorldMatVars.Contains(a) || svPosToWorldMatVars.Contains(b)))
                svPosToWorldMatVars.Add(outVar);
            if (op == "fdiv" && ty == "float" && svPosToWorldMatVars.Contains(a) && svPosToWorldMatVars.Contains(b))
            {
                int compIdx = homogeneousWorldDivComponents.TryGetValue(b, out int prev) ? prev : 0;
                if (compIdx < 3)
                {
                    homogeneousWorldDivComponents[b] = compIdx + 1;
                    usesCameraDistance = true;
                    outType = "float";
                    outExpr = compIdx switch
                    {
                        0 => "(effectPosition.x * 100.0)",
                        1 => "(effectPosition.z * 100.0)",
                        _ => "(effectPosition.y * 100.0)"
                    };
                    return true;
                }
            }

            // Detect UE linear SceneDepth - PixelDepth reconstruction (DepthFade and DistortionDepthBias).
            if (invDeviceZVars.Contains(a) || invDeviceZVars.Contains(b))
                invDeviceZVars.Add(outVar);

            string? depthA = sceneDepthLinearExpr.TryGetValue(a, out string? depthValA) ? depthValA : null;
            string? depthB = sceneDepthLinearExpr.TryGetValue(b, out string? depthValB) ? depthValB : null;
            if (depthA is not null && depthB is not null && op == "fadd" && (pixelDepthVars.Contains(a) || pixelDepthVars.Contains(b)))
            {
                outType = "float";
                outExpr = $"({depthA} - lfx_pixel_depth())";
                return true;
            }
            if (depthA is not null) sceneDepthLinearExpr[outVar] = depthA;
            else if (depthB is not null) sceneDepthLinearExpr[outVar] = depthB;

            if (op == "fsub" && invDeviceZVars.Contains(a) && pixelDepthVars.Contains(b))
                pixelDepthVars.Add(outVar);
            if (op == "fadd" && (pixelDepthVars.Contains(a) || pixelDepthVars.Contains(b)))
                pixelDepthVars.Add(outVar);

            if (ty == "float")
            {
                outType = "float";
                string ea = ResolveFloat(a, ssaExpr);
                string eb = ResolveFloat(b, ssaExpr);
                outExpr = op switch
                {
                    "fadd" => $"({ea} + {eb})",
                    "fsub" => $"({ea} - {eb})",
                    "fmul" => $"({ea} * {eb})",
                    "fdiv" => double.TryParse(eb, NumberStyles.Float, CultureInfo.InvariantCulture, out double divLit) && Math.Abs(divLit) >= 1.0e-30
                        ? $"({ea} / {eb})"
                        : $"({ea} / (({eb}) == 0.0 ? 1.0e-30 : ({eb})))",
                    "frem" => $"mod({ea}, {eb})",
                    _ => null
                };
                return outExpr is not null;
            }
            if (ty == "i32")
            {
                outType = "int";
                string ea = ResolveInt(a, ssaExpr);
                string eb = ResolveInt(b, ssaExpr);
                outExpr = op switch
                {
                    "and" => $"({ea} & {eb})",
                    "or" => $"({ea} | {eb})",
                    "xor" => $"({ea} ^ {eb})",
                    "add" => $"({ea} + {eb})",
                    "sub" => $"({ea} - {eb})",
                    "mul" => $"({ea} * {eb})",
                    "srem" => $"(({eb}) == 0 || (({ea}) == (-2147483647 - 1) && ({eb}) == -1) ? 0 : (({ea}) % ({eb})))",
                    "shl" => $"({ea} << {eb})",
                    "ashr" or "lshr" => $"({ea} >> {eb})",
                    _ => null
                };
                return outExpr is not null;
            }
            if (ty == "i1")
            {
                outType = "bool";
                string ea = ResolveBool(a, ssaExpr);
                string eb = ResolveBool(b, ssaExpr);
                outExpr = op switch
                {
                    "and" => $"({ea} && {eb})",
                    "or" => $"({ea} || {eb})",
                    "xor" => $"({ea} != {eb})",
                    _ => null
                };
                return outExpr is not null;
            }
            return false;
        }

        // fcmp / icmp
        Match cmp = CmpRegex().Match(line);
        if (cmp.Success)
        {
            outVar = cmp.Groups[1].Value;
            string kind = cmp.Groups[2].Value;
            string pred = cmp.Groups[3].Value;
            string ty = cmp.Groups[4].Value;
            string a = cmp.Groups[5].Value;
            string b = cmp.Groups[6].Value;
            outType = "bool";
            outOp = kind;
            string ea = ty == "float" ? ResolveFloat(a, ssaExpr) : ResolveInt(a, ssaExpr);
            string eb = ty == "float" ? ResolveFloat(b, ssaExpr) : ResolveInt(b, ssaExpr);
            string glOp = pred switch
            {
                "eq" or "oeq" or "ueq" => "==",
                "ne" or "one" or "une" => "!=",
                "olt" or "ult" or "slt" => "<",
                "ole" or "ule" or "sle" => "<=",
                "ogt" or "ugt" or "sgt" => ">",
                "oge" or "uge" or "sge" => ">=",
                _ => "=="
            };
            outExpr = $"({ea} {glOp} {eb})";
            return true;
        }

        // select i1 %c, T %t, T %f
        Match sel = SelectRegex().Match(line);
        if (sel.Success)
        {
            outVar = sel.Groups[1].Value;
            string cond = sel.Groups[2].Value;
            string ty = sel.Groups[3].Value;
            string tVal = sel.Groups[4].Value;
            string fVal = sel.Groups[5].Value;
            outOp = "select";
            if (invDeviceZVars.Contains(tVal) && pixelDepthVars.Contains(fVal))
            {
                pixelDepthVars.Add(outVar);
                outType = "float";
                outExpr = "lfx_pixel_depth()";
                return true;
            }
            string c = ResolveBool(cond, ssaExpr);
            if (ty == "float")
            {
                outType = "float";
                outExpr = $"({c} ? {ResolveFloat(tVal, ssaExpr)} : {ResolveFloat(fVal, ssaExpr)})";
                return true;
            }
            if (ty == "i32")
            {
                outType = "int";
                outExpr = $"({c} ? {ResolveInt(tVal, ssaExpr)} : {ResolveInt(fVal, ssaExpr)})";
                return true;
            }
            return false;
        }

        // Casts: uitofp / sitofp / fptoui / fptosi / zext / sext
        Match cast = CastRegex().Match(line);
        if (cast.Success)
        {
            outVar = cast.Groups[1].Value;
            string op = cast.Groups[2].Value;
            string srcType = cast.Groups[3].Value;
            string src = cast.Groups[4].Value;
            outOp = op;
            if (op is "uitofp" or "sitofp")
            {
                outType = "float";
                if (srcType == "i1" || (ssaType.TryGetValue(src, out string? st) && st == "bool"))
                {
                    string trueFloat = op == "sitofp" ? "-1.0" : "1.0";
                    outExpr = $"({ResolveBool(src, ssaExpr)} ? {trueFloat} : 0.0)";
                }
                else
                {
                    outExpr = $"float({ResolveInt(src, ssaExpr)})";
                }
                return true;
            }
            if (op is "fptoui" or "fptosi")
            {
                outType = "int";
                outExpr = $"int({ResolveFloat(src, ssaExpr)})";
                return true;
            }
            if (op is "zext" or "sext")
            {
                outType = "int";
                if (srcType == "i1" || ssaType.TryGetValue(src, out string? st) && st == "bool")
                {
                    string trueValue = op == "sext" ? "-1" : "1";
                    outExpr = $"({ResolveBool(src, ssaExpr)} ? {trueValue} : 0)";
                }
                else
                {
                    outExpr = ResolveInt(src, ssaExpr);
                }
                return true;
            }
            return false;
        }

        // dx.op.unary.f32
        Match un = DxUnaryRegex().Match(line);
        if (un.Success)
        {
            outVar = un.Groups[1].Value;
            int opcode = int.Parse(un.Groups[2].Value, CultureInfo.InvariantCulture);
            string a = un.Groups[3].Value;
            outType = "float";
            outOp = "unary_" + opcode;
            string ea = ResolveFloat(a, ssaExpr);
            outExpr = opcode switch
            {
                6 => $"abs({ea})",                 // FAbs
                7 => $"clamp({ea}, 0.0, 1.0)",     // Saturate
                12 => $"cos({ea})",                // Cos
                13 => $"sin({ea})",                // Sin
                14 => $"tan({ea})",                // Tan
                15 => $"acos(clamp({ea}, -1.0, 1.0))", // Acos
                16 => $"asin(clamp({ea}, -1.0, 1.0))", // Asin
                17 => $"atan({ea})",               // Atan
                21 => $"exp2({ea})",               // Exp (base-2)
                22 => $"fract({ea})",              // Frc
                23 => $"log2(max({ea}, 1.0e-30))", // Log (base-2)
                24 => $"sqrt(max({ea}, 0.0))",     // Sqrt
                25 => $"inversesqrt(max({ea}, 1.0e-30))", // Rsqrt
                26 => $"roundEven({ea})",          // Round_ne
                27 => $"floor({ea})",              // Round_ni
                28 => $"ceil({ea})",               // Round_pi
                29 => $"trunc({ea})",              // Round_z
                83 or 85 => $"dFdx({ea})",         // DerivCoarseX / DerivFineX
                84 or 86 => $"(-dFdy({ea}))",      // DerivCoarseY / DerivFineY (MC 26.2 GL & Vulkan dFdy both increase upward)
                _ => null
            };
            return outExpr is not null;
        }

        // dx.op.binary.f32
        Match db = DxBinaryRegex().Match(line);
        if (db.Success)
        {
            outVar = db.Groups[1].Value;
            int opcode = int.Parse(db.Groups[2].Value, CultureInfo.InvariantCulture);
            string a = db.Groups[3].Value;
            string b = db.Groups[4].Value;
            outType = "float";
            outOp = "binary_" + opcode;
            string ea = ResolveFloat(a, ssaExpr);
            string eb = ResolveFloat(b, ssaExpr);
            outExpr = opcode switch
            {
                35 => $"max({ea}, {eb})", // FMax
                36 => $"min({ea}, {eb})", // FMin
                _ => null
            };
            return outExpr is not null;
        }

        // dx.op.tertiary.f32 (FMad = 46)
        Match dt = DxTertiaryRegex().Match(line);
        if (dt.Success)
        {
            outVar = dt.Groups[1].Value;
            int opcode = int.Parse(dt.Groups[2].Value, CultureInfo.InvariantCulture);
            if (opcode == 46)
            {
                string fA = dt.Groups[3].Value, fB = dt.Groups[4].Value, fC = dt.Groups[5].Value;
                if (svPosToWorldMatVars.Contains(fA) || svPosToWorldMatVars.Contains(fB) || svPosToWorldMatVars.Contains(fC))
                    svPosToWorldMatVars.Add(outVar);
                outType = "float";
                outOp = "fmad";
                outExpr = $"({ResolveFloat(fA, ssaExpr)} * {ResolveFloat(fB, ssaExpr)} + {ResolveFloat(fC, ssaExpr)})";
                return true;
            }
            return false;
        }

        // dx.op.dot2.f32
        Match dot2 = DxDot2Regex().Match(line);
        if (dot2.Success)
        {
            outVar = dot2.Groups[1].Value;
            outType = "float";
            outOp = "dot2";
            outExpr = $"dot(vec2({ResolveFloat(dot2.Groups[2].Value, ssaExpr)}, {ResolveFloat(dot2.Groups[3].Value, ssaExpr)}), " +
                      $"vec2({ResolveFloat(dot2.Groups[4].Value, ssaExpr)}, {ResolveFloat(dot2.Groups[5].Value, ssaExpr)}))";
            return true;
        }

        // dx.op.dot3.f32
        Match dot3 = DxDot3Regex().Match(line);
        if (dot3.Success)
        {
            outVar = dot3.Groups[1].Value;
            outType = "float";
            outOp = "dot3";
            outExpr = $"dot(vec3({ResolveFloat(dot3.Groups[2].Value, ssaExpr)}, {ResolveFloat(dot3.Groups[3].Value, ssaExpr)}, {ResolveFloat(dot3.Groups[4].Value, ssaExpr)}), " +
                      $"vec3({ResolveFloat(dot3.Groups[5].Value, ssaExpr)}, {ResolveFloat(dot3.Groups[6].Value, ssaExpr)}, {ResolveFloat(dot3.Groups[7].Value, ssaExpr)}))";
            return true;
        }

        // dx.op.dot4.f32
        Match dot4 = DxDot4Regex().Match(line);
        if (dot4.Success)
        {
            outVar = dot4.Groups[1].Value;
            outType = "float";
            outOp = "dot4";
            outExpr = $"dot(vec4({ResolveFloat(dot4.Groups[2].Value, ssaExpr)}, {ResolveFloat(dot4.Groups[3].Value, ssaExpr)}, {ResolveFloat(dot4.Groups[4].Value, ssaExpr)}, {ResolveFloat(dot4.Groups[5].Value, ssaExpr)}), " +
                      $"vec4({ResolveFloat(dot4.Groups[6].Value, ssaExpr)}, {ResolveFloat(dot4.Groups[7].Value, ssaExpr)}, {ResolveFloat(dot4.Groups[8].Value, ssaExpr)}, {ResolveFloat(dot4.Groups[9].Value, ssaExpr)}))";
            return true;
        }

        return false;
    }

    private static double[][] EvaluatePreshaderCb(CookedMaterialSpec spec, CookedMaterialOverrides overrides)
    {
        var orderedParams = spec.NumericParameters.OrderBy(p => p.Index).ToList();
        var scalarDefaults = new Dictionary<string, List<double>>(StringComparer.OrdinalIgnoreCase);
        var vectorDefaults = new Dictionary<string, List<double[]>>(StringComparer.OrdinalIgnoreCase);
        var firstParamIndexByName = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        var knownScalarNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var knownVectorNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var p in orderedParams)
        {
            firstParamIndexByName.TryAdd(p.Name, p.Index);
            if (p.Type == "Scalar")
            {
                if (!scalarDefaults.TryGetValue(p.Name, out var sList))
                    scalarDefaults[p.Name] = sList = new List<double>();
                sList.Add(p.Values.Length > 0 ? p.Values[0] : 0d);
                knownScalarNames.Add(p.Name);
            }
            else
            {
                if (!vectorDefaults.TryGetValue(p.Name, out var list))
                    vectorDefaults[p.Name] = list = new List<double[]>();
                list.Add(p.Values);
                knownVectorNames.Add(p.Name);
            }
        }
        foreach (string ovName in overrides.Scalars.Keys)
            knownScalarNames.Add(ovName);
        foreach (string ovName in overrides.Vectors.Keys)
            knownVectorNames.Add(ovName);

        var scalarOccurrenceByName = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);

        double GetScalar(string name, bool advanceOccurrence = true, int? parameterIndex = null)
        {
            if (scalarDefaults.TryGetValue(name, out var list) && list.Count > 1)
            {
                int occ = scalarOccurrenceByName.TryGetValue(name, out int prev) ? prev : 0;
                if (advanceOccurrence)
                    scalarOccurrenceByName[name] = occ + 1;
                if (parameterIndex is int sourceIndex)
                {
                    if (overrides.Scalars.TryGetValue($"{name}@{sourceIndex}", out double stableIndexOv))
                        return stableIndexOv;
                    if (overrides.Scalars.TryGetValue($"{name}_{sourceIndex}", out stableIndexOv))
                        return stableIndexOv;
                    int occurrenceIndex = orderedParams
                        .Where(p => p.Type == "Scalar" && string.Equals(p.Name, name, StringComparison.OrdinalIgnoreCase))
                        .OrderBy(p => p.Index)
                        .Select((p, i) => (p, i))
                        .FirstOrDefault(x => x.p.Index == sourceIndex).i;
                    if (overrides.Scalars.TryGetValue($"{name}_{occurrenceIndex}", out double occurrenceOv))
                        return occurrenceOv;
                    var indexedDefault = orderedParams.FirstOrDefault(p => p.Index == sourceIndex && p.Type == "Scalar");
                    if (indexedDefault is not null)
                        return indexedDefault.Values.Length > 0 ? indexedDefault.Values[0] : 0d;
                }
                if (overrides.Scalars.TryGetValue($"{name}_{occ}", out double indexedOv))
                    return indexedOv;
                bool hasAnyIndexedOverride = Enumerable.Range(0, list.Count)
                    .Any(k => overrides.Scalars.ContainsKey($"{name}_{k}"));
                if (!hasAnyIndexedOverride && occ == 0 && overrides.Scalars.TryGetValue(name, out double baseOv))
                    return baseOv;
                return list[Math.Clamp(occ, 0, list.Count - 1)];
            }
            if (overrides.Scalars.TryGetValue(name, out double value)) return value;
            if (scalarDefaults.TryGetValue(name, out var single) && single.Count > 0) return single[0];
            return 0d;
        }

        double[] GetVector(string name, int occurrence = 0)
        {
            if (vectorDefaults.TryGetValue(name, out var list) && list.Count > 1)
            {
                // UE5 stores FName-numbered duplicate parameters (e.g. Param_0, Param_1, Param_2) with a shared base name.
                // Determine whether preshader occurrences run high-to-low (N-1..0) or low-to-high (0..N-1) from the default
                // ramp ordering so an un-overridden stop never steals a different stop's override or default.
                double firstLum = list[0][0] + list[0][1] + list[0][2];
                double nextLum = list[1][0] + list[1][1] + list[1][2];
                double lastLum = list[^1][0] + list[^1][1] + list[^1][2];
                bool descending = firstLum > lastLum + 1e-6 || firstLum > nextLum + 1e-6;
                int targetIdx = descending ? list.Count - 1 - occurrence : occurrence;
                if (targetIdx >= 0 && overrides.Vectors.TryGetValue($"{name}_{targetIdx}", out double[]? indexedOv))
                    return indexedOv;
                bool hasAnyIndexedOverride = Enumerable.Range(0, list.Count)
                    .Any(k => overrides.Vectors.ContainsKey($"{name}_{k}"));
                if (!hasAnyIndexedOverride && occurrence == 0 && overrides.Vectors.TryGetValue(name, out double[]? baseOv))
                    return baseOv;
                if (descending)
                {
                    var ascendingDefaults = list
                        .OrderBy(v => v[0] + v[1] + v[2])
                        .ThenBy(v => v[3])
                        .ToList();
                    return ascendingDefaults[Math.Clamp(targetIdx, 0, ascendingDefaults.Count - 1)];
                }
                return list[Math.Clamp(targetIdx, 0, list.Count - 1)];
            }
            if (overrides.Vectors.TryGetValue(name, out double[]? ov)) return ov;
            if (vectorDefaults.TryGetValue(name, out var single) && single.Count > 0)
                return single[0];
            return new[] { 0d, 0d, 0d, 0d };
        }

        int maxRow = Math.Max(spec.MaterialCbRowsExpected, 1);
        foreach (string key in spec.PreshaderCbMap.Keys)
        {
            Match m = RowKeyRegex().Match(key);
            if (m.Success) maxRow = Math.Max(maxRow, int.Parse(m.Groups[1].Value, CultureInfo.InvariantCulture) + 1);
        }
        double[][] rows = new double[maxRow][];
        for (int r = 0; r < maxRow; r++) rows[r] = new double[4];

        var orderedEntries = spec.PreshaderCbMap
            .Select(kv => (Key: kv.Key, Expr: kv.Value, Match: RowKeyRegex().Match(kv.Key)))
            .Where(x => x.Match.Success)
            .Select(x => (Key: x.Key, Row: int.Parse(x.Match.Groups[1].Value, CultureInfo.InvariantCulture),
                          Comp: "xyzw".IndexOf(x.Match.Groups[2].Value[0]),
                          Expr: x.Expr.Trim(),
                          ParameterIndex: spec.EffectivePreshaderParameterIndices.TryGetValue(x.Key, out int parameterIndex) ? parameterIndex : (int?)null))
            .OrderBy(x => x.Row).ThenBy(x => x.Comp)
            .ToList();

        // Precompute which parameter indices are referenced by each preshader entry (supports names with spaces/parens/colons).
        var referencedByEntry = new List<List<int>>(orderedEntries.Count);
        foreach (var entry in orderedEntries)
        {
            var indices = new List<int>();
            foreach (Match id in IdentifierRegex().Matches(entry.Expr))
            {
                if (firstParamIndexByName.TryGetValue(id.Value, out int pIdx) && !indices.Contains(pIdx))
                    indices.Add(pIdx);
            }
            foreach (var p in orderedParams)
            {
                if (string.IsNullOrEmpty(p.Name) || indices.Contains(p.Index)) continue;
                if (entry.Expr.Contains(p.Name, StringComparison.OrdinalIgnoreCase))
                {
                    bool hasSpecial = p.Name.Any(ch => !(char.IsAsciiLetterOrDigit(ch) || ch == '_'));
                    if (hasSpecial) indices.Add(p.Index);
                }
            }
            if (entry.ParameterIndex is int explicitIndex)
            {
                var explicitParam = orderedParams.FirstOrDefault(p => p.Index == explicitIndex && p.Type == "Scalar");
                if (explicitParam is null)
                    throw new InvalidDataException($"Preshader parameter index {explicitIndex} for {entry.Key} does not identify a scalar numeric parameter in {spec.Name}.");
                if (entry.Expr.Contains(explicitParam.Name, StringComparison.OrdinalIgnoreCase))
                {
                    indices.Clear();
                    indices.Add(explicitIndex);
                }
            }
            referencedByEntry.Add(indices);
        }

        var consumedParamIndices = new HashSet<int>();
        var vecRgbOccurrenceByName = new Dictionary<string, Dictionary<int, int>>(StringComparer.OrdinalIgnoreCase);
        var vecAlphaOccurrenceByName = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        int cursorParamIndex = -1;
        double lastScalarValue = 0d;
        double lastRoundVal = 1d;

        double ResolveElidedScalar(int entryIdx, bool allowLookaheadNextDirectScalar)
        {
            int nextNamedIdx = int.MaxValue;
            for (int j = entryIdx + 1; j < orderedEntries.Count; j++)
            {
                if (referencedByEntry[j].Count > 0)
                {
                    nextNamedIdx = referencedByEntry[j].Min();
                    break;
                }
            }
            var gapScalar = orderedParams.FirstOrDefault(p =>
                p.Type == "Scalar"
                && p.Index > cursorParamIndex
                && p.Index < nextNamedIdx
                && !consumedParamIndices.Contains(p.Index));
            if (gapScalar is not null)
            {
                consumedParamIndices.Add(gapScalar.Index);
                cursorParamIndex = gapScalar.Index;
                lastScalarValue = GetScalar(gapScalar.Name);
                return lastScalarValue;
            }
            if (allowLookaheadNextDirectScalar && entryIdx + 1 < orderedEntries.Count
                && referencedByEntry[entryIdx + 1].Count == 1)
            {
                int nextIdx = referencedByEntry[entryIdx + 1][0];
                var nextParam = orderedParams.FirstOrDefault(p => p.Index == nextIdx);
                if (nextParam is { Type: "Scalar" } && nextParam.Index > cursorParamIndex && !consumedParamIndices.Contains(nextParam.Index))
                {
                    lastScalarValue = GetScalar(nextParam.Name, advanceOccurrence: false);
                    return lastScalarValue;
                }
            }
            return lastScalarValue;
        }

        for (int idx = 0; idx < orderedEntries.Count; idx++)
        {
            var (row, comp, expr) = (orderedEntries[idx].Row, orderedEntries[idx].Comp, orderedEntries[idx].Expr);
            if (expr == "Round")
            {
                double raw = ResolveElidedScalar(idx, allowLookaheadNextDirectScalar: true);
                lastRoundVal = Math.Round(raw, MidpointRounding.ToEven);
                rows[row][comp] = lastRoundVal;
                continue;
            }
            if (expr == "rcp(Round)")
            {
                rows[row][comp] = Math.Abs(lastRoundVal) > 1e-12 ? 1d / lastRoundVal : 0d;
                continue;
            }
            if (expr == "abs(Sign)")
            {
                double raw = ResolveElidedScalar(idx, allowLookaheadNextDirectScalar: false);
                rows[row][comp] = raw == 0d ? 0d : 1d;
                continue;
            }
            if (expr == "Sign")
            {
                double raw = ResolveElidedScalar(idx, allowLookaheadNextDirectScalar: false);
                rows[row][comp] = Math.Sign(raw);
                continue;
            }
            if (expr is "Floor" or "Ceil" or "Trunc" or "Frac")
            {
                double raw = ResolveElidedScalar(idx, allowLookaheadNextDirectScalar: true);
                rows[row][comp] = expr switch
                {
                    "Floor" => Math.Floor(raw),
                    "Ceil" => Math.Ceiling(raw),
                    "Trunc" => Math.Truncate(raw),
                    _ => raw - Math.Floor(raw)
                };
                continue;
            }

            foreach (int pIdx in referencedByEntry[idx])
            {
                consumedParamIndices.Add(pIdx);
                if (pIdx > cursorParamIndex) cursorParamIndex = pIdx;
                var pObj = orderedParams.FirstOrDefault(p => p.Index == pIdx);
                if (pObj is { Type: "Scalar" })
                    lastScalarValue = GetScalar(pObj.Name, advanceOccurrence: false);
            }

            int? explicitScalarIndex = orderedEntries[idx].ParameterIndex;

            var entryVecCache = new Dictionary<string, double[]>(StringComparer.OrdinalIgnoreCase);
            var entryScalarCache = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
            double[] evalResult = EvaluatePreshaderValue(
                expr,
                knownScalarNames,
                knownVectorNames,
                scalarName =>
                {
                    if (!entryScalarCache.TryGetValue(scalarName, out double cached))
                        entryScalarCache[scalarName] = cached = GetScalar(
                            scalarName,
                            advanceOccurrence: true,
                            parameterIndex: explicitScalarIndex is int explicitIndex
                                && orderedParams.Any(p => p.Index == explicitIndex && p.Type == "Scalar"
                                    && string.Equals(p.Name, scalarName, StringComparison.OrdinalIgnoreCase))
                                ? explicitIndex
                                : null);
                    return cached;
                },
                vecName =>
                {
                    if (entryVecCache.TryGetValue(vecName, out double[]? cached))
                        return cached;
                    double[] resolved;
                    if (vectorDefaults.TryGetValue(vecName, out var list) && list.Count > 1)
                    {
                        if (expr.EndsWith(".w", StringComparison.Ordinal))
                        {
                            int aOcc = vecAlphaOccurrenceByName.TryGetValue(vecName, out int prev) ? prev : 0;
                            vecAlphaOccurrenceByName[vecName] = aOcc + 1;
                            resolved = GetVector(vecName, aOcc);
                        }
                        else
                        {
                            if (!vecRgbOccurrenceByName.TryGetValue(vecName, out var rowMap))
                                vecRgbOccurrenceByName[vecName] = rowMap = new Dictionary<int, int>();
                            if (!rowMap.TryGetValue(row, out int rOcc))
                                rowMap[row] = rOcc = rowMap.Count;
                            resolved = GetVector(vecName, rOcc);
                        }
                    }
                    else
                    {
                        resolved = GetVector(vecName, 0);
                    }
                    entryVecCache[vecName] = resolved;
                    return resolved;
                });
            rows[row][comp] = evalResult.Length > 0 ? evalResult[0] : 0d;
        }

        return rows;
    }

    private static double[] EvaluatePreshaderValue(
        string expr,
        HashSet<string> knownScalarNames,
        HashSet<string> knownVectorNames,
        Func<string, double> getScalar,
        Func<string, double[]> getVector)
    {
        expr = expr.Trim();
        if (expr.Length == 0) return new[] { 0d };

        if (double.TryParse(expr, NumberStyles.Float, CultureInfo.InvariantCulture, out double lit))
            return new[] { lit };

        // Exact parameter match FIRST (handles names with spaces/parens/colons/question marks such as `Mode(1:On;0:Off)` or `Contrast(0-1)`).
        if (knownScalarNames.Contains(expr))
            return new[] { getScalar(expr) };
        if (knownVectorNames.Contains(expr))
            return getVector(expr);

        // Outer matching parens: unwrap single expression `(a)` or evaluate tuple literal `(a, b, ...)`.
        if (expr.StartsWith('(') && expr.EndsWith(')') && AreOuterParensMatching(expr))
        {
            string inner = expr[1..^1].Trim();
            List<string> tupleArgs = SplitTopLevelArgs(inner);
            if (tupleArgs.Count > 1)
                return ConcatPreshaderArgs(tupleArgs, knownScalarNames, knownVectorNames, getScalar, getVector);
            return EvaluatePreshaderValue(inner, knownScalarNames, knownVectorNames, getScalar, getVector);
        }

        // Top-level binary operators by precedence: + / - first (left-to-right), then * / / (left-to-right).
        int addSubPos = FindRightmostTopLevelOperator(expr, '+', '-');
        if (addSubPos > 0)
        {
            char op = expr[addSubPos];
            double[] lhs = EvaluatePreshaderValue(expr[..addSubPos], knownScalarNames, knownVectorNames, getScalar, getVector);
            double[] rhs = EvaluatePreshaderValue(expr[(addSubPos + 1)..], knownScalarNames, knownVectorNames, getScalar, getVector);
            return ApplyBinaryOp(lhs, rhs, op);
        }
        int mulDivPos = FindRightmostTopLevelOperator(expr, '*', '/');
        if (mulDivPos > 0)
        {
            char op = expr[mulDivPos];
            double[] lhs = EvaluatePreshaderValue(expr[..mulDivPos], knownScalarNames, knownVectorNames, getScalar, getVector);
            double[] rhs = EvaluatePreshaderValue(expr[(mulDivPos + 1)..], knownScalarNames, knownVectorNames, getScalar, getVector);
            return ApplyBinaryOp(lhs, rhs, op);
        }

        // Unary +/- at top level (e.g. `-Param` or `-(a + b)`).
        if (expr[0] == '-' && expr.Length > 1)
        {
            double[] v = EvaluatePreshaderValue(expr[1..], knownScalarNames, knownVectorNames, getScalar, getVector);
            double[] neg = new double[v.Length];
            for (int i = 0; i < v.Length; i++) neg[i] = -v[i];
            return neg;
        }
        if (expr[0] == '+' && expr.Length > 1)
            return EvaluatePreshaderValue(expr[1..], knownScalarNames, knownVectorNames, getScalar, getVector);

        // Trailing swizzle `.x/.y/.z/.w/.xy/.xyz/.xyzw` (works on any expression: `(vec(Color_G.xyz, Color_G.w).xyz).x`, `vec(...).w`, `Param.xyz.xy.x`, etc.).
        if (TrySplitTrailingSwizzle(expr, out string swizzleBase, out string swizzle))
        {
            double[] baseVal = EvaluatePreshaderValue(swizzleBase, knownScalarNames, knownVectorNames, getScalar, getVector);
            double[] result = new double[swizzle.Length];
            for (int i = 0; i < swizzle.Length; i++)
            {
                int ci = "xyzw".IndexOf(swizzle[i]);
                result[i] = ci >= 0 && ci < baseVal.Length ? baseVal[ci] : (baseVal.Length == 1 ? baseVal[0] : 0d);
            }
            return result;
        }

        // Function calls: `vec(...)`, `rcp(...)`, `Max(...)`, `Min(...)`, `abs(...)`, `saturate(...)`, `cos(...)`, `sin(...)`, `floor(...)`, `ceil(...)`, etc.
        int openParen = expr.IndexOf('(');
        if (openParen > 0 && expr.EndsWith(')') && AreOuterParensMatching(expr[openParen..]))
        {
            string fn = expr[..openParen].Trim();
            string argBody = expr[(openParen + 1)..^1].Trim();
            List<string> args = SplitTopLevelArgs(argBody);

            if (string.Equals(fn, "vec", StringComparison.OrdinalIgnoreCase))
                return ConcatPreshaderArgs(args, knownScalarNames, knownVectorNames, getScalar, getVector);

            if (args.Count == 1)
            {
                double[] a = EvaluatePreshaderValue(args[0], knownScalarNames, knownVectorNames, getScalar, getVector);
                return fn.ToLowerInvariant() switch
                {
                    "rcp" => ApplyUnaryOp(a, x => Math.Abs(x) > 1e-12 ? 1d / x : 0d),
                    "abs" => ApplyUnaryOp(a, Math.Abs),
                    "saturate" => ApplyUnaryOp(a, x => Math.Clamp(x, 0d, 1d)),
                    "cos" => ApplyUnaryOp(a, Math.Cos),
                    "sin" => ApplyUnaryOp(a, Math.Sin),
                    "floor" => ApplyUnaryOp(a, Math.Floor),
                    "ceil" => ApplyUnaryOp(a, Math.Ceiling),
                    "round" => ApplyUnaryOp(a, x => Math.Round(x, MidpointRounding.ToEven)),
                    "trunc" => ApplyUnaryOp(a, Math.Truncate),
                    "frac" => ApplyUnaryOp(a, x => x - Math.Floor(x)),
                    "sign" => ApplyUnaryOp(a, x => Math.Sign(x)),
                    "sqrt" => ApplyUnaryOp(a, x => x > 0d ? Math.Sqrt(x) : 0d),
                    _ => new[] { getScalar(expr) }
                };
            }
            if (args.Count == 2)
            {
                double[] a = EvaluatePreshaderValue(args[0], knownScalarNames, knownVectorNames, getScalar, getVector);
                double[] b = EvaluatePreshaderValue(args[1], knownScalarNames, knownVectorNames, getScalar, getVector);
                return fn.ToLowerInvariant() switch
                {
                    "max" => ApplyBinaryFunc(a, b, Math.Max),
                    "min" => ApplyBinaryFunc(a, b, Math.Min),
                    "pow" => ApplyBinaryFunc(a, b, (x, y) => x > 0d ? Math.Pow(x, y) : 0d),
                    "fmod" => ApplyBinaryFunc(a, b, (x, y) => Math.Abs(y) > 1e-12 ? x % y : 0d),
                    _ => new[] { getScalar(expr) }
                };
            }
            if (args.Count == 3)
            {
                double[] a = EvaluatePreshaderValue(args[0], knownScalarNames, knownVectorNames, getScalar, getVector);
                double[] b = EvaluatePreshaderValue(args[1], knownScalarNames, knownVectorNames, getScalar, getVector);
                double[] c = EvaluatePreshaderValue(args[2], knownScalarNames, knownVectorNames, getScalar, getVector);
                return fn.ToLowerInvariant() switch
                {
                    "clamp" => ApplyTernaryFunc(a, b, c, Math.Clamp),
                    "lerp" => ApplyTernaryFunc(a, b, c, (x, y, t) => x + (y - x) * t),
                    _ => new[] { getScalar(expr) }
                };
            }
        }

        // Plain identifier fallback (scalar or vector).
        return new[] { getScalar(expr) };
    }

    private static double[] ConcatPreshaderArgs(
        List<string> args,
        HashSet<string> knownScalarNames,
        HashSet<string> knownVectorNames,
        Func<string, double> getScalar,
        Func<string, double[]> getVector)
    {
        var list = new List<double>(4);
        foreach (string arg in args)
            list.AddRange(EvaluatePreshaderValue(arg, knownScalarNames, knownVectorNames, getScalar, getVector));
        return list.Count > 0 ? list.ToArray() : new[] { 0d };
    }

    private static double[] ApplyUnaryOp(double[] a, Func<double, double> fn)
    {
        double[] res = new double[a.Length];
        for (int i = 0; i < a.Length; i++) res[i] = fn(a[i]);
        return res;
    }

    private static double[] ApplyBinaryOp(double[] lhs, double[] rhs, char op) => op switch
    {
        '+' => ApplyBinaryFunc(lhs, rhs, (a, b) => a + b),
        '-' => ApplyBinaryFunc(lhs, rhs, (a, b) => a - b),
        '*' => ApplyBinaryFunc(lhs, rhs, (a, b) => a * b),
        '/' => ApplyBinaryFunc(lhs, rhs, (a, b) => Math.Abs(b) > 1e-12 ? a / b : 0d),
        _ => new[] { 0d }
    };

    private static double[] ApplyBinaryFunc(double[] a, double[] b, Func<double, double, double> fn)
    {
        int n = Math.Max(a.Length, b.Length);
        double[] res = new double[n];
        for (int i = 0; i < n; i++)
        {
            double va = i < a.Length ? a[i] : (a.Length == 1 ? a[0] : 0d);
            double vb = i < b.Length ? b[i] : (b.Length == 1 ? b[0] : 0d);
            res[i] = fn(va, vb);
        }
        return res;
    }

    private static double[] ApplyTernaryFunc(double[] a, double[] b, double[] c, Func<double, double, double, double> fn)
    {
        int n = Math.Max(a.Length, Math.Max(b.Length, c.Length));
        double[] res = new double[n];
        for (int i = 0; i < n; i++)
        {
            double va = i < a.Length ? a[i] : (a.Length == 1 ? a[0] : 0d);
            double vb = i < b.Length ? b[i] : (b.Length == 1 ? b[0] : 0d);
            double vc = i < c.Length ? c[i] : (c.Length == 1 ? c[0] : 0d);
            res[i] = fn(va, vb, vc);
        }
        return res;
    }

    private static bool TrySplitTrailingSwizzle(string expr, out string baseExpr, out string swizzle)
    {
        baseExpr = "";
        swizzle = "";
        int depth = 0;
        int dotPos = -1;
        for (int i = expr.Length - 1; i >= 0; i--)
        {
            char c = expr[i];
            if (c == ')') depth++;
            else if (c == '(') depth--;
            else if (c == '.' && depth == 0)
            {
                dotPos = i;
                break;
            }
        }
        if (dotPos <= 0 || dotPos >= expr.Length - 1) return false;
        string tail = expr[(dotPos + 1)..];
        if (tail.Length is < 1 or > 4) return false;
        foreach (char ch in tail)
        {
            if (ch is not ('x' or 'y' or 'z' or 'w')) return false;
        }
        baseExpr = expr[..dotPos].Trim();
        if (baseExpr.Length == 0) return false;
        swizzle = tail;
        return true;
    }

    private static List<string> SplitTopLevelArgs(string s)
    {
        var result = new List<string>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.Length; i++)
        {
            if (s[i] == '(') depth++;
            else if (s[i] == ')') depth--;
            else if (s[i] == ',' && depth == 0)
            {
                result.Add(s[start..i].Trim());
                start = i + 1;
            }
        }
        result.Add(s[start..].Trim());
        return result;
    }

    private static int FindRightmostTopLevelOperator(string s, char opA, char opB)
    {
        int depth = 0;
        for (int i = s.Length - 1; i >= 1; i--)
        {
            if (s[i] == ')') depth++;
            else if (s[i] == '(') depth--;
            else if (depth == 0 && (s[i] == opA || s[i] == opB))
            {
                if ((s[i] is '+' or '-') && (s[i - 1] is 'e' or 'E')) continue;
                int prev = i - 1;
                while (prev >= 0 && char.IsWhiteSpace(s[prev])) prev--;
                if (prev < 0 || s[prev] is '+' or '-' or '*' or '/' or '(' or ',') continue;
                return i;
            }
        }
        return -1;
    }

    private static bool AreOuterParensMatching(string s)
    {
        int depth = 0;
        for (int i = 0; i < s.Length; i++)
        {
            if (s[i] == '(') depth++;
            else if (s[i] == ')') depth--;
            if (depth == 0 && i < s.Length - 1) return false;
        }
        return depth == 0;
    }

    private static bool ShouldEmitTemp(string expr) => expr.Length > 28;
    private static string GlVar(string ssa) => "lfx_dx_" + ssa.TrimStart('%');

    private static string ResolveFloat(string token, Dictionary<string, string> ssaExpr)
    {
        token = token.Trim();
        if (token.StartsWith('%'))
            return ssaExpr.TryGetValue(token, out string? v) ? v : "0.0";
        if (token == "undef") return "0.0";
        if (token.StartsWith("0x", StringComparison.OrdinalIgnoreCase))
        {
            ulong bits = Convert.ToUInt64(token[2..], 16);
            double d = BitConverter.Int64BitsToDouble(unchecked((long)bits));
            return FormatFloat(d);
        }
        if (double.TryParse(token, NumberStyles.Float, CultureInfo.InvariantCulture, out double val))
            return FormatFloat(val);
        return "0.0";
    }

    private static string ResolveInt(string token, Dictionary<string, string> ssaExpr)
    {
        token = token.Trim();
        if (token.StartsWith('%'))
            return ssaExpr.TryGetValue(token, out string? v) ? v : "0";
        if (int.TryParse(token, NumberStyles.Integer, CultureInfo.InvariantCulture, out int val))
            return val.ToString(CultureInfo.InvariantCulture);
        return "0";
    }

    private static string ResolveBool(string token, Dictionary<string, string> ssaExpr)
    {
        token = token.Trim();
        if (token.StartsWith('%'))
            return ssaExpr.TryGetValue(token, out string? v) ? v : "false";
        return token is "true" or "1" ? "true" : "false";
    }

    private static string FormatFloat(double value)
    {
        if (!double.IsFinite(value)) return "0.0";
        if (value == 0d) return "0.0";
        string text = ((float)value).ToString("G9", CultureInfo.InvariantCulture);
        if (!text.Contains('.') && !text.Contains('E') && !text.Contains('e')) text += ".0";
        return text;
    }

    private static string? ResolveCookedTexturePath(
        string slotName,
        int texIndex,
        CookedMaterialOverrides overrides,
        Func<string, int, string?> fallbackTextureResolver)
    {
        if (!string.IsNullOrWhiteSpace(slotName) && !string.Equals(slotName, "None", StringComparison.OrdinalIgnoreCase)
            && overrides.Textures.TryGetValue(slotName, out string? ov))
        {
            return ov;
        }
        return fallbackTextureResolver(slotName, texIndex);
    }

    private static bool IsCubeResourceDescription(string resDesc) =>
        resDesc.StartsWith("TextureCube<", StringComparison.Ordinal);

    private static HashSet<int> CollectCubeSrvRegisters(string[] lines, int mainEnd, CookedMaterialShaderEntry ps)
    {
        var cubeRegs = new HashSet<int>();
        for (int i = mainEnd + 1; i < lines.Length; i++)
        {
            Match m = DxilCubeSrvMetaRegex().Match(lines[i]);
            if (m.Success)
                cubeRegs.Add(int.Parse(m.Groups[1].Value, CultureInfo.InvariantCulture));
        }
        foreach (JObject r in ps.Resources.OfType<JObject>())
        {
            string dim = r.Value<string>("dim") ?? "";
            if (string.Equals(dim, "cube", StringComparison.OrdinalIgnoreCase)
                && TryParseTextureRegisterKey(r.Value<string>("bind") ?? "", out int reg))
            {
                cubeRegs.Add(reg);
            }
        }
        return cubeRegs;
    }

    private static Dictionary<int, CookedMaterialTextureSlot> BuildExplicitTextureSlotMap(
        CookedMaterialShaderEntry ps,
        IReadOnlyList<CookedMaterialTextureSlot> orderedSlots,
        string expectedDim = "2d")
    {
        var explicitSlotByReg = new Dictionary<int, CookedMaterialTextureSlot>();
        if (orderedSlots.Count == 0) return explicitSlotByReg;

        bool isCube = string.Equals(expectedDim, "cube", StringComparison.OrdinalIgnoreCase);
        string expectedPrefix = isCube ? "Material_TextureCube_" : "Material_Texture2D_";
        string otherPrefix = isCube ? "Material_Texture2D_" : "Material_TextureCube_";

        var slotByIndex = new Dictionary<int, CookedMaterialTextureSlot>();
        var slotByExactName = new Dictionary<string, CookedMaterialTextureSlot>(StringComparer.Ordinal);
        var slotByNameIgnoreCase = new Dictionary<string, CookedMaterialTextureSlot>(StringComparer.OrdinalIgnoreCase);
        foreach (CookedMaterialTextureSlot slot in orderedSlots)
        {
            slotByIndex.TryAdd(slot.Slot, slot);
            if (!string.IsNullOrWhiteSpace(slot.Name)
                && !string.Equals(slot.Name, "None", StringComparison.OrdinalIgnoreCase))
            {
                slotByExactName.TryAdd(slot.Name, slot);
                slotByNameIgnoreCase.TryAdd(slot.Name, slot);
            }
        }

        // (a) Explicit binding_info mappings: texture_register_slots / srv_to_material_slot.
        foreach (string mapKey in new[] { "texture_register_slots", "srv_to_material_slot" })
        {
            if (ps.BindingInfo?[mapKey] is not JObject regMap) continue;
            foreach (JProperty prop in regMap.Properties())
            {
                if (!TryParseTextureRegisterKey(prop.Name, out int reg)) continue;
                if (prop.Value.Type == JTokenType.String
                    && (prop.Value.Value<string>() ?? "").Trim().StartsWith(otherPrefix, StringComparison.Ordinal))
                    continue;
                CookedMaterialTextureSlot? matched = ResolveExplicitTextureSlotToken(
                    prop.Value, slotByIndex, slotByExactName, slotByNameIgnoreCase, expectedPrefix);
                if (matched is not null)
                    explicitSlotByReg.TryAdd(reg, matched);
            }
        }

        // (b) Explicit resource names on ps.Resources (Material_Texture2D_<slot> / Material_TextureCube_<slot> or exact Name).
        foreach (JObject r in ps.Resources.OfType<JObject>())
        {
            string resType = r.Value<string>("type") ?? "";
            if (!string.IsNullOrEmpty(resType)
                && !string.Equals(resType, "texture", StringComparison.OrdinalIgnoreCase)
                && !string.Equals(resType, "srv", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }
            string dim = r.Value<string>("dim") ?? "";
            if (!string.IsNullOrEmpty(dim) && !string.Equals(dim, expectedDim, StringComparison.OrdinalIgnoreCase))
                continue;

            string bind = r.Value<string>("bind") ?? "";
            if (!TryParseTextureRegisterKey(bind, out int reg)) continue;

            string resName = (r.Value<string>("name") ?? "").Trim();
            if (resName.Length == 0 || resName.StartsWith(otherPrefix, StringComparison.Ordinal)) continue;

            CookedMaterialTextureSlot? matched = null;
            if (TryParseMaterialTextureSlot(resName, expectedPrefix, out int matSlot))
                slotByIndex.TryGetValue(matSlot, out matched);
            else if (slotByExactName.TryGetValue(resName, out var exactSlot))
                matched = exactSlot;

            if (matched is not null)
                explicitSlotByReg.TryAdd(reg, matched);
        }

        return explicitSlotByReg;
    }

    private static CookedMaterialTextureSlot? ResolveExplicitTextureSlotToken(
        JToken value,
        IReadOnlyDictionary<int, CookedMaterialTextureSlot> slotByIndex,
        IReadOnlyDictionary<string, CookedMaterialTextureSlot> slotByExactName,
        IReadOnlyDictionary<string, CookedMaterialTextureSlot> slotByNameIgnoreCase,
        string expectedPrefix)
    {
        if (value.Type == JTokenType.Integer)
            return slotByIndex.TryGetValue(value.Value<int>(), out var byIdx) ? byIdx : null;

        if (value.Type == JTokenType.String)
        {
            string text = (value.Value<string>() ?? "").Trim();
            if (text.Length == 0) return null;
            if (slotByExactName.TryGetValue(text, out var exact)) return exact;
            if (slotByNameIgnoreCase.TryGetValue(text, out var ci)) return ci;
            if (TryParseMaterialTextureSlot(text, expectedPrefix, out int matSlot) && slotByIndex.TryGetValue(matSlot, out var byMat))
                return byMat;
            if (int.TryParse(text, NumberStyles.Integer, CultureInfo.InvariantCulture, out int parsedIdx)
                && slotByIndex.TryGetValue(parsedIdx, out var byStrIdx))
                return byStrIdx;
        }
        return null;
    }

    private static bool TryParseTextureRegisterKey(string key, out int reg)
    {
        reg = -1;
        ReadOnlySpan<char> span = key.AsSpan().Trim();
        if (span.IsEmpty) return false;
        if (span[0] is 't' or 'T')
            span = span[1..];
        return !span.IsEmpty
            && int.TryParse(span, NumberStyles.None, CultureInfo.InvariantCulture, out reg);
    }

    private static bool TryParseMaterialTextureSlot(string name, string prefix, out int slot)
    {
        slot = -1;
        if (!name.StartsWith(prefix, StringComparison.Ordinal)) return false;
        return int.TryParse(name.AsSpan(prefix.Length), NumberStyles.None, CultureInfo.InvariantCulture, out slot);
    }

    private static int ParseRegIndex(string reg)
    {
        Match m = TrailingDigitsRegex().Match(reg);
        return m.Success ? int.Parse(m.Value, CultureInfo.InvariantCulture) : 0;
    }

    private static void CollectVars(string expr, HashSet<string> target)
    {
        foreach (Match m in GlVarRegex().Matches(expr))
            target.Add(m.Value);
    }

    private static bool TryParseCreateHandle(string s, out string varName, out ResourceBind bind)
    {
        varName = ""; bind = default;
        Match m = CreateHandleRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        if (m.Groups[2].Value == "zeroinitializer")
        {
            bind = new ResourceBind(0, 0, 0);
            return true;
        }
        bind = new ResourceBind(
            int.Parse(m.Groups[5].Value, CultureInfo.InvariantCulture),
            int.Parse(m.Groups[3].Value, CultureInfo.InvariantCulture),
            int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture));
        return true;
    }

    private static bool TryParseAnnotateHandle(string s, out string varName, out string srcHandle, out string resDesc)
    {
        varName = srcHandle = resDesc = "";
        Match m = AnnotateHandleRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        srcHandle = m.Groups[2].Value;
        resDesc = m.Groups[3].Value;
        return true;
    }

    private static bool TryParseCBufferLoad(string s, out string varName, out string handle, out int row, out string ty)
    {
        varName = handle = ty = ""; row = 0;
        Match m = CBufferLoadRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        ty = m.Groups[2].Value;
        handle = m.Groups[3].Value;
        row = int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture);
        return true;
    }

    private static bool TryParseLoadInput(string s, out string varName, out int sigId, out int colIdx, out bool isIntInput)
        => TryParseLoadInput(s, out varName, out sigId, out _, out colIdx, out isIntInput);

    private static bool TryParseLoadInput(string s, out string varName, out int sigId, out int rowIdx, out int colIdx, out bool isIntInput)
    {
        varName = ""; sigId = rowIdx = colIdx = 0; isIntInput = false;
        Match m = LoadInputRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        isIntInput = m.Groups[2].Value.StartsWith("i", StringComparison.Ordinal);
        sigId = int.Parse(m.Groups[3].Value, CultureInfo.InvariantCulture);
        rowIdx = int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture);
        colIdx = int.Parse(m.Groups[5].Value, CultureInfo.InvariantCulture);
        return true;
    }

    private static bool TryParseExtractValue(string s, out string varName, out string aggType, out string aggVar, out int idx)
    {
        varName = aggType = aggVar = ""; idx = 0;
        Match m = ExtractValueRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        aggType = m.Groups[2].Value;
        aggVar = m.Groups[3].Value;
        idx = int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture);
        return true;
    }

    private enum DxilSampleKind { Implicit, Bias, Level, Grad }

    private static string VolumeAtlasSample(JObject atlas, string name, string sampler,
        string u, string v, string w, DxilSampleKind kind)
    {
        int width = atlas.Value<int>("width"), height = atlas.Value<int>("height");
        int depth = atlas.Value<int>("depth"), columns = atlas.Value<int>("columns");
        if (kind != DxilSampleKind.Implicit || width < 1 || height < 1 || depth < 1 || columns < 1
            || depth % columns != 0 || atlas.Value<int>("mips") != 1 || atlas.Value<string>("address") != "wrap")
            throw new ConversionException($"Unsupported cooked volume atlas for {sampler}");
        // Wrap the eight voxel addresses before flattening them. A plain filtered 2-D sample
        // would cross unrelated slices at the external edges of every tile.
        string size = $"ivec3({width}, {height}, {depth})";
        string Corner(string x, string y, string z) =>
            $"texelFetch({sampler}, ivec2({name}_{x}.x + ({name}_{z}.z % {columns}) * {width}, " +
            $"{name}_{y}.y + ({name}_{z}.z / {columns}) * {height}), 0)";
        string Row(string y, string z) => $"mix({Corner("lo", y, z)}, {Corner("hi", y, z)}, {name}_f.x)";
        string Plane(string z) => $"mix({Row("lo", z)}, {Row("hi", z)}, {name}_f.y)";
        return $"vec3 {name}_p = fract(vec3({u}, {v}, {w})) * vec3({size}) - vec3(0.5);\n" +
               $"vec3 {name}_f = fract({name}_p);\n" +
               $"ivec3 {name}_lo = (ivec3(floor({name}_p)) + {size}) % {size};\n" +
               $"ivec3 {name}_hi = ({name}_lo + ivec3(1)) % {size};\n" +
               $"vec4 {name} = mix({Plane("lo")}, {Plane("hi")}, {name}_f.z);";
    }

    private static string FormatMaterialTextureSample(
        string samplerName,
        string u,
        string v,
        DxilSampleKind sampleKind,
        string? lodOrBiasArg,
        (string Ddx0, string Ddx1, string Ddx2, string Ddy0, string Ddy1, string Ddy2)? gradArgs,
        Dictionary<string, string> ssaExpr,
        string? w = null,
        bool isCube = false)
    {
        string coord = isCube ? $"vec3({u}, {v}, {w ?? "0.0"})" : $"vec2({u}, {v})";
        switch (sampleKind)
        {
            case DxilSampleKind.Level:
            {
                string lod = lodOrBiasArg is not null ? ResolveFloat(lodOrBiasArg, ssaExpr) : "0.0";
                return $"textureLod({samplerName}, {coord}, {lod})";
            }
            case DxilSampleKind.Bias:
            {
                string bias = lodOrBiasArg is not null ? ResolveFloat(lodOrBiasArg, ssaExpr) : "0.0";
                return bias == "0.0"
                    ? $"texture({samplerName}, {coord})"
                    : $"texture({samplerName}, {coord}, {bias})";
            }
            case DxilSampleKind.Grad when gradArgs is { } g:
            {
                string ddx0 = ResolveFloat(g.Ddx0, ssaExpr);
                string ddx1 = ResolveFloat(g.Ddx1, ssaExpr);
                string ddy0 = ResolveFloat(g.Ddy0, ssaExpr);
                string ddy1 = ResolveFloat(g.Ddy1, ssaExpr);
                if (isCube)
                {
                    string ddx2 = ResolveFloat(g.Ddx2, ssaExpr);
                    string ddy2 = ResolveFloat(g.Ddy2, ssaExpr);
                    return $"textureGrad({samplerName}, {coord}, vec3({ddx0}, {ddx1}, {ddx2}), vec3({ddy0}, {ddy1}, {ddy2}))";
                }
                return $"textureGrad({samplerName}, {coord}, vec2({ddx0}, {ddx1}), vec2({ddy0}, {ddy1}))";
            }
            default:
                return $"texture({samplerName}, {coord})";
        }
    }

    private static bool TryParseSampleAny(string s, out string varName, out string texH, out string sampH,
        out string uArg, out string vArg, out string wArg, out string? lodOrBiasArg, out DxilSampleKind sampleKind,
        out (string Ddx0, string Ddx1, string Ddx2, string Ddy0, string Ddy1, string Ddy2)? gradArgs)
    {
        varName = texH = sampH = uArg = vArg = wArg = "";
        lodOrBiasArg = null;
        sampleKind = DxilSampleKind.Implicit;
        gradArgs = null;

        Match ml = SampleLevelRegex().Match(s);
        if (ml.Success)
        {
            varName = ml.Groups[1].Value;
            texH = ml.Groups[2].Value;
            sampH = ml.Groups[3].Value;
            uArg = ml.Groups[4].Value;
            vArg = ml.Groups[5].Value;
            wArg = ml.Groups[6].Value;
            lodOrBiasArg = ml.Groups[7].Value;
            sampleKind = DxilSampleKind.Level;
            return true;
        }
        Match mbi = SampleBiasRegex().Match(s);
        if (mbi.Success)
        {
            varName = mbi.Groups[1].Value;
            texH = mbi.Groups[2].Value;
            sampH = mbi.Groups[3].Value;
            uArg = mbi.Groups[4].Value;
            vArg = mbi.Groups[5].Value;
            wArg = mbi.Groups[6].Value;
            lodOrBiasArg = mbi.Groups[7].Value;
            sampleKind = DxilSampleKind.Bias;
            return true;
        }
        Match mg = SampleGradRegex().Match(s);
        if (mg.Success)
        {
            varName = mg.Groups[1].Value;
            texH = mg.Groups[2].Value;
            sampH = mg.Groups[3].Value;
            uArg = mg.Groups[4].Value;
            vArg = mg.Groups[5].Value;
            wArg = mg.Groups[6].Value;
            gradArgs = (mg.Groups[7].Value, mg.Groups[8].Value, mg.Groups[9].Value, mg.Groups[10].Value, mg.Groups[11].Value, mg.Groups[12].Value);
            sampleKind = DxilSampleKind.Grad;
            return true;
        }
        Match mb = SampleBiasOrSampleRegex().Match(s);
        if (mb.Success)
        {
            varName = mb.Groups[1].Value;
            texH = mb.Groups[2].Value;
            sampH = mb.Groups[3].Value;
            uArg = mb.Groups[4].Value;
            vArg = mb.Groups[5].Value;
            wArg = mb.Groups[6].Value;
            sampleKind = DxilSampleKind.Implicit;
            return true;
        }
        return false;
    }

    private static bool TryParseRawBufferLoad(string s, out string varName)
    {
        varName = "";
        Match m = RawBufferLoadRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        return true;
    }

    private static bool TryParseTextureLoad(string s, out string varName)
    {
        varName = "";
        Match m = TextureLoadRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        return true;
    }

    private static bool TryParseDiscard(string s, out string cond)
    {
        cond = "";
        Match m = DiscardRegex().Match(s);
        if (!m.Success) return false;
        cond = m.Groups[1].Value;
        return true;
    }

    private static MaterialTextureSamplerSource ParseCookedSamplerSource(string? raw)
    {
        string mode = (raw ?? "SSM_FromTextureAsset").Split("::").Last().Trim();
        return mode switch
        {
            "SSM_Wrap_WorldGroupSettings" or "1" => MaterialTextureSamplerSource.WorldWrap,
            "SSM_Clamp_WorldGroupSettings" or "2" => MaterialTextureSamplerSource.WorldClamp,
            "SSM_TerrainWeightmapGroupSettings" or "3" => MaterialTextureSamplerSource.TerrainWeightmap,
            _ => MaterialTextureSamplerSource.Asset
        };
    }

    [GeneratedRegex(@"^!\d+\s*=\s*!\{i32\s+\d+,\s*%([^\s\*]+)\*\s+undef,\s*!"""",\s*i32\s+0,\s*i32\s+(\d+),\s*i32\s+1,\s*i32\s+\d+,\s*null\}")]
    private static partial Regex DxilCbMetaRegex();
    [GeneratedRegex(@"^!\d+\s*=\s*!\{i32\s+\d+,\s*%""class\.TextureCube<[^""]*""\*\s+undef,\s*!""[^""]*"",\s*i32\s+0,\s*i32\s+(\d+),\s*i32\s+1,\s*i32\s+5,")]
    private static partial Regex DxilCubeSrvMetaRegex();
    [GeneratedRegex(@"^br\s+i1\s+(%\d+),\s*label\s+%(\d+),\s*label\s+%(\d+)")]
    private static partial Regex CondBranchRegex();
    [GeneratedRegex(@"^br\s+label\s+%(\d+)")]
    private static partial Regex UncondBranchRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*phi\s+float\s+(.+)$")]
    private static partial Regex PhiFloatRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*phi\s+(float|i32)\s+(.+)$")]
    private static partial Regex PhiScalarRegex();
    [GeneratedRegex(@"\[\s*([^,\]]+),\s*%[^\]]+\]")]
    private static partial Regex PhiIncomingRegex();
    [GeneratedRegex(@"^call\s+void\s+@dx\.op\.storeOutput\.f32\(i32\s+5,\s*i32\s+0,\s*i32\s+0,\s*i8\s+(\d+),\s*float\s+([^)]+)\)")]
    private static partial Regex StoreOutputRegex();
    [GeneratedRegex(@"^call\s+void\s+@dx\.op\.storeOutput\.f32\(i32\s+5,\s*i32\s+3,\s*i32\s+0,\s*i8\s+(\d+),\s*float\s+([^)]+)\)")]
    private static partial Regex StoreOutputTarget3Regex();
    [GeneratedRegex(@"^row(\d+)\.([xyzw])$")]
    private static partial Regex RowKeyRegex();
    [GeneratedRegex(@"\b[A-Za-z_][A-Za-z0-9_]*\b")]
    private static partial Regex IdentifierRegex();
    [GeneratedRegex(@"\d+$")]
    private static partial Regex TrailingDigitsRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(.+)$")]
    private static partial Regex SsaDefRegex();
    [GeneratedRegex(@"\[\s*([^,\]]+),\s*(%\d+)\s*\]")]
    private static partial Regex PhiIncomingWithPredRegex();
    [GeneratedRegex(@"^!dx\.entryPoints\s*=\s*!\{!(\d+)\}")]
    private static partial Regex DxilEntryPointsRegex();
    [GeneratedRegex(@"^!(\d+)\s*=\s*!\{(.*)\}$")]
    private static partial Regex DxilMetaNodeRegex();
    [GeneratedRegex(@"!(\d+)")]
    private static partial Regex DxilMetaRefRegex();
    [GeneratedRegex(@"^i32\s+(\d+),\s*!""([^""]+)"",\s*i8\s+\d+,\s*i8\s+\d+,\s*!(\d+),\s*i8\s+\d+,\s*i32\s+\d+,\s*i8\s+\d+,\s*i32\s+(-?\d+)")]
    private static partial Regex DxilSigElementRegex();
    [GeneratedRegex(@"i32\s+(\d+)")]
    private static partial Regex DxilFirstI32Regex();
    [GeneratedRegex(@"^;\s*([A-Za-z_][A-Za-z0-9_]*)\s+(\d+)\s+[xyzw]+\s+(\d+|N/A)\s+\w+\s+\w+")]
    private static partial Regex HeaderSigRowRegex();
    [GeneratedRegex(@"\b(?:lfx_dx_\d+|lfx_dx_out_\d+|lfx_dx_vt_\d+|lfx_dxm_(?:vt_)?\d+|lfx_distort_offset|lfx_distort_px|lfx_distort_mag|lfx_refract_rgb)\b")]
    private static partial Regex GlVarRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.Handle\s+@dx\.op\.createHandleFromBinding\(i32\s+217,\s*%dx\.types\.ResBind\s+(\{ i32 (\d+), i32 \d+, i32 (\d+), i8 (\d+) \}|zeroinitializer)")]
    private static partial Regex CreateHandleRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.Handle\s+@dx\.op\.annotateHandle\(i32\s+216,\s*%dx\.types\.Handle\s+(%\d+),.*resource:\s*(.+)$")]
    private static partial Regex AnnotateHandleRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.CBufRet\.(\w+)\s+@dx\.op\.cbufferLoadLegacy\.\w+\(i32\s+59,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+(\d+)\)")]
    private static partial Regex CBufferLoadRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+(\w+)\s+@dx\.op\.loadInput\.\w+\(i32\s+4,\s*i32\s+(\d+),\s*i32\s+(\d+),\s*i8\s+(\d+),")]
    private static partial Regex LoadInputRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*extractvalue\s+(%dx\.types\.\S+)\s+(%\d+),\s*(\d+)")]
    private static partial Regex ExtractValueRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.f32\s+@dx\.op\.sampleLevel\.f32\(i32\s+62,\s*%dx\.types\.Handle\s+(%\d+),\s*%dx\.types\.Handle\s+(%\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*float\s+([^)]+)\)")]
    private static partial Regex SampleLevelRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.f32\s+@dx\.op\.sampleBias\.f32\(i32\s+61,\s*%dx\.types\.Handle\s+(%\d+),\s*%dx\.types\.Handle\s+(%\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*float\s+([^,]+),")]
    private static partial Regex SampleBiasRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.f32\s+@dx\.op\.sampleGrad\.f32\(i32\s+63,\s*%dx\.types\.Handle\s+(%\d+),\s*%dx\.types\.Handle\s+(%\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),")]
    private static partial Regex SampleGradRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.f32\s+@dx\.op\.sample(?:Bias)?\.f32\(i32\s+(?:60|61),\s*%dx\.types\.Handle\s+(%\d+),\s*%dx\.types\.Handle\s+(%\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),")]
    private static partial Regex SampleBiasOrSampleRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.\w+\s+@dx\.op\.rawBufferLoad\.")]
    private static partial Regex RawBufferLoadRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.\w+\s+@dx\.op\.textureLoad\.")]
    private static partial Regex TextureLoadRegex();
    [GeneratedRegex(@"^call\s+void\s+@dx\.op\.discard\(i32\s+82,\s*i1\s+([^)]+)\)")]
    private static partial Regex DiscardRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(fadd|fsub|fmul|fdiv|frem|add|sub|mul|srem|and|or|xor|shl|ashr|lshr)\s+(?:fast\s+|nsw\s+|nuw\s+)*(float|i32|i1)\s+([^,]+),\s*([^\s;]+)")]
    private static partial Regex BinaryOpRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(fcmp|icmp)\s+(?:fast\s+)*(\w+)\s+(float|i32)\s+([^,]+),\s*([^\s;]+)")]
    private static partial Regex CmpRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*select\s+i1\s+([^,]+),\s*(float|i32)\s+([^,]+),\s*(?:float|i32)\s+([^\s;]+)")]
    private static partial Regex SelectRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(uitofp|sitofp|fptoui|fptosi|zext|sext)\s+(\w+)\s+(\S+)\s+to\s+(\w+)")]
    private static partial Regex CastRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.unary\.f32\(i32\s+(\d+),\s*float\s+([^)]+)\)")]
    private static partial Regex DxUnaryRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.binary\.f32\(i32\s+(\d+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")]
    private static partial Regex DxBinaryRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.tertiary\.f32\(i32\s+(\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")]
    private static partial Regex DxTertiaryRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.dot2\.f32\(i32\s+54,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")]
    private static partial Regex DxDot2Regex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.dot3\.f32\(i32\s+55,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")]
    private static partial Regex DxDot3Regex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.dot4\.f32\(i32\s+56,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")]
    private static partial Regex DxDot4Regex();
    [GeneratedRegex(@"%\d+\b")]
    private static partial Regex SsaRefRegex();
}
