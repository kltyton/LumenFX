using LumenFx.Compiler.Unreal.Cooked;
using LumenFx.Compiler.Unreal.Geometry.MeshBuild;
using LumenFx.Compiler.Unreal.Geometry.MeshDescription;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Geometry.Cooked;

internal sealed record CookedMeshSectionSpec(
    int SectionIndex,
    int MaterialIndex,
    int FirstIndex,
    int NumTriangles,
    int MinVertexIndex,
    int MaxVertexIndex,
    bool EnableCollision,
    bool CastShadow,
    bool ForceOpaque,
    bool VisibleInRayTracing);

internal sealed record CookedMeshLodSpec(
    int LodIndex,
    float ScreenSize,
    float MaxDeviation,
    int NumVertices,
    int NumTexCoords,
    int NumColorVertices,
    int NumIndices,
    IReadOnlyList<CookedMeshSectionSpec> Sections);

internal sealed record CookedMeshReportEntry(
    string PakPath,
    string FullObjectPath,
    string AssetName,
    string GlbPath,
    IReadOnlyList<CookedMeshLodSpec> Lods,
    IReadOnlyList<StaticMeshMaterialSlot> StaticMaterials);

/// <summary>Loads cooked StaticMesh LOD0 geometry from a cooked report + GLB directory or embedded RenderData.</summary>
internal sealed class CookedStaticMeshSource
{
    private readonly Dictionary<string, CookedMeshReportEntry> byKey = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, string[]> glbByName = new(StringComparer.OrdinalIgnoreCase);

    private CookedStaticMeshSource() { }

    internal static CookedStaticMeshSource Load(string reportPath, string glbRoot)
    {
        string fullReport = Path.GetFullPath(reportPath);
        string fullGlbRoot = Path.GetFullPath(glbRoot);
        if (!File.Exists(fullReport))
            throw new FileNotFoundException($"Cooked static mesh report not found: {fullReport}", fullReport);
        if (!Directory.Exists(fullGlbRoot))
            throw new DirectoryNotFoundException($"Cooked static mesh GLB directory not found: {fullGlbRoot}");

        JToken root = JToken.Parse(File.ReadAllText(fullReport));
        JArray entries = root as JArray
            ?? root["meshes"] as JArray
            ?? throw new ConversionException($"Invalid cooked static mesh report format: {fullReport}");

        var source = new CookedStaticMeshSource();
        var glbByName = Directory.EnumerateFiles(fullGlbRoot, "*.glb", SearchOption.AllDirectories)
            .GroupBy(file => Path.GetFileNameWithoutExtension(file), StringComparer.OrdinalIgnoreCase)
            .ToDictionary(group => group.Key, group => group.ToArray(), StringComparer.OrdinalIgnoreCase);
        foreach (var (k, v) in glbByName)
            source.glbByName[k] = v;

        foreach (JObject item in entries.OfType<JObject>())
        {
            string pakPath = item.Value<string>("pakPath") ?? "";
            string fullObjectPath = item.Value<string>("fullObjectPath") ?? "";
            string assetName = ExtractAssetName(pakPath, fullObjectPath);
            string glbPath = ResolveGlbPath(item, fullGlbRoot, pakPath, assetName, glbByName);
            var lods = ParseLods(item["lods"] as JArray, assetName);
            var staticMaterials = ParseMaterials(item["staticMaterials"] as JArray);
            var entry = new CookedMeshReportEntry(pakPath, fullObjectPath, assetName, glbPath, lods, staticMaterials);
            source.Register(entry);
        }
        return source;
    }

    internal bool TryCompile(SourceAsset asset, SourceObject mesh, out StaticMeshSourceData data)
    {
        string objectPath = asset.ObjectPath(mesh.Index);
        if (TryFind(objectPath, asset.Name, mesh.Name) is { } report)
        {
            data = CompileFromReport(asset, mesh, objectPath, report);
            return true;
        }
        return TryCompileGlbFallback(asset, mesh, objectPath, mesh.Name, out data);
    }

    internal bool TryCompileByPath(string objectPath, out StaticMeshSourceData data)
    {
        string packageName = objectPath.Split('.')[0];
        string assetName = ExtractAssetName(packageName, objectPath);
        if (TryFind(objectPath, packageName, assetName) is { } report)
        {
            data = CompileFromReport(null, null, objectPath, report);
            return true;
        }
        return TryCompileGlbFallback(null, null, objectPath, assetName, out data);
    }

    private bool TryCompileGlbFallback(SourceAsset? asset, SourceObject? mesh, string objectPath, string assetName, out StaticMeshSourceData data)
    {
        if (glbByName.TryGetValue(assetName, out string[]? glbCandidates) && glbCandidates.Length == 1)
        {
            GlbPrimitiveData glb = GlbMeshReader.ReadFirstPrimitive(glbCandidates[0]);
            bool hasNonZeroColors = glb.Colors is not null && glb.Colors.Any(c => c != 0f);
            var fallbackLod = new CookedMeshLodSpec(
                0, 1.0f, 0.0f,
                glb.VertexCount,
                Math.Max(1, glb.TextureCoordinates.Count),
                hasNonZeroColors ? glb.VertexCount : 0,
                glb.Indices.Length,
                new[]
                {
                    new CookedMeshSectionSpec(0, 0, 0, glb.Indices.Length / 3, 0, Math.Max(0, glb.VertexCount - 1),
                        true, true, false, true)
                });
            var fallbackReport = new CookedMeshReportEntry(
                objectPath.Split('.')[0], objectPath, assetName, glbCandidates[0],
                new[] { fallbackLod },
                new[] { new StaticMeshMaterialSlot("Slot_0", "Slot_0", "None") });
            data = CompileFromReport(asset, mesh, objectPath, fallbackReport);
            return true;
        }
        data = null!;
        return false;
    }

    private CookedMeshReportEntry? TryFind(string objectPath, string packageName, string meshName)
    {
        foreach (string key in UnrealMountPath.CandidateKeys(objectPath, packageName, meshName))
        {
            if (byKey.TryGetValue(key, out var entry)) return entry;
        }
        return null;
    }

    private void Register(CookedMeshReportEntry entry)
    {
        foreach (string key in UnrealMountPath.CandidateKeys(entry.FullObjectPath, entry.PakPath, entry.AssetName))
            byKey[key] = entry;
    }

    private static StaticMeshSourceData CompileFromReport(SourceAsset? asset, SourceObject? mesh, string objectPath, CookedMeshReportEntry report)
    {
        if (report.Lods.Count == 0)
            throw new ConversionException($"Cooked static mesh report has no LOD entries: {report.AssetName}");
        CookedMeshLodSpec lod0 = report.Lods[0];
        GlbPrimitiveData glb = GlbMeshReader.ReadFirstPrimitive(report.GlbPath);
        if (glb.VertexCount != lod0.NumVertices)
            throw new ConversionException(
                $"Cooked static mesh GLB vertex count mismatch for {report.AssetName}: GLB={glb.VertexCount}, cooked LOD0={lod0.NumVertices}");
        if (glb.Indices.Length != lod0.NumIndices)
            throw new ConversionException(
                $"Cooked static mesh GLB index count mismatch for {report.AssetName}: GLB={glb.Indices.Length}, cooked LOD0={lod0.NumIndices}");
        if (lod0.NumTexCoords < 1 || glb.TextureCoordinates.Count < lod0.NumTexCoords)
            throw new ConversionException(
                $"Cooked static mesh GLB UV channel count mismatch for {report.AssetName}: GLB={glb.TextureCoordinates.Count}, cooked LOD0={lod0.NumTexCoords}");

        JObject properties = mesh?.Properties ?? new JObject();
        StaticMeshMaterialSlot[] materials = ReadMaterialSlots(asset, properties, report.StaticMaterials);

        int vertexCount = glb.VertexCount;
        int[] sourceInstanceIds = new int[vertexCount];
        float[] positions = new float[checked(vertexCount * 3)];
        float[] normals = new float[checked(vertexCount * 3)];
        float[] tangents = new float[checked(vertexCount * 3)];
        float[] binormalSigns = new float[vertexCount];

        // Convert glTF right-handed Y-up meters (x, y, z) back to Unreal left-handed Z-up centimeters (x*100, z*100, y*100).
        // Swapping Y and Z has determinant -1, which restores UE left-handed CW front-face winding with identical index order.
        for (int i = 0; i < vertexCount; i++)
        {
            sourceInstanceIds[i] = i;
            int v3 = i * 3;
            positions[v3 + 0] = glb.Positions[v3 + 0] * 100f;
            positions[v3 + 1] = glb.Positions[v3 + 2] * 100f;
            positions[v3 + 2] = glb.Positions[v3 + 1] * 100f;

            normals[v3 + 0] = glb.Normals[v3 + 0];
            normals[v3 + 1] = glb.Normals[v3 + 2];
            normals[v3 + 2] = glb.Normals[v3 + 1];

            tangents[v3 + 0] = glb.Tangents[v3 + 0];
            tangents[v3 + 1] = glb.Tangents[v3 + 2];
            tangents[v3 + 2] = glb.Tangents[v3 + 1];

            binormalSigns[i] = glb.BinormalSigns[i];
        }

        // Preserve exact vertex colors only when cooked LOD0 actually carries a color buffer (numColorVertices > 0).
        // Otherwise supply UE's default opaque white vertex color so zero-padded GLB COLOR_0 does not darken the mesh.
        float[] colors = new float[checked(vertexCount * 4)];
        if (lod0.NumColorVertices > 0)
        {
            if (lod0.NumColorVertices != vertexCount || glb.Colors is null)
                throw new ConversionException(
                    $"Cooked static mesh vertex color mismatch for {report.AssetName}: cooked={lod0.NumColorVertices}, GLB={(glb.Colors is null ? 0 : vertexCount)}");
            Array.Copy(glb.Colors, colors, colors.Length);
        }
        else
        {
            for (int i = 0; i < colors.Length; i++) colors[i] = 1f;
        }

        // Trim GLB zero-padded UV channels to exact cooked numTexCoords.
        var uvs = new List<float[]>(lod0.NumTexCoords);
        for (int ch = 0; ch < lod0.NumTexCoords; ch++)
            uvs.Add(glb.TextureCoordinates[ch]);

        // Build exact section-to-material-slot mapping and SectionInfoMap from cooked LOD0 sections.
        var sections = new List<StaticMeshSection>(lod0.Sections.Count);
        var sectionInfoMap = new MeshSectionInfoMap(null);
        foreach (CookedMeshSectionSpec sec in lod0.Sections)
        {
            int indexCount = checked(sec.NumTriangles * 3);
            if (sec.FirstIndex < 0 || sec.FirstIndex + indexCount > glb.Indices.Length)
                throw new ConversionException($"Cooked static mesh section out of bounds in {report.AssetName}: section {sec.SectionIndex}");
            string slotName = sec.MaterialIndex >= 0 && sec.MaterialIndex < materials.Length
                ? materials[sec.MaterialIndex].Name
                : $"Slot_{sec.MaterialIndex}";
            sections.Add(new StaticMeshSection(sec.SectionIndex, slotName, sec.FirstIndex, indexCount));
            sectionInfoMap.Set(lod0.LodIndex, sec.SectionIndex, new MeshSectionInfo(
                sec.MaterialIndex, sec.EnableCollision, sec.CastShadow, sec.VisibleInRayTracing,
                AffectDistanceFieldLighting: true, sec.ForceOpaque));
        }

        var geometry = new StaticMeshGeometry(
            sourceInstanceIds, positions, normals, tangents, binormalSigns, colors, uvs, glb.Indices, sections)
        {
            VertexIdKind = MeshVertexIdKind.RenderVertex
        };

        JObject lodSettings = new()
        {
            ["ScreenSize"] = new JObject { ["default"] = lod0.ScreenSize, ["overrides"] = new JObject() },
            ["CookedNumTexCoords"] = lod0.NumTexCoords,
            ["CookedNumColorVertices"] = lod0.NumColorVertices,
            ["CookedSourceGlb"] = Path.GetFileName(report.GlbPath)
        };

        JObject settings = SelectProperties(properties,
            "bAutoComputeLODScreenSize", "MinLOD", "MinQualityLevelLOD", "bOverrideMinLOD", "LODGroup",
            "ExtendedBounds", "PositiveBoundsExtension", "NegativeBoundsExtension",
            "NaniteSettings", "LightmapUVVersion", "bSupportRayTracing", "bAllowCPUAccess",
            "bSupportUniformlyDistributedSampling", "bSupportGpuUniformlyDistributedSampling",
            "bGenerateMeshDistanceField", "LODStreaming", "NumStreamedLODs", "NeverStream");
        NormalizePlatformSetting(settings, "MinLOD");
        NormalizePlatformSetting(settings, "MinQualityLevelLOD");
        if (settings["SectionInfoMap"] is null)
            settings["SectionInfoMap"] = sectionInfoMap.ToJson();
        settings["bAutoComputeLODScreenSize"] ??= false;
        settings["legacy_tangent_scaling"] = false;
        settings["cooked_lod0"] = true;

        var lod = new StaticMeshSourceLod(0, lodSettings, null, geometry);
        return new StaticMeshSourceData(objectPath, settings, materials, [lod])
        {
            ArchiveOwner = asset
        };
    }

    private static StaticMeshMaterialSlot[] ReadMaterialSlots(
        SourceAsset? asset, JObject properties, IReadOnlyList<StaticMeshMaterialSlot> reportSlots)
    {
        if (asset is not null && properties["StaticMaterials"] is JArray slots && slots.Count > 0)
        {
            var result = new StaticMeshMaterialSlot[slots.Count];
            for (int i = 0; i < slots.Count; i++)
            {
                JObject slot = (JObject)slots[i];
                // A cooked mesh can carry an empty slot for a renderer material override.
                // CUE4Parse serializes that null FPackageIndex both as zero and as "None".
                JToken? material = slot["MaterialInterface"];
                int matRef = material?.Type == JTokenType.String && (string?)material == "None"
                    ? 0 : slot.Value<int?>("MaterialInterface") ?? 0;
                string matPath = matRef == 0 ? "None" : asset.ObjectPath(matRef);
                string slotName = slot.Value<string>("MaterialSlotName") ?? (i < reportSlots.Count ? reportSlots[i].Name : "None");
                string importedName = slot.Value<string>("ImportedMaterialSlotName") ?? slotName;
                result[i] = new StaticMeshMaterialSlot(slotName, importedName, matPath);
            }
            return result;
        }
        return reportSlots.ToArray();
    }

    private static IReadOnlyList<CookedMeshLodSpec> ParseLods(JArray? array, string assetName)
    {
        if (array is null || array.Count == 0)
            throw new ConversionException($"Cooked static mesh report missing lods for {assetName}");
        var list = new List<CookedMeshLodSpec>(array.Count);
        foreach (JObject lod in array.OfType<JObject>())
        {
            var sections = new List<CookedMeshSectionSpec>();
            foreach (JObject sec in lod["sections"] as JArray ?? new JArray())
            {
                sections.Add(new CookedMeshSectionSpec(
                    sec.Value<int?>("sectionIndex") ?? sections.Count,
                    sec.Value<int?>("materialIndex") ?? 0,
                    sec.Value<int?>("firstIndex") ?? 0,
                    sec.Value<int?>("numTriangles") ?? 0,
                    sec.Value<int?>("minVertexIndex") ?? 0,
                    sec.Value<int?>("maxVertexIndex") ?? 0,
                    sec.Value<bool?>("bEnableCollision") ?? true,
                    sec.Value<bool?>("bCastShadow") ?? true,
                    sec.Value<bool?>("bForceOpaque") ?? false,
                    sec.Value<bool?>("bVisibleInRayTracing") ?? true));
            }
            int numVerts = lod.Value<int?>("numVertices_PosVB") ?? lod.Value<int?>("numVertices") ?? 0;
            list.Add(new CookedMeshLodSpec(
                lod.Value<int?>("lodIndex") ?? list.Count,
                lod.Value<float?>("screenSize") ?? 1f,
                lod.Value<float?>("maxDeviation") ?? 0f,
                numVerts,
                lod.Value<int?>("numTexCoords") ?? 1,
                lod.Value<int?>("numColorVertices") ?? 0,
                lod.Value<int?>("numIndices") ?? 0,
                sections));
        }
        return list;
    }

    private static IReadOnlyList<StaticMeshMaterialSlot> ParseMaterials(JArray? array)
    {
        var list = new List<StaticMeshMaterialSlot>();
        foreach (JObject slot in array?.OfType<JObject>() ?? Enumerable.Empty<JObject>())
        {
            string name = slot.Value<string>("materialSlotName") ?? "None";
            string imported = slot.Value<string>("importedMaterialSlotName") ?? name;
            string rawMat = slot.Value<string>("materialInterface") ?? "None";
            int quote = rawMat.IndexOf('\'');
            string matPath = quote >= 0 && rawMat.EndsWith('\'') ? rawMat[(quote + 1)..^1] : rawMat;
            list.Add(new StaticMeshMaterialSlot(name, imported, matPath));
        }
        return list;
    }

    private static string ExtractAssetName(string pakPath, string fullObjectPath)
    {
        if (!string.IsNullOrWhiteSpace(pakPath))
        {
            string file = pakPath.Replace('\\', '/').Split('/').Last();
            if (file.EndsWith(".uasset", StringComparison.OrdinalIgnoreCase))
                file = file[..^".uasset".Length];
            return file;
        }
        string cleaned = fullObjectPath.Trim('\'');
        int dot = cleaned.LastIndexOf('.');
        return dot >= 0 ? cleaned[(dot + 1)..] : cleaned.Split('/').Last();
    }

    private static string ResolveGlbPath(JObject item, string glbRoot, string pakPath, string assetName,
        IReadOnlyDictionary<string, string[]> glbByName)
    {
        if (item.Value<string>("glbPath") is { Length: > 0 } explicitPath && File.Exists(explicitPath))
            return Path.GetFullPath(explicitPath);
        string direct = Path.Combine(glbRoot, assetName + ".glb");
        if (File.Exists(direct))
            return direct;
        if (glbByName.TryGetValue(assetName, out string[]? matches) && matches.Length == 1)
            return matches[0];
        if (matches is { Length: > 1 } && !string.IsNullOrEmpty(pakPath))
        {
            string normalized = pakPath.Replace('\\', '/').Replace(".uasset", ".glb", StringComparison.OrdinalIgnoreCase);
            string? best = matches.FirstOrDefault(candidate =>
                candidate.Replace('\\', '/').EndsWith(normalized.Split("/Content/", 2).Last(), StringComparison.OrdinalIgnoreCase));
            if (best is not null) return best;
        }
        throw new ConversionException($"Cannot locate GLB for cooked static mesh {assetName} under {glbRoot}");
    }

    private static JObject SelectProperties(JObject source, params string[] names) => new(names
        .Where(name => source[name] is not null).Select(name => new JProperty(name, source[name]!.DeepClone())));

    private static void NormalizePlatformSetting(JObject settings, string key)
    {
        if (settings[key] is not JObject obj) return;
        JToken? defaultToken = obj["default"] ?? obj["Default"];
        if (defaultToken is null) return;
        JObject overrides = obj["overrides"] as JObject
            ?? obj["PerPlatform"] as JObject
            ?? obj["PerQuality"] as JObject
            ?? new JObject();
        settings[key] = new JObject
        {
            ["default"] = defaultToken.DeepClone(),
            ["overrides"] = overrides.DeepClone()
        };
    }
}
