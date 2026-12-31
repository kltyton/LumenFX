using LumenFx.Compiler.Unreal.Cooked;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Materials.Cooked;

internal sealed record CookedMaterialTextureSlot(
    int Slot, string Name, int TextureIndex, string SamplerSource, int TextureTypeGroup = 0,
    string? ScopedName = null);

internal sealed record CookedMaterialNumericDefault(int Index, string Name, string Type, double[] Values);

internal sealed record CookedMaterialShaderEntry(
    string VertexFactory,
    string ShaderType,
    string Frequency,
    string DxilLlPath,
    string DetectedMaterialCb,
    JArray Inputs,
    JArray Resources,
    JObject BindingInfo,
    string ShaderMapHash = "");

internal sealed record CookedMaterialSpec(
    string Name,
    string Package,
    string ClassName,
    string BlendMode,
    string ShadingModel,
    bool TwoSided,
    double OpacityMaskClip,
    int MaterialCbRowsExpected,
    bool HasStaticParametersMetadata,
    IReadOnlyDictionary<string, bool> StaticSwitches,
    IReadOnlyDictionary<string, string> PreshaderCbMap,
    IReadOnlyList<CookedMaterialTextureSlot> Textures,
    IReadOnlyList<CookedMaterialNumericDefault> NumericParameters,
    IReadOnlyList<CookedMaterialShaderEntry> Shaders,
    IReadOnlyDictionary<string, string> DefaultTextureParameters,
    IReadOnlyList<string> DefaultReferencedTextures,
    string SourceReportPath = "",
    string ShaderMapHash = "",
    IReadOnlyList<string>? ParameterCollections = null,
    IReadOnlyList<string>? SourceDirectories = null,
    IReadOnlyDictionary<string, int>? PreshaderParameterIndices = null,
    int PreshaderRowOffset = 0)
{
    internal IReadOnlyList<string> EffectiveParameterCollections => ParameterCollections ?? Array.Empty<string>();
    internal IReadOnlyList<string> EffectiveSourceDirectories => SourceDirectories ?? Array.Empty<string>();
    internal IReadOnlyDictionary<string, int> EffectivePreshaderParameterIndices => PreshaderParameterIndices ?? new Dictionary<string, int>();
}

/// <summary>Catalog of delivered cooked compiled materials (*.material_dxil.json / *.decompiled.json + *.dxil.ll / *.idxc.ll).</summary>
internal sealed class CookedMaterialCatalog
{
    private readonly Dictionary<string, CookedMaterialSpec> byKey = new(StringComparer.OrdinalIgnoreCase);

    private CookedMaterialCatalog() { }

    internal static CookedMaterialCatalog Load(string directory) => Load(new[] { directory });

    internal static CookedMaterialCatalog Load(IEnumerable<string> directories)
    {
        var catalog = new CookedMaterialCatalog();
        var roots = new List<string>();
        foreach (string rawDir in directories)
        {
            foreach (string part in rawDir.Split(';', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
            {
                string fullRoot = Path.GetFullPath(part);
                if (!Directory.Exists(fullRoot))
                    throw new DirectoryNotFoundException($"Cooked material directory not found: {fullRoot}");
                if (!roots.Contains(fullRoot, StringComparer.OrdinalIgnoreCase))
                    roots.Add(fullRoot);
            }
        }

        // Also index sibling compiled_shaders / decompiled_shaders directories if the caller passed one side of a split delivery tree.
        var shaderSearchRoots = new List<string>(roots);
        foreach (string root in roots)
        {
            string? parent = Path.GetDirectoryName(root);
            string leaf = Path.GetFileName(root);
            if (!string.IsNullOrEmpty(parent) && string.Equals(leaf, "decompiled_shaders", StringComparison.OrdinalIgnoreCase))
            {
                string siblingCompiled = Path.Combine(parent, "compiled_shaders");
                if (Directory.Exists(siblingCompiled) && !shaderSearchRoots.Contains(siblingCompiled, StringComparer.OrdinalIgnoreCase))
                    shaderSearchRoots.Add(siblingCompiled);
            }
        }

        var shaderDirsByStem = IndexShaderDirectories(shaderSearchRoots);
        var looseShadersByStem = IndexLoosePixelShaders(shaderSearchRoots);
        foreach (string fullRoot in roots)
        {
            var reportPaths = Directory.EnumerateFiles(fullRoot, "*.material_dxil.json", SearchOption.AllDirectories)
                .Concat(Directory.EnumerateFiles(fullRoot, "*.decompiled.json", SearchOption.AllDirectories))
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .OrderBy(p => p, StringComparer.OrdinalIgnoreCase);

            foreach (string jsonPath in reportPaths)
                catalog.MergeAndRegister(ParseSpec(jsonPath, shaderDirsByStem, looseShadersByStem));
        }
        return catalog;
    }

    internal CookedMaterialSpec? TryFind(string objectPath, string packageName, string materialName)
    {
        foreach (string key in UnrealMountPath.CandidateKeys(objectPath, packageName, materialName))
            if (byKey.TryGetValue(key, out var spec)) return spec;
        return null;
    }

    internal IEnumerable<CookedMaterialSpec> FindByShaderMapHash(string shaderMapHash)
    {
        if (string.IsNullOrWhiteSpace(shaderMapHash))
            yield break;
        var yielded = new HashSet<CookedMaterialSpec>();
        foreach (CookedMaterialSpec spec in byKey.Values)
        {
            if (yielded.Contains(spec)) continue;
            bool match = string.Equals(spec.ShaderMapHash, shaderMapHash, StringComparison.OrdinalIgnoreCase)
                || spec.Shaders.Any(s => string.Equals(s.ShaderMapHash, shaderMapHash, StringComparison.OrdinalIgnoreCase));
            if (match && yielded.Add(spec))
                yield return spec;
        }
    }

    internal IEnumerable<CookedMaterialSpec> AllDistinctSpecs()
    {
        var yielded = new HashSet<CookedMaterialSpec>();
        foreach (CookedMaterialSpec spec in byKey.Values)
        {
            if (yielded.Add(spec))
                yield return spec;
        }
    }

    private static CookedMaterialSpec ParseSpec(
        string jsonPath,
        IReadOnlyDictionary<string, List<string>> shaderDirsByStem,
        IReadOnlyDictionary<string, List<(string Vf, string ShaderType, string Path, int ResourceRank)>> looseShadersByStem)
    {
        JObject doc = JObject.Parse(File.ReadAllText(jsonPath));
        string fileStem = Path.GetFileName(jsonPath);
        if (fileStem.EndsWith(".material_dxil.json", StringComparison.OrdinalIgnoreCase))
            fileStem = fileStem[..^".material_dxil.json".Length];
        else if (fileStem.EndsWith(".decompiled.json", StringComparison.OrdinalIgnoreCase))
            fileStem = fileStem[..^".decompiled.json".Length];

        string name = doc.Value<string>("name") ?? fileStem;
        string package = doc.Value<string>("package") ?? "";
        string className = doc.Value<string>("class") ?? "Material";
        JObject? bpo = doc["base_property_overrides"] as JObject;
        string blendMode = ResolveBlendMode(doc["blend_mode"], bpo?["BlendMode"]);
        string shadingModel = ResolveShadingModel(doc["shading_model"], bpo?["ShadingModel"]);
        bool twoSided = doc.Value<bool?>("two_sided") ?? bpo?.Value<bool?>("TwoSided") ?? false;
        double opacityMaskClip = doc.Value<double?>("opacity_mask_clip") ?? bpo?.Value<double?>("OpacityMaskClipValue") ?? 0.3333;
        int rowsExpected = doc.Value<int?>("material_cb_rows_expected") ?? 0;
        int preshaderRowOffset = doc.Value<int?>("preshader_row_offset") ?? 0;
        string shaderMapHash = doc.Value<string>("shader_map_hash") ?? doc.Value<string>("shadermap_hash") ?? "";

        bool hasStaticMeta = doc["static_parameters"] is JObject;
        var staticSwitches = new Dictionary<string, bool>(StringComparer.OrdinalIgnoreCase);
        if (doc["static_parameters"] is JObject spObj && spObj["StaticSwitchParameters"] is JArray swArr)
        {
            foreach (JObject entry in swArr.OfType<JObject>())
            {
                if (entry.Value<bool?>("bOverride") != true) continue;
                var info = entry["ParameterInfo"] as JObject ?? entry;
                string? swName = info.Value<string>("Name");
                if (string.IsNullOrWhiteSpace(swName)) continue;
                string key = MaterialCompiler.CookedSwitchKey(swName, info["Association"], info.Value<int?>("Index") ?? -1);
                staticSwitches[key] = entry.Value<bool?>("Value") ?? false;
            }
        }

        var preshader = new Dictionary<string, string>(StringComparer.Ordinal);
        if (doc["preshader_cb_map"] is JObject map)
        {
            foreach (JProperty prop in map.Properties())
                preshader[prop.Name] = prop.Value.Value<string>() ?? "";
        }

        var preshaderParameterIndices = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        if (doc["preshader_parameter_indices"] is JObject parameterIndices)
        {
            foreach (JProperty prop in parameterIndices.Properties())
            {
                if (prop.Value.Type == JTokenType.Integer)
                    preshaderParameterIndices[prop.Name] = prop.Value.Value<int>();
            }
        }

        var textures = new List<CookedMaterialTextureSlot>();
        foreach (JObject group in doc["textures"] as JArray ?? new JArray())
        {
            int groupId = group.Value<int?>("texture_type_group") ?? 0;
            if (groupId is not (0 or 1 or 4 or 5)) continue;
            foreach (JObject entry in group["entries"] as JArray ?? new JArray())
            {
                string slotName = entry.Value<string>("name") ?? $"Tex_{textures.Count}";
                string? scoped = TextureScope(slotName, entry["association"], entry.Value<int?>("layer_index"));
                textures.Add(new CookedMaterialTextureSlot(
                    entry.Value<int>("slot"),
                    slotName,
                    entry.Value<int?>("texture_index") ?? -1,
                    entry.Value<string>("sampler_source") ?? "SSM_FromTextureAsset",
                    groupId, scoped));
            }
        }

        var numeric = new List<CookedMaterialNumericDefault>();
        foreach (JObject param in doc["numeric_parameters"] as JArray ?? new JArray())
        {
            string paramType = param.Value<string>("type") ?? "Scalar";
            double[] values;
            if (paramType == "Vector" && param["default_value"] is JObject vec)
            {
                values = new[]
                {
                    vec.Value<double?>("R") ?? 0d,
                    vec.Value<double?>("G") ?? 0d,
                    vec.Value<double?>("B") ?? 0d,
                    vec.Value<double?>("A") ?? 0d
                };
            }
            else
            {
                values = new[] { param["default_value"]?.Value<double>() ?? 0d };
            }
            numeric.Add(new CookedMaterialNumericDefault(
                param.Value<int?>("index") ?? numeric.Count,
                param.Value<string>("name") ?? "",
                paramType,
                values));
        }

        var shaders = new List<CookedMaterialShaderEntry>();
        string baseDir = Path.GetDirectoryName(jsonPath)!;
        foreach (JObject s in doc["shaders_analyzed"] as JArray ?? new JArray())
        {
            string rawLl = s.Value<string>("dxil_ll") ?? "";
            string resolvedLl = ResolveDxilPath(rawLl, baseDir);
            string entryHash = s.Value<string>("shader_map_hash") ?? s.Value<string>("shadermap_hash") ?? shaderMapHash;
            shaders.Add(new CookedMaterialShaderEntry(
                s.Value<string>("vf") ?? "",
                s.Value<string>("shader_type") ?? "",
                s.Value<string>("frequency") ?? "",
                resolvedLl,
                s.Value<string>("detected_material_cb") ?? "",
                s["inputs"] as JArray ?? new JArray(),
                s["resources"] as JArray ?? new JArray(),
                s["binding_info"] as JObject ?? new JObject(),
                entryHash));
        }

        DiscoverSiblingCompanionPixelShaders(baseDir, name, shaderMapHash, shaderDirsByStem, looseShadersByStem, shaders);

        var (defaultTexParams, defaultRefTexs, paramCollections) = TryLoadSiblingFullExportMetadata(
            name, baseDir, shaders, textures.Any(slot => slot.ScopedName is not null));

        return new CookedMaterialSpec(
            name, package, className, blendMode, shadingModel, twoSided, opacityMaskClip, rowsExpected,
            hasStaticMeta, staticSwitches, preshader, textures, numeric, shaders,
            defaultTexParams, defaultRefTexs, Path.GetFullPath(jsonPath), shaderMapHash, paramCollections,
            new[] { Path.GetFullPath(baseDir) }, preshaderParameterIndices, preshaderRowOffset);
    }

    private static Dictionary<string, List<string>> IndexShaderDirectories(IEnumerable<string> roots)
    {
        var map = new Dictionary<string, List<string>>(StringComparer.OrdinalIgnoreCase);
        foreach (string root in roots)
        {
            IEnumerable<string> dirs;
            try
            {
                dirs = Directory.EnumerateDirectories(CookedDxilDisassembler.ToLongPath(root), "*_shaders_r*", SearchOption.AllDirectories);
            }
            catch
            {
                continue;
            }
            foreach (string dir in dirs)
            {
                string folderName = Path.GetFileName(dir);
                int idx = folderName.LastIndexOf("_shaders_r", StringComparison.OrdinalIgnoreCase);
                if (idx <= 0) continue;
                string stem = folderName[..idx];
                if (!map.TryGetValue(stem, out var list))
                {
                    list = new List<string>();
                    map[stem] = list;
                }
                if (!list.Contains(dir, StringComparer.OrdinalIgnoreCase))
                    list.Add(dir);
            }
        }
        return map;
    }

    private static Dictionary<string, List<(string Vf, string ShaderType, string Path, int ResourceRank)>> IndexLoosePixelShaders(IEnumerable<string> roots)
    {
        var map = new Dictionary<string, List<(string Vf, string ShaderType, string Path, int ResourceRank)>>(StringComparer.OrdinalIgnoreCase);
        foreach (string root in roots)
        {
            string longRoot = CookedDxilDisassembler.ToLongPath(root);
            if (!Directory.Exists(longRoot)) continue;
            foreach (string pattern in new[] { "*.dxil.ll", "*.dxil" })
            {
                IEnumerable<string> files;
                try
                {
                    files = Directory.EnumerateFiles(longRoot, pattern, SearchOption.AllDirectories);
                }
                catch
                {
                    continue;
                }
                foreach (string shaderPath in files)
                {
                    if (!TryParseNamedDeliveryPixelShader(Path.GetFileName(shaderPath), out string matStem, out string vf, out string shaderType, out int resRank))
                        continue;
                    if (!map.TryGetValue(matStem, out var list))
                    {
                        list = new List<(string, string, string, int)>();
                        map[matStem] = list;
                    }
                    list.Add((vf, shaderType, shaderPath, resRank));
                }
            }
        }
        return map;
    }

    private static bool TryParseNamedDeliveryPixelShader(
        string fileName,
        out string materialStem,
        out string vf,
        out string shaderType,
        out int resourceRank)
    {
        materialStem = vf = shaderType = "";
        resourceRank = 0;

        string stem = fileName;
        if (stem.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase))
            stem = stem[..^".dxil.ll".Length];
        else if (stem.EndsWith(".dxil", StringComparison.OrdinalIgnoreCase))
            stem = stem[..^".dxil".Length];
        else
            return false;

        // Format A: <MaterialName>_r<N>_<VfTag>_<ShaderType>_p<P>_res<R>_PS
        // e.g. M_FX_DecalLit_001_r0_TopLevel_FDeferredDecalPS_p0_res46_PS
        if (stem.EndsWith("_PS", StringComparison.OrdinalIgnoreCase))
        {
            var m = System.Text.RegularExpressions.Regex.Match(
                stem,
                @"^(.+)_r(\d+)_(TopLevel|MaterialRoot|LocalVF|NiagaraSpriteVF|NiagaraMeshVF|NiagaraRibbonVF)_([A-Za-z0-9_]+)_p\d+_res\d+_PS$",
                System.Text.RegularExpressions.RegexOptions.IgnoreCase);
            if (m.Success)
            {
                materialStem = m.Groups[1].Value;
                resourceRank = int.Parse(m.Groups[2].Value, System.Globalization.CultureInfo.InvariantCulture);
                vf = m.Groups[3].Value.ToLowerInvariant() switch
                {
                    "toplevel" or "materialroot" => "MaterialRoot",
                    "localvf" => "FLocalVertexFactory",
                    "niagaraspritevf" => "FNiagaraSpriteVertexFactory",
                    "niagarameshvf" => "FNiagaraMeshVertexFactory",
                    "niagararibbonvf" => "FNiagaraRibbonVertexFactory",
                    _ => ""
                };
                shaderType = m.Groups[4].Value;
                return !string.IsNullOrEmpty(vf) && !string.IsNullOrEmpty(shaderType);
            }
        }

        // Format B: <MaterialName>[_r<N>]_DecalTop
        var mDecalTop = System.Text.RegularExpressions.Regex.Match(
            stem,
            @"^(.+?)(?:_r(\d+))?_DecalTop$",
            System.Text.RegularExpressions.RegexOptions.IgnoreCase);
        if (mDecalTop.Success)
        {
            materialStem = mDecalTop.Groups[1].Value;
            resourceRank = mDecalTop.Groups[2].Success
                ? int.Parse(mDecalTop.Groups[2].Value, System.Globalization.CultureInfo.InvariantCulture)
                : 0;
            vf = "MaterialRoot";
            shaderType = "FDeferredDecalPS";
            return true;
        }

        return false;
    }

    private static void DiscoverSiblingCompanionPixelShaders(
        string baseDir,
        string materialName,
        string shaderMapHash,
        IReadOnlyDictionary<string, List<string>> shaderDirsByStem,
        IReadOnlyDictionary<string, List<(string Vf, string ShaderType, string Path, int ResourceRank)>> looseShadersByStem,
        List<CookedMaterialShaderEntry> shaders)
    {
        var searchDirs = new List<string>();
        if (Directory.Exists(baseDir))
            searchDirs.Add(baseDir);
        if (shaderDirsByStem.TryGetValue(materialName, out var indexedDirs))
        {
            foreach (string d in indexedDirs)
            {
                if (!searchDirs.Contains(d, StringComparer.OrdinalIgnoreCase))
                    searchDirs.Add(d);
            }
        }
        if (searchDirs.Count == 0) return;

        var existingKeys = new HashSet<(string Vf, string ShaderType)>();
        var existingPaths = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (CookedMaterialShaderEntry s in shaders)
        {
            if (CookedDxilDisassembler.PathExists(s.DxilLlPath))
            {
                existingKeys.Add((s.VertexFactory.ToUpperInvariant(), s.ShaderType.ToUpperInvariant()));
                existingPaths.Add(Path.GetFullPath(s.DxilLlPath));
            }
        }

        // First scan pre-disassembled *.dxil.ll, then fall back to raw *.dxil binaries (lazily disassembled via dxc -dumpbin on compile).
        foreach (string pattern in new[] { "*.dxil.ll", "*.dxil" })
        {
            foreach (string dir in searchDirs)
            {
                string longDir = CookedDxilDisassembler.ToLongPath(dir);
                if (!Directory.Exists(longDir)) continue;
                IEnumerable<string> files;
                try
                {
                    files = Directory.EnumerateFiles(longDir, pattern, SearchOption.TopDirectoryOnly)
                        .OrderBy(p => p, StringComparer.OrdinalIgnoreCase);
                }
                catch
                {
                    continue;
                }
                foreach (string shaderPath in files)
                {
                    string fileName = Path.GetFileName(shaderPath);
                    string stem = fileName;
                    if (stem.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase))
                        stem = stem[..^".dxil.ll".Length];
                    else if (stem.EndsWith(".dxil", StringComparison.OrdinalIgnoreCase))
                        stem = stem[..^".dxil".Length];
                    else
                        continue;

                    string? vf = null;
                    string? shaderType = null;
                    if (stem.Contains("__", StringComparison.Ordinal))
                    {
                        string[] parts = stem.Split("__", StringSplitOptions.RemoveEmptyEntries);
                        if (parts.Length >= 3 && string.Equals(parts[2], "SF_Pixel", StringComparison.OrdinalIgnoreCase))
                        {
                            vf = parts[0];
                            shaderType = parts[1];
                        }
                    }
                    else
                    {
                        int dash = stem.IndexOf('-');
                        if (dash > 0 && dash + 1 < stem.Length)
                        {
                            string prefix = stem[..dash];
                            string pass = stem[(dash + 1)..];
                            if (pass.Contains("PS", StringComparison.OrdinalIgnoreCase) && !pass.Contains("VS", StringComparison.OrdinalIgnoreCase))
                            {
                                vf = prefix.ToLowerInvariant() switch
                                {
                                    "mesh" => "FNiagaraMeshVertexFactory",
                                    "sprite" => "FNiagaraSpriteVertexFactory",
                                    "ribbon" => "FNiagaraRibbonVertexFactory",
                                    "local" => "FLocalVertexFactory",
                                    _ => null
                                };
                                shaderType = pass;
                            }
                        }
                    }

                    if (string.IsNullOrWhiteSpace(vf) || string.IsNullOrWhiteSpace(shaderType))
                        continue;

                    var key = (vf.ToUpperInvariant(), shaderType.ToUpperInvariant());
                    if (existingKeys.Contains(key)) continue;
                    if (existingPaths.Contains(shaderPath)) continue;

                    shaders.Add(new CookedMaterialShaderEntry(
                        vf,
                        shaderType,
                        "SF_Pixel",
                        shaderPath,
                        "",
                        new JArray(),
                        new JArray(),
                        new JObject(),
                        shaderMapHash));
                    existingKeys.Add(key);
                    existingPaths.Add(shaderPath);
                }
            }
        }

        // Also register loose named delivery shaders (e.g., xieshan_decals/<Material>_r0_TopLevel_FDeferredDecalPS_*.dxil.ll).
        if (looseShadersByStem.TryGetValue(materialName, out var looseEntries))
        {
            foreach (var entry in looseEntries
                .OrderBy(e => e.Path.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase) ? 0 : 1)
                .ThenBy(e => e.ResourceRank)
                .ThenBy(e => e.Path, StringComparer.OrdinalIgnoreCase))
            {
                var key = (entry.Vf.ToUpperInvariant(), entry.ShaderType.ToUpperInvariant());
                if (existingKeys.Contains(key)) continue;
                if (existingPaths.Contains(entry.Path)) continue;
                shaders.Add(new CookedMaterialShaderEntry(
                    entry.Vf,
                    entry.ShaderType,
                    "SF_Pixel",
                    entry.Path,
                    "",
                    new JArray(),
                    new JArray(),
                    new JObject(),
                    shaderMapHash));
                existingKeys.Add(key);
                existingPaths.Add(entry.Path);
            }
        }
    }

    private static string ResolveDxilPath(string rawLl, string baseDir)
    {
        if (string.IsNullOrWhiteSpace(rawLl)) return "";
        if (CookedDxilDisassembler.PathExists(rawLl)) return CookedDxilDisassembler.ToLongPath(rawLl);
        string localCandidate = Path.Combine(baseDir, Path.GetFileName(rawLl));
        if (CookedDxilDisassembler.PathExists(localCandidate)) return CookedDxilDisassembler.ToLongPath(localCandidate);
        if (rawLl.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase))
        {
            string rawDxil = rawLl[..^".ll".Length];
            if (CookedDxilDisassembler.PathExists(rawDxil)) return CookedDxilDisassembler.ToLongPath(rawDxil);
            string localDxil = Path.Combine(baseDir, Path.GetFileName(rawDxil));
            if (CookedDxilDisassembler.PathExists(localDxil)) return CookedDxilDisassembler.ToLongPath(localDxil);
        }
        return rawLl;
    }

    private static string? TextureScope(string name, JToken? association, int? index)
    {
        if (association is null || association.Type == JTokenType.Null || index is not >= 0 || name == "None")
            return null;
        string key = MaterialCompiler.CookedSwitchKey(name, association, index.Value);
        return key.StartsWith("GlobalParameter[", StringComparison.Ordinal) ? null : key;
    }

    private static (Dictionary<string, string> Params, List<string> Referenced, List<string> ParameterCollections) TryLoadSiblingFullExportMetadata(
        string materialName,
        string reportDir,
        IReadOnlyList<CookedMaterialShaderEntry> shaders,
        bool scopedTextures)
    {
        string Key(string name, JToken? info) => scopedTextures
            ? TextureScope(name, info?["Association"], info?.Value<int?>("Index")) ?? name : name;
        var texParams = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var refTextures = new List<string>();
        var paramCollections = new List<string>();
        var candidateFiles = new List<string>
        {
            Path.Combine(reportDir, materialName + ".full.json"),
            Path.Combine(reportDir, materialName + ".uasset.full.json")
        };
        foreach (CookedMaterialShaderEntry shader in shaders)
        {
            if (string.IsNullOrWhiteSpace(shader.DxilLlPath)) continue;
            string? shaderDir = Path.GetDirectoryName(shader.DxilLlPath);
            string? parentDir = shaderDir is null ? null : Path.GetDirectoryName(shaderDir);
            if (!string.IsNullOrEmpty(parentDir))
            {
                candidateFiles.Add(Path.Combine(parentDir, materialName + ".full.json"));
                candidateFiles.Add(Path.Combine(parentDir, materialName + ".uasset.full.json"));
            }
        }

        string? found = candidateFiles.FirstOrDefault(File.Exists);
        if (found is null) return (texParams, refTextures, paramCollections);

        try
        {
            JToken parsed = JToken.Parse(File.ReadAllText(found));
            IEnumerable<JObject> exports = parsed is JArray arr
                ? arr.OfType<JObject>()
                : parsed is JObject obj && obj["Exports"] is JArray expArr
                    ? expArr.OfType<JObject>()
                    : parsed is JObject singleObj
                        ? new[] { singleObj }
                        : Array.Empty<JObject>();

            foreach (JObject exp in exports)
            {
                string type = exp.Value<string>("Type") ?? "";
                if (!type.Contains("Material", StringComparison.OrdinalIgnoreCase)) continue;

                JObject? ced = exp["CachedExpressionData"] as JObject
                    ?? exp["Properties"]?["CachedExpressionData"] as JObject;
                if (ced is not null)
                {
                    if (ced["ReferencedTextures"] is JArray rArr)
                    {
                        foreach (JToken rt in rArr)
                        {
                            // Preserve sparse/null slots so texture_index addresses the exact UE array slot.
                            refTextures.Add(ExtractUnrealAssetPath(rt) ?? "");
                        }
                    }
                    if (ced["ParameterCollectionValues"] is JArray pcvArr)
                    {
                        foreach (JToken pc in pcvArr)
                        {
                            string? pcPath = ExtractUnrealAssetPath(pc);
                            if (!string.IsNullOrWhiteSpace(pcPath) && !paramCollections.Contains(pcPath, StringComparer.OrdinalIgnoreCase))
                                paramCollections.Add(pcPath);
                        }
                    }
                    if (ced["ParameterCollectionInfos"] is JArray pciArr)
                    {
                        foreach (JObject pci in pciArr.OfType<JObject>())
                        {
                            string? pcPath = ExtractUnrealAssetPath(pci["ParameterCollection"]);
                            if (!string.IsNullOrWhiteSpace(pcPath) && !paramCollections.Contains(pcPath, StringComparer.OrdinalIgnoreCase))
                                paramCollections.Add(pcPath);
                        }
                    }
                    if (ced["RuntimeEntries[3]"]?["ParameterInfoSet"] is JArray pInfoSet
                        && ced["TextureValues"] is JArray tVals)
                    {
                        int count = Math.Min(pInfoSet.Count, tVals.Count);
                        for (int i = 0; i < count; i++)
                        {
                            string? pName = pInfoSet[i]?.Value<string>("Name");
                            string? tPath = ExtractUnrealAssetPath(tVals[i]);
                            if (!string.IsNullOrWhiteSpace(pName) && !string.IsNullOrWhiteSpace(tPath))
                                texParams.TryAdd(Key(pName, pInfoSet[i]), tPath);
                        }
                    }
                }
                if (exp["Properties"]?["TextureParameterValues"] is JArray tpv)
                {
                    foreach (JObject entry in tpv.OfType<JObject>())
                    {
                        string? pName = entry["ParameterInfo"]?.Value<string>("Name");
                        string? tPath = ExtractUnrealAssetPath(entry["ParameterValue"]);
                        if (!string.IsNullOrWhiteSpace(pName) && !string.IsNullOrWhiteSpace(tPath))
                            texParams[Key(pName, entry["ParameterInfo"])] = tPath;
                    }
                }
            }
        }
        catch
        {
            // Ignore malformed optional sibling exports; primary report remains authoritative.
        }
        return (texParams, refTextures, paramCollections);
    }

    private static string? ExtractUnrealAssetPath(JToken? token)
    {
        if (token is null || token.Type == JTokenType.Null) return null;
        string? raw = token.Type == JTokenType.String
            ? token.Value<string>()
            : token["AssetPathName"]?.Value<string>()
              ?? token["ObjectPath"]?.Value<string>();
        if (string.IsNullOrWhiteSpace(raw) || string.Equals(raw, "None", StringComparison.OrdinalIgnoreCase))
            return null;
        // Strip ".0" export index suffix used by CUE4Parse ObjectPath; normalize to "/Package/Asset.Asset".
        string pkg = raw.Split('.')[0];
        string obj = pkg.Split('/').Last();
        if (string.IsNullOrWhiteSpace(pkg) || string.IsNullOrWhiteSpace(obj)) return null;
        return $"{pkg}.{obj}";
    }

    private static string ResolveBlendMode(JToken? primary, JToken? bpo)
    {
        string? direct = primary?.Value<string>();
        if (!string.IsNullOrWhiteSpace(direct)) return direct.Split("::").Last();
        if (bpo is null || bpo.Type == JTokenType.Null) return "BLEND_Opaque";
        if (bpo.Type == JTokenType.Integer)
        {
            return bpo.Value<int>() switch
            {
                0 => "BLEND_Opaque",
                1 => "BLEND_Masked",
                2 => "BLEND_Translucent",
                3 => "BLEND_Additive",
                4 => "BLEND_Modulate",
                5 => "BLEND_AlphaComposite",
                6 => "BLEND_AlphaHoldout",
                7 => "BLEND_TranslucentColoredTransmittance",
                _ => "BLEND_Translucent"
            };
        }
        return (bpo.Value<string>() ?? "BLEND_Opaque").Split("::").Last();
    }

    private static string ResolveShadingModel(JToken? primary, JToken? bpo)
    {
        string? direct = primary?.Value<string>();
        if (!string.IsNullOrWhiteSpace(direct)) return direct.Split("::").Last();
        if (bpo is null || bpo.Type == JTokenType.Null) return "MSM_DefaultLit";
        if (bpo.Type == JTokenType.Integer)
        {
            return bpo.Value<int>() switch
            {
                0 => "MSM_Unlit",
                1 => "MSM_DefaultLit",
                _ => "MSM_DefaultLit"
            };
        }
        return (bpo.Value<string>() ?? "MSM_DefaultLit").Split("::").Last();
    }

    private void MergeAndRegister(CookedMaterialSpec incoming)
    {
        string[] keys = UnrealMountPath.CandidateKeys("", incoming.Package, incoming.Name).ToArray();
        CookedMaterialSpec? existing = null;
        foreach (string key in keys)
        {
            if (byKey.TryGetValue(key, out existing)) break;
        }

        CookedMaterialSpec merged = existing is null ? incoming : MergeSpecs(existing, incoming);
        foreach (string key in keys)
            byKey[key] = merged;
    }

    private static CookedMaterialSpec MergeSpecs(CookedMaterialSpec a, CookedMaterialSpec b)
    {
        var shaderMap = new Dictionary<(string Vf, string ShaderType, string Freq), CookedMaterialShaderEntry>();
        void AddShader(CookedMaterialShaderEntry s)
        {
            var key = (s.VertexFactory.ToUpperInvariant(), s.ShaderType.ToUpperInvariant(), s.Frequency.ToUpperInvariant());
            shaderMap.TryGetValue(key, out var cur);
            bool curExists = CookedDxilDisassembler.PathExists(cur?.DxilLlPath);
            bool newExists = CookedDxilDisassembler.PathExists(s.DxilLlPath);
            bool preferNew = !curExists && newExists
                || (curExists && newExists && cur!.DxilLlPath.EndsWith(".dxil", StringComparison.OrdinalIgnoreCase)
                    && s.DxilLlPath.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase));
            if (cur is null || preferNew)
                shaderMap[key] = s;
        }
        foreach (var s in a.Shaders) AddShader(s);
        foreach (var s in b.Shaders) AddShader(s);

        var mergedTexParams = new Dictionary<string, string>(a.DefaultTextureParameters, StringComparer.OrdinalIgnoreCase);
        foreach (var kv in b.DefaultTextureParameters) mergedTexParams.TryAdd(kv.Key, kv.Value);

        var mergedRefTex = a.DefaultReferencedTextures.Count >= b.DefaultReferencedTextures.Count
            ? a.DefaultReferencedTextures : b.DefaultReferencedTextures;

        bool preferB = b.Shaders.Count(s => CookedDxilDisassembler.PathExists(s.DxilLlPath)) > a.Shaders.Count(s => CookedDxilDisassembler.PathExists(s.DxilLlPath));
        CookedMaterialSpec primary = preferB ? b : a;
        CookedMaterialSpec secondary = preferB ? a : b;

        var mergedParamCollections = a.EffectiveParameterCollections.Count >= b.EffectiveParameterCollections.Count
            ? a.EffectiveParameterCollections : b.EffectiveParameterCollections;
        var mergedSourceDirs = a.EffectiveSourceDirectories
            .Concat(b.EffectiveSourceDirectories)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToArray();

        return primary with
        {
            HasStaticParametersMetadata = primary.HasStaticParametersMetadata || secondary.HasStaticParametersMetadata,
            StaticSwitches = primary.HasStaticParametersMetadata ? primary.StaticSwitches : secondary.StaticSwitches,
            PreshaderCbMap = primary.PreshaderCbMap.Count > 0 ? primary.PreshaderCbMap : secondary.PreshaderCbMap,
            Textures = primary.Textures.Count > 0 ? primary.Textures : secondary.Textures,
            NumericParameters = primary.NumericParameters.Count > 0 ? primary.NumericParameters : secondary.NumericParameters,
            PreshaderParameterIndices = primary.EffectivePreshaderParameterIndices.Count > 0
                ? primary.EffectivePreshaderParameterIndices
                : secondary.EffectivePreshaderParameterIndices,
            Shaders = shaderMap.Values.ToList(),
            DefaultTextureParameters = mergedTexParams,
            DefaultReferencedTextures = mergedRefTex,
            ShaderMapHash = !string.IsNullOrWhiteSpace(primary.ShaderMapHash) ? primary.ShaderMapHash : secondary.ShaderMapHash,
            ParameterCollections = mergedParamCollections,
            SourceDirectories = mergedSourceDirs,
            PreshaderRowOffset = primary.PreshaderRowOffset > 0 ? primary.PreshaderRowOffset : secondary.PreshaderRowOffset
        };
    }
}
