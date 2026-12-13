using System.Buffers.Binary;
using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Geometry.Cooked;

/// <summary>
/// Compiles a cooked Unreal Engine SkeletalMesh (.full.json) + Skeleton (.full.json) + skinned glTF (.glb)
/// into the native LumenFX .lfsk v6 binary format.
/// </summary>
internal static partial class CookedSkeletalMeshCompiler
{
    private const uint LfskMagic = 0x4b53464c; // "LFSK"
    private const uint LfskVersion = 6;
    private const int LodFlagsAllCpuSampling = 1 | 2 | 4 | 8 | 16; // cpuAccess | hasColors | cpuColors | unlimitedInfluences | supportsUniformlyDistributedSampling
    private const int SkinIndexBytes = 2;
    private const int SkinWeightBytes = 2;

    private const uint GlbMagic = 0x46546C67; // "glTF"
    private const uint GlbChunkJson = 0x4E4F534A; // "JSON"
    private const uint GlbChunkBin = 0x004E4942; // "BIN\0"
    private const int ComponentByte = 5120;
    private const int ComponentUnsignedByte = 5121;
    private const int ComponentShort = 5122;
    private const int ComponentUnsignedShort = 5123;
    private const int ComponentUnsignedInt = 5125;
    private const int ComponentFloat = 5126;

    [GeneratedRegex("^[a-z0-9_]+:[a-z0-9_/.-]+$")]
    private static partial Regex IdentifierPattern();

    internal sealed record CompiledSummary(
        string OutputPath,
        int ByteLength,
        int LodCount,
        int BoneCount,
        int SocketCount,
        int VertexCount,
        int TriangleCount,
        int SectionCount,
        int UvChannelCount,
        int RegionCount,
        double OriginX, double OriginY, double OriginZ,
        double ExtentX, double ExtentY, double ExtentZ,
        double SphereRadius,
        double ComputedOriginX, double ComputedOriginY, double ComputedOriginZ,
        double ComputedExtentX, double ComputedExtentY, double ComputedExtentZ,
        double ComputedSphereRadius,
        float TotalSurfaceArea,
        double MaxInverseBindError,
        IReadOnlyList<string> Diagnostics);

    private readonly record struct Vec3D(double X, double Y, double Z);
    private readonly record struct QuatD(double X, double Y, double Z, double W);
    private readonly record struct LocalPose(Vec3D Location, QuatD Rotation, Vec3D Scale);
    private readonly record struct BoundsD(Vec3D Origin, Vec3D Extent, double SphereRadius);

    private sealed record BoneRecord(string Name, int ParentIndex, LocalPose Reference, LocalPose ComponentReference, float[] InverseBind);
    private sealed record SocketRecord(string Name, string BoneName, LocalPose Relative);
    private sealed record MaterialSlotRecord(string SlotName, string ImportedSlotName);
    private sealed record CookedSectionSpec(int MaterialIndex, int BaseIndex, int NumTriangles, int BaseVertexIndex, int NumVertices);
    private sealed record CookedLodModelSpec(int? NumVertices, int? NumTexCoords, int TotalTriangles, IReadOnlyList<CookedSectionSpec> Sections);

    private sealed record BoneFilterSpec(string BoneName, bool Include, bool ApplyToChildren);
    private sealed record RegionSpec(string Name, int SourceLodIndex, bool SupportUniformlyDistributedSampling,
        IReadOnlyList<string> MaterialFilters, IReadOnlyList<BoneFilterSpec> BoneFilters);
    private sealed record RegionBuiltDataSpec(int[] TriangleIndices, int[] Vertices, int[] BoneIndices, AliasTableRecord AreaWeightedSampler);

    private sealed record SectionRecord(int MaterialIndex, int FirstIndex, int Triangles, int FirstVertex, int Vertices, int[] BoneMap);
    private sealed record AliasTableRecord(float[] Probability, int[] Alias, float TotalWeight);
    private sealed record CompiledLod(
        int VertexCount,
        int UvChannelCount,
        float[] Positions,
        float[] Normals,
        float[] Tangents,
        float[] BinormalSigns,
        float[] Colors,
        IReadOnlyList<float[]> Uvs,
        int[] Indices,
        List<SectionRecord> Sections,
        List<(int LocalBone, ushort Weight)>[] EncodedWeights,
        List<(int SkeletonBone, float Weight)>[] RawVertexInfluences,
        float[] TriangleAreas,
        AliasTableRecord AreaSampler,
        int? MatchedCookedLodIndex);
    private sealed record CompiledRegion(string Name, int Lod, bool AreaWeighted, int[] TriangleOffsets, int[] Vertices, int[] Bones, AliasTableRecord AreaSampler);

    private sealed record GlbPrimitive(
        int MaterialIndex,
        string? MaterialName,
        int VertexCount,
        float[] Positions,
        float[] Normals,
        float[] Tangents,
        float[] BinormalSigns,
        float[]? Colors,
        IReadOnlyList<float[]> Uvs,
        int[] Indices,
        int[][] JointSets,
        float[][] WeightSets);

    private sealed record SkinnedGlb(IReadOnlyList<GlbPrimitive> Primitives, IReadOnlyList<string> JointNodeNames);

    internal static CompiledSummary CompileToResources(
        string skeletalMeshJsonPath,
        string skeletonJsonPath,
        string glbPath,
        string identifier,
        string resourcesDirectory) =>
        CompileToResources(skeletalMeshJsonPath, skeletonJsonPath, [glbPath], identifier, resourcesDirectory);

    internal static CompiledSummary CompileToResources(
        string skeletalMeshJsonPath,
        string skeletonJsonPath,
        IReadOnlyList<string> glbPaths,
        string identifier,
        string resourcesDirectory)
    {
        if (!IdentifierPattern().IsMatch(identifier) || identifier.Contains("..", StringComparison.Ordinal))
            throw new ConversionException($"Invalid skeletal mesh identifier: {identifier}");
        if (glbPaths.Count == 0)
            throw new ConversionException("At least one skinned mesh GLB path is required");

        string[] parts = identifier.Split(':');
        string root = Path.GetFullPath(Path.Combine(resourcesDirectory, "assets", parts[0]));
        string relative = Path.Combine("lumenfx", "skinned_meshes", parts[1].Replace('/', Path.DirectorySeparatorChar) + ".lfsk");
        string outputPath = Path.GetFullPath(Path.Combine(root, relative));
        if (!outputPath.StartsWith(root + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
            throw new ConversionException("Skeletal mesh output escapes resource namespace");

        string[] fullGlbPaths = glbPaths.Select(Path.GetFullPath).ToArray();
        (byte[] payload, CompiledSummary rawSummary) = CompileCore(
            Path.GetFullPath(skeletalMeshJsonPath),
            Path.GetFullPath(skeletonJsonPath),
            fullGlbPaths,
            outputPath);

        Directory.CreateDirectory(Path.GetDirectoryName(outputPath)!);
        File.WriteAllBytes(outputPath, payload);
        return rawSummary;
    }

    private static (byte[] Payload, CompiledSummary Summary) CompileCore(
        string skeletalMeshJsonPath,
        string skeletonJsonPath,
        IReadOnlyList<string> glbPaths,
        string outputPath)
    {
        if (!File.Exists(skeletalMeshJsonPath))
            throw new FileNotFoundException($"SkeletalMesh JSON not found: {skeletalMeshJsonPath}", skeletalMeshJsonPath);
        if (!File.Exists(skeletonJsonPath))
            throw new FileNotFoundException($"Skeleton JSON not found: {skeletonJsonPath}", skeletonJsonPath);
        foreach (string glbPath in glbPaths)
        {
            if (!File.Exists(glbPath))
                throw new FileNotFoundException($"Skinned mesh GLB not found: {glbPath}", glbPath);
        }

        List<JObject> meshExports = LoadExports(skeletalMeshJsonPath);
        List<JObject> skeletonExports = LoadExports(skeletonJsonPath);
        JObject skeletalMeshExport = FindSkeletalMeshExport(meshExports, skeletalMeshJsonPath);
        JObject skeletonExport = FindSkeletonExport(skeletonExports, skeletonJsonPath);
        JObject meshProperties = skeletalMeshExport["Properties"] as JObject ?? new JObject();

        // 1. Reference skeleton bones, component-space reference transforms, and inverse bind matrices.
        (List<BoneRecord> bones, double maxInvBindError) = BuildReferenceSkeleton(skeletalMeshExport, skeletonExport, skeletalMeshJsonPath);
        var boneIndexByName = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        for (int i = 0; i < bones.Count; i++)
            boneIndexByName.TryAdd(bones[i].Name, i);

        // 2. Sockets from SkeletalMesh (higher priority) and Skeleton, deduplicated by SocketName.
        List<SocketRecord> sockets = ReadActiveSockets(meshExports, skeletalMeshExport, skeletonExports, skeletonExport);

        // 3. Material slots, cooked LODModels metadata, and whole-mesh sampling built data.
        List<MaterialSlotRecord> materialSlots = ReadMaterialSlots(skeletalMeshExport, meshProperties);
        List<CookedLodModelSpec> cookedLodSpecs = ReadCookedLodSpecs(skeletalMeshExport);
        List<AliasTableRecord?> wholeMeshBuiltDatas = ReadWholeMeshBuiltData(skeletalMeshExport, meshProperties);
        bool? meshHasVertexColors = meshProperties.Value<bool?>("bHasVertexColors");

        // 4. Compile each supplied LOD GLB (LOD0, LOD1, ..., LODn) in order.
        var compiledLods = new List<CompiledLod>(glbPaths.Count);
        for (int lodIdx = 0; lodIdx < glbPaths.Count; lodIdx++)
        {
            compiledLods.Add(CompileLod(
                glbPaths[lodIdx],
                lodIdx,
                glbPaths.Count,
                boneIndexByName,
                materialSlots,
                cookedLodSpecs,
                wholeMeshBuiltDatas,
                meshHasVertexColors));
        }

        CompiledLod lod0 = compiledLods[0];

        // 5. Compute geometric bounds on LOD0 and resolve asset bounds (preferring cooked ImportedBounds when valid).
        BoundsD computedBounds = ComputeBounds(lod0.Positions, lod0.VertexCount);
        BoundsD assetBounds = ReadBounds(skeletalMeshExport, meshProperties) ?? computedBounds;

        // 6. Compile SamplingInfo.Regions generically across supplied LODs, preserving authored LODIndex and verbatim BuiltData when matched.
        List<RegionSpec> regionSpecs = ReadSamplingRegions(skeletalMeshExport, meshProperties);
        List<RegionBuiltDataSpec?> regionBuiltDatas = ReadSamplingRegionBuiltData(skeletalMeshExport, meshProperties);
        var diagnostics = new List<string>();
        List<CompiledRegion> compiledRegions = BuildSamplingRegions(
            regionSpecs, regionBuiltDatas, cookedLodSpecs, compiledLods,
            bones, boneIndexByName, materialSlots, diagnostics);

        // 7. Serialize .lfsk v6 binary payload (all supplied LODs inline).
        byte[] payload = WriteLfskV6(assetBounds, bones, sockets, compiledLods, compiledRegions);

        var summary = new CompiledSummary(
            outputPath,
            payload.Length,
            compiledLods.Count,
            bones.Count,
            sockets.Count,
            lod0.VertexCount,
            lod0.Indices.Length / 3,
            lod0.Sections.Count,
            lod0.UvChannelCount,
            compiledRegions.Count,
            assetBounds.Origin.X, assetBounds.Origin.Y, assetBounds.Origin.Z,
            assetBounds.Extent.X, assetBounds.Extent.Y, assetBounds.Extent.Z,
            assetBounds.SphereRadius,
            computedBounds.Origin.X, computedBounds.Origin.Y, computedBounds.Origin.Z,
            computedBounds.Extent.X, computedBounds.Extent.Y, computedBounds.Extent.Z,
            computedBounds.SphereRadius,
            lod0.AreaSampler.TotalWeight,
            maxInvBindError,
            diagnostics);

        return (payload, summary);
    }

    private static CompiledLod CompileLod(
        string glbPath,
        int suppliedLodIndex,
        int suppliedLodCount,
        Dictionary<string, int> boneIndexByName,
        IReadOnlyList<MaterialSlotRecord> materialSlots,
        IReadOnlyList<CookedLodModelSpec> cookedLodSpecs,
        IReadOnlyList<AliasTableRecord?> wholeMeshBuiltDatas,
        bool? meshHasVertexColors)
    {
        SkinnedGlb glb = ReadSkinnedGlb(glbPath);
        if (glb.Primitives.Count == 0)
            throw new ConversionException($"GLB contains no mesh primitives: {glbPath}");

        int[] jointToSkeletonBone = ResolveJointMapping(glb.JointNodeNames, boneIndexByName, glbPath);

        int totalVertices = 0;
        int totalIndices = 0;
        foreach (GlbPrimitive prim in glb.Primitives)
        {
            if (prim.Indices.Length % 3 != 0)
                throw new ConversionException($"GLB primitive index count is not divisible by 3: {glbPath}");
            totalVertices = checked(totalVertices + prim.VertexCount);
            totalIndices = checked(totalIndices + prim.Indices.Length);
        }
        if (totalVertices < 1 || totalIndices < 3)
            throw new ConversionException($"GLB has no renderable triangle geometry: {glbPath}");

        int triangleCount = totalIndices / 3;
        (int? matchedCookedLodIndex, CookedLodModelSpec? cookedLodSpec) = FindMatchingCookedLod(
            cookedLodSpecs, suppliedLodIndex, suppliedLodCount, totalVertices, triangleCount);

        int uvChannels = ResolveUvChannelCount(glb.Primitives, cookedLodSpec);

        float[] positions = new float[checked(totalVertices * 3)];
        float[] normals = new float[checked(totalVertices * 3)];
        float[] tangents = new float[checked(totalVertices * 3)];
        float[] binormalSigns = new float[totalVertices];
        float[] colors = new float[checked(totalVertices * 4)];
        var uvs = new List<float[]>(uvChannels);
        for (int ch = 0; ch < uvChannels; ch++)
            uvs.Add(new float[checked(totalVertices * 2)]);
        int[] indices = new int[totalIndices];

        var rawVertexInfluences = new List<(int SkeletonBone, float Weight)>[totalVertices];
        var primitiveSections = new List<SectionRecord>(glb.Primitives.Count);

        int vertexCursor = 0;
        int indexCursor = 0;
        for (int p = 0; p < glb.Primitives.Count; p++)
        {
            GlbPrimitive prim = glb.Primitives[p];
            int primFirstVertex = vertexCursor;
            int primFirstIndex = indexCursor;

            bool usePrimColors = prim.Colors is not null && meshHasVertexColors != false;
            for (int v = 0; v < prim.VertexCount; v++)
            {
                int dst = vertexCursor + v;
                int s3 = v * 3;
                int d3 = dst * 3;

                // Convert glTF right-handed Y-up meters (x, y, z) -> Unreal left-handed Z-up centimeters (x*100, z*100, y*100).
                // Swapping Y and Z has determinant -1, restoring UE left-handed front-face winding with identical index order.
                positions[d3 + 0] = prim.Positions[s3 + 0] * 100f;
                positions[d3 + 1] = prim.Positions[s3 + 2] * 100f;
                positions[d3 + 2] = prim.Positions[s3 + 1] * 100f;

                normals[d3 + 0] = prim.Normals[s3 + 0];
                normals[d3 + 1] = prim.Normals[s3 + 2];
                normals[d3 + 2] = prim.Normals[s3 + 1];

                tangents[d3 + 0] = prim.Tangents[s3 + 0];
                tangents[d3 + 1] = prim.Tangents[s3 + 2];
                tangents[d3 + 2] = prim.Tangents[s3 + 1];

                binormalSigns[dst] = prim.BinormalSigns[v];

                int d4 = dst * 4;
                if (usePrimColors)
                {
                    int s4 = v * 4;
                    colors[d4 + 0] = prim.Colors![s4 + 0];
                    colors[d4 + 1] = prim.Colors[s4 + 1];
                    colors[d4 + 2] = prim.Colors[s4 + 2];
                    colors[d4 + 3] = prim.Colors[s4 + 3];
                }
                else
                {
                    colors[d4 + 0] = 1f;
                    colors[d4 + 1] = 1f;
                    colors[d4 + 2] = 1f;
                    colors[d4 + 3] = 1f;
                }

                int d2 = dst * 2;
                int s2 = v * 2;
                for (int ch = 0; ch < uvChannels; ch++)
                {
                    if (ch < prim.Uvs.Count)
                    {
                        uvs[ch][d2 + 0] = prim.Uvs[ch][s2 + 0];
                        uvs[ch][d2 + 1] = prim.Uvs[ch][s2 + 1];
                    }
                }

                rawVertexInfluences[dst] = ExtractVertexInfluences(prim, v, jointToSkeletonBone);
            }

            for (int i = 0; i < prim.Indices.Length; i++)
            {
                int localIdx = prim.Indices[i];
                if (localIdx < 0 || localIdx >= prim.VertexCount)
                    throw new ConversionException($"GLB primitive {p} index {localIdx} out of range [0, {prim.VertexCount})");
                indices[indexCursor + i] = primFirstVertex + localIdx;
            }

            int matSlotIndex = ResolvePrimitiveMaterialIndex(prim, p, materialSlots);
            primitiveSections.Add(new SectionRecord(
                matSlotIndex, primFirstIndex, prim.Indices.Length / 3, primFirstVertex, prim.VertexCount, Array.Empty<int>()));

            vertexCursor += prim.VertexCount;
            indexCursor += prim.Indices.Length;
        }

        // Build LOD sections (prefer exact cooked LOD sections when GLB has 1 primitive and ranges match cleanly).
        List<SectionRecord> baseSections = ResolveLodSections(glb.Primitives.Count, totalVertices, totalIndices, cookedLodSpec, primitiveSections);

        // Populate section BoneMaps and encode quantized uint16 section-local skin weights (summing to 65535).
        (List<SectionRecord> sections, List<(int LocalBone, ushort Weight)>[] encodedWeights, _) =
            BuildSectionBoneMapsAndWeights(baseSections, totalVertices, rawVertexInfluences);

        // Compute triangle areas and resolve LOD area-weighted AliasTable (preserving verbatim WholeMeshBuiltData when valid).
        float[] triangleAreas = ComputeTriangleAreas(positions, indices, triangleCount);
        AliasTableRecord lodAreaSampler;
        if (matchedCookedLodIndex is int matchedIdx
            && matchedIdx >= 0 && matchedIdx < wholeMeshBuiltDatas.Count
            && wholeMeshBuiltDatas[matchedIdx] is AliasTableRecord wholeMeshSampler
            && wholeMeshSampler.Probability.Length == triangleCount
            && IsValidAliasTable(wholeMeshSampler, triangleCount))
        {
            lodAreaSampler = wholeMeshSampler;
        }
        else
        {
            lodAreaSampler = BuildAliasTable(triangleAreas);
        }

        return new CompiledLod(
            totalVertices,
            uvChannels,
            positions,
            normals,
            tangents,
            binormalSigns,
            colors,
            uvs,
            indices,
            sections,
            encodedWeights,
            rawVertexInfluences,
            triangleAreas,
            lodAreaSampler,
            matchedCookedLodIndex);
    }

    private static (int? MatchedIndex, CookedLodModelSpec? Spec) FindMatchingCookedLod(
        IReadOnlyList<CookedLodModelSpec> cookedLodSpecs,
        int suppliedLodIndex,
        int suppliedLodCount,
        int vertexCount,
        int triangleCount)
    {
        if (cookedLodSpecs.Count == 0)
            return (null, null);

        if (suppliedLodIndex < cookedLodSpecs.Count && MatchesLodGeometry(cookedLodSpecs[suppliedLodIndex], vertexCount, triangleCount))
            return (suppliedLodIndex, cookedLodSpecs[suppliedLodIndex]);

        // When a subset of LODs is supplied (e.g. LOD0 + coarsest LOD4), match by exact cooked geometry counts.
        if (suppliedLodCount < cookedLodSpecs.Count)
        {
            for (int k = suppliedLodIndex; k < cookedLodSpecs.Count; k++)
            {
                if (MatchesLodGeometry(cookedLodSpecs[k], vertexCount, triangleCount))
                    return (k, cookedLodSpecs[k]);
            }
            for (int k = 0; k < Math.Min(suppliedLodIndex, cookedLodSpecs.Count); k++)
            {
                if (MatchesLodGeometry(cookedLodSpecs[k], vertexCount, triangleCount))
                    return (k, cookedLodSpecs[k]);
            }
        }

        return (null, suppliedLodIndex < cookedLodSpecs.Count ? cookedLodSpecs[suppliedLodIndex] : null);
    }

    private static bool MatchesLodGeometry(CookedLodModelSpec spec, int vertexCount, int triangleCount)
    {
        bool hasMetadata = spec.NumVertices.HasValue || spec.TotalTriangles > 0;
        if (!hasMetadata)
            return false;
        if (spec.NumVertices is int expectedVerts && expectedVerts != vertexCount)
            return false;
        if (spec.TotalTriangles > 0 && spec.TotalTriangles != triangleCount)
            return false;
        return true;
    }

    // -------------------------------------------------------------------------
    // JSON Export & Metadata Readers
    // -------------------------------------------------------------------------

    private static List<JObject> LoadExports(string path)
    {
        JToken token = JToken.Parse(File.ReadAllText(path));
        if (token is JArray array)
            return array.OfType<JObject>().ToList();
        if (token is JObject obj)
        {
            if (obj["Exports"] is JArray exportsArray)
                return exportsArray.OfType<JObject>().ToList();
            return new List<JObject> { obj };
        }
        throw new ConversionException($"Unsupported JSON root in {path}");
    }

    private static JObject FindSkeletalMeshExport(IReadOnlyList<JObject> exports, string path)
    {
        JObject? match = exports.FirstOrDefault(e =>
            string.Equals(e.Value<string>("Type"), "SkeletalMesh", StringComparison.OrdinalIgnoreCase)
            || (e.Value<string>("Class")?.Contains("SkeletalMesh", StringComparison.OrdinalIgnoreCase) ?? false));
        match ??= exports.FirstOrDefault(e => e["LODModels"] is not null || e["ImportedBounds"] is not null || e["SkeletalMaterials"] is not null);
        return match ?? throw new ConversionException($"No SkeletalMesh export found in {path}");
    }

    private static JObject FindSkeletonExport(IReadOnlyList<JObject> exports, string path)
    {
        JObject? match = exports.FirstOrDefault(e =>
            string.Equals(e.Value<string>("Type"), "Skeleton", StringComparison.OrdinalIgnoreCase)
            || (e.Value<string>("Class")?.Contains("'Skeleton'", StringComparison.OrdinalIgnoreCase) ?? false));
        match ??= exports.FirstOrDefault(e => e["ReferenceSkeleton"] is not null || e["Properties"]?["BoneTree"] is not null);
        return match ?? throw new ConversionException($"No Skeleton export found in {path}");
    }

    private static (List<BoneRecord> Bones, double MaxInverseBindError) BuildReferenceSkeleton(
        JObject skeletalMeshExport, JObject skeletonExport, string sourcePath)
    {
        JObject? refSkel = FindReferenceSkeletonObject(skeletalMeshExport)
            ?? FindReferenceSkeletonObject(skeletonExport)
            ?? throw new ConversionException($"Neither SkeletalMesh nor Skeleton contains a ReferenceSkeleton: {sourcePath}");

        JArray? boneInfo = refSkel["FinalRefBoneInfo"] as JArray ?? refSkel["RawRefBoneInfo"] as JArray;
        JArray? bonePose = refSkel["FinalRefBonePose"] as JArray ?? refSkel["RawRefBonePose"] as JArray;
        if (boneInfo is null || bonePose is null || boneInfo.Count == 0 || boneInfo.Count != bonePose.Count)
            throw new ConversionException($"Invalid ReferenceSkeleton bone arrays in {sourcePath}");

        int count = boneInfo.Count;
        var bones = new List<BoneRecord>(count);
        var compPoses = new LocalPose[count];
        double maxInvBindError = 0.0;

        for (int i = 0; i < count; i++)
        {
            JObject info = (JObject)boneInfo[i];
            JObject poseObj = (JObject)bonePose[i];
            string name = info.Value<string>("Name") ?? $"Bone_{i}";
            int parent = info.Value<int?>("ParentIndex") ?? -1;
            if (parent < -1 || parent >= i)
                throw new ConversionException($"ReferenceSkeleton bone '{name}' ({i}) has out-of-order parent index {parent}");

            LocalPose local = ReadTransformPose(poseObj);
            LocalPose comp = parent >= 0 ? ComposeTransform(compPoses[parent], local) : local;
            compPoses[i] = comp;

            double[] compMat = BuildSrtMatrix(comp);
            double[] invMat = SafeInvertMatrix(compMat);

            // Verify component * inverseBind == Identity for non-singular transforms.
            if (Math.Abs(Determinant4x4(compMat)) > 1e-10)
            {
                double[] product = Multiply4x4(compMat, invMat);
                for (int c = 0; c < 4; c++)
                {
                    for (int r = 0; r < 4; r++)
                    {
                        double expected = c == r ? 1.0 : 0.0;
                        double err = Math.Abs(product[c * 4 + r] - expected);
                        if (err > maxInvBindError) maxInvBindError = err;
                    }
                }
            }

            float[] invBindFloat = new float[16];
            for (int k = 0; k < 16; k++)
                invBindFloat[k] = (float)invMat[k];

            bones.Add(new BoneRecord(name, parent, local, comp, invBindFloat));
        }

        return (bones, maxInvBindError);
    }

    private static JObject? FindReferenceSkeletonObject(JObject export)
    {
        if (export["ReferenceSkeleton"] is JObject direct && HasBoneArrays(direct))
            return direct;
        if (export["Properties"]?["ReferenceSkeleton"] is JObject nested && HasBoneArrays(nested))
            return nested;
        return null;

        static bool HasBoneArrays(JObject obj) =>
            (obj["FinalRefBoneInfo"] is JArray a && a.Count > 0)
            || (obj["RawRefBoneInfo"] is JArray b && b.Count > 0);
    }

    private static LocalPose ReadTransformPose(JObject obj)
    {
        Vec3D loc = ReadVec3(obj["Translation"] ?? obj["Location"], new Vec3D(0, 0, 0));
        Vec3D scale = ReadVec3(obj["Scale3D"] ?? obj["Scale"], new Vec3D(1, 1, 1));
        QuatD rot = ReadQuat(obj["Rotation"]);
        return new LocalPose(loc, rot, scale);
    }

    private static List<SocketRecord> ReadActiveSockets(
        IReadOnlyList<JObject> meshExports, JObject skeletalMeshExport,
        IReadOnlyList<JObject> skeletonExports, JObject skeletonExport)
    {
        var result = new List<SocketRecord>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // UE5 USkeletalMesh::GetActiveSocketList gives mesh sockets precedence over skeleton sockets.
        CollectSocketsFromAsset(meshExports, skeletalMeshExport, result, seen);
        CollectSocketsFromAsset(skeletonExports, skeletonExport, result, seen);
        return result;
    }

    private static void CollectSocketsFromAsset(
        IReadOnlyList<JObject> exports, JObject ownerExport,
        List<SocketRecord> destination, HashSet<string> seenNames)
    {
        var socketByName = new Dictionary<string, JObject>(StringComparer.OrdinalIgnoreCase);
        var allSocketExports = new List<JObject>();
        foreach (JObject export in exports)
        {
            if (string.Equals(export.Value<string>("Type"), "SkeletalMeshSocket", StringComparison.OrdinalIgnoreCase))
            {
                allSocketExports.Add(export);
                if (export.Value<string>("Name") is { Length: > 0 } exportName)
                    socketByName.TryAdd(exportName, export);
            }
        }

        var orderedSocketExports = new List<JObject>();
        var addedObjects = new HashSet<JObject>();

        if (ownerExport["Properties"]?["Sockets"] is JArray refs)
        {
            foreach (JToken entry in refs)
            {
                JObject? resolved = ResolveSocketToken(entry, exports, socketByName);
                if (resolved is not null && addedObjects.Add(resolved))
                    orderedSocketExports.Add(resolved);
            }
        }

        foreach (JObject extra in allSocketExports)
        {
            if (addedObjects.Add(extra))
                orderedSocketExports.Add(extra);
        }

        foreach (JObject socketObj in orderedSocketExports)
        {
            JObject props = socketObj["Properties"] as JObject ?? socketObj;
            string? socketName = props.Value<string>("SocketName");
            string? boneName = props.Value<string>("BoneName");
            if (string.IsNullOrWhiteSpace(socketName) || string.IsNullOrWhiteSpace(boneName))
                continue;
            if (!seenNames.Add(socketName))
                continue;

            Vec3D loc = ReadVec3(props["RelativeLocation"], new Vec3D(0, 0, 0));
            QuatD rot = ReadRotatorOrQuat(props["RelativeRotation"]);
            Vec3D scale = ReadVec3(props["RelativeScale"], new Vec3D(1, 1, 1));
            destination.Add(new SocketRecord(socketName, boneName, new LocalPose(loc, rot, scale)));
        }
    }

    private static JObject? ResolveSocketToken(
        JToken entry, IReadOnlyList<JObject> exports, Dictionary<string, JObject> socketByName)
    {
        if (entry is not JObject obj) return null;
        if (obj["SocketName"] is not null || obj["Properties"]?["SocketName"] is not null)
            return obj;

        string? objectName = obj.Value<string>("ObjectName");
        if (!string.IsNullOrEmpty(objectName))
        {
            int colon = objectName.LastIndexOf(':');
            if (colon >= 0)
            {
                string candidate = objectName[(colon + 1)..].Trim('\'', ' ');
                if (socketByName.TryGetValue(candidate, out JObject? byName))
                    return byName;
            }
        }

        string? objectPath = obj.Value<string>("ObjectPath");
        if (!string.IsNullOrEmpty(objectPath))
        {
            int dot = objectPath.LastIndexOf('.');
            if (dot >= 0 && int.TryParse(objectPath[(dot + 1)..], out int exportIndex))
            {
                // CUE4Parse ObjectPath ".N" is 0-based index into the JSON export array (or 1-based in some dumps).
                if (exportIndex >= 0 && exportIndex < exports.Count
                    && string.Equals(exports[exportIndex].Value<string>("Type"), "SkeletalMeshSocket", StringComparison.OrdinalIgnoreCase))
                    return exports[exportIndex];
                if (exportIndex - 1 >= 0 && exportIndex - 1 < exports.Count
                    && string.Equals(exports[exportIndex - 1].Value<string>("Type"), "SkeletalMeshSocket", StringComparison.OrdinalIgnoreCase))
                    return exports[exportIndex - 1];
            }
        }

        return null;
    }

    private static List<MaterialSlotRecord> ReadMaterialSlots(JObject skeletalMeshExport, JObject properties)
    {
        var list = new List<MaterialSlotRecord>();
        JArray? mats = skeletalMeshExport["SkeletalMaterials"] as JArray
            ?? properties["Materials"] as JArray
            ?? properties["SkeletalMaterials"] as JArray;
        if (mats is null) return list;

        for (int i = 0; i < mats.Count; i++)
        {
            if (mats[i] is not JObject slot) continue;
            string slotName = slot.Value<string>("MaterialSlotName") ?? $"Slot_{i}";
            string imported = slot.Value<string>("ImportedMaterialSlotName") ?? slotName;
            list.Add(new MaterialSlotRecord(slotName, imported));
        }
        return list;
    }

    private static List<CookedLodModelSpec> ReadCookedLodSpecs(JObject skeletalMeshExport)
    {
        var specs = new List<CookedLodModelSpec>();
        if (skeletalMeshExport["LODModels"] is not JArray lodModels || lodModels.Count == 0)
            return specs;

        foreach (JToken token in lodModels)
        {
            if (token is not JObject lodObj)
            {
                specs.Add(new CookedLodModelSpec(null, null, 0, Array.Empty<CookedSectionSpec>()));
                continue;
            }

            int? numVertices = lodObj.Value<int?>("NumVertices");
            int? numTexCoords = lodObj.Value<int?>("NumTexCoords");
            var sections = new List<CookedSectionSpec>();
            int totalTriangles = 0;
            if (lodObj["Sections"] is JArray secArray)
            {
                foreach (JObject sec in secArray.OfType<JObject>())
                {
                    if (sec.Value<bool?>("bDisabled") == true)
                        continue;
                    int numTriangles = sec.Value<int?>("NumTriangles") ?? 0;
                    totalTriangles = checked(totalTriangles + Math.Max(0, numTriangles));
                    sections.Add(new CookedSectionSpec(
                        sec.Value<int?>("MaterialIndex") ?? 0,
                        sec.Value<int?>("BaseIndex") ?? 0,
                        numTriangles,
                        sec.Value<int?>("BaseVertexIndex") ?? 0,
                        sec.Value<int?>("NumVertices") ?? 0));
                }
            }
            if (totalTriangles == 0 && lodObj["Indices"] is JArray idxArray && idxArray.Count >= 3)
                totalTriangles = idxArray.Count / 3;

            specs.Add(new CookedLodModelSpec(numVertices, numTexCoords, totalTriangles, sections));
        }

        return specs;
    }

    private static BoundsD? ReadBounds(JObject skeletalMeshExport, JObject properties)
    {
        JToken? boundsToken = skeletalMeshExport["ImportedBounds"]
            ?? properties["ImportedBounds"]
            ?? properties["ExtendedBounds"]
            ?? (properties["SourceModels"] as JArray)?.FirstOrDefault()?["Bounds"];

        if (boundsToken is not JObject obj) return null;
        Vec3D origin = ReadVec3(obj["Origin"], new Vec3D(0, 0, 0));
        Vec3D extent = ReadVec3(obj["BoxExtent"], new Vec3D(0, 0, 0));
        double radius = obj.Value<double?>("SphereRadius") ?? 0.0;
        if (radius <= 0.0 && extent.X == 0.0 && extent.Y == 0.0 && extent.Z == 0.0)
            return null;
        if (!IsFinite(origin) || !IsFinite(extent) || !double.IsFinite(radius))
            return null;
        return new BoundsD(origin, extent, radius);
    }

    private static List<RegionSpec> ReadSamplingRegions(JObject skeletalMeshExport, JObject properties)
    {
        var regions = new List<RegionSpec>();
        JToken? samplingInfo = properties["SamplingInfo"] ?? skeletalMeshExport["SamplingInfo"];
        if (samplingInfo?["Regions"] is not JArray regionArray)
            return regions;

        foreach (JObject reg in regionArray.OfType<JObject>())
        {
            string name = reg.Value<string>("Name") ?? "None";
            int lodIndex = reg.Value<int?>("LODIndex") ?? -1;
            bool uniform = reg.Value<bool?>("bSupportUniformlyDistributedSampling") ?? false;

            var matFilters = new List<string>();
            if (reg["MaterialFilters"] is JArray mfArray)
            {
                foreach (JToken mf in mfArray)
                {
                    string? matName = mf.Type == JTokenType.String
                        ? mf.Value<string>()
                        : (mf as JObject)?.Value<string>("MaterialName");
                    if (!string.IsNullOrWhiteSpace(matName))
                        matFilters.Add(matName);
                }
            }

            var boneFilters = new List<BoneFilterSpec>();
            if (reg["BoneFilters"] is JArray bfArray)
            {
                foreach (JObject bf in bfArray.OfType<JObject>())
                {
                    string? boneName = bf.Value<string>("BoneName");
                    if (string.IsNullOrWhiteSpace(boneName)) continue;
                    bool include = bf.Value<bool?>("bIncludeOrExclude") ?? true;
                    bool applyToChildren = bf.Value<bool?>("bApplyToChildren") ?? false;
                    boneFilters.Add(new BoneFilterSpec(boneName, include, applyToChildren));
                }
            }

            regions.Add(new RegionSpec(name, lodIndex, uniform, matFilters, boneFilters));
        }

        return regions;
    }

    private static List<RegionBuiltDataSpec?> ReadSamplingRegionBuiltData(JObject skeletalMeshExport, JObject properties)
    {
        var result = new List<RegionBuiltDataSpec?>();
        JToken? samplingInfo = properties["SamplingInfo"] ?? skeletalMeshExport["SamplingInfo"];
        if (samplingInfo?["BuiltData"]?["RegionBuiltData"] is not JArray builtArray)
            return result;

        foreach (JToken entry in builtArray)
        {
            if (entry is not JObject obj)
            {
                result.Add(null);
                continue;
            }

            int[] triangleIndices = ReadIntArray(obj["TriangleIndices"]);
            int[] vertices = ReadIntArray(obj["Vertices"]);
            int[] boneIndices = ReadIntArray(obj["BoneIndices"]);
            AliasTableRecord sampler = ReadAliasTable(obj["AreaWeightedSampler"]);
            result.Add(new RegionBuiltDataSpec(triangleIndices, vertices, boneIndices, sampler));
        }

        return result;
    }

    private static List<AliasTableRecord?> ReadWholeMeshBuiltData(JObject skeletalMeshExport, JObject properties)
    {
        var result = new List<AliasTableRecord?>();
        JToken? samplingInfo = properties["SamplingInfo"] ?? skeletalMeshExport["SamplingInfo"];
        if (samplingInfo?["BuiltData"]?["WholeMeshBuiltData"] is not JArray builtArray)
            return result;

        foreach (JToken entry in builtArray)
        {
            if (entry is not JObject obj)
            {
                result.Add(null);
                continue;
            }
            JToken? samplerToken = obj["AreaWeightedTriangleSampler"] ?? obj["AreaWeightedSampler"];
            result.Add(samplerToken is JObject ? ReadAliasTable(samplerToken) : null);
        }

        return result;
    }

    private static AliasTableRecord ReadAliasTable(JToken? token)
    {
        if (token is not JObject obj)
            return new AliasTableRecord(Array.Empty<float>(), Array.Empty<int>(), 0f);
        float[] prob = ReadFloatArray(obj["Prob"]);
        int[] alias = ReadIntArray(obj["Alias"]);
        float totalWeight = obj.Value<float?>("TotalWeight") ?? 0f;
        return new AliasTableRecord(prob, alias, totalWeight);
    }

    private static int[] ReadIntArray(JToken? token)
    {
        if (token is not JArray arr || arr.Count == 0)
            return Array.Empty<int>();
        int[] values = new int[arr.Count];
        for (int i = 0; i < arr.Count; i++)
            values[i] = arr[i].Value<int>();
        return values;
    }

    private static float[] ReadFloatArray(JToken? token)
    {
        if (token is not JArray arr || arr.Count == 0)
            return Array.Empty<float>();
        float[] values = new float[arr.Count];
        for (int i = 0; i < arr.Count; i++)
            values[i] = arr[i].Value<float>();
        return values;
    }

    private static Vec3D ReadVec3(JToken? token, Vec3D fallback)
    {
        if (token is not JObject obj) return fallback;
        double x = obj.Value<double?>("X") ?? fallback.X;
        double y = obj.Value<double?>("Y") ?? fallback.Y;
        double z = obj.Value<double?>("Z") ?? fallback.Z;
        return new Vec3D(SanitizeZero(x), SanitizeZero(y), SanitizeZero(z));
    }

    private static QuatD ReadQuat(JToken? token)
    {
        if (token is not JObject obj) return new QuatD(0, 0, 0, 1);
        double x = obj.Value<double?>("X") ?? 0.0;
        double y = obj.Value<double?>("Y") ?? 0.0;
        double z = obj.Value<double?>("Z") ?? 0.0;
        double w = obj.Value<double?>("W") ?? 1.0;
        return NormalizeQuat(new QuatD(x, y, z, w));
    }

    private static QuatD ReadRotatorOrQuat(JToken? token)
    {
        if (token is not JObject obj) return new QuatD(0, 0, 0, 1);
        if (obj["W"] is not null)
            return ReadQuat(obj);
        double pitch = obj.Value<double?>("Pitch") ?? 0.0;
        double yaw = obj.Value<double?>("Yaw") ?? 0.0;
        double roll = obj.Value<double?>("Roll") ?? 0.0;
        return RotatorToQuaternion(pitch, yaw, roll);
    }

    // -------------------------------------------------------------------------
    // Transform, Quaternion, and Matrix Math (matching LumenFX runtime exactly)
    // -------------------------------------------------------------------------

    /// <summary>
    /// Converts Unreal Rotator (Pitch, Yaw, Roll in degrees) to UE Quaternion,
    /// matching NativeSceneMath.rotatorQuaternion / UE5 TRotator::Quaternion().
    /// </summary>
    private static QuatD RotatorToQuaternion(double pitch, double yaw, double roll)
    {
        const double DegToHalfRad = (Math.PI / 180.0) * 0.5;
        double halfPitch = (pitch % 360.0) * DegToHalfRad;
        double halfYaw = (yaw % 360.0) * DegToHalfRad;
        double halfRoll = (roll % 360.0) * DegToHalfRad;

        double sp = Math.Sin(halfPitch), cp = Math.Cos(halfPitch);
        double sy = Math.Sin(halfYaw), cy = Math.Cos(halfYaw);
        double sr = Math.Sin(halfRoll), cr = Math.Cos(halfRoll);

        double qx = cr * sp * sy - sr * cp * cy;
        double qy = -cr * sp * cy - sr * cp * sy;
        double qz = cr * cp * sy - sr * sp * cy;
        double qw = cr * cp * cy + sr * sp * sy;
        return NormalizeQuat(new QuatD(qx, qy, qz, qw));
    }

    private static QuatD NormalizeQuat(QuatD q)
    {
        double lenSq = q.X * q.X + q.Y * q.Y + q.Z * q.Z + q.W * q.W;
        if (!double.IsFinite(lenSq) || lenSq < 1e-16)
            return new QuatD(0, 0, 0, 1);
        double inv = 1.0 / Math.Sqrt(lenSq);
        return new QuatD(SanitizeZero(q.X * inv), SanitizeZero(q.Y * inv), SanitizeZero(q.Z * inv), SanitizeZero(q.W * inv));
    }

    private static QuatD MultiplyQuat(QuatD a, QuatD b) => NormalizeQuat(new QuatD(
        a.W * b.X + a.X * b.W + a.Y * b.Z - a.Z * b.Y,
        a.W * b.Y - a.X * b.Z + a.Y * b.W + a.Z * b.X,
        a.W * b.Z + a.X * b.Y - a.Y * b.X + a.Z * b.W,
        a.W * b.W - a.X * b.X - a.Y * b.Y - a.Z * b.Z));

    /// <summary>
    /// Composes parent * child transform identically to SceneComponentTransform.compose / UE FTransform::Multiply.
    /// </summary>
    private static LocalPose ComposeTransform(LocalPose parent, LocalPose local)
    {
        double[] parentMat = BuildSrtMatrix(parent);
        double[] localMat = BuildSrtMatrix(local);
        double[] composed = Multiply4x4(parentMat, localMat);

        var location = new Vec3D(composed[12], composed[13], composed[14]);
        var scale = new Vec3D(
            parent.Scale.X * local.Scale.X,
            parent.Scale.Y * local.Scale.Y,
            parent.Scale.Z * local.Scale.Z);

        bool negativeScale = parent.Scale.X < 0 || parent.Scale.Y < 0 || parent.Scale.Z < 0
            || local.Scale.X < 0 || local.Scale.Y < 0 || local.Scale.Z < 0;

        QuatD rotation = negativeScale
            ? ExtractQuaternionWithScale(composed, scale)
            : MultiplyQuat(parent.Rotation, local.Rotation);

        return new LocalPose(location, rotation, scale);
    }

    /// <summary>
    /// Builds a 4x4 matrix in JOML column-major order (identical to UE FMatrix row-by-row serialization),
    /// matching NiagaraComponentMatrices.srt(qx, qy, qz, qw, sx, sy, sz, tx, ty, tz).
    /// Layout: m[col * 4 + row].
    /// </summary>
    private static double[] BuildSrtMatrix(LocalPose pose)
    {
        double x = pose.Rotation.X, y = pose.Rotation.Y, z = pose.Rotation.Z, w = pose.Rotation.W;
        double sx = pose.Scale.X, sy = pose.Scale.Y, sz = pose.Scale.Z;
        double tx = pose.Location.X, ty = pose.Location.Y, tz = pose.Location.Z;

        double x2 = x + x, y2 = y + y, z2 = z + z;
        double xx = x * x2, yy = y * y2, zz = z * z2;
        double xy = x * y2, xz = x * z2, yz = y * z2;
        double wx = w * x2, wy = w * y2, wz = w * z2;

        return new double[16]
        {
            (1.0 - (yy + zz)) * sx, (xy + wz) * sx,         (xz - wy) * sx,         0.0,
            (xy - wz) * sy,         (1.0 - (xx + zz)) * sy, (yz + wx) * sy,         0.0,
            (xz + wy) * sz,         (yz - wx) * sz,         (1.0 - (xx + yy)) * sz, 0.0,
            tx,                     ty,                     tz,                     1.0
        };
    }

    private static double[] Multiply4x4(double[] a, double[] b)
    {
        double[] res = new double[16];
        for (int col = 0; col < 4; col++)
        {
            for (int row = 0; row < 4; row++)
            {
                double sum = 0.0;
                for (int k = 0; k < 4; k++)
                    sum += a[k * 4 + row] * b[col * 4 + k];
                res[col * 4 + row] = sum;
            }
        }
        return res;
    }

    private static double Determinant4x4(double[] m)
    {
        double m00 = m[0], m01 = m[1], m02 = m[2], m03 = m[3];
        double m10 = m[4], m11 = m[5], m12 = m[6], m13 = m[7];
        double m20 = m[8], m21 = m[9], m22 = m[10], m23 = m[11];
        double m30 = m[12], m31 = m[13], m32 = m[14], m33 = m[15];

        double b00 = m00 * m11 - m01 * m10;
        double b01 = m00 * m12 - m02 * m10;
        double b02 = m00 * m13 - m03 * m10;
        double b03 = m01 * m12 - m02 * m11;
        double b04 = m01 * m13 - m03 * m11;
        double b05 = m02 * m13 - m03 * m12;
        double b06 = m20 * m31 - m21 * m30;
        double b07 = m20 * m32 - m22 * m30;
        double b08 = m20 * m33 - m23 * m30;
        double b09 = m21 * m32 - m22 * m31;
        double b10 = m21 * m33 - m23 * m31;
        double b11 = m22 * m33 - m23 * m32;

        return b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;
    }

    /// <summary>
    /// Computes the safe 4x4 inverse matching NiagaraComponentMatrices.inverse().
    /// </summary>
    private static double[] SafeInvertMatrix(double[] m)
    {
        bool nil = Math.Abs(m[0]) <= 1e-8 && Math.Abs(m[1]) <= 1e-8 && Math.Abs(m[2]) <= 1e-8
            && Math.Abs(m[4]) <= 1e-8 && Math.Abs(m[5]) <= 1e-8 && Math.Abs(m[6]) <= 1e-8
            && Math.Abs(m[8]) <= 1e-8 && Math.Abs(m[9]) <= 1e-8 && Math.Abs(m[10]) <= 1e-8;
        double det = Determinant4x4(m);
        if (nil || det == 0.0 || !double.IsFinite(det))
        {
            return new double[16]
            {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
            };
        }

        double m00 = m[0], m01 = m[1], m02 = m[2], m03 = m[3];
        double m10 = m[4], m11 = m[5], m12 = m[6], m13 = m[7];
        double m20 = m[8], m21 = m[9], m22 = m[10], m23 = m[11];
        double m30 = m[12], m31 = m[13], m32 = m[14], m33 = m[15];

        double b00 = m00 * m11 - m01 * m10;
        double b01 = m00 * m12 - m02 * m10;
        double b02 = m00 * m13 - m03 * m10;
        double b03 = m01 * m12 - m02 * m11;
        double b04 = m01 * m13 - m03 * m11;
        double b05 = m02 * m13 - m03 * m12;
        double b06 = m20 * m31 - m21 * m30;
        double b07 = m20 * m32 - m22 * m30;
        double b08 = m20 * m33 - m23 * m30;
        double b09 = m21 * m32 - m22 * m31;
        double b10 = m21 * m33 - m23 * m31;
        double b11 = m22 * m33 - m23 * m32;

        double invDet = 1.0 / det;
        return new double[16]
        {
            (m11 * b11 - m12 * b10 + m13 * b09) * invDet,
            (-m01 * b11 + m02 * b10 - m03 * b09) * invDet,
            (m31 * b05 - m32 * b04 + m33 * b03) * invDet,
            (-m21 * b05 + m22 * b04 - m23 * b03) * invDet,

            (-m10 * b11 + m12 * b08 - m13 * b07) * invDet,
            (m00 * b11 - m02 * b08 + m03 * b07) * invDet,
            (-m30 * b05 + m32 * b02 - m33 * b01) * invDet,
            (m20 * b05 - m22 * b02 + m23 * b01) * invDet,

            (m10 * b10 - m11 * b08 + m13 * b06) * invDet,
            (-m00 * b10 + m01 * b08 - m03 * b06) * invDet,
            (m30 * b04 - m31 * b02 + m33 * b00) * invDet,
            (-m20 * b04 + m21 * b02 - m23 * b00) * invDet,

            (-m10 * b09 + m11 * b07 - m12 * b06) * invDet,
            (m00 * b09 - m01 * b07 + m02 * b06) * invDet,
            (-m30 * b03 + m31 * b01 - m32 * b00) * invDet,
            (m20 * b03 - m21 * b01 + m22 * b00) * invDet
        };
    }

    private static QuatD ExtractQuaternionWithScale(double[] matrix, Vec3D scale)
    {
        double[] rotMat = (double[])matrix.Clone();
        for (int col = 0; col < 3; col++)
        {
            double x = rotMat[col * 4 + 0], y = rotMat[col * 4 + 1], z = rotMat[col * 4 + 2];
            double sq = x * x + y * y + z * z;
            double invLen = sq > 0.0 ? 1.0 / Math.Sqrt(sq) : 1.0;
            double desired = col == 0 ? scale.X : col == 1 ? scale.Y : scale.Z;
            double mult = (desired >= 0.0 ? 1.0 : -1.0) * invLen;
            rotMat[col * 4 + 0] = x * mult;
            rotMat[col * 4 + 1] = y * mult;
            rotMat[col * 4 + 2] = z * mult;
        }

        for (int col = 0; col < 3; col++)
        {
            if (Math.Abs(rotMat[col * 4 + 0]) <= 0.0001
                && Math.Abs(rotMat[col * 4 + 1]) <= 0.0001
                && Math.Abs(rotMat[col * 4 + 2]) <= 0.0001)
                return new QuatD(0, 0, 0, 1);
        }

        double trace = rotMat[0] + rotMat[5] + rotMat[10];
        if (trace > 0.0)
        {
            double inv = 1.0 / Math.Sqrt(trace + 1.0);
            double s = 0.5 * inv;
            return NormalizeQuat(new QuatD(
                (rotMat[6] - rotMat[9]) * s,
                (rotMat[8] - rotMat[2]) * s,
                (rotMat[1] - rotMat[4]) * s,
                0.5 / inv));
        }

        int i = rotMat[5] > rotMat[0] ? 1 : 0;
        if (rotMat[10] > rotMat[i * 4 + i]) i = 2;
        int j = (i + 1) % 3, k = (j + 1) % 3;
        double invDiag = 1.0 / Math.Sqrt(rotMat[i * 4 + i] - rotMat[j * 4 + j] - rotMat[k * 4 + k] + 1.0);
        double[] q = new double[4];
        q[i] = 0.5 / invDiag;
        double s2 = 0.5 * invDiag;
        q[3] = (rotMat[j * 4 + k] - rotMat[k * 4 + j]) * s2;
        q[j] = (rotMat[i * 4 + j] + rotMat[j * 4 + i]) * s2;
        q[k] = (rotMat[i * 4 + k] + rotMat[k * 4 + i]) * s2;
        return NormalizeQuat(new QuatD(q[0], q[1], q[2], q[3]));
    }

    private static double SanitizeZero(double value) => value == 0.0 ? 0.0 : value;
    private static bool IsFinite(Vec3D v) => double.IsFinite(v.X) && double.IsFinite(v.Y) && double.IsFinite(v.Z);

    // -------------------------------------------------------------------------
    // Skinned glTF 2.0 (.glb) Reader
    // -------------------------------------------------------------------------

    private static SkinnedGlb ReadSkinnedGlb(string path)
    {
        byte[] raw = File.ReadAllBytes(path);
        if (raw.Length < 20)
            throw new ConversionException($"Truncated GLB file: {path}");
        uint magic = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(0, 4));
        uint version = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(4, 4));
        uint totalLength = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(8, 4));
        if (magic != GlbMagic || version != 2 || totalLength > raw.Length)
            throw new ConversionException($"Invalid GLB header in {path}");

        JObject? document = null;
        ReadOnlyMemory<byte> binary = ReadOnlyMemory<byte>.Empty;
        int offset = 12;
        while (offset + 8 <= totalLength)
        {
            int chunkLength = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(offset, 4)));
            uint chunkType = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(offset + 4, 4));
            offset += 8;
            if (chunkLength < 0 || offset + chunkLength > totalLength)
                throw new ConversionException($"Invalid GLB chunk bounds in {path}");
            if (chunkType == GlbChunkJson)
                document = JObject.Parse(Encoding.UTF8.GetString(raw, offset, chunkLength));
            else if (chunkType == GlbChunkBin)
                binary = new ReadOnlyMemory<byte>(raw, offset, chunkLength);
            offset += chunkLength;
        }
        if (document is null)
            throw new ConversionException($"Missing JSON chunk in GLB: {path}");
        if (binary.IsEmpty)
            throw new ConversionException($"Missing BIN chunk in GLB: {path}");

        JArray meshes = document["meshes"] as JArray
            ?? throw new ConversionException($"GLB contains no meshes: {path}");
        JArray accessors = document["accessors"] as JArray
            ?? throw new ConversionException($"GLB has no accessors: {path}");
        JArray bufferViews = document["bufferViews"] as JArray
            ?? throw new ConversionException($"GLB has no bufferViews: {path}");
        JArray? nodes = document["nodes"] as JArray;
        JArray? skins = document["skins"] as JArray;
        JArray? materials = document["materials"] as JArray;

        int meshIndex = 0;
        int skinIndex = 0;
        if (nodes is not null)
        {
            foreach (JObject node in nodes.OfType<JObject>())
            {
                if (node.Value<int?>("mesh") is int foundMesh)
                {
                    meshIndex = foundMesh;
                    if (node.Value<int?>("skin") is int foundSkin)
                        skinIndex = foundSkin;
                    break;
                }
            }
        }

        var jointNames = new List<string>();
        if (skins is not null && skinIndex >= 0 && skinIndex < skins.Count && nodes is not null)
        {
            if (skins[skinIndex]?["joints"] is JArray jointArray)
            {
                foreach (JToken jTok in jointArray)
                {
                    int nodeIdx = jTok.Value<int>();
                    if (nodeIdx < 0 || nodeIdx >= nodes.Count)
                        throw new ConversionException($"GLB skin joint node index {nodeIdx} out of range: {path}");
                    string nodeName = nodes[nodeIdx]?.Value<string>("name") ?? $"Joint_{jointNames.Count}";
                    jointNames.Add(nodeName);
                }
            }
        }

        if (meshIndex < 0 || meshIndex >= meshes.Count)
            throw new ConversionException($"GLB mesh index {meshIndex} out of range: {path}");

        JArray primitivesArray = meshes[meshIndex]?["primitives"] as JArray
            ?? throw new ConversionException($"GLB mesh contains no primitives: {path}");

        var primitives = new List<GlbPrimitive>(primitivesArray.Count);
        foreach (JObject prim in primitivesArray.OfType<JObject>())
        {
            JObject attributes = prim["attributes"] as JObject
                ?? throw new ConversionException($"GLB primitive has no attributes: {path}");

            int positionIndex = attributes.Value<int?>("POSITION")
                ?? throw new ConversionException($"GLB primitive missing POSITION attribute: {path}");
            float[] gltfPositions = ReadFloats(accessors, bufferViews, binary.Span, positionIndex, 3, out int vertexCount);

            float[] gltfNormals = attributes.Value<int?>("NORMAL") is int normalIndex
                ? ReadFloats(accessors, bufferViews, binary.Span, normalIndex, 3, out int normalCount)
                : CreateDefaultNormals(vertexCount, out normalCount);
            if (normalCount != vertexCount)
                throw new ConversionException($"GLB NORMAL count {normalCount} != POSITION count {vertexCount}: {path}");

            float[] gltfTangents = new float[checked(vertexCount * 3)];
            float[] binormalSigns = new float[vertexCount];
            if (attributes.Value<int?>("TANGENT") is int tangentIndex)
            {
                float[] tangents4 = ReadFloats(accessors, bufferViews, binary.Span, tangentIndex, 4, out int tangentCount);
                if (tangentCount != vertexCount)
                    throw new ConversionException($"GLB TANGENT count {tangentCount} != POSITION count {vertexCount}: {path}");
                for (int i = 0; i < vertexCount; i++)
                {
                    gltfTangents[i * 3 + 0] = tangents4[i * 4 + 0];
                    gltfTangents[i * 3 + 1] = tangents4[i * 4 + 1];
                    gltfTangents[i * 3 + 2] = tangents4[i * 4 + 2];
                    binormalSigns[i] = tangents4[i * 4 + 3] < 0f ? -1f : 1f;
                }
            }
            else
            {
                for (int i = 0; i < vertexCount; i++)
                {
                    gltfTangents[i * 3 + 0] = 1f;
                    binormalSigns[i] = 1f;
                }
            }

            float[]? colors = null;
            if (attributes.Value<int?>("COLOR_0") is int colorIndex)
            {
                JObject colorAccessor = (JObject)accessors[colorIndex];
                string colorType = colorAccessor.Value<string>("type") ?? "VEC4";
                int components = colorType == "VEC3" ? 3 : 4;
                float[] rawColor = ReadFloats(accessors, bufferViews, binary.Span, colorIndex, components, out int colorCount);
                if (colorCount != vertexCount)
                    throw new ConversionException($"GLB COLOR_0 count {colorCount} != POSITION count {vertexCount}: {path}");
                if (components == 4)
                {
                    colors = rawColor;
                }
                else
                {
                    colors = new float[checked(vertexCount * 4)];
                    for (int i = 0; i < vertexCount; i++)
                    {
                        colors[i * 4 + 0] = rawColor[i * 3 + 0];
                        colors[i * 4 + 1] = rawColor[i * 3 + 1];
                        colors[i * 4 + 2] = rawColor[i * 3 + 2];
                        colors[i * 4 + 3] = 1f;
                    }
                }
            }

            var uvs = new List<float[]>();
            for (int ch = 0; ch < 8; ch++)
            {
                if (attributes.Value<int?>("TEXCOORD_" + ch) is not int uvIndex) break;
                float[] uv = ReadFloats(accessors, bufferViews, binary.Span, uvIndex, 2, out int uvCount);
                if (uvCount != vertexCount)
                    throw new ConversionException($"GLB TEXCOORD_{ch} count {uvCount} != POSITION count {vertexCount}: {path}");
                uvs.Add(uv);
            }

            var jointSets = new List<int[]>();
            var weightSets = new List<float[]>();
            for (int set = 0; set < 4; set++)
            {
                int? jIdx = attributes.Value<int?>("JOINTS_" + set);
                int? wIdx = attributes.Value<int?>("WEIGHTS_" + set);
                if (jIdx is null || wIdx is null) break;

                int[] joints = ReadUnsignedInts(accessors, bufferViews, binary.Span, jIdx.Value, 4, out int jCount);
                float[] weights = ReadFloats(accessors, bufferViews, binary.Span, wIdx.Value, 4, out int wCount);
                if (jCount != vertexCount || wCount != vertexCount)
                    throw new ConversionException($"GLB JOINTS_{set}/WEIGHTS_{set} count mismatch against POSITION ({vertexCount}): {path}");
                jointSets.Add(joints);
                weightSets.Add(weights);
            }

            int[] indices;
            if (prim.Value<int?>("indices") is int indicesIndex)
            {
                indices = ReadScalarIndices(accessors, bufferViews, binary.Span, indicesIndex);
            }
            else
            {
                indices = new int[vertexCount];
                for (int i = 0; i < vertexCount; i++) indices[i] = i;
            }

            int matIdx = prim.Value<int?>("material") ?? -1;
            string? matName = materials is not null && matIdx >= 0 && matIdx < materials.Count
                ? materials[matIdx]?.Value<string>("name")
                : null;

            primitives.Add(new GlbPrimitive(
                matIdx, matName, vertexCount, gltfPositions, gltfNormals, gltfTangents, binormalSigns,
                colors, uvs, indices, jointSets.ToArray(), weightSets.ToArray()));
        }

        return new SkinnedGlb(primitives, jointNames);
    }

    private static float[] CreateDefaultNormals(int vertexCount, out int count)
    {
        count = vertexCount;
        float[] normals = new float[checked(vertexCount * 3)];
        for (int i = 0; i < vertexCount; i++) normals[i * 3 + 1] = 1f;
        return normals;
    }

    private static float[] ReadFloats(JArray accessors, JArray bufferViews, ReadOnlySpan<byte> bin,
        int accessorIndex, int expectedComponents, out int count)
    {
        JObject accessor = (JObject)accessors[accessorIndex];
        int bufferViewIndex = accessor.Value<int>("bufferView");
        JObject view = (JObject)bufferViews[bufferViewIndex];
        int componentType = accessor.Value<int>("componentType");
        bool normalized = accessor.Value<bool?>("normalized") ?? false;
        count = accessor.Value<int>("count");
        int baseOffset = (view.Value<int?>("byteOffset") ?? 0) + (accessor.Value<int?>("byteOffset") ?? 0);
        int componentSize = ComponentByteSize(componentType);
        int elementSize = checked(componentSize * expectedComponents);
        int stride = view.Value<int?>("byteStride") ?? elementSize;
        if (stride < elementSize)
            throw new ConversionException($"Invalid GLB bufferView byteStride {stride} < {elementSize}");

        float[] output = new float[checked(count * expectedComponents)];
        for (int i = 0; i < count; i++)
        {
            int elemOffset = checked(baseOffset + i * stride);
            for (int c = 0; c < expectedComponents; c++)
            {
                int pos = checked(elemOffset + c * componentSize);
                output[i * expectedComponents + c] = ReadScalarAsFloat(bin.Slice(pos, componentSize), componentType, normalized);
            }
        }
        return output;
    }

    private static int[] ReadUnsignedInts(JArray accessors, JArray bufferViews, ReadOnlySpan<byte> bin,
        int accessorIndex, int expectedComponents, out int count)
    {
        JObject accessor = (JObject)accessors[accessorIndex];
        int bufferViewIndex = accessor.Value<int>("bufferView");
        JObject view = (JObject)bufferViews[bufferViewIndex];
        int componentType = accessor.Value<int>("componentType");
        count = accessor.Value<int>("count");
        int baseOffset = (view.Value<int?>("byteOffset") ?? 0) + (accessor.Value<int?>("byteOffset") ?? 0);
        int componentSize = ComponentByteSize(componentType);
        int elementSize = checked(componentSize * expectedComponents);
        int stride = view.Value<int?>("byteStride") ?? elementSize;
        if (stride < elementSize)
            throw new ConversionException($"Invalid GLB bufferView byteStride {stride} < {elementSize}");

        int[] output = new int[checked(count * expectedComponents)];
        for (int i = 0; i < count; i++)
        {
            int elemOffset = checked(baseOffset + i * stride);
            for (int c = 0; c < expectedComponents; c++)
            {
                int pos = checked(elemOffset + c * componentSize);
                output[i * expectedComponents + c] = componentType switch
                {
                    ComponentUnsignedByte => bin[pos],
                    ComponentUnsignedShort => BinaryPrimitives.ReadUInt16LittleEndian(bin.Slice(pos, 2)),
                    ComponentUnsignedInt => checked((int)BinaryPrimitives.ReadUInt32LittleEndian(bin.Slice(pos, 4))),
                    _ => throw new ConversionException($"Unsupported GLB joint componentType {componentType}")
                };
            }
        }
        return output;
    }

    private static int[] ReadScalarIndices(JArray accessors, JArray bufferViews, ReadOnlySpan<byte> bin, int accessorIndex)
    {
        JObject accessor = (JObject)accessors[accessorIndex];
        int bufferViewIndex = accessor.Value<int>("bufferView");
        JObject view = (JObject)bufferViews[bufferViewIndex];
        int componentType = accessor.Value<int>("componentType");
        int count = accessor.Value<int>("count");
        int baseOffset = (view.Value<int?>("byteOffset") ?? 0) + (accessor.Value<int?>("byteOffset") ?? 0);
        int componentSize = ComponentByteSize(componentType);
        int stride = view.Value<int?>("byteStride") ?? componentSize;

        int[] indices = new int[count];
        for (int i = 0; i < count; i++)
        {
            int pos = checked(baseOffset + i * stride);
            indices[i] = componentType switch
            {
                ComponentUnsignedByte => bin[pos],
                ComponentUnsignedShort => BinaryPrimitives.ReadUInt16LittleEndian(bin.Slice(pos, 2)),
                ComponentUnsignedInt => checked((int)BinaryPrimitives.ReadUInt32LittleEndian(bin.Slice(pos, 4))),
                _ => throw new ConversionException($"Unsupported GLB index componentType {componentType}")
            };
        }
        return indices;
    }

    private static int ComponentByteSize(int componentType) => componentType switch
    {
        ComponentByte or ComponentUnsignedByte => 1,
        ComponentShort or ComponentUnsignedShort => 2,
        ComponentUnsignedInt or ComponentFloat => 4,
        _ => throw new ConversionException($"Unsupported GLB componentType {componentType}")
    };

    private static float ReadScalarAsFloat(ReadOnlySpan<byte> slice, int componentType, bool normalized) => componentType switch
    {
        ComponentFloat => BinaryPrimitives.ReadSingleLittleEndian(slice),
        ComponentUnsignedByte => normalized ? slice[0] / 255f : slice[0],
        ComponentByte => normalized ? Math.Max(((sbyte)slice[0]) / 127f, -1f) : (sbyte)slice[0],
        ComponentUnsignedShort => normalized
            ? BinaryPrimitives.ReadUInt16LittleEndian(slice) / 65535f
            : BinaryPrimitives.ReadUInt16LittleEndian(slice),
        ComponentShort => normalized
            ? Math.Max(BinaryPrimitives.ReadInt16LittleEndian(slice) / 32767f, -1f)
            : BinaryPrimitives.ReadInt16LittleEndian(slice),
        ComponentUnsignedInt => BinaryPrimitives.ReadUInt32LittleEndian(slice),
        _ => throw new ConversionException($"Unsupported GLB componentType {componentType}")
    };

    // -------------------------------------------------------------------------
    // Geometry, Sections, Skin Weights, Area Sampling & Regions
    // -------------------------------------------------------------------------

    private static int[] ResolveJointMapping(
        IReadOnlyList<string> jointNodeNames, Dictionary<string, int> boneIndexByName, string glbPath)
    {
        int[] map = new int[jointNodeNames.Count];
        for (int j = 0; j < jointNodeNames.Count; j++)
        {
            if (boneIndexByName.TryGetValue(jointNodeNames[j], out int boneIdx))
            {
                map[j] = boneIdx;
            }
            else
            {
                map[j] = -1;
            }
        }
        return map;
    }

    private static List<(int SkeletonBone, float Weight)> ExtractVertexInfluences(
        GlbPrimitive prim, int vertexIndex, int[] jointToSkeletonBone)
    {
        var list = new List<(int SkeletonBone, float Weight)>(4);
        for (int set = 0; set < prim.JointSets.Length; set++)
        {
            int[] joints = prim.JointSets[set];
            float[] weights = prim.WeightSets[set];
            int baseIdx = vertexIndex * 4;
            for (int lane = 0; lane < 4; lane++)
            {
                float w = weights[baseIdx + lane];
                if (!float.IsFinite(w) || w <= 0f) continue;

                int jointIdx = joints[baseIdx + lane];
                int boneIdx;
                if (jointToSkeletonBone.Length == 0)
                {
                    boneIdx = 0;
                }
                else
                {
                    if (jointIdx < 0 || jointIdx >= jointToSkeletonBone.Length)
                        throw new ConversionException($"Vertex {vertexIndex} references out-of-range glTF joint {jointIdx}");
                    boneIdx = jointToSkeletonBone[jointIdx];
                    if (boneIdx < 0)
                        throw new ConversionException($"Vertex {vertexIndex} references glTF joint {jointIdx} not present in ReferenceSkeleton");
                }

                // Merge duplicate bone entries on the same vertex.
                bool merged = false;
                for (int k = 0; k < list.Count; k++)
                {
                    if (list[k].SkeletonBone == boneIdx)
                    {
                        list[k] = (boneIdx, list[k].Weight + w);
                        merged = true;
                        break;
                    }
                }
                if (!merged)
                    list.Add((boneIdx, w));
            }
        }

        if (list.Count == 0)
            list.Add((0, 1f));
        return list;
    }

    private static int ResolveUvChannelCount(IReadOnlyList<GlbPrimitive> primitives, CookedLodModelSpec? cookedLod)
    {
        int maxGlbUvs = 0;
        foreach (GlbPrimitive prim in primitives)
            if (prim.Uvs.Count > maxGlbUvs) maxGlbUvs = prim.Uvs.Count;

        if (maxGlbUvs == 0) return 0;

        if (cookedLod?.NumTexCoords is int cookedCount && cookedCount >= 1 && cookedCount <= maxGlbUvs)
            return Math.Min(cookedCount, 8);

        // Trim trailing all-zero UV padding channels while preserving at least TEXCOORD_0.
        int active = 1;
        for (int ch = maxGlbUvs - 1; ch >= 1; ch--)
        {
            bool hasNonZero = false;
            foreach (GlbPrimitive prim in primitives)
            {
                if (ch < prim.Uvs.Count && prim.Uvs[ch].Any(v => v != 0f))
                {
                    hasNonZero = true;
                    break;
                }
            }
            if (hasNonZero)
            {
                active = ch + 1;
                break;
            }
        }
        return Math.Min(active, 8);
    }

    private static int ResolvePrimitiveMaterialIndex(
        GlbPrimitive prim, int primitiveIndex, IReadOnlyList<MaterialSlotRecord> materialSlots)
    {
        if (prim.MaterialIndex >= 0 && (materialSlots.Count == 0 || prim.MaterialIndex < materialSlots.Count))
            return prim.MaterialIndex;
        if (!string.IsNullOrEmpty(prim.MaterialName))
        {
            for (int i = 0; i < materialSlots.Count; i++)
            {
                if (string.Equals(materialSlots[i].SlotName, prim.MaterialName, StringComparison.OrdinalIgnoreCase)
                    || string.Equals(materialSlots[i].ImportedSlotName, prim.MaterialName, StringComparison.OrdinalIgnoreCase))
                    return i;
            }
        }
        return primitiveIndex;
    }

    private static List<SectionRecord> ResolveLodSections(
        int primitiveCount, int totalVertices, int totalIndices,
        CookedLodModelSpec? cookedLod, List<SectionRecord> primitiveSections)
    {
        if (primitiveCount == 1 && cookedLod is not null && cookedLod.Sections.Count > 0)
        {
            bool valid = true;
            var covered = new bool[totalVertices];
            int totalSecTriangles = 0;
            var candidate = new List<SectionRecord>(cookedLod.Sections.Count);

            foreach (CookedSectionSpec sec in cookedLod.Sections)
            {
                if (sec.BaseVertexIndex < 0 || sec.NumVertices < 0 || sec.BaseVertexIndex + sec.NumVertices > totalVertices
                    || sec.BaseIndex < 0 || sec.NumTriangles < 0 || sec.BaseIndex + sec.NumTriangles * 3L > totalIndices)
                {
                    valid = false;
                    break;
                }
                for (int v = sec.BaseVertexIndex; v < sec.BaseVertexIndex + sec.NumVertices; v++)
                {
                    if (covered[v])
                    {
                        valid = false;
                        break;
                    }
                    covered[v] = true;
                }
                if (!valid) break;
                totalSecTriangles += sec.NumTriangles;
                candidate.Add(new SectionRecord(
                    sec.MaterialIndex, sec.BaseIndex, sec.NumTriangles, sec.BaseVertexIndex, sec.NumVertices, Array.Empty<int>()));
            }

            if (valid && totalSecTriangles * 3 == totalIndices && covered.All(c => c))
                return candidate;
        }

        return primitiveSections;
    }

    private static (List<SectionRecord> Sections, List<(int LocalBone, ushort Weight)>[] EncodedWeights, int[] VertexSectionMap)
        BuildSectionBoneMapsAndWeights(
            List<SectionRecord> baseSections,
            int totalVertices,
            List<(int SkeletonBone, float Weight)>[] rawVertexInfluences)
    {
        int[] vertexSectionMap = new int[totalVertices];
        Array.Fill(vertexSectionMap, -1);

        var finalSections = new List<SectionRecord>(baseSections.Count);
        var sectionBoneMaps = new Dictionary<int, int>[baseSections.Count];

        for (int s = 0; s < baseSections.Count; s++)
        {
            SectionRecord sec = baseSections[s];
            var usedBones = new SortedSet<int>();
            int endVertex = sec.FirstVertex + sec.Vertices;
            for (int v = sec.FirstVertex; v < endVertex; v++)
            {
                if (vertexSectionMap[v] == -1) vertexSectionMap[v] = s;
                foreach ((int boneIdx, float weight) in rawVertexInfluences[v])
                {
                    if (weight > 0f) usedBones.Add(boneIdx);
                }
            }
            if (usedBones.Count == 0) usedBones.Add(0);

            int[] boneMap = usedBones.ToArray();
            var reverse = new Dictionary<int, int>(boneMap.Length);
            for (int i = 0; i < boneMap.Length; i++)
                reverse[boneMap[i]] = i;

            sectionBoneMaps[s] = reverse;
            finalSections.Add(sec with { BoneMap = boneMap });
        }

        var encodedWeights = new List<(int LocalBone, ushort Weight)>[totalVertices];
        for (int v = 0; v < totalVertices; v++)
        {
            int secIdx = vertexSectionMap[v];
            if (secIdx < 0)
                throw new ConversionException($"Vertex {v} is not covered by any skeletal mesh section");

            Dictionary<int, int> boneToLocal = sectionBoneMaps[secIdx];
            List<(int SkeletonBone, float Weight)> influences = rawVertexInfluences[v];
            encodedWeights[v] = QuantizeVertexWeights(influences, boneToLocal);
        }

        return (finalSections, encodedWeights, vertexSectionMap);
    }

    private static List<(int LocalBone, ushort Weight)> QuantizeVertexWeights(
        List<(int SkeletonBone, float Weight)> influences, Dictionary<int, int> boneToLocal)
    {
        const int TargetSum = 65535;
        double totalWeight = 0.0;
        foreach ((_, float w) in influences)
            if (w > 0f) totalWeight += w;

        if (totalWeight <= 0.0)
            return new List<(int, ushort)> { (0, TargetSum) };

        int n = influences.Count;
        var entries = new (int LocalBone, double Exact, int Floor, double Remainder, float RawWeight)[n];
        int floorSum = 0;
        for (int i = 0; i < n; i++)
        {
            int localBone = boneToLocal[influences[i].SkeletonBone];
            double exact = (influences[i].Weight / totalWeight) * TargetSum;
            int fl = (int)Math.Floor(exact);
            floorSum += fl;
            entries[i] = (localBone, exact, fl, exact - fl, influences[i].Weight);
        }

        int remainder = TargetSum - floorSum;
        int[] order = Enumerable.Range(0, n)
            .OrderByDescending(i => entries[i].Remainder)
            .ThenByDescending(i => entries[i].RawWeight)
            .ThenBy(i => entries[i].LocalBone)
            .ToArray();

        int[] quantized = new int[n];
        for (int i = 0; i < n; i++)
            quantized[i] = entries[i].Floor;
        for (int k = 0; k < remainder; k++)
            quantized[order[k % n]]++;

        var result = new List<(int LocalBone, ushort Weight)>(n);
        for (int i = 0; i < n; i++)
        {
            if (quantized[i] > 0)
                result.Add((entries[i].LocalBone, checked((ushort)quantized[i])));
        }
        if (result.Count == 0)
            result.Add((entries[0].LocalBone, TargetSum));

        result.Sort((a, b) =>
        {
            int cmp = b.Weight.CompareTo(a.Weight);
            return cmp != 0 ? cmp : a.LocalBone.CompareTo(b.LocalBone);
        });
        return result;
    }

    private static float[] ComputeTriangleAreas(float[] positions, int[] indices, int triangleCount)
    {
        float[] areas = new float[triangleCount];
        for (int t = 0; t < triangleCount; t++)
        {
            int i0 = indices[t * 3 + 0] * 3;
            int i1 = indices[t * 3 + 1] * 3;
            int i2 = indices[t * 3 + 2] * 3;

            double e1x = positions[i1 + 0] - positions[i0 + 0];
            double e1y = positions[i1 + 1] - positions[i0 + 1];
            double e1z = positions[i1 + 2] - positions[i0 + 2];

            double e2x = positions[i2 + 0] - positions[i0 + 0];
            double e2y = positions[i2 + 1] - positions[i0 + 1];
            double e2z = positions[i2 + 2] - positions[i0 + 2];

            double cx = e1y * e2z - e1z * e2y;
            double cy = e1z * e2x - e1x * e2z;
            double cz = e1x * e2y - e1y * e2x;

            double area = 0.5 * Math.Sqrt(cx * cx + cy * cy + cz * cz);
            areas[t] = double.IsFinite(area) && area > 0.0 ? (float)area : 0f;
        }
        return areas;
    }

    /// <summary>
    /// Builds a Vose alias table matching NiagaraWeightedAliasTable.java and SkeletalMeshAsset.AliasTable validation.
    /// </summary>
    private static AliasTableRecord BuildAliasTable(float[] weights)
    {
        int size = weights.Length;
        if (size == 0)
            return new AliasTableRecord(Array.Empty<float>(), Array.Empty<int>(), 0f);

        double sumD = 0.0;
        for (int i = 0; i < size; i++)
        {
            if (float.IsFinite(weights[i]) && weights[i] > 0f)
                sumD += weights[i];
        }
        float total = (float)sumD;

        float[] probability = new float[size];
        int[] alias = new int[size];
        float[] scaled = new float[size];
        int[] small = new int[size];
        int[] large = new int[size];
        int smallCount = 0, largeCount = 0;

        float scale = total > 0f ? size / total : 0f;
        for (int index = size - 1; index >= 0; index--)
        {
            float w = float.IsFinite(weights[index]) && weights[index] > 0f ? weights[index] : 0f;
            scaled[index] = w * scale;
            if (scaled[index] < 1f) small[smallCount++] = index;
            else large[largeCount++] = index;
        }

        while (smallCount != 0 && largeCount != 0)
        {
            int low = small[--smallCount];
            int high = large[--largeCount];
            probability[low] = Math.Clamp(scaled[low], 0f, 1f);
            alias[low] = high;
            scaled[high] = (scaled[high] + scaled[low]) - 1f;
            if (scaled[high] < 1f) small[smallCount++] = high;
            else large[largeCount++] = high;
        }

        for (int i = 0; i < smallCount; i++)
        {
            int idx = small[i];
            probability[idx] = 1f;
            alias[idx] = idx;
        }
        for (int i = 0; i < largeCount; i++)
        {
            int idx = large[i];
            probability[idx] = 1f;
            alias[idx] = idx;
        }

        return new AliasTableRecord(probability, alias, total);
    }

    private static BoundsD ComputeBounds(float[] positions, int vertexCount)
    {
        double minX = double.PositiveInfinity, minY = double.PositiveInfinity, minZ = double.PositiveInfinity;
        double maxX = double.NegativeInfinity, maxY = double.NegativeInfinity, maxZ = double.NegativeInfinity;
        for (int i = 0; i < vertexCount; i++)
        {
            double x = positions[i * 3 + 0];
            double y = positions[i * 3 + 1];
            double z = positions[i * 3 + 2];
            if (x < minX) minX = x; if (x > maxX) maxX = x;
            if (y < minY) minY = y; if (y > maxY) maxY = y;
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
        }

        var origin = new Vec3D((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5);
        var extent = new Vec3D((maxX - minX) * 0.5, (maxY - minY) * 0.5, (maxZ - minZ) * 0.5);
        double maxDistSq = 0.0;
        for (int i = 0; i < vertexCount; i++)
        {
            double dx = positions[i * 3 + 0] - origin.X;
            double dy = positions[i * 3 + 1] - origin.Y;
            double dz = positions[i * 3 + 2] - origin.Z;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > maxDistSq) maxDistSq = distSq;
        }
        return new BoundsD(origin, extent, Math.Sqrt(maxDistSq));
    }

    private static bool IsValidAliasTable(AliasTableRecord table, int? expectedCount)
    {
        if (table.Probability.Length != table.Alias.Length)
            return false;
        if (expectedCount.HasValue && table.Probability.Length != expectedCount.Value)
            return false;
        if (!float.IsFinite(table.TotalWeight) || table.TotalWeight < 0f)
            return false;
        int n = table.Alias.Length;
        for (int i = 0; i < n; i++)
        {
            float p = table.Probability[i];
            int a = table.Alias[i];
            if (!float.IsFinite(p) || p < 0f || p > 1f || a < 0 || a >= n)
                return false;
        }
        return true;
    }

    private static List<CompiledRegion> BuildSamplingRegions(
        IReadOnlyList<RegionSpec> specs,
        IReadOnlyList<RegionBuiltDataSpec?> builtDatas,
        IReadOnlyList<CookedLodModelSpec> cookedLodSpecs,
        IReadOnlyList<CompiledLod> compiledLods,
        IReadOnlyList<BoneRecord> bones,
        Dictionary<string, int> boneIndexByName,
        IReadOnlyList<MaterialSlotRecord> materialSlots,
        List<string> diagnostics)
    {
        var compiled = new List<CompiledRegion>(specs.Count);
        for (int r = 0; r < specs.Count; r++)
        {
            RegionSpec spec = specs[r];
            int authoredLodIndex = spec.SourceLodIndex;
            int emittedRegionLod = authoredLodIndex < 0
                ? -1
                : Math.Clamp(authoredLodIndex, 0, compiledLods.Count - 1);
            int resolvedLodIndex = authoredLodIndex < 0
                ? compiledLods.Count - 1
                : Math.Clamp(authoredLodIndex, 0, compiledLods.Count - 1);

            CompiledLod targetLod = compiledLods[resolvedLodIndex];
            int targetLodTris = targetLod.Indices.Length / 3;

            int sourceLodIndex = -1;
            CookedLodModelSpec? sourceLodSpec = null;
            if (cookedLodSpecs.Count > 0)
            {
                sourceLodIndex = authoredLodIndex < 0
                    ? cookedLodSpecs.Count - 1
                    : Math.Clamp(authoredLodIndex, 0, cookedLodSpecs.Count - 1);
                sourceLodSpec = cookedLodSpecs[sourceLodIndex];
            }

            // 1. Evaluate BoneFilters in order (propagating to descendants when bApplyToChildren is true).
            bool hasIncludeFilter = spec.BoneFilters.Any(f => f.Include);
            bool[] includedBones = new bool[bones.Count];
            if (!hasIncludeFilter)
                Array.Fill(includedBones, true);

            foreach (BoneFilterSpec filter in spec.BoneFilters)
            {
                if (!boneIndexByName.TryGetValue(filter.BoneName, out int targetBone))
                    continue;
                if (!filter.ApplyToChildren)
                {
                    includedBones[targetBone] = filter.Include;
                }
                else
                {
                    bool[] affected = new bool[bones.Count];
                    affected[targetBone] = true;
                    // Parent indices strictly precede children in ReferenceSkeleton order.
                    for (int b = targetBone + 1; b < bones.Count; b++)
                    {
                        int parent = bones[b].ParentIndex;
                        if (parent >= 0 && affected[parent])
                            affected[b] = true;
                    }
                    for (int b = targetBone; b < bones.Count; b++)
                    {
                        if (affected[b])
                            includedBones[b] = filter.Include;
                    }
                }
            }

            // 2. Try preserving SamplingInfo.BuiltData.RegionBuiltData[r] verbatim when baked for targetLod.
            RegionBuiltDataSpec? builtData = r < builtDatas.Count ? builtDatas[r] : null;
            if (builtData is not null)
            {
                bool allTriOffsetsValid = true;
                for (int i = 0; i < builtData.TriangleIndices.Length; i++)
                {
                    int triOffset = builtData.TriangleIndices[i];
                    if (triOffset < 0 || (triOffset % 3) != 0 || triOffset + 2 >= targetLod.Indices.Length)
                    {
                        allTriOffsetsValid = false;
                        break;
                    }
                }

                bool allVerticesValid = true;
                for (int i = 0; i < builtData.Vertices.Length; i++)
                {
                    int v = builtData.Vertices[i];
                    if (v < 0 || v >= targetLod.VertexCount)
                    {
                        allVerticesValid = false;
                        break;
                    }
                }

                bool allBonesValid = true;
                for (int i = 0; i < builtData.BoneIndices.Length; i++)
                {
                    int b = builtData.BoneIndices[i];
                    if (b < 0 || b >= bones.Count)
                    {
                        allBonesValid = false;
                        break;
                    }
                }

                bool samplerValid = spec.SupportUniformlyDistributedSampling
                    ? IsValidAliasTable(builtData.AreaWeightedSampler, builtData.TriangleIndices.Length)
                    : IsValidAliasTable(builtData.AreaWeightedSampler, null);

                bool sourceLodMatchesTarget;
                if (sourceLodSpec is not null && (sourceLodSpec.NumVertices.HasValue || sourceLodSpec.TotalTriangles > 0))
                {
                    sourceLodMatchesTarget = MatchesLodGeometry(sourceLodSpec, targetLod.VertexCount, targetLodTris);
                }
                else
                {
                    bool hasExcludingFilter = spec.MaterialFilters.Count > 0 || !includedBones.All(x => x);
                    sourceLodMatchesTarget = hasExcludingFilter || builtData.TriangleIndices.Length == targetLodTris;
                }

                bool nonEmptyWhenTargetPopulated = targetLodTris == 0 || builtData.TriangleIndices.Length > 0;

                if (allTriOffsetsValid && allVerticesValid && allBonesValid && samplerValid
                    && sourceLodMatchesTarget && nonEmptyWhenTargetPopulated)
                {
                    string targetDesc = sourceLodIndex >= 0 ? $"source LOD{sourceLodIndex}" : $"LOD{resolvedLodIndex}";
                    diagnostics.Add(string.Format(
                        CultureInfo.InvariantCulture,
                        "Region '{0}': preserved verbatim BuiltData for authored LODIndex={1} -> {2} ({3} verts, {4} tris, regionTris={5}, totalWeight={6:F4}).",
                        spec.Name,
                        authoredLodIndex,
                        targetDesc,
                        targetLod.VertexCount,
                        targetLodTris,
                        builtData.TriangleIndices.Length,
                        builtData.AreaWeightedSampler.TotalWeight));

                    compiled.Add(new CompiledRegion(
                        spec.Name,
                        emittedRegionLod,
                        spec.SupportUniformlyDistributedSampling,
                        builtData.TriangleIndices,
                        builtData.Vertices,
                        builtData.BoneIndices,
                        builtData.AreaWeightedSampler));
                    continue;
                }

                string suppliedLodLabel = authoredLodIndex < 0 ? "coarsest LOD" : $"LOD{resolvedLodIndex}";
                string lodKeepNote = emittedRegionLod == authoredLodIndex
                    ? $"keeping LODIndex={emittedRegionLod}"
                    : $"clamping LODIndex={emittedRegionLod}";
                int srcVerts = sourceLodSpec?.NumVertices ?? builtData.Vertices.Length;
                int srcTris = sourceLodSpec is { TotalTriangles: > 0 } ? sourceLodSpec.TotalTriangles : builtData.TriangleIndices.Length;
                string sourceLodLabel = sourceLodIndex >= 0 ? $"LOD{sourceLodIndex}" : $"LOD{resolvedLodIndex}";
                string mismatchReason = allTriOffsetsValid && builtData.TriangleIndices.Length > 0 && builtData.TriangleIndices.Length < targetLodTris
                    ? string.Format(CultureInfo.InvariantCulture, "to avoid invalid {0:F1}% partial indexing", 100.0 * builtData.TriangleIndices.Length / targetLodTris)
                    : "to avoid invalid LOD BuiltData indexing";

                diagnostics.Add(string.Format(
                    CultureInfo.InvariantCulture,
                    "Region '{0}': authored LODIndex={1} targets source {2} ({3} verts, {4} tris, BuiltData totalWeight={5:F4}); supplied {6} has {7} verts, {8} tris -> recomputing region faithfully on supplied LOD ({9}) {10}; supply {2} GLB via --lod-glb to emit bit-exact BuiltData.",
                    spec.Name,
                    authoredLodIndex,
                    sourceLodLabel,
                    srcVerts,
                    srcTris,
                    builtData.AreaWeightedSampler.TotalWeight,
                    suppliedLodLabel,
                    targetLod.VertexCount,
                    targetLodTris,
                    lodKeepNote,
                    mismatchReason));
            }

            // 3. Recompute region faithfully on targetLod via BoneFilters + MaterialFilters while preserving emittedRegionLod.
            var regionBoneIndices = new List<int>();
            for (int b = 0; b < bones.Count; b++)
                if (includedBones[b]) regionBoneIndices.Add(b);

            var materialFilterSet = new HashSet<string>(spec.MaterialFilters, StringComparer.OrdinalIgnoreCase);
            bool[] sectionEligible = new bool[targetLod.Sections.Count];
            for (int s = 0; s < targetLod.Sections.Count; s++)
            {
                if (materialFilterSet.Count == 0)
                {
                    sectionEligible[s] = true;
                    continue;
                }
                int matIdx = targetLod.Sections[s].MaterialIndex;
                if (matIdx >= 0 && matIdx < materialSlots.Count)
                {
                    MaterialSlotRecord slot = materialSlots[matIdx];
                    sectionEligible[s] = materialFilterSet.Contains(slot.SlotName)
                        || materialFilterSet.Contains(slot.ImportedSlotName);
                }
            }

            bool[] vertexIncluded = new bool[targetLod.VertexCount];
            if (spec.BoneFilters.Count == 0)
            {
                Array.Fill(vertexIncluded, true);
            }
            else
            {
                for (int v = 0; v < targetLod.VertexCount; v++)
                {
                    foreach ((int boneIdx, float weight) in targetLod.RawVertexInfluences[v])
                    {
                        if (weight > 0f && includedBones[boneIdx])
                        {
                            vertexIncluded[v] = true;
                            break;
                        }
                    }
                }
            }

            var triangleOffsets = new List<int>();
            var regionVertexSet = new SortedSet<int>();
            var regionTriAreas = new List<float>();

            for (int s = 0; s < targetLod.Sections.Count; s++)
            {
                if (!sectionEligible[s]) continue;
                SectionRecord sec = targetLod.Sections[s];
                int startTri = sec.FirstIndex / 3;
                int endTri = startTri + sec.Triangles;
                for (int t = startTri; t < endTri; t++)
                {
                    int v0 = targetLod.Indices[t * 3 + 0];
                    int v1 = targetLod.Indices[t * 3 + 1];
                    int v2 = targetLod.Indices[t * 3 + 2];
                    if (vertexIncluded[v0] && vertexIncluded[v1] && vertexIncluded[v2])
                    {
                        triangleOffsets.Add(t * 3);
                        regionVertexSet.Add(v0);
                        regionVertexSet.Add(v1);
                        regionVertexSet.Add(v2);
                        regionTriAreas.Add(targetLod.TriangleAreas[t]);
                    }
                }
            }

            AliasTableRecord sampler = spec.SupportUniformlyDistributedSampling
                ? BuildAliasTable(regionTriAreas.ToArray())
                : new AliasTableRecord(Array.Empty<float>(), Array.Empty<int>(), 0f);

            compiled.Add(new CompiledRegion(
                spec.Name,
                emittedRegionLod,
                spec.SupportUniformlyDistributedSampling,
                triangleOffsets.ToArray(),
                regionVertexSet.ToArray(),
                regionBoneIndices.ToArray(),
                sampler));
        }
        return compiled;
    }

    // -------------------------------------------------------------------------
    // .lfsk v6 Binary Writer (matching SkeletalMeshAssetLoader.java exactly)
    // -------------------------------------------------------------------------

    private static byte[] WriteLfskV6(
        BoundsD bounds,
        IReadOnlyList<BoneRecord> bones,
        IReadOnlyList<SocketRecord> sockets,
        IReadOnlyList<CompiledLod> lods,
        IReadOnlyList<CompiledRegion> regions)
    {
        using var stream = new MemoryStream();
        using var writer = new BinaryWriter(stream, Encoding.UTF8, leaveOpen: true);

        // Header (8 x int32)
        writer.Write(LfskMagic);
        writer.Write(LfskVersion);
        writer.Write(lods.Count);     // lodCount
        writer.Write(bones.Count);    // boneCount
        writer.Write(sockets.Count);  // socketCount
        writer.Write(regions.Count);  // regionCount
        writer.Write(lods.Count);     // inlineLods (all supplied LODs inline)
        writer.Write(bones.Count);    // rawBones = boneCount

        // Bounds (7 x float64)
        writer.Write(bounds.Origin.X);
        writer.Write(bounds.Origin.Y);
        writer.Write(bounds.Origin.Z);
        writer.Write(bounds.Extent.X);
        writer.Write(bounds.Extent.Y);
        writer.Write(bounds.Extent.Z);
        writer.Write(bounds.SphereRadius);

        // Reference skeleton bones
        for (int i = 0; i < bones.Count; i++)
        {
            BoneRecord bone = bones[i];
            writer.Write(bone.ParentIndex);
            WriteText(writer, bone.Name);
            WritePose(writer, bone.Reference);
            WritePose(writer, bone.ComponentReference);
            for (int k = 0; k < 16; k++)
                writer.Write(bone.InverseBind[k]);
        }

        // Sockets
        foreach (SocketRecord socket in sockets)
        {
            WriteText(writer, socket.Name);
            WriteText(writer, socket.BoneName);
            WritePose(writer, socket.Relative);
        }

        // Inline LODs (LOD0..LODn, storage kind = 0)
        for (int lodIndex = 0; lodIndex < lods.Count; lodIndex++)
        {
            CompiledLod lod = lods[lodIndex];
            writer.Write(0);
            writer.Write(lod.VertexCount);
            writer.Write(lod.Indices.Length);
            writer.Write(lod.Uvs.Count);
            writer.Write(lod.Sections.Count);
            writer.Write(LodFlagsAllCpuSampling);
            writer.Write(SkinIndexBytes);
            writer.Write(SkinWeightBytes);

            // Vertex channels
            WriteFloats(writer, lod.Positions);
            WriteFloats(writer, lod.Normals);
            WriteFloats(writer, lod.Tangents);
            WriteFloats(writer, lod.BinormalSigns);
            WriteFloats(writer, lod.Colors);
            foreach (float[] uvChannel in lod.Uvs)
                WriteFloats(writer, uvChannel);

            // Index buffer
            for (int i = 0; i < lod.Indices.Length; i++)
                writer.Write(lod.Indices[i]);

            // Render sections
            foreach (SectionRecord section in lod.Sections)
            {
                writer.Write(section.MaterialIndex);
                writer.Write(section.FirstIndex);
                writer.Write(section.Triangles);
                writer.Write(section.FirstVertex);
                writer.Write(section.Vertices);
                WriteIndices(writer, section.BoneMap);
            }

            // Per-vertex skin weights
            for (int v = 0; v < lod.VertexCount; v++)
            {
                List<(int LocalBone, ushort Weight)> list = lod.EncodedWeights[v];
                writer.Write(list.Count);
                foreach ((int localBone, ushort weight) in list)
                {
                    writer.Write(localBone);
                    writer.Write(weight);
                }
            }

            // LOD area sampler
            WriteAliasTable(writer, lod.AreaSampler);
        }

        // Sampling regions
        foreach (CompiledRegion region in regions)
        {
            WriteText(writer, region.Name);
            writer.Write(region.Lod);
            writer.Write(region.AreaWeighted ? 1 : 0);
            WriteIndices(writer, region.TriangleOffsets);
            WriteIndices(writer, region.Vertices);
            WriteIndices(writer, region.Bones);
            WriteAliasTable(writer, region.AreaSampler);
        }

        writer.Flush();
        return stream.ToArray();
    }

    private static void WriteText(BinaryWriter writer, string value)
    {
        byte[] bytes = Encoding.UTF8.GetBytes(value);
        writer.Write(bytes.Length);
        writer.Write(bytes);
    }

    private static void WritePose(BinaryWriter writer, LocalPose pose)
    {
        writer.Write((float)pose.Location.X);
        writer.Write((float)pose.Location.Y);
        writer.Write((float)pose.Location.Z);
        writer.Write((float)pose.Rotation.X);
        writer.Write((float)pose.Rotation.Y);
        writer.Write((float)pose.Rotation.Z);
        writer.Write((float)pose.Rotation.W);
        writer.Write((float)pose.Scale.X);
        writer.Write((float)pose.Scale.Y);
        writer.Write((float)pose.Scale.Z);
    }

    private static void WriteFloats(BinaryWriter writer, float[] values)
    {
        for (int i = 0; i < values.Length; i++)
            writer.Write(values[i]);
    }

    private static void WriteIndices(BinaryWriter writer, int[] values)
    {
        writer.Write(values.Length);
        for (int i = 0; i < values.Length; i++)
            writer.Write(values[i]);
    }

    private static void WriteAliasTable(BinaryWriter writer, AliasTableRecord table)
    {
        writer.Write(table.Probability.Length);
        writer.Write(table.TotalWeight);
        for (int i = 0; i < table.Probability.Length; i++)
        {
            writer.Write(table.Probability[i]);
            writer.Write(table.Alias[i]);
        }
    }
}
