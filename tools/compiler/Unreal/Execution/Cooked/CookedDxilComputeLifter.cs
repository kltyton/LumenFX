using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace LumenFx.Compiler.Unreal.Execution.Cooked;

/// <summary>
/// Deterministically lifts a cooked Unreal Niagara SM6 DXIL compute shader (.asm LLVM IR) + named binding layout
/// into standalone HLSL matching LumenFX's Niagara GPU runtime ABI (Vulkan & OpenGL via StageBake).
/// </summary>
internal static partial class CookedDxilComputeLifter
{
    private readonly record struct ResBind(int ClassId, int Reg, int Space); // 0=SRV, 1=UAV, 2=CBV, 3=Sampler
    private readonly record struct CbSlot(string HlslName, string ScalarKind, int ByteOffset, int ByteSize, int ElementCount, int VectorWidth, bool IsMatrix);
    private sealed class BasicBlock
    {
        public required string Label { get; init; }
        public required int Id { get; init; }
        public List<string> Instructions { get; } = new();
        public List<string> Successors { get; } = new();
        public List<string> Predecessors { get; } = new();
        public bool HasBarrier { get; set; }
    }

    private sealed record PhiEntry(string DestVar, string LlvmType, IReadOnlyList<(string Value, string PredLabel)> Incoming);

    internal static string LiftToHlsl(CookedGpuScriptEntry entry, string emitterName, IReadOnlyDictionary<string, string> shaderKeywords)
    {
        if (!File.Exists(entry.AsmFile))
            throw new FileNotFoundException($"Cooked GPU SM6 ASM file not found: {entry.AsmFile}", entry.AsmFile);

        string[] lines = File.ReadAllLines(entry.AsmFile);
        int fnStart = Array.FindIndex(lines, l => l.TrimStart().StartsWith("define void @" + entry.DispatchEntry, StringComparison.Ordinal));
        if (fnStart < 0)
            throw new ConversionException($"Cooked GPU ASM missing entry {entry.DispatchEntry}: {entry.AsmFile}");

        // 1. Build named lookup tables for resources, static samplers, CB0 ($Globals), CB1/CB2 (External / View).
        var diSymbolByIndex = entry.DataInterfaceParameters.ToDictionary(d => d.Index, d => d.HlslSymbol);
        var srvNames = new Dictionary<(int Reg, int Space), (string Name, string HlslType, string ElemKind)>();
        var uavNames = new Dictionary<(int Reg, int Space), (string Name, string HlslType, string ElemKind)>();
        var samplerNames = new Dictionary<(int Reg, int Space), string>();

        foreach (CookedGpuResource res in entry.Resources)
        {
            int reg = ParseReg(res.Register);
            string hlslName = ResolveResourceHlslName(res, diSymbolByIndex);
            string elemKind = ParseResourceElemKind(res.Type);
            if (res.BaseType == "UBMT_SRV" || res.Register.StartsWith("t", StringComparison.OrdinalIgnoreCase))
                srvNames[(reg, res.Space)] = (hlslName, res.Type, elemKind);
            else if (res.BaseType == "UBMT_UAV" || res.Register.StartsWith("u", StringComparison.OrdinalIgnoreCase))
                uavNames[(reg, res.Space)] = (hlslName, res.Type, elemKind);
            else if (res.BaseType == "UBMT_SAMPLER" || res.Register.StartsWith("s", StringComparison.OrdinalIgnoreCase))
                samplerNames[(reg, res.Space)] = hlslName;
        }
        foreach (CookedStaticSampler sm in entry.StaticSamplers)
        {
            int reg = ParseReg(sm.Register);
            string name = sm.FieldName.Contains("GlobalDistanceFieldPageAtlasTextureSampler", StringComparison.Ordinal)
                ? "GlobalDistanceFieldPageAtlasTextureSampler"
                : sm.FieldName.Split(' ')[0];
            samplerNames[(reg, sm.Space)] = name;
        }

        // CB0 ($Globals) slots
        var cb0Slots = new List<CbSlot>();
        foreach (CookedCb0Field f in entry.GlobalsCb0)
            cb0Slots.Add(BuildCb0Slot(f, diSymbolByIndex));

        // CB1 / CB2 slots (FNiagaraExternalParameters, PREV_FNiagaraExternalParameters, View)
        var cbByReg = new Dictionary<int, (string BlockName, List<CbSlot> Slots)>();
        cbByReg[0] = ("$Globals", cb0Slots);
        foreach (CookedUniformBuffer ub in entry.UniformBuffers)
        {
            int reg = ParseReg(ub.Register);
            var slots = new List<CbSlot>();
            if (ub.FieldName == "View")
            {
                foreach (CookedViewMember vm in entry.ViewUsedMembers)
                {
                    bool isMatrix = vm.Format == "float4x4";
                    int vecWidth = vm.Format switch
                    {
                        "float4x4" or "float4" or "int4" or "uint4" => 4,
                        "float3" or "int3" or "uint3" => 3,
                        "float2" or "int2" or "uint2" => 2,
                        _ => 1
                    };
                    string scalarKind = vm.Format.StartsWith("uint", StringComparison.Ordinal) ? "uint"
                        : vm.Format.StartsWith("int", StringComparison.Ordinal) ? "int"
                        : "float";
                    slots.Add(new CbSlot(
                        "View_" + vm.FieldName,
                        scalarKind,
                        vm.MemberByteOffset,
                        vm.ByteSize,
                        1,
                        vecWidth,
                        isMatrix));
                }
            }
            else
            {
                bool isPrev = ub.FieldName.StartsWith("PREV_", StringComparison.Ordinal);
                foreach (CookedExternalField ef in ub.Fields)
                {
                    string hlslFieldName = ExternalParameterSymbol(ef.FieldName, emitterName, isPrev, shaderKeywords);
                    int vecWidth = ef.ByteSize / 4;
                    slots.Add(new CbSlot(hlslFieldName, "float", ef.GpuByteOffset, ef.ByteSize, 1, vecWidth, false));
                }
            }
            cbByReg[reg] = (ub.FieldName, slots);
        }

        // 2. Parse basic blocks and groupshared globals.
        var groupsharedDecls = new Dictionary<string, (string HlslName, int? ArrayLen)>(StringComparer.Ordinal);
        for (int i = 0; i < fnStart; i++)
        {
            string s = lines[i].Trim();
            Match mArr = GroupSharedArrayRegex().Match(s);
            if (mArr.Success)
            {
                string rawSym = mArr.Groups[1].Value;
                int len = int.Parse(mArr.Groups[2].Value, CultureInfo.InvariantCulture);
                groupsharedDecls[rawSym] = (CleanGroupSharedName(rawSym), len);
                continue;
            }
            Match mScalar = GroupSharedScalarRegex().Match(s);
            if (mScalar.Success)
            {
                string rawSym = mScalar.Groups[1].Value;
                groupsharedDecls[rawSym] = (CleanGroupSharedName(rawSym), null);
            }
        }

        var blocks = new List<BasicBlock>();
        var blockByLabel = new Dictionary<string, BasicBlock>(StringComparer.Ordinal);
        BasicBlock currentBlock = new() { Label = "%0", Id = 0 };
        blocks.Add(currentBlock);
        blockByLabel["%0"] = currentBlock;

        for (int i = fnStart + 1; i < lines.Length; i++)
        {
            string s = lines[i].Trim();
            if (s == "}") break;
            if (string.IsNullOrEmpty(s)) continue;
            Match lbl = LabelRegex().Match(s);
            if (lbl.Success)
            {
                string name = "%" + lbl.Groups[1].Value;
                currentBlock = new BasicBlock { Label = name, Id = blocks.Count };
                blocks.Add(currentBlock);
                blockByLabel[name] = currentBlock;
                continue;
            }
            if (s.StartsWith(';')) continue;
            if (s.Contains("@dx.op.barrier(", StringComparison.Ordinal))
                currentBlock.HasBarrier = true;
            currentBlock.Instructions.Add(s);
        }

        // Build CFG edges and collect all SSA variable declarations, local allocas, handles, GEPs, and PHI nodes.
        var varTypes = new Dictionary<string, string>(StringComparer.Ordinal); // %N -> "float" / "int" / "bool" / "float4" / "int4" / "uint4"
        var handles = new Dictionary<string, ResBind>(StringComparer.Ordinal);
        var cbLoadHandles = new Dictionary<string, (int CbReg, int Row, string RetKind)>(StringComparer.Ordinal);
        var localAllocas = new Dictionary<string, (string HlslName, string ElemType, int Count, bool IsArray)>(StringComparer.Ordinal);
        var gepTargets = new Dictionary<string, string>(StringComparer.Ordinal); // %ptr -> "GroupSharedIndex[uint(idx)]" or "_lfx_alloca_25[idx]"
        var gepElemTypes = new Dictionary<string, string>(StringComparer.Ordinal); // %ptr -> "float" / "int" / "uint" / "bool"
        var gepBaseIndex = new Dictionary<string, (string ArrayName, string IndexExpr)>(StringComparer.Ordinal);
        var phisByBlock = new Dictionary<string, List<PhiEntry>>(StringComparer.Ordinal);
        var phiCopiesByEdge = new Dictionary<(string From, string To), List<(string Dest, string Value, string Type)>>();

        // Pass 1: CFG edges, resource handles, local allocas, and PHI nodes.
        foreach (BasicBlock bb in blocks)
        {
            if (bb.Instructions.Count == 0) continue;
            string term = bb.Instructions[^1];
            if (term.StartsWith("br ", StringComparison.Ordinal))
            {
                foreach (Match m in BranchTargetRegex().Matches(term))
                {
                    string target = m.Groups[1].Value;
                    if (!bb.Successors.Contains(target))
                        bb.Successors.Add(target);
                    if (blockByLabel.TryGetValue(target, out var dst) && !dst.Predecessors.Contains(bb.Label))
                        dst.Predecessors.Add(bb.Label);
                }
            }
            foreach (string inst in bb.Instructions)
            {
                if (TryParseCreateHandle(inst, out string chVar, out ResBind chBind))
                {
                    handles[chVar] = chBind;
                    continue;
                }
                if (TryParseAnnotateHandle(inst, out string ahVar, out string ahSrc))
                {
                    if (handles.TryGetValue(ahSrc, out var b)) handles[ahVar] = b;
                    continue;
                }
                if (TryParseAlloca(inst, out string allocaVar, out string elemType, out int count, out bool isArray))
                {
                    localAllocas[allocaVar] = ("_lfx_alloca_" + allocaVar.TrimStart('%'), elemType, count, isArray);
                    continue;
                }
                if (TryParsePhi(inst, out PhiEntry phi))
                {
                    if (!phisByBlock.TryGetValue(bb.Label, out var list))
                        phisByBlock[bb.Label] = list = new List<PhiEntry>();
                    list.Add(phi);
                    varTypes[phi.DestVar] = HlslTypeFromLlvm(phi.LlvmType);
                    foreach (var (val, pred) in phi.Incoming)
                    {
                        var key = (pred, bb.Label);
                        if (!phiCopiesByEdge.TryGetValue(key, out var copies))
                            phiCopiesByEdge[key] = copies = new List<(string, string, string)>();
                        copies.Add((phi.DestVar, val, HlslTypeFromLlvm(phi.LlvmType)));
                    }
                    continue;
                }
            }
        }

        // Resolve implicit SceneTexturesStruct resources when bound via UniformBuffer ParameterReferences
        // (e.g., NiagaraDataInterfaceCollisionQuery::QuerySceneDepthGPU reads SceneDepthTexture/GBufferATexture/PointClampSampler).
        bool hasSceneTexturesDi = entry.DataInterfaceParameters.Any(di =>
            di.DiClassName is "NiagaraDataInterfaceCollisionQuery" or "NiagaraDataInterfaceGBuffer" or "NiagaraDataInterfaceOcclusion");
        if (hasSceneTexturesDi)
        {
            bool refsT0 = handles.Values.Any(b => b.ClassId == 0 && b.Space == 0 && b.Reg == 0);
            bool refsT1 = handles.Values.Any(b => b.ClassId == 0 && b.Space == 0 && b.Reg == 1);
            bool refsS0 = handles.Values.Any(b => b.ClassId == 3 && b.Space == 0 && b.Reg == 0);
            if (refsT0 && !srvNames.ContainsKey((0, 0)))
                srvNames[(0, 0)] = ("SceneTexturesStruct_SceneDepthTexture", "Texture2D<float4>", "float4");
            if (refsT1 && !srvNames.ContainsKey((1, 0)))
                srvNames[(1, 0)] = ("SceneTexturesStruct_GBufferATexture", "Texture2D<float4>", "float4");
            if (refsS0 && !samplerNames.ContainsKey((0, 0)))
                samplerNames[(0, 0)] = "SceneTexturesStruct_PointClampSampler";
        }

        // Some archives omit the engine static sampler table. The SM6 instruction
        // still identifies both the bound atlas and its trilinear wrap sampler.
        // Do not infer missing sampler names for arbitrary textures at this slot.
        if (!samplerNames.ContainsKey((4, 1000)) && handles.ContainsValue(new ResBind(3, 4, 1000)))
        {
            bool atlasRead = false;
            foreach (string inst in blocks.SelectMany(block => block.Instructions))
            {
                Match sample = SampleLevelRegex().Match(inst);
                if (!sample.Success || !handles.TryGetValue(sample.Groups[3].Value, out var sampler)
                    || sampler != new ResBind(3, 4, 1000)) continue;
                if (!handles.TryGetValue(sample.Groups[2].Value, out var tex) || tex.ClassId != 0
                    || !srvNames.TryGetValue((tex.Reg, tex.Space), out var srv)
                    || srv.Name != "GlobalDistanceFieldPageAtlasTexture")
                    throw new ConversionException($"Unidentified static sampler s4, space1000: {entry.ScriptObjectPath}");
                atlasRead = true;
            }
            if (atlasRead) samplerNames[(4, 1000)] = "GlobalDistanceFieldPageAtlasTextureSampler";
        }

        // Pass 2: GEPs and SSA type inference (after handles, allocas, and implicit resources are resolved).
        foreach (BasicBlock bb in blocks)
        {
            foreach (string inst in bb.Instructions)
            {
                if (TryParseCreateHandle(inst, out _, out _) || TryParseAnnotateHandle(inst, out _, out _)
                    || TryParseAlloca(inst, out _, out _, out _, out _) || inst.Contains(" = phi ", StringComparison.Ordinal))
                    continue;
                if (TryParseGep(inst, groupsharedDecls, localAllocas, gepTargets, gepElemTypes, gepBaseIndex, entry.HandleName))
                    continue;
                InferDeclaredType(inst, handles, cbLoadHandles, srvNames, varTypes);
            }
        }

        // 3. Compute post-dominators to find the top-level spine (ensuring all Barrier blocks are at top-level uniform flow!).
        BasicBlock exitBlock = blocks.Last(b => b.Instructions.Count > 0 && b.Instructions[^1].StartsWith("ret", StringComparison.Ordinal));
        var postDom = ComputePostDominators(blocks, exitBlock.Label);
        var spine = BuildPostDominatorSpine(blocks[0].Label, exitBlock.Label, postDom, blockByLabel);
        var spineSet = new HashSet<string>(spine, StringComparer.Ordinal);
        foreach (BasicBlock bb in blocks)
        {
            if (bb.HasBarrier && !spineSet.Contains(bb.Label))
                throw new ConversionException($"Barrier block {bb.Label} in {entry.HandleName} is not a post-dominator cut-point");
        }

        // 4. Emit HLSL header: resources, constant buffers, groupshared variables.
        bool usesDynamicCb0F32 = blocks.SelectMany(b => b.Instructions).Any(inst =>
        {
            Match m = DynamicCBufferLoadRegex().Match(inst);
            return m.Success && m.Groups[2].Value == "f32";
        });
        bool usesDynamicCb0I32 = blocks.SelectMany(b => b.Instructions).Any(inst =>
        {
            Match m = DynamicCBufferLoadRegex().Match(inst);
            return m.Success && m.Groups[2].Value != "f32";
        });

        var hlsl = new StringBuilder();
        hlsl.AppendLine($"// Cooked SM6 Niagara GPU Compute Shader: {entry.SystemName} / {entry.HandleName}");
        hlsl.AppendLine($"// Source: {entry.ScriptObjectPath} (compileHash={entry.BaseCompileHash})");
        hlsl.AppendLine();

        // Particle & DI SRVs / UAVs / Samplers
        foreach (var (_, (name, type, _)) in srvNames.OrderBy(kv => kv.Key.Space).ThenBy(kv => kv.Key.Reg))
            hlsl.AppendLine($"{type} {name};");
        foreach (var (_, (name, type, _)) in uavNames.OrderBy(kv => kv.Key.Space).ThenBy(kv => kv.Key.Reg))
            hlsl.AppendLine($"{type} {name};");
        foreach (var (_, name) in samplerNames.OrderBy(kv => kv.Key.Space).ThenBy(kv => kv.Key.Reg))
            hlsl.AppendLine($"SamplerState {name};");
        hlsl.AppendLine();

        // $Globals (top-level uniforms so DXC packs them into $Globals with exact LumenFX runtime names)
        foreach (CbSlot slot in cb0Slots)
            hlsl.AppendLine($"{FormatHlslDecl(slot)};");
        hlsl.AppendLine();

        // External / View cbuffers (only emitted when present in uniform_buffers!)
        foreach (var (reg, (blockName, slots)) in cbByReg.OrderBy(kv => kv.Key))
        {
            if (reg == 0 || slots.Count == 0) continue;
            hlsl.AppendLine($"cbuffer {blockName}");
            hlsl.AppendLine("{");
            foreach (CbSlot slot in slots)
                hlsl.AppendLine($"    {FormatHlslDecl(slot)};");
            hlsl.AppendLine("};");
            hlsl.AppendLine();
        }

        // Groupshared
        foreach (var (_, (gsName, len)) in groupsharedDecls.OrderBy(kv => kv.Value.HlslName, StringComparer.Ordinal))
        {
            if (len.HasValue) hlsl.AppendLine($"groupshared uint {gsName}[{len.Value}];");
            else hlsl.AppendLine($"groupshared uint {gsName};");
        }
        hlsl.AppendLine();

        // Dynamic CB0 array row helpers (used by EmitterSpawnInfoParams and GlobalDistanceField clipmap arrays).
        if (usesDynamicCb0F32)
        {
            hlsl.AppendLine("float4 _lfx_cb0_load_f32(int row)");
            hlsl.AppendLine("{");
            foreach (CbSlot slot in cb0Slots.Where(s => s.ElementCount > 1 && s.ScalarKind == "float" && s.VectorWidth == 4))
            {
                int startRow = slot.ByteOffset / 16;
                int endRow = startRow + slot.ElementCount;
                hlsl.AppendLine($"    if (row >= {startRow} && row < {endRow}) return {slot.HlslName}[row - {startRow}];");
            }
            hlsl.AppendLine("    return float4(0.0, 0.0, 0.0, 0.0);");
            hlsl.AppendLine("}");
            hlsl.AppendLine();
        }
        if (usesDynamicCb0I32)
        {
            hlsl.AppendLine("int4 _lfx_cb0_load_i32(int row)");
            hlsl.AppendLine("{");
            foreach (CbSlot slot in cb0Slots.Where(s => s.ElementCount > 1 && s.ScalarKind == "int" && s.VectorWidth == 4))
            {
                int startRow = slot.ByteOffset / 16;
                int endRow = startRow + slot.ElementCount;
                hlsl.AppendLine($"    if (row >= {startRow} && row < {endRow}) return {slot.HlslName}[row - {startRow}];");
            }
            hlsl.AppendLine("    return int4(0, 0, 0, 0);");
            hlsl.AppendLine("}");
            hlsl.AppendLine();
        }

        // Function signature
        int ntX = entry.DispatchThreads.Count == 3 ? entry.DispatchThreads[0] : 64;
        int ntY = entry.DispatchThreads.Count == 3 ? entry.DispatchThreads[1] : 1;
        int ntZ = entry.DispatchThreads.Count == 3 ? entry.DispatchThreads[2] : 1;
        hlsl.AppendLine($"[numthreads({ntX}, {ntY}, {ntZ})]");
        hlsl.AppendLine($"void {entry.DispatchEntry}(uint3 DispatchThreadId : SV_DispatchThreadID, uint3 GroupThreadId : SV_GroupThreadID)");
        hlsl.AppendLine("{");

        // Declare function-scope zero-initialized local stack allocations (alloca).
        foreach (var (_, (hlslName, elemType, count, isArray)) in localAllocas
            .OrderBy(kv => ParseSsaSortKey(kv.Key))
            .ThenBy(kv => kv.Key, StringComparer.Ordinal))
        {
            string zero = elemType switch { "bool" => "false", "float" => "0.0", "uint" => "0u", _ => "0" };
            if (isArray)
                hlsl.AppendLine($"    {elemType} {hlslName}[{count}] = {{ {string.Join(", ", Enumerable.Repeat(zero, count))} }};");
            else
                hlsl.AppendLine($"    {elemType} {hlslName} = {zero};");
        }

        // Declare all SSA locals at top of function so values live cleanly across structured regions & loops.
        // Also declare PHI temp copies when multiple PHIs exist on an edge (parallel copy semantics).
        var orderedVars = varTypes
            .Where(kv => kv.Value is "float" or "int" or "bool" or "float4" or "int4" or "uint4")
            .OrderBy(kv => ParseSsaSortKey(kv.Key))
            .ThenBy(kv => kv.Key, StringComparer.Ordinal)
            .ToList();
        foreach (var (v, ty) in orderedVars)
        {
            string init = ty switch { "bool" => "false", "int" => "0", "float" => "0.0", "float4" => "float4(0,0,0,0)", "int4" => "int4(0,0,0,0)", _ => "uint4(0,0,0,0)" };
            hlsl.AppendLine($"    {ty} {HlslVar(v)} = {init};");
        }
        hlsl.AppendLine();

        // Build per-block instruction emission helper.
        void EmitBlockBody(BasicBlock bb, string indent)
        {
            foreach (string inst in bb.Instructions)
            {
                if (inst.StartsWith("br ", StringComparison.Ordinal) || inst.StartsWith("ret", StringComparison.Ordinal))
                    break;
                if (inst.Contains(" = phi ", StringComparison.Ordinal))
                    continue;
                if (TryParseCreateHandle(inst, out _, out _) || TryParseAnnotateHandle(inst, out _, out _)
                    || TryParseAlloca(inst, out _, out _, out _, out _))
                    continue;
                if (TryParseCBufferLoad(inst, out string cbv, out string h, out int row, out string rty))
                {
                    if (handles.TryGetValue(h, out var b) && b.ClassId == 2)
                        cbLoadHandles[cbv] = (b.Reg, row, rty);
                    continue;
                }
                if (IsGepInstruction(inst))
                    continue;
                string? stmt = TranslateInstruction(
                    inst, handles, cbLoadHandles, cbByReg, srvNames, uavNames, samplerNames,
                    groupsharedDecls, localAllocas, gepTargets, gepElemTypes, varTypes, entry.HandleName);
                if (stmt is not null)
                    hlsl.AppendLine(indent + stmt);
            }
        }

        void EmitEdgePhiCopies(string fromLabel, string toLabel, string indent)
        {
            if (!phiCopiesByEdge.TryGetValue((fromLabel, toLabel), out var copies) || copies.Count == 0)
                return;
            if (copies.Count == 1)
            {
                var (dest, val, ty) = copies[0];
                hlsl.AppendLine($"{indent}{HlslVar(dest)} = {ResolveTyped(val, ty)};");
                return;
            }
            // Parallel-copy semantics via temporaries in case a loop back-edge swaps PHI variables.
            for (int k = 0; k < copies.Count; k++)
            {
                var (_, val, ty) = copies[k];
                hlsl.AppendLine($"{indent}{ty} _phi_tmp_{k} = {ResolveTyped(val, ty)};");
            }
            for (int k = 0; k < copies.Count; k++)
            {
                hlsl.AppendLine($"{indent}{HlslVar(copies[k].Dest)} = _phi_tmp_{k};");
            }
        }

        // Emit each top-level spine segment `spine[s] -> spine[s+1]`.
        for (int s = 0; s < spine.Count; s++)
        {
            BasicBlock start = blockByLabel[spine[s]];
            if (s == spine.Count - 1)
            {
                EmitBlockBody(start, "    ");
                break;
            }
            string nextCut = spine[s + 1];
            // Collect all blocks reachable from `start` without crossing `nextCut`.
            var region = CollectRegion(start.Label, nextCut, blockByLabel);
            if (region.Count == 1)
            {
                // Straight-line block `start -> nextCut`
                EmitBlockBody(start, "    ");
                EmitEdgePhiCopies(start.Label, nextCut, "    ");
                continue;
            }

            // Emit `start` itself at top level (so any `Barrier` in `start` is strictly in top-level uniform control flow!)
            EmitBlockBody(start, "    ");
            string startTerm = start.Instructions[^1];
            if (TryParseCondBranch(startTerm, out string condTok, out string trueLbl, out string falseLbl))
            {
                // Simple if/else diamond directly reaching nextCut?
                bool trueSimple = trueLbl == nextCut || (blockByLabel[trueLbl].Successors.Count == 1 && blockByLabel[trueLbl].Successors[0] == nextCut);
                bool falseSimple = falseLbl == nextCut || (blockByLabel[falseLbl].Successors.Count == 1 && blockByLabel[falseLbl].Successors[0] == nextCut);
                if (trueSimple && falseSimple && region.Count <= 3)
                {
                    hlsl.AppendLine($"    if ({ResolveBool(condTok)})");
                    hlsl.AppendLine("    {");
                    EmitEdgePhiCopies(start.Label, trueLbl, "        ");
                    if (trueLbl != nextCut)
                    {
                        EmitBlockBody(blockByLabel[trueLbl], "        ");
                        EmitEdgePhiCopies(trueLbl, nextCut, "        ");
                    }
                    hlsl.AppendLine("    }");
                    bool needElse = falseLbl != nextCut || phiCopiesByEdge.ContainsKey((start.Label, falseLbl));
                    if (needElse)
                    {
                        hlsl.AppendLine("    else");
                        hlsl.AppendLine("    {");
                        EmitEdgePhiCopies(start.Label, falseLbl, "        ");
                        if (falseLbl != nextCut)
                        {
                            EmitBlockBody(blockByLabel[falseLbl], "        ");
                            EmitEdgePhiCopies(falseLbl, nextCut, "        ");
                        }
                        hlsl.AppendLine("    }");
                    }
                    continue;
                }
            }

            // General single-entry single-exit region (zero barriers inside!) -> structured state-machine loop terminating at nextCut.
            int nextCutId = blockByLabel[nextCut].Id;
            hlsl.AppendLine("    {");
            hlsl.AppendLine($"        int _bb = {nextCutId};");
            if (TryParseCondBranch(startTerm, out string cTok, out string tLbl, out string fLbl))
            {
                hlsl.AppendLine($"        if ({ResolveBool(cTok)})");
                hlsl.AppendLine("        {");
                EmitEdgePhiCopies(start.Label, tLbl, "            ");
                hlsl.AppendLine($"            _bb = {blockByLabel[tLbl].Id};");
                hlsl.AppendLine("        }");
                hlsl.AppendLine("        else");
                hlsl.AppendLine("        {");
                EmitEdgePhiCopies(start.Label, fLbl, "            ");
                hlsl.AppendLine($"            _bb = {blockByLabel[fLbl].Id};");
                hlsl.AppendLine("        }");
            }
            else if (TryParseUncondBranch(startTerm, out string uLbl))
            {
                EmitEdgePhiCopies(start.Label, uLbl, "        ");
                hlsl.AppendLine($"        _bb = {blockByLabel[uLbl].Id};");
            }

            hlsl.AppendLine($"        [allow_uav_condition] while (_bb != {nextCutId})");
            hlsl.AppendLine("        {");
            hlsl.AppendLine("            switch (_bb)");
            hlsl.AppendLine("            {");
            foreach (string lbl in region)
            {
                if (lbl == start.Label) continue;
                BasicBlock bb = blockByLabel[lbl];
                hlsl.AppendLine($"            case {bb.Id}: // {bb.Label}");
                hlsl.AppendLine("            {");
                EmitBlockBody(bb, "                ");
                string term = bb.Instructions[^1];
                if (TryParseCondBranch(term, out string bc, out string bt, out string bf))
                {
                    hlsl.AppendLine($"                if ({ResolveBool(bc)})");
                    hlsl.AppendLine("                {");
                    EmitEdgePhiCopies(bb.Label, bt, "                    ");
                    hlsl.AppendLine($"                    _bb = {blockByLabel[bt].Id};");
                    hlsl.AppendLine("                }");
                    hlsl.AppendLine("                else");
                    hlsl.AppendLine("                {");
                    EmitEdgePhiCopies(bb.Label, bf, "                    ");
                    hlsl.AppendLine($"                    _bb = {blockByLabel[bf].Id};");
                    hlsl.AppendLine("                }");
                }
                else if (TryParseUncondBranch(term, out string bu))
                {
                    EmitEdgePhiCopies(bb.Label, bu, "                ");
                    hlsl.AppendLine($"                _bb = {blockByLabel[bu].Id};");
                }
                else
                {
                    hlsl.AppendLine($"                _bb = {nextCutId};");
                }
                hlsl.AppendLine("                break;");
                hlsl.AppendLine("            }");
            }
            hlsl.AppendLine($"            default: _bb = {nextCutId}; break;");
            hlsl.AppendLine("            }");
            hlsl.AppendLine("        }");
            hlsl.AppendLine("    }");
        }

        hlsl.AppendLine("}");
        return hlsl.ToString();
    }

    private static string ResolveResourceHlslName(CookedGpuResource res, Dictionary<int, string> diSymbolByIndex)
    {
        if (res.DiIndex is null)
            return res.FieldName;
        if (res.FieldName is "GlobalDistanceFieldPageAtlasTexture" or "GlobalDistanceFieldPageTableTexture"
            or "GlobalDistanceFieldCoverageAtlasTexture" or "GlobalDistanceFieldMipTexture")
            return res.FieldName;
        string sym = diSymbolByIndex[res.DiIndex.Value];
        if (res.BaseType == "UBMT_SAMPLER" && res.FieldName == "Sampler")
            return sym + "_TextureSampler";
        return sym + "_" + res.FieldName;
    }

    private static CbSlot BuildCb0Slot(CookedCb0Field f, Dictionary<int, string> diSymbolByIndex)
    {
        string hlslName;
        if (f.DiIndex is int diIdx)
        {
            // GlobalDistanceField fields have no DI symbol prefix in LumenFX (see NiagaraGlobalDistanceField.java).
            if (f.FieldName.StartsWith("GlobalDistanceField", StringComparison.Ordinal)
                || f.FieldName.StartsWith("GlobalVolume", StringComparison.Ordinal)
                || f.FieldName is "MaxGlobalDFAOConeDistance" or "NumGlobalSDFClipmaps")
            {
                hlslName = f.FieldName;
            }
            else
            {
                hlslName = diSymbolByIndex[diIdx] + "_" + f.FieldName;
            }
        }
        else
        {
            hlslName = f.FieldName;
        }

        return f.Type switch
        {
            "uint3" => new CbSlot(hlslName, "uint", f.GpuByteOffset, f.ByteSize, 1, 3, false),
            "uint32" or "UBMT_UINT32(1x1)" => new CbSlot(hlslName, "uint", f.GpuByteOffset, f.ByteSize, 1, 1, false),
            "UBMT_UINT32(1x2)" => new CbSlot(hlslName, "uint", f.GpuByteOffset, f.ByteSize, 1, 2, false),
            "UBMT_UINT32(1x3)" => new CbSlot(hlslName, "uint", f.GpuByteOffset, f.ByteSize, 1, 3, false),
            "UBMT_UINT32(1x4)" => new CbSlot(hlslName, "uint", f.GpuByteOffset, f.ByteSize, 1, 4, false),
            "UBMT_INT32(1x1)" => new CbSlot(hlslName, "int", f.GpuByteOffset, f.ByteSize, 1, 1, false),
            "UBMT_INT32(1x2)" => new CbSlot(hlslName, "int", f.GpuByteOffset, f.ByteSize, 1, 2, false),
            "UBMT_INT32(1x3)" => new CbSlot(hlslName, "int", f.GpuByteOffset, f.ByteSize, 1, 3, false),
            "UBMT_INT32(1x4)" => new CbSlot(hlslName, "int", f.GpuByteOffset, f.ByteSize, 1, 4, false),
            "int4[1]" => new CbSlot(hlslName, "int", f.GpuByteOffset, f.ByteSize, 1, 4, false),
            "int4[2]" => new CbSlot(hlslName, "int", f.GpuByteOffset, f.ByteSize, 2, 4, false),
            "float4[8]" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 8, 4, false),
            "UBMT_FLOAT32(1x4)[6]" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 6, 4, false),
            "UBMT_FLOAT32(1x1)" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 1, 1, false),
            "UBMT_FLOAT32(1x2)" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 1, 2, false),
            "UBMT_FLOAT32(1x3)" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 1, 3, false),
            "UBMT_FLOAT32(1x4)" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 1, 4, false),
            "UBMT_FLOAT32(4x4)" => new CbSlot(hlslName, "float", f.GpuByteOffset, f.ByteSize, 1, 4, true),
            _ => throw new ConversionException($"Unsupported cooked GPU CB0 field type '{f.Type}' for {f.QualifiedName}")
        };
    }

    private static string ExternalParameterSymbol(string fieldName, string emitterName, bool isPrev, IReadOnlyDictionary<string, string> shaderKeywords)
    {
        string raw = isPrev && fieldName.StartsWith("PREV_", StringComparison.Ordinal) ? fieldName[5..] : fieldName;
        string alias = GpuProgramCompiler.ExecutionShaderAlias(raw, emitterName);
        string sym = GpuProgramCompiler.ParameterShaderSymbol(alias, shaderKeywords);
        return isPrev ? "PREV_" + sym : sym;
    }

    private static string FormatHlslDecl(CbSlot slot)
    {
        string baseTy = slot.IsMatrix
            ? "float4x4"
            : slot.VectorWidth == 1 ? slot.ScalarKind : $"{slot.ScalarKind}{slot.VectorWidth}";
        return slot.ElementCount > 1 ? $"{baseTy} {slot.HlslName}[{slot.ElementCount}]" : $"{baseTy} {slot.HlslName}";
    }

    private static string LookupCbField(
        Dictionary<int, (string BlockName, List<CbSlot> Slots)> cbByReg,
        int cbReg, int row, int comp, string retKind, string handleName)
    {
        int byteOffset = row * 16 + comp * 4;
        if (!cbByReg.TryGetValue(cbReg, out var cb))
            throw new ConversionException($"Cooked GPU shader {handleName} loads unmapped CB{cbReg}[{row}].{comp}");
        foreach (CbSlot slot in cb.Slots)
        {
            if (byteOffset < slot.GpuByteEnd() && byteOffset >= slot.ByteOffset)
            {
                int rel = byteOffset - slot.ByteOffset;
                string access;
                if (slot.IsMatrix)
                {
                    int col = rel / 16;
                    int r = (rel % 16) / 4;
                    access = $"{slot.HlslName}[{r}][{col}]";
                }
                else if (slot.ElementCount > 1)
                {
                    int elemStride = slot.ByteSize / slot.ElementCount;
                    int elem = rel / elemStride;
                    int c = (rel % elemStride) / 4;
                    access = slot.VectorWidth == 1 ? $"{slot.HlslName}[{elem}]" : $"{slot.HlslName}[{elem}].{"xyzw"[c]}";
                }
                else
                {
                    int c = rel / 4;
                    access = slot.VectorWidth == 1 ? slot.HlslName : $"{slot.HlslName}.{"xyzw"[c]}";
                }
                // Cast to match CBufRet kind (f32 vs i32)
                if (retKind == "f32")
                    return slot.ScalarKind == "float" ? access : $"asfloat({access})";
                return slot.ScalarKind switch
                {
                    "int" => access,
                    "uint" => $"int({access})",
                    "float" => $"asint({access})",
                    _ => access
                };
            }
        }
        throw new ConversionException($"Cooked GPU shader {handleName} loads unmapped offset {byteOffset} in {cb.BlockName} (cb{cbReg}[{row}].{comp})");
    }

    private static int GpuByteEnd(this CbSlot slot) => slot.ByteOffset + slot.ByteSize;

    private static string? TranslateInstruction(
        string inst,
        Dictionary<string, ResBind> handles,
        Dictionary<string, (int CbReg, int Row, string RetKind)> cbLoadHandles,
        Dictionary<int, (string BlockName, List<CbSlot> Slots)> cbByReg,
        Dictionary<(int Reg, int Space), (string Name, string HlslType, string ElemKind)> srvNames,
        Dictionary<(int Reg, int Space), (string Name, string HlslType, string ElemKind)> uavNames,
        Dictionary<(int Reg, int Space), string> samplerNames,
        Dictionary<string, (string HlslName, int? ArrayLen)> groupsharedDecls,
        Dictionary<string, (string HlslName, string ElemType, int Count, bool IsArray)> localAllocas,
        Dictionary<string, string> gepTargets,
        Dictionary<string, string> gepElemTypes,
        Dictionary<string, string> varTypes,
        string handleName)
    {
        // Barrier
        if (inst.Contains("@dx.op.barrier(", StringComparison.Ordinal))
            return "GroupMemoryBarrierWithGroupSync();";

        // ThreadId / ThreadIdInGroup
        Match tid = ThreadIdRegex().Match(inst);
        if (tid.Success)
        {
            string dst = HlslVar(tid.Groups[1].Value);
            string kind = tid.Groups[2].Value;
            int comp = int.Parse(tid.Groups[3].Value, CultureInfo.InvariantCulture);
            string swz = "xyz"[comp].ToString();
            string src = kind == "threadId" ? $"int(DispatchThreadId.{swz})" : $"int(GroupThreadId.{swz})";
            return $"{dst} = {src};";
        }

        // Dynamic cbufferLoadLegacy (CB0 array indexing such as EmitterSpawnInfoParams / GlobalVolume clipmaps)
        Match dynCb = DynamicCBufferLoadRegex().Match(inst);
        if (dynCb.Success)
        {
            string dst = HlslVar(dynCb.Groups[1].Value);
            string rty = dynCb.Groups[2].Value;
            string hVar = dynCb.Groups[3].Value;
            string rowTok = dynCb.Groups[4].Value;
            ResBind b = handles[hVar];
            if (b.ClassId != 2 || b.Reg != 0)
                throw new ConversionException($"Dynamic cbufferLoadLegacy on non-CB0 handle cb{b.Reg} in {handleName}: {inst}");
            string helper = rty == "f32" ? "_lfx_cb0_load_f32" : "_lfx_cb0_load_i32";
            return $"{dst} = {helper}({ResolveInt(rowTok)});";
        }

        // extractvalue
        Match ev = ExtractValueRegex().Match(inst);
        if (ev.Success)
        {
            string dst = HlslVar(ev.Groups[1].Value);
            string aggTy = ev.Groups[2].Value;
            string aggVar = ev.Groups[3].Value;
            int idx = int.Parse(ev.Groups[4].Value, CultureInfo.InvariantCulture);
            if (cbLoadHandles.TryGetValue(aggVar, out var cbl))
            {
                string val = LookupCbField(cbByReg, cbl.CbReg, cbl.Row, idx, cbl.RetKind, handleName);
                return $"{dst} = {val};";
            }
            string swz = "xyzw"[idx].ToString();
            string srcTy = varTypes.GetValueOrDefault(aggVar, "float4");
            string access = $"{HlslVar(aggVar)}.{swz}";
            if (aggTy.EndsWith(".i32", StringComparison.Ordinal) && srcTy == "uint4")
                access = $"int({access})";
            return $"{dst} = {access};";
        }

        // BufferLoad
        Match bl = BufferLoadRegex().Match(inst);
        if (bl.Success)
        {
            string dst = HlslVar(bl.Groups[1].Value);
            string rty = bl.Groups[2].Value;
            string hVar = bl.Groups[3].Value;
            string idxTok = bl.Groups[4].Value;
            ResBind b = handles[hVar];
            string bufName = b.ClassId == 0 ? srvNames[(b.Reg, b.Space)].Name : uavNames[(b.Reg, b.Space)].Name;
            string elemKind = b.ClassId == 0 ? srvNames[(b.Reg, b.Space)].ElemKind : uavNames[(b.Reg, b.Space)].ElemKind;
            string read = $"{bufName}[uint({ResolveInt(idxTok)})]";
            if (rty == "f32")
            {
                return elemKind switch
                {
                    "float4" => $"{dst} = {read};",
                    "float3" => $"{dst} = float4({read}, 0.0);",
                    "float2" => $"{dst} = float4({read}, 0.0, 0.0);",
                    "int4" or "uint4" => $"{dst} = asfloat({read});",
                    "int3" or "uint3" => $"{dst} = float4(asfloat({read}), 0.0);",
                    "int2" or "uint2" => $"{dst} = float4(asfloat({read}), 0.0, 0.0);",
                    "float" => $"{dst} = float4({read}, 0.0, 0.0, 0.0);",
                    _ => $"{dst} = float4(asfloat({read}), 0.0, 0.0, 0.0);"
                };
            }
            return elemKind switch
            {
                "int4" => $"{dst} = {read};",
                "int3" => $"{dst} = int4({read}, 0);",
                "int2" => $"{dst} = int4({read}, 0, 0);",
                "uint4" => $"{dst} = int4({read});",
                "uint3" => $"{dst} = int4(int3({read}), 0);",
                "uint2" => $"{dst} = int4(int2({read}), 0, 0);",
                "float4" => $"{dst} = asint({read});",
                "float3" => $"{dst} = int4(asint({read}), 0);",
                "float2" => $"{dst} = int4(asint({read}), 0, 0);",
                "int" => $"{dst} = int4({read}, 0, 0, 0);",
                "uint" => $"{dst} = int4(int({read}), 0, 0, 0);",
                _ => $"{dst} = int4(asint({read}), 0, 0, 0);"
            };
        }

        // BufferStore
        Match bs = BufferStoreRegex().Match(inst);
        if (bs.Success)
        {
            string rty = bs.Groups[1].Value;
            string hVar = bs.Groups[2].Value;
            string idxTok = bs.Groups[3].Value;
            string valTok = bs.Groups[4].Value;
            ResBind b = handles[hVar];
            var (bufName, _, elemKind) = uavNames[(b.Reg, b.Space)];
            string valExpr = rty == "f32" ? ResolveFloat(valTok) : ResolveInt(valTok);
            if (elemKind == "uint" && rty != "f32") valExpr = $"uint({valExpr})";
            return $"{bufName}[uint({ResolveInt(idxTok)})] = {valExpr};";
        }

        // AtomicBinOp (atomicOp 0 = Add)
        Match atom = AtomicBinOpRegex().Match(inst);
        if (atom.Success)
        {
            string dst = HlslVar(atom.Groups[1].Value);
            string hVar = atom.Groups[2].Value;
            int op = int.Parse(atom.Groups[3].Value, CultureInfo.InvariantCulture);
            string idxTok = atom.Groups[4].Value;
            string valTok = atom.Groups[5].Value;
            ResBind b = handles[hVar];
            var (bufName, _, elemKind) = uavNames[(b.Reg, b.Space)];
            string opFn = op switch { 0 => "InterlockedAdd", 1 => "InterlockedAnd", 2 => "InterlockedOr", 3 => "InterlockedXor", 4 => "InterlockedMin", 5 => "InterlockedMax", _ => throw new ConversionException($"Unsupported DXIL atomicOp {op}") };
            if (elemKind == "uint")
                return $"{{ uint _atomPrev = 0; {opFn}({bufName}[uint({ResolveInt(idxTok)})], uint({ResolveInt(valTok)}), _atomPrev); {dst} = int(_atomPrev); }}";
            return $"{opFn}({bufName}[uint({ResolveInt(idxTok)})], {ResolveInt(valTok)}, {dst});";
        }

        // TextureLoad (Texture1D / Texture2D / Texture3D, scalar & vector channels)
        Match tl = TextureLoadRegex().Match(inst);
        if (tl.Success)
        {
            string dst = HlslVar(tl.Groups[1].Value);
            string rty = tl.Groups[2].Value;
            string hVar = tl.Groups[3].Value;
            string mip = tl.Groups[4].Value;
            string c0 = tl.Groups[5].Value;
            string c1 = tl.Groups[6].Value;
            string c2 = tl.Groups[7].Value;
            ResBind b = handles[hVar];
            var (texName, texType, elemKind) = srvNames[(b.Reg, b.Space)];
            bool is1D = texType.StartsWith("Texture1D", StringComparison.Ordinal) && !texType.StartsWith("Texture1DArray", StringComparison.Ordinal);
            bool is2D = texType.StartsWith("Texture2D", StringComparison.Ordinal) && !texType.StartsWith("Texture2DArray", StringComparison.Ordinal);
            string loadCoord = is1D
                ? $"int2({ResolveInt(c0)}, {ResolveInt(mip)})"
                : is2D
                    ? $"int3({ResolveInt(c0)}, {ResolveInt(c1)}, {ResolveInt(mip)})"
                    : $"int4({ResolveInt(c0)}, {ResolveInt(c1)}, {ResolveInt(c2)}, {ResolveInt(mip)})";
            string loadExpr = $"{texName}.Load({loadCoord})";
            if (rty == "f32")
            {
                return elemKind switch
                {
                    "float4" => $"{dst} = {loadExpr};",
                    "float3" => $"{dst} = float4({loadExpr}, 0.0);",
                    "float2" => $"{dst} = float4({loadExpr}, 0.0, 0.0);",
                    "float" => $"{dst} = float4({loadExpr}, 0.0, 0.0, 0.0);",
                    "int4" or "uint4" => $"{dst} = asfloat({loadExpr});",
                    "int3" or "uint3" => $"{dst} = float4(asfloat({loadExpr}), 0.0);",
                    "int2" or "uint2" => $"{dst} = float4(asfloat({loadExpr}), 0.0, 0.0);",
                    _ => $"{dst} = float4(asfloat({loadExpr}), 0.0, 0.0, 0.0);"
                };
            }
            return elemKind switch
            {
                "int4" => $"{dst} = {loadExpr};",
                "int3" => $"{dst} = int4({loadExpr}, 0);",
                "int2" => $"{dst} = int4({loadExpr}, 0, 0);",
                "int" => $"{dst} = int4({loadExpr}, 0, 0, 0);",
                "uint4" => $"{dst} = {loadExpr};",
                "uint3" => $"{dst} = uint4({loadExpr}, 0);",
                "uint2" => $"{dst} = uint4({loadExpr}, 0, 0);",
                "uint" => $"{dst} = uint4({loadExpr}, 0, 0, 0);",
                "float4" => $"{dst} = asuint({loadExpr});",
                "float3" => $"{dst} = uint4(asuint({loadExpr}), 0);",
                "float2" => $"{dst} = uint4(asuint({loadExpr}), 0, 0);",
                _ => $"{dst} = uint4(asuint({loadExpr}), 0, 0, 0);"
            };
        }

        // SampleLevel (Texture1D / Texture2D / Texture3D / Texture2DArray / TextureCube)
        Match sl = SampleLevelRegex().Match(inst);
        if (sl.Success)
        {
            string dst = HlslVar(sl.Groups[1].Value);
            string texH = sl.Groups[2].Value;
            string sampH = sl.Groups[3].Value;
            string u = sl.Groups[4].Value;
            string v = sl.Groups[5].Value;
            string w = sl.Groups[6].Value;
            string lod = sl.Groups[7].Value;
            ResBind tb = handles[texH];
            ResBind sb = handles[sampH];
            var (texName, texType, elemKind) = srvNames[(tb.Reg, tb.Space)];
            string sampName = samplerNames[(sb.Reg, sb.Space)];
            bool is1D = texType.StartsWith("Texture1D", StringComparison.Ordinal) && !texType.StartsWith("Texture1DArray", StringComparison.Ordinal);
            bool is2D = texType.StartsWith("Texture2D", StringComparison.Ordinal) && !texType.StartsWith("Texture2DArray", StringComparison.Ordinal);
            string coords = is1D
                ? ResolveFloat(u)
                : is2D
                    ? $"float2({ResolveFloat(u)}, {ResolveFloat(v)})"
                    : $"float3({ResolveFloat(u)}, {ResolveFloat(v)}, {ResolveFloat(w)})";
            string sampleExpr = $"{texName}.SampleLevel({sampName}, {coords}, {ResolveFloat(lod)})";
            return elemKind switch
            {
                "float4" => $"{dst} = {sampleExpr};",
                "float3" => $"{dst} = float4({sampleExpr}, 0.0);",
                "float2" => $"{dst} = float4({sampleExpr}, 0.0, 0.0);",
                "float" => $"{dst} = float4({sampleExpr}, 0.0, 0.0, 0.0);",
                _ => $"{dst} = {sampleExpr};"
            };
        }

        // TextureGather (opcode 73: GatherRed / GatherGreen / GatherBlue / GatherAlpha)
        Match tg = TextureGatherRegex().Match(inst);
        if (tg.Success)
        {
            string dst = HlslVar(tg.Groups[1].Value);
            string texH = tg.Groups[3].Value;
            string sampH = tg.Groups[4].Value;
            string u = tg.Groups[5].Value;
            string v = tg.Groups[6].Value;
            string c2 = tg.Groups[7].Value;
            string off0Expr = ResolveInt(tg.Groups[9].Value);
            string off1Expr = ResolveInt(tg.Groups[10].Value);
            int chan = int.Parse(tg.Groups[11].Value.Trim(), CultureInfo.InvariantCulture);
            string method = chan switch
            {
                0 => "GatherRed",
                1 => "GatherGreen",
                2 => "GatherBlue",
                3 => "GatherAlpha",
                _ => throw new ConversionException($"Unsupported DXIL textureGather channel {chan} in {handleName}")
            };
            ResBind tb = handles[texH];
            ResBind sb = handles[sampH];
            var (texName, texType, _) = srvNames[(tb.Reg, tb.Space)];
            string sampName = samplerNames[(sb.Reg, sb.Space)];
            bool is3Coord = texType.StartsWith("Texture2DArray", StringComparison.Ordinal)
                || texType.StartsWith("TextureCube", StringComparison.Ordinal);
            string coords = is3Coord
                ? $"float3({ResolveFloat(u)}, {ResolveFloat(v)}, {ResolveFloat(c2)})"
                : $"float2({ResolveFloat(u)}, {ResolveFloat(v)})";
            bool hasOffset = off0Expr != "0" || off1Expr != "0";
            string call = hasOffset
                ? $"{texName}.{method}({sampName}, {coords}, int2({off0Expr}, {off1Expr}))"
                : $"{texName}.{method}({sampName}, {coords})";
            return $"{dst} = {call};";
        }

        // Load (addrspace(3) groupshared & addrspace(0) local alloca)
        Match ld = LoadRegex().Match(inst);
        if (ld.Success)
        {
            string dst = HlslVar(ld.Groups[1].Value);
            string llvmTy = ld.Groups[2].Value;
            string addrSpace = ld.Groups[3].Value;
            string ptr = ld.Groups[4].Value;
            if (addrSpace == "3")
            {
                string target = ResolveGroupSharedPtr(ptr, gepTargets, groupsharedDecls);
                return $"{dst} = int({target});";
            }
            string localTarget = ResolveLocalPtr(ptr, gepTargets, gepElemTypes, localAllocas, handleName, out string elemTy);
            string dstTy = HlslTypeFromLlvm(llvmTy);
            if (elemTy == "uint" && dstTy == "int") return $"{dst} = int({localTarget});";
            if (elemTy == "float" && dstTy == "int") return $"{dst} = asint({localTarget});";
            if (elemTy == "int" && dstTy == "float") return $"{dst} = asfloat({localTarget});";
            return $"{dst} = {localTarget};";
        }

        // Store (addrspace(3) groupshared & addrspace(0) local alloca)
        Match st = StoreRegex().Match(inst);
        if (st.Success)
        {
            string llvmTy = st.Groups[1].Value;
            string valTok = st.Groups[2].Value;
            string addrSpace = st.Groups[3].Value;
            string ptr = st.Groups[4].Value;
            if (addrSpace == "3")
            {
                string target = ResolveGroupSharedPtr(ptr, gepTargets, groupsharedDecls);
                return $"{target} = uint({ResolveInt(valTok)});";
            }
            string localTarget = ResolveLocalPtr(ptr, gepTargets, gepElemTypes, localAllocas, handleName, out string elemTy);
            string valTy = HlslTypeFromLlvm(llvmTy);
            string valExpr = ResolveTyped(valTok, valTy);
            if (elemTy == "uint" && valTy == "int") valExpr = $"uint({valExpr})";
            else if (elemTy == "float" && valTy == "int") valExpr = $"asfloat({valExpr})";
            else if (elemTy == "int" && valTy == "float") valExpr = $"asint({valExpr})";
            return $"{localTarget} = {valExpr};";
        }

        // Bitcast
        Match bc = BitcastRegex().Match(inst);
        if (bc.Success)
        {
            string dst = HlslVar(bc.Groups[1].Value);
            string fromTy = bc.Groups[2].Value;
            string src = bc.Groups[3].Value;
            string toTy = bc.Groups[4].Value;
            if (fromTy == "float" && toTy == "i32") return $"{dst} = asint({ResolveFloat(src)});";
            if (fromTy == "i32" && toTy == "float") return $"{dst} = asfloat({ResolveInt(src)});";
            throw new ConversionException($"Unsupported bitcast {fromTy} -> {toTy} in {handleName}");
        }

        // Casts (zext / sext / sitofp / uitofp / fptosi / fptoui)
        Match cast = CastRegex().Match(inst);
        if (cast.Success)
        {
            string dst = HlslVar(cast.Groups[1].Value);
            string op = cast.Groups[2].Value;
            string fromTy = cast.Groups[3].Value;
            string src = cast.Groups[4].Value;
            return op switch
            {
                "zext" when fromTy == "i1" => $"{dst} = ({ResolveBool(src)} ? 1 : 0);",
                "sext" when fromTy == "i1" => $"{dst} = ({ResolveBool(src)} ? -1 : 0);",
                "sitofp" => $"{dst} = float({ResolveInt(src)});",
                "uitofp" => $"{dst} = float(uint({ResolveInt(src)}));",
                "fptosi" => $"{dst} = int({ResolveFloat(src)});",
                "fptoui" => $"{dst} = int(uint({ResolveFloat(src)}));",
                _ => throw new ConversionException($"Unsupported cast {op} {fromTy} in {handleName}")
            };
        }

        // Select
        Match sel = SelectRegex().Match(inst);
        if (sel.Success)
        {
            string dst = HlslVar(sel.Groups[1].Value);
            string cond = sel.Groups[2].Value;
            string ty = sel.Groups[3].Value;
            string tVal = sel.Groups[4].Value;
            string fVal = sel.Groups[5].Value;
            string hlslTy = HlslTypeFromLlvm(ty);
            return $"{dst} = ({ResolveBool(cond)} ? {ResolveTyped(tVal, hlslTy)} : {ResolveTyped(fVal, hlslTy)});";
        }

        // fcmp / icmp
        Match cmp = CmpRegex().Match(inst);
        if (cmp.Success)
        {
            string dst = HlslVar(cmp.Groups[1].Value);
            string pred = cmp.Groups[3].Value;
            string ty = cmp.Groups[4].Value;
            string a = cmp.Groups[5].Value;
            string b = cmp.Groups[6].Value;
            if (ty == "float")
            {
                string ea = ResolveFloat(a), eb = ResolveFloat(b);
                string expr = pred switch
                {
                    "oeq" or "ueq" => $"({ea} == {eb})",
                    "one" or "une" => $"({ea} != {eb})",
                    "olt" => $"({ea} < {eb})",
                    "ole" => $"({ea} <= {eb})",
                    "ogt" => $"({ea} > {eb})",
                    "oge" => $"({ea} >= {eb})",
                    "ult" => $"!({ea} >= {eb})",
                    "ule" => $"!({ea} > {eb})",
                    "ugt" => $"!({ea} <= {eb})",
                    "uge" => $"!({ea} < {eb})",
                    "ord" => $"({ea} == {ea} && {eb} == {eb})",
                    "uno" => $"({ea} != {ea} || {eb} != {eb})",
                    _ => throw new ConversionException($"Unsupported fcmp predicate {pred}")
                };
                return $"{dst} = {expr};";
            }
            bool unsigned = pred is "ult" or "ule" or "ugt" or "uge";
            string ia = unsigned ? $"uint({ResolveInt(a)})" : ResolveInt(a);
            string ib = unsigned ? $"uint({ResolveInt(b)})" : ResolveInt(b);
            string iop = pred switch
            {
                "eq" => "==", "ne" => "!=",
                "slt" or "ult" => "<", "sle" or "ule" => "<=",
                "sgt" or "ugt" => ">", "sge" or "uge" => ">=",
                _ => throw new ConversionException($"Unsupported icmp predicate {pred}")
            };
            return $"{dst} = ({ia} {iop} {ib});";
        }

        // LLVM Binary ops
        Match bin = BinaryOpRegex().Match(inst);
        if (bin.Success)
        {
            string dst = HlslVar(bin.Groups[1].Value);
            string op = bin.Groups[2].Value;
            string ty = bin.Groups[3].Value;
            string a = bin.Groups[4].Value;
            string b = bin.Groups[5].Value;
            if (ty == "float")
            {
                string ea = ResolveFloat(a), eb = ResolveFloat(b);
                string opStr = op switch { "fadd" => "+", "fsub" => "-", "fmul" => "*", "fdiv" => "/", _ => throw new ConversionException($"Unsupported float op {op}") };
                return $"{dst} = ({ea} {opStr} {eb});";
            }
            if (ty == "i32")
            {
                string ea = ResolveInt(a), eb = ResolveInt(b);
                return op switch
                {
                    "add" => $"{dst} = int(uint({ea}) + uint({eb}));",
                    "sub" => $"{dst} = int(uint({ea}) - uint({eb}));",
                    "mul" => $"{dst} = int(uint({ea}) * uint({eb}));",
                    "sdiv" => $"{dst} = (({eb}) == 0 ? 0 : (({ea}) == (-2147483647 - 1) && ({eb}) == -1 ? (-2147483647 - 1) : (({ea}) / ({eb}))));",
                    "udiv" => $"{dst} = ((uint({eb}) == 0u) ? 0 : int(uint({ea}) / uint({eb})));",
                    "srem" => $"{dst} = (({eb}) == 0 || (({ea}) == (-2147483647 - 1) && ({eb}) == -1) ? 0 : (({ea}) % ({eb})));",
                    "urem" => $"{dst} = ((uint({eb}) == 0u) ? 0 : int(uint({ea}) % uint({eb})));",
                    "and" => $"{dst} = ({ea} & {eb});",
                    "or" => $"{dst} = ({ea} | {eb});",
                    "xor" => $"{dst} = ({ea} ^ {eb});",
                    "shl" => $"{dst} = int(uint({ea}) << (uint({eb}) & 31u));",
                    "lshr" => $"{dst} = int(uint({ea}) >> (uint({eb}) & 31u));",
                    "ashr" => $"{dst} = ({ea} >> (uint({eb}) & 31u));",
                    _ => throw new ConversionException($"Unsupported i32 op {op}")
                };
            }
            if (ty == "i1")
            {
                string ea = ResolveBool(a), eb = ResolveBool(b);
                return op switch
                {
                    "and" => $"{dst} = ({ea} && {eb});",
                    "or" => $"{dst} = ({ea} || {eb});",
                    "xor" => $"{dst} = ({ea} != {eb});",
                    _ => throw new ConversionException($"Unsupported i1 op {op}")
                };
            }
        }

        // DXIL Unary f32
        Match un = DxUnaryRegex().Match(inst);
        if (un.Success)
        {
            string dst = HlslVar(un.Groups[1].Value);
            int op = int.Parse(un.Groups[2].Value, CultureInfo.InvariantCulture);
            string a = ResolveFloat(un.Groups[3].Value);
            string expr = op switch
            {
                6 => $"abs({a})",
                7 => $"saturate({a})",
                12 => $"cos({a})",
                13 => $"sin({a})",
                15 => $"acos(clamp({a}, -1.0, 1.0))",
                16 => $"asin(clamp({a}, -1.0, 1.0))",
                17 => $"atan({a})",
                21 => $"exp2({a})",
                22 => $"frac({a})",
                23 => $"log2({a})",
                24 => $"sqrt({a})",
                25 => $"rsqrt({a})",
                26 => $"round({a})",
                27 => $"floor({a})",
                28 => $"ceil({a})",
                29 => $"trunc({a})",
                _ => throw new ConversionException($"Unsupported DXIL unary op {op} in {handleName}")
            };
            return $"{dst} = {expr};";
        }

        // DXIL Binary f32 / i32
        Match db = DxBinaryRegex().Match(inst);
        if (db.Success)
        {
            string dst = HlslVar(db.Groups[1].Value);
            string rty = db.Groups[2].Value;
            int op = int.Parse(db.Groups[3].Value, CultureInfo.InvariantCulture);
            string a = db.Groups[4].Value;
            string b = db.Groups[5].Value;
            if (rty == "f32")
            {
                string ea = ResolveFloat(a), eb = ResolveFloat(b);
                return op switch
                {
                    35 => $"{dst} = max({ea}, {eb});",
                    36 => $"{dst} = min({ea}, {eb});",
                    _ => throw new ConversionException($"Unsupported DXIL binary.f32 op {op}")
                };
            }
            string ia = ResolveInt(a), ib = ResolveInt(b);
            return op switch
            {
                37 => $"{dst} = max({ia}, {ib});",
                38 => $"{dst} = min({ia}, {ib});",
                39 => $"{dst} = int(max(uint({ia}), uint({ib})));",
                40 => $"{dst} = int(min(uint({ia}), uint({ib})));",
                _ => throw new ConversionException($"Unsupported DXIL binary.i32 op {op}")
            };
        }

        // DXIL Tertiary (FMad = 46)
        Match dt = DxTertiaryRegex().Match(inst);
        if (dt.Success)
        {
            string dst = HlslVar(dt.Groups[1].Value);
            int op = int.Parse(dt.Groups[2].Value, CultureInfo.InvariantCulture);
            if (op == 46)
                return $"{dst} = mad({ResolveFloat(dt.Groups[3].Value)}, {ResolveFloat(dt.Groups[4].Value)}, {ResolveFloat(dt.Groups[5].Value)});";
            throw new ConversionException($"Unsupported DXIL tertiary op {op}");
        }

        // Dot2 / Dot3 / Dot4
        Match dot2 = DxDot2Regex().Match(inst);
        if (dot2.Success)
        {
            string dst = HlslVar(dot2.Groups[1].Value);
            return $"{dst} = dot(float2({ResolveFloat(dot2.Groups[2].Value)}, {ResolveFloat(dot2.Groups[3].Value)}), float2({ResolveFloat(dot2.Groups[4].Value)}, {ResolveFloat(dot2.Groups[5].Value)}));";
        }
        Match dot3 = DxDot3Regex().Match(inst);
        if (dot3.Success)
        {
            string dst = HlslVar(dot3.Groups[1].Value);
            return $"{dst} = dot(float3({ResolveFloat(dot3.Groups[2].Value)}, {ResolveFloat(dot3.Groups[3].Value)}, {ResolveFloat(dot3.Groups[4].Value)}), float3({ResolveFloat(dot3.Groups[5].Value)}, {ResolveFloat(dot3.Groups[6].Value)}, {ResolveFloat(dot3.Groups[7].Value)}));";
        }
        Match dot4 = DxDot4Regex().Match(inst);
        if (dot4.Success)
        {
            string dst = HlslVar(dot4.Groups[1].Value);
            return $"{dst} = dot(float4({ResolveFloat(dot4.Groups[2].Value)}, {ResolveFloat(dot4.Groups[3].Value)}, {ResolveFloat(dot4.Groups[4].Value)}, {ResolveFloat(dot4.Groups[5].Value)}), float4({ResolveFloat(dot4.Groups[6].Value)}, {ResolveFloat(dot4.Groups[7].Value)}, {ResolveFloat(dot4.Groups[8].Value)}, {ResolveFloat(dot4.Groups[9].Value)}));";
        }

        throw new ConversionException($"Unhandled DXIL instruction in {handleName}: {inst}");
    }

    private static void InferDeclaredType(
        string inst,
        Dictionary<string, ResBind> handles,
        Dictionary<string, (int CbReg, int Row, string RetKind)> cbLoadHandles,
        Dictionary<(int Reg, int Space), (string Name, string HlslType, string ElemKind)> srvNames,
        Dictionary<string, string> varTypes)
    {
        if (TryParseCBufferLoad(inst, out string cbv, out string h, out int row, out string rty))
        {
            if (handles.TryGetValue(h, out var b) && b.ClassId == 2)
                cbLoadHandles[cbv] = (b.Reg, row, rty);
            return;
        }
        Match dynCb = DynamicCBufferLoadRegex().Match(inst);
        if (dynCb.Success)
        {
            varTypes[dynCb.Groups[1].Value] = dynCb.Groups[2].Value == "f32" ? "float4" : "int4";
            return;
        }
        Match ev = ExtractValueRegex().Match(inst);
        if (ev.Success)
        {
            varTypes[ev.Groups[1].Value] = ev.Groups[2].Value.EndsWith(".f32", StringComparison.Ordinal) ? "float" : "int";
            return;
        }
        Match bl = BufferLoadRegex().Match(inst);
        if (bl.Success)
        {
            varTypes[bl.Groups[1].Value] = bl.Groups[2].Value == "f32" ? "float4" : "int4";
            return;
        }
        Match tl = TextureLoadRegex().Match(inst);
        if (tl.Success)
        {
            string tlRty = tl.Groups[2].Value;
            if (tlRty == "f32")
            {
                varTypes[tl.Groups[1].Value] = "float4";
            }
            else if (handles.TryGetValue(tl.Groups[3].Value, out var tb)
                && srvNames.TryGetValue((tb.Reg, tb.Space), out var srvInfo)
                && srvInfo.ElemKind.StartsWith("int", StringComparison.Ordinal))
            {
                varTypes[tl.Groups[1].Value] = "int4";
            }
            else
            {
                varTypes[tl.Groups[1].Value] = "uint4";
            }
            return;
        }
        Match sl = SampleLevelRegex().Match(inst);
        if (sl.Success) { varTypes[sl.Groups[1].Value] = "float4"; return; }
        Match tg = TextureGatherRegex().Match(inst);
        if (tg.Success)
        {
            string tgRty = tg.Groups[2].Value;
            if (tgRty == "f32")
            {
                varTypes[tg.Groups[1].Value] = "float4";
            }
            else if (handles.TryGetValue(tg.Groups[3].Value, out var tb)
                && srvNames.TryGetValue((tb.Reg, tb.Space), out var srvInfo)
                && srvInfo.ElemKind.StartsWith("uint", StringComparison.Ordinal))
            {
                varTypes[tg.Groups[1].Value] = "uint4";
            }
            else
            {
                varTypes[tg.Groups[1].Value] = "int4";
            }
            return;
        }
        Match tid = ThreadIdRegex().Match(inst);
        if (tid.Success) { varTypes[tid.Groups[1].Value] = "int"; return; }
        Match atom = AtomicBinOpRegex().Match(inst);
        if (atom.Success) { varTypes[atom.Groups[1].Value] = "int"; return; }
        Match ld = LoadRegex().Match(inst);
        if (ld.Success)
        {
            varTypes[ld.Groups[1].Value] = ld.Groups[3].Value == "3" ? "int" : HlslTypeFromLlvm(ld.Groups[2].Value);
            return;
        }
        Match bc = BitcastRegex().Match(inst);
        if (bc.Success) { varTypes[bc.Groups[1].Value] = HlslTypeFromLlvm(bc.Groups[4].Value); return; }
        Match cast = CastRegex().Match(inst);
        if (cast.Success) { varTypes[cast.Groups[1].Value] = cast.Groups[2].Value is "sitofp" or "uitofp" ? "float" : "int"; return; }
        Match sel = SelectRegex().Match(inst);
        if (sel.Success) { varTypes[sel.Groups[1].Value] = HlslTypeFromLlvm(sel.Groups[3].Value); return; }
        Match cmp = CmpRegex().Match(inst);
        if (cmp.Success) { varTypes[cmp.Groups[1].Value] = "bool"; return; }
        Match bin = BinaryOpRegex().Match(inst);
        if (bin.Success) { varTypes[bin.Groups[1].Value] = HlslTypeFromLlvm(bin.Groups[3].Value); return; }
        Match un = DxUnaryRegex().Match(inst);
        if (un.Success) { varTypes[un.Groups[1].Value] = "float"; return; }
        Match db = DxBinaryRegex().Match(inst);
        if (db.Success) { varTypes[db.Groups[1].Value] = db.Groups[2].Value == "f32" ? "float" : "int"; return; }
        Match dt = DxTertiaryRegex().Match(inst);
        if (dt.Success) { varTypes[dt.Groups[1].Value] = "float"; return; }
        Match dot2 = DxDot2Regex().Match(inst);
        if (dot2.Success) { varTypes[dot2.Groups[1].Value] = "float"; return; }
        Match dot3 = DxDot3Regex().Match(inst);
        if (dot3.Success) { varTypes[dot3.Groups[1].Value] = "float"; return; }
        Match dot4 = DxDot4Regex().Match(inst);
        if (dot4.Success) { varTypes[dot4.Groups[1].Value] = "float"; return; }
    }

    private static Dictionary<string, HashSet<string>> ComputePostDominators(List<BasicBlock> blocks, string exitLabel)
    {
        var allLabels = blocks.Select(b => b.Label).ToHashSet(StringComparer.Ordinal);
        var postDom = new Dictionary<string, HashSet<string>>(StringComparer.Ordinal);
        foreach (BasicBlock b in blocks)
            postDom[b.Label] = b.Label == exitLabel ? new HashSet<string>(StringComparer.Ordinal) { exitLabel } : new HashSet<string>(allLabels, StringComparer.Ordinal);
        bool changed = true;
        while (changed)
        {
            changed = false;
            for (int i = blocks.Count - 1; i >= 0; i--)
            {
                BasicBlock b = blocks[i];
                if (b.Label == exitLabel || b.Successors.Count == 0) continue;
                var next = new HashSet<string>(postDom[b.Successors[0]], StringComparer.Ordinal);
                for (int s = 1; s < b.Successors.Count; s++)
                    next.IntersectWith(postDom[b.Successors[s]]);
                next.Add(b.Label);
                if (!next.SetEquals(postDom[b.Label]))
                {
                    postDom[b.Label] = next;
                    changed = true;
                }
            }
        }
        return postDom;
    }

    private static List<string> BuildPostDominatorSpine(
        string entryLabel, string exitLabel,
        Dictionary<string, HashSet<string>> postDom,
        Dictionary<string, BasicBlock> blockByLabel)
    {
        var spine = new List<string> { entryLabel };
        string cur = entryLabel;
        while (cur != exitLabel)
        {
            var strict = postDom[cur].Where(lbl => lbl != cur).ToList();
            if (strict.Count == 0)
                throw new ConversionException($"Cannot find post-dominator from {cur} to {exitLabel}");
            // Immediate post-dominator is the strict post-dominator that is post-dominated by all other strict post-dominators
            // (i.e., has the largest postDom set, or equivalently earliest block Id among strict post-dominators).
            string ipdom = strict.OrderByDescending(lbl => postDom[lbl].Count).ThenBy(lbl => blockByLabel[lbl].Id).First();
            spine.Add(ipdom);
            cur = ipdom;
        }
        return spine;
    }

    private static List<string> CollectRegion(string startLabel, string stopLabel, Dictionary<string, BasicBlock> blockByLabel)
    {
        var visited = new HashSet<string>(StringComparer.Ordinal);
        var queue = new Queue<string>();
        queue.Enqueue(startLabel);
        visited.Add(startLabel);
        while (queue.Count > 0)
        {
            string cur = queue.Dequeue();
            foreach (string succ in blockByLabel[cur].Successors)
            {
                if (succ == stopLabel) continue;
                if (visited.Add(succ)) queue.Enqueue(succ);
            }
        }
        return visited.OrderBy(lbl => blockByLabel[lbl].Id).ToList();
    }

    private static string ParseResourceElemKind(string hlslType)
    {
        int lt = hlslType.IndexOf('<');
        int gt = hlslType.LastIndexOf('>');
        if (lt >= 0 && gt > lt)
        {
            string inner = hlslType[(lt + 1)..gt].Trim();
            return inner switch
            {
                "int" or "int2" or "int3" or "int4" => inner,
                "uint" or "uint2" or "uint3" or "uint4" => inner,
                "float" or "float2" or "float3" or "float4" => inner,
                "half" => "float",
                "half2" => "float2",
                "half3" => "float3",
                "half4" => "float4",
                _ => "float"
            };
        }
        if (hlslType.StartsWith("Texture", StringComparison.Ordinal))
            return "float4";
        return "float";
    }

    private static string ResolveGroupSharedPtr(string ptr, Dictionary<string, string> gepTargets,
        Dictionary<string, (string HlslName, int? ArrayLen)> groupsharedDecls)
    {
        if (gepTargets.TryGetValue(ptr, out string? target))
            return target;
        if (groupsharedDecls.TryGetValue(ptr, out var gs))
            return gs.HlslName;
        throw new ConversionException($"Unknown groupshared pointer: {ptr}");
    }

    private static string ResolveLocalPtr(
        string ptr,
        Dictionary<string, string> gepTargets,
        Dictionary<string, string> gepElemTypes,
        Dictionary<string, (string HlslName, string ElemType, int Count, bool IsArray)> localAllocas,
        string handleName,
        out string elemType)
    {
        if (gepTargets.TryGetValue(ptr, out string? target))
        {
            elemType = gepElemTypes.GetValueOrDefault(ptr, "");
            return target;
        }
        if (localAllocas.TryGetValue(ptr, out var alloca))
        {
            elemType = alloca.ElemType;
            return alloca.IsArray ? $"{alloca.HlslName}[0]" : alloca.HlslName;
        }
        throw new ConversionException($"Unknown local alloca pointer {ptr} in {handleName}");
    }

    private static int ParseSsaSortKey(string ssa) =>
        ssa.Length > 1 && int.TryParse(ssa.AsSpan(1), NumberStyles.Integer, CultureInfo.InvariantCulture, out int n)
            ? n
            : int.MaxValue;

    private static string HlslTypeFromAllocaElem(string ty) => ty switch
    {
        "float" => "float",
        "i32" => "int",
        "u32" => "uint",
        "i1" => "bool",
        _ => "int"
    };

    private static string CleanGroupSharedName(string rawSym)
    {
        // @"\01?GroupSharedIndex@@3PAIA" -> GroupSharedIndex
        Match m = Regex.Match(rawSym, @"\?([A-Za-z0-9_]+)@@");
        return m.Success ? m.Groups[1].Value : "GS_" + Math.Abs(rawSym.GetHashCode());
    }

    private static string HlslVar(string ssa) => "v_" + ssa.TrimStart('%');
    private static string HlslTypeFromLlvm(string ty) => ty switch { "float" => "float", "i1" => "bool", _ => "int" };

    private static string ResolveTyped(string tok, string hlslType) => hlslType switch
    {
        "float" => ResolveFloat(tok),
        "bool" => ResolveBool(tok),
        _ => ResolveInt(tok)
    };

    private static string ResolveFloat(string tok)
    {
        tok = tok.Trim();
        if (tok.StartsWith('%')) return HlslVar(tok);
        if (tok == "undef") return "0.0";
        if (tok.StartsWith("0x", StringComparison.OrdinalIgnoreCase))
        {
            ulong bits = Convert.ToUInt64(tok[2..], 16);
            double d = BitConverter.Int64BitsToDouble(unchecked((long)bits));
            return FormatFloat(d);
        }
        if (double.TryParse(tok, NumberStyles.Float, CultureInfo.InvariantCulture, out double v))
            return FormatFloat(v);
        return "0.0";
    }

    private static string ResolveInt(string tok)
    {
        tok = tok.Trim();
        if (tok.StartsWith('%')) return HlslVar(tok);
        if (tok == "undef") return "0";
        if (long.TryParse(tok, NumberStyles.Integer, CultureInfo.InvariantCulture, out long v))
        {
            int iv = unchecked((int)v);
            return iv == int.MinValue ? "(-2147483647 - 1)" : iv.ToString(CultureInfo.InvariantCulture);
        }
        return "0";
    }

    private static string ResolveBool(string tok)
    {
        tok = tok.Trim();
        if (tok.StartsWith('%')) return HlslVar(tok);
        return tok is "true" or "1" ? "true" : "false";
    }

    private static string FormatFloat(double d)
    {
        if (double.IsNaN(d)) return "asfloat(0x7fc00000)";
        if (double.IsPositiveInfinity(d)) return "asfloat(0x7f800000)";
        if (double.IsNegativeInfinity(d)) return "asfloat(0xff800000)";
        if (d == 0d) return BitConverter.DoubleToInt64Bits(d) < 0 ? "-0.0" : "0.0";
        float f = (float)d;
        string text = f.ToString("G9", CultureInfo.InvariantCulture);
        if (!text.Contains('.') && !text.Contains('E') && !text.Contains('e')) text += ".0";
        return text;
    }

    private static int ParseReg(string reg)
    {
        Match m = TrailingDigitsRegex().Match(reg);
        return m.Success ? int.Parse(m.Value, CultureInfo.InvariantCulture) : 0;
    }

    private static bool TryParseCreateHandle(string s, out string varName, out ResBind bind)
    {
        varName = ""; bind = default;
        Match m = CreateHandleRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        if (m.Groups[2].Value == "zeroinitializer") { bind = new ResBind(0, 0, 0); return true; }
        bind = new ResBind(
            int.Parse(m.Groups[5].Value, CultureInfo.InvariantCulture),
            int.Parse(m.Groups[3].Value, CultureInfo.InvariantCulture),
            int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture));
        return true;
    }

    private static bool TryParseAnnotateHandle(string s, out string varName, out string src)
    {
        varName = src = "";
        Match m = AnnotateHandleRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        src = m.Groups[2].Value;
        return true;
    }

    private static bool TryParseCBufferLoad(string s, out string varName, out string handle, out int row, out string rty)
    {
        varName = handle = rty = ""; row = 0;
        Match m = CBufferLoadRegex().Match(s);
        if (!m.Success) return false;
        varName = m.Groups[1].Value;
        rty = m.Groups[2].Value;
        handle = m.Groups[3].Value;
        row = int.Parse(m.Groups[4].Value, CultureInfo.InvariantCulture);
        return true;
    }

    private static bool TryParseAlloca(string s, out string varName, out string elemType, out int count, out bool isArray)
    {
        varName = elemType = ""; count = 1; isArray = false;
        Match mArr = AllocaArrayRegex().Match(s);
        if (mArr.Success)
        {
            varName = mArr.Groups[1].Value;
            count = int.Parse(mArr.Groups[2].Value, CultureInfo.InvariantCulture);
            elemType = HlslTypeFromAllocaElem(mArr.Groups[3].Value);
            isArray = true;
            return true;
        }
        Match mScalar = AllocaScalarRegex().Match(s);
        if (mScalar.Success)
        {
            varName = mScalar.Groups[1].Value;
            elemType = HlslTypeFromAllocaElem(mScalar.Groups[2].Value);
            count = 1;
            isArray = false;
            return true;
        }
        return false;
    }

    private static bool IsGepInstruction(string s) => s.Contains(" = getelementptr ", StringComparison.Ordinal);

    private static bool TryParseGep(
        string s,
        Dictionary<string, (string HlslName, int? ArrayLen)> groupsharedDecls,
        Dictionary<string, (string HlslName, string ElemType, int Count, bool IsArray)> localAllocas,
        Dictionary<string, string> gepTargets,
        Dictionary<string, string> gepElemTypes,
        Dictionary<string, (string ArrayName, string IndexExpr)> gepBaseIndex,
        string handleName)
    {
        if (!IsGepInstruction(s)) return false;

        // 1. addrspace(3) groupshared array GEP
        Match mGs = GepRegex().Match(s);
        if (mGs.Success)
        {
            string varName = mGs.Groups[1].Value;
            string sym = mGs.Groups[2].Value;
            string idxExpr = $"uint({ResolveInt(mGs.Groups[3].Value)})";
            string gsName = groupsharedDecls[sym].HlslName;
            gepTargets[varName] = $"{gsName}[{idxExpr}]";
            gepElemTypes[varName] = "uint";
            gepBaseIndex[varName] = (gsName, idxExpr);
            return true;
        }

        // 2. addrspace(0) local alloca array GEP: getelementptr [inbounds] [N x T], [N x T]* %base, i32 0, i32 %idx
        Match mArr = GepLocalArrayRegex().Match(s);
        if (mArr.Success)
        {
            string varName = mArr.Groups[1].Value;
            string baseVar = mArr.Groups[3].Value;
            string idxExpr = ResolveInt(mArr.Groups[4].Value);
            if (!localAllocas.TryGetValue(baseVar, out var alloca))
                throw new ConversionException($"Unknown local alloca base {baseVar} in GEP of {handleName}: {s}");
            gepTargets[varName] = $"{alloca.HlslName}[{idxExpr}]";
            gepElemTypes[varName] = alloca.ElemType;
            gepBaseIndex[varName] = (alloca.HlslName, idxExpr);
            return true;
        }

        // 3. Element-pointer / chained GEP: getelementptr [inbounds] T, T* %base, i32 %idx
        Match mElem = GepElemRegex().Match(s);
        if (mElem.Success)
        {
            string varName = mElem.Groups[1].Value;
            string llvmTy = mElem.Groups[2].Value;
            string baseVar = mElem.Groups[3].Value;
            string idxExpr = ResolveInt(mElem.Groups[4].Value);
            if (localAllocas.TryGetValue(baseVar, out var alloca))
            {
                if (alloca.IsArray)
                {
                    gepTargets[varName] = $"{alloca.HlslName}[{idxExpr}]";
                    gepBaseIndex[varName] = (alloca.HlslName, idxExpr);
                }
                else
                {
                    gepTargets[varName] = alloca.HlslName;
                }
                gepElemTypes[varName] = alloca.ElemType;
                return true;
            }
            if (gepTargets.TryGetValue(baseVar, out string? existingTarget))
            {
                if (idxExpr == "0")
                {
                    gepTargets[varName] = existingTarget;
                    if (gepBaseIndex.TryGetValue(baseVar, out var bi))
                        gepBaseIndex[varName] = bi;
                }
                else if (gepBaseIndex.TryGetValue(baseVar, out var bi))
                {
                    string combined = bi.IndexExpr == "0" ? idxExpr : $"({bi.IndexExpr} + {idxExpr})";
                    gepTargets[varName] = $"{bi.ArrayName}[{combined}]";
                    gepBaseIndex[varName] = (bi.ArrayName, combined);
                }
                else
                {
                    gepTargets[varName] = existingTarget;
                }
                gepElemTypes[varName] = gepElemTypes.GetValueOrDefault(baseVar, HlslTypeFromAllocaElem(llvmTy));
                return true;
            }
            throw new ConversionException($"Unknown GEP base pointer {baseVar} in {handleName}: {s}");
        }

        throw new ConversionException($"Unsupported DXIL getelementptr in {handleName}: {s}");
    }

    private static bool TryParsePhi(string s, out PhiEntry entry)
    {
        entry = null!;
        Match m = PhiHeadRegex().Match(s);
        if (!m.Success) return false;
        var incoming = new List<(string, string)>();
        foreach (Match p in PhiPairRegex().Matches(m.Groups[3].Value))
            incoming.Add((p.Groups[1].Value.Trim(), p.Groups[2].Value.Trim()));
        entry = new PhiEntry(m.Groups[1].Value, m.Groups[2].Value, incoming);
        return true;
    }

    private static bool TryParseCondBranch(string s, out string cond, out string trueLbl, out string falseLbl)
    {
        cond = trueLbl = falseLbl = "";
        Match m = CondBranchRegex().Match(s);
        if (!m.Success) return false;
        cond = m.Groups[1].Value;
        trueLbl = m.Groups[2].Value;
        falseLbl = m.Groups[3].Value;
        return true;
    }

    private static bool TryParseUncondBranch(string s, out string target)
    {
        target = "";
        Match m = UncondBranchRegex().Match(s);
        if (!m.Success) return false;
        target = m.Groups[1].Value;
        return true;
    }

    [GeneratedRegex(@"\d+$")] private static partial Regex TrailingDigitsRegex();
    [GeneratedRegex(@"^;\s*<label>:(\d+)")] private static partial Regex LabelRegex();
    [GeneratedRegex(@"label\s+(%\d+)")] private static partial Regex BranchTargetRegex();
    [GeneratedRegex(@"^br\s+i1\s+([^,]+),\s*label\s+(%\d+),\s*label\s+(%\d+)")] private static partial Regex CondBranchRegex();
    [GeneratedRegex(@"^br\s+label\s+(%\d+)")] private static partial Regex UncondBranchRegex();
    [GeneratedRegex(@"^(@""[^""]+"")\s*=\s*external\s+addrspace\(3\)\s+global\s+\[(\d+)\s+x\s+i32\]")] private static partial Regex GroupSharedArrayRegex();
    [GeneratedRegex(@"^(@""[^""]+"")\s*=\s*external\s+addrspace\(3\)\s+global\s+i32\b")] private static partial Regex GroupSharedScalarRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.Handle\s+@dx\.op\.createHandleFromBinding\(i32\s+217,\s*%dx\.types\.ResBind\s+(\{ i32 (\d+), i32 \d+, i32 (\d+), i8 (\d+) \}|zeroinitializer)")] private static partial Regex CreateHandleRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.Handle\s+@dx\.op\.annotateHandle\(i32\s+216,\s*%dx\.types\.Handle\s+(%\d+),")] private static partial Regex AnnotateHandleRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.CBufRet\.(\w+)\s+@dx\.op\.cbufferLoadLegacy\.\w+\(i32\s+59,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+(\d+)\)")] private static partial Regex CBufferLoadRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.CBufRet\.(\w+)\s+@dx\.op\.cbufferLoadLegacy\.\w+\(i32\s+59,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+(%\d+)\)")] private static partial Regex DynamicCBufferLoadRegex();
    [GeneratedRegex(@"^(%\w+)\s*=\s*alloca\s+\[(\d+)\s+x\s+(\w+)\]")] private static partial Regex AllocaArrayRegex();
    [GeneratedRegex(@"^(%\w+)\s*=\s*alloca\s+(\w+)\b")] private static partial Regex AllocaScalarRegex();
    [GeneratedRegex(@"^(%\w+)\s*=\s*getelementptr\s+(?:inbounds\s+)?\[\d+\s+x\s+i32\],\s*\[\d+\s+x\s+i32\]\s+addrspace\(3\)\*\s+(@""[^""]+""),\s*i32\s+0,\s*i32\s+([^\s,;]+)")] private static partial Regex GepRegex();
    [GeneratedRegex(@"^(%\w+)\s*=\s*getelementptr\s+(?:inbounds\s+)?\[\d+\s+x\s+(\w+)\],\s*\[\d+\s+x\s+\w+\]\*\s+(%\w+),\s*i32\s+0,\s*i32\s+([^\s,;]+)")] private static partial Regex GepLocalArrayRegex();
    [GeneratedRegex(@"^(%\w+)\s*=\s*getelementptr\s+(?:inbounds\s+)?(\w+),\s*\w+\*\s+(%\w+),\s*i32\s+([^\s,;]+)")] private static partial Regex GepElemRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*phi\s+(\w+)\s+(.+)$")] private static partial Regex PhiHeadRegex();
    [GeneratedRegex(@"\[\s*([^,\]]+),\s*(%\d+)\s*\]")] private static partial Regex PhiPairRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+i32\s+@dx\.op\.(threadId|threadIdInGroup)\.i32\(i32\s+\d+,\s*i32\s+(\d+)\)")] private static partial Regex ThreadIdRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*extractvalue\s+(%dx\.types\.\S+)\s+(%\d+),\s*(\d+)")] private static partial Regex ExtractValueRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.(\w+)\s+@dx\.op\.bufferLoad\.\w+\(i32\s+68,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+([^,]+),")] private static partial Regex BufferLoadRegex();
    [GeneratedRegex(@"^call\s+void\s+@dx\.op\.bufferStore\.(\w+)\(i32\s+69,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+([^,]+),\s*i32\s+[^,]+,\s*\w+\s+([^,]+),")] private static partial Regex BufferStoreRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+i32\s+@dx\.op\.atomicBinOp\.i32\(i32\s+78,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+(\d+),\s*i32\s+([^,]+),\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+([^)]+)\)")] private static partial Regex AtomicBinOpRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.(\w+)\s+@dx\.op\.textureLoad\.\w+\(i32\s+66,\s*%dx\.types\.Handle\s+(%\d+),\s*i32\s+([^,]+),\s*i32\s+([^,]+),\s*i32\s+([^,]+),\s*i32\s+([^,]+),")] private static partial Regex TextureLoadRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.f32\s+@dx\.op\.sampleLevel\.f32\(i32\s+62,\s*%dx\.types\.Handle\s+(%\d+),\s*%dx\.types\.Handle\s+(%\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*i32\s+[^,]+,\s*float\s+([^)]+)\)")] private static partial Regex SampleLevelRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+%dx\.types\.ResRet\.(\w+)\s+@dx\.op\.textureGather\.\w+\(i32\s+73,\s*%dx\.types\.Handle\s+(%\d+),\s*%dx\.types\.Handle\s+(%\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*i32\s+([^,]+),\s*i32\s+([^,]+),\s*i32\s+([^)]+)\)")] private static partial Regex TextureGatherRegex();
    [GeneratedRegex(@"^(%\w+)\s*=\s*load\s+(\w+),\s*\w+(?:\s+addrspace\((\d+)\))?\*\s+([^,\s;]+)")] private static partial Regex LoadRegex();
    [GeneratedRegex(@"^store\s+(\w+)\s+([^,]+),\s*\w+(?:\s+addrspace\((\d+)\))?\*\s+([^,\s;]+)")] private static partial Regex StoreRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*bitcast\s+(\w+)\s+(\S+)\s+to\s+(\w+)")] private static partial Regex BitcastRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(zext|sext|sitofp|uitofp|fptosi|fptoui)\s+(\w+)\s+(\S+)\s+to\s+\w+")] private static partial Regex CastRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*select\s+i1\s+([^,]+),\s*(\w+)\s+([^,]+),\s*\w+\s+([^\s;]+)")] private static partial Regex SelectRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(fcmp|icmp)\s+(?:fast\s+)*(\w+)\s+(float|i32)\s+([^,]+),\s*([^\s;]+)")] private static partial Regex CmpRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*(fadd|fsub|fmul|fdiv|add|sub|mul|sdiv|udiv|srem|urem|and|or|xor|shl|lshr|ashr)\s+(?:fast\s+|nsw\s+|nuw\s+)*(float|i32|i1)\s+([^,]+),\s*([^\s;]+)")] private static partial Regex BinaryOpRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.unary\.f32\(i32\s+(\d+),\s*float\s+([^)]+)\)")] private static partial Regex DxUnaryRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+\w+\s+@dx\.op\.binary\.(\w+)\(i32\s+(\d+),\s*\w+\s+([^,]+),\s*\w+\s+([^)]+)\)")] private static partial Regex DxBinaryRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.tertiary\.f32\(i32\s+(\d+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")] private static partial Regex DxTertiaryRegex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.dot2\.f32\(i32\s+54,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")] private static partial Regex DxDot2Regex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.dot3\.f32\(i32\s+55,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")] private static partial Regex DxDot3Regex();
    [GeneratedRegex(@"^(%\d+)\s*=\s*call\s+float\s+@dx\.op\.dot4\.f32\(i32\s+56,\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^,]+),\s*float\s+([^)]+)\)")] private static partial Regex DxDot4Regex();
}
