using System.Globalization;
using System.Text.RegularExpressions;
using LumenFx.Compiler.Unreal.Cooked;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Execution.Cooked;

internal sealed record CookedCb0Field(
    int GpuByteOffset,
    int ByteSize,
    string FieldName,
    string QualifiedName,
    string StructName,
    string Type,
    int? DiIndex);

internal sealed record CookedExternalField(
    string FieldName,
    int StoreOffset,
    int GpuByteOffset,
    int ByteSize);

internal sealed record CookedUniformBuffer(
    string Register,
    int Space,
    int ByteSize,
    string FieldName,
    IReadOnlyList<CookedExternalField> Fields);

internal sealed record CookedGpuResource(
    string Register,
    int Space,
    string BaseType,
    string FieldName,
    string QualifiedName,
    string Type,
    int? DiIndex);

internal sealed record CookedStaticSampler(
    string Register,
    int Space,
    string FieldName);

internal sealed record CookedDiParamInfo(
    int Index,
    string DiClassName,
    string CompileName,
    string Name,
    string HlslSymbol);

internal sealed record CookedViewMember(
    int MemberByteOffset,
    string FieldName,
    string Format,
    int ByteSize);

internal sealed record CookedGpuScriptEntry(
    string SystemName,
    string HandleName,
    string ScriptObjectPath,
    string BaseCompileHash,
    string ShaderMapResourceHash,
    string ArchiveShaderHash,
    string DxilFile,
    string AsmFile,
    bool NeedsViewUniformBuffer,
    string DispatchEntry,
    IReadOnlyList<int> DispatchThreads,
    IReadOnlyList<int> DxilCbSizes,
    IReadOnlyList<CookedCb0Field> GlobalsCb0,
    IReadOnlyList<CookedUniformBuffer> UniformBuffers,
    IReadOnlyList<CookedGpuResource> Resources,
    IReadOnlyList<CookedStaticSampler> StaticSamplers,
    IReadOnlyList<CookedDiParamInfo> DataInterfaceParameters,
    IReadOnlyList<CookedViewMember> ViewUsedMembers,
    IReadOnlyList<string> AdditionalDefines);

/// <summary>Catalog of delivered cooked SM6 Niagara GPU compute shaders and their verified named bindings.</summary>
internal sealed class CookedGpuScriptCatalog
{
    private readonly Dictionary<string, CookedGpuScriptEntry> byObjectPath = new(StringComparer.OrdinalIgnoreCase);
    private readonly Dictionary<string, CookedGpuScriptEntry?> byCompileHash = new(StringComparer.OrdinalIgnoreCase);

    private CookedGpuScriptCatalog() { }

    internal static CookedGpuScriptCatalog Load(string evidencePath)
    {
        string fullPath = Path.GetFullPath(evidencePath);
        if (!File.Exists(fullPath))
            throw new FileNotFoundException($"Cooked GPU named binding evidence not found: {fullPath}", fullPath);

        JObject doc = JObject.Parse(File.ReadAllText(fullPath));
        var viewMembers = new List<CookedViewMember>();
        foreach (JObject vm in doc["view_used_members"] as JArray ?? new JArray())
        {
            viewMembers.Add(new CookedViewMember(
                vm.Value<int>("member_byte_offset"),
                vm.Value<string>("field_name") ?? "",
                vm.Value<string>("format") ?? "float3",
                vm.Value<int>("byte_size")));
        }

        var catalog = new CookedGpuScriptCatalog();
        foreach (JObject s in doc["scripts"] as JArray ?? new JArray())
        {
            int[] cbSizes = (s["dxil_cb_sizes"] as JArray ?? new JArray()).Select(v => v.Value<int>()).ToArray();
            var cb0 = new List<CookedCb0Field>();
            foreach (JObject g in s["globals_cb0"] as JArray ?? new JArray())
            {
                cb0.Add(new CookedCb0Field(
                    g.Value<int>("gpu_byte_offset"),
                    g.Value<int>("byte_size"),
                    g.Value<string>("field_name") ?? "",
                    g.Value<string>("qualified_name") ?? "",
                    g.Value<string>("struct") ?? "",
                    g.Value<string>("type") ?? "",
                    g["di_index"]?.Type == JTokenType.Integer ? g.Value<int>("di_index") : null));
            }
            var ubs = new List<CookedUniformBuffer>();
            foreach (JObject u in s["uniform_buffers"] as JArray ?? new JArray())
            {
                var fields = new List<CookedExternalField>();
                foreach (JObject f in u["fields"] as JArray ?? new JArray())
                {
                    fields.Add(new CookedExternalField(
                        f.Value<string>("field_name") ?? "",
                        f.Value<int>("store_offset"),
                        f.Value<int>("gpu_byte_offset"),
                        f.Value<int>("byte_size")));
                }
                ubs.Add(new CookedUniformBuffer(
                    u.Value<string>("register") ?? "",
                    u.Value<int?>("space") ?? 0,
                    u.Value<int>("byte_size"),
                    u.Value<string>("field_name") ?? "",
                    fields));
            }
            var resources = new List<CookedGpuResource>();
            foreach (JObject r in s["resources"] as JArray ?? new JArray())
            {
                resources.Add(new CookedGpuResource(
                    r.Value<string>("register") ?? "",
                    r.Value<int?>("space") ?? 0,
                    r.Value<string>("base_type") ?? "",
                    r.Value<string>("field_name") ?? "",
                    r.Value<string>("qualified_name") ?? "",
                    r.Value<string>("type") ?? "",
                    r["di_index"]?.Type == JTokenType.Integer ? r.Value<int>("di_index") : null));
            }
            var samplers = new List<CookedStaticSampler>();
            foreach (JObject sm in s["static_samplers"] as JArray ?? new JArray())
            {
                samplers.Add(new CookedStaticSampler(
                    sm.Value<string>("register") ?? "",
                    sm.Value<int?>("space") ?? 0,
                    sm.Value<string>("field_name") ?? ""));
            }
            var dis = new List<CookedDiParamInfo>();
            foreach (JObject di in s["data_interface_parameters"] as JArray ?? new JArray())
            {
                dis.Add(new CookedDiParamInfo(
                    di.Value<int>("index"),
                    (di.Value<string>("DIClassName") ?? "").Split('.').Last(),
                    di.Value<string>("CompileName") ?? "",
                    di.Value<string>("Name") ?? "",
                    di.Value<string>("DataInterfaceHLSLSymbol") ?? ""));
            }
            string[] defines = (s["shader_map_id"]?["AdditionalDefines"] as JArray
                ?? s["AdditionalDefines"] as JArray
                ?? new JArray()).Select(v => v.Value<string>()).Where(v => !string.IsNullOrEmpty(v)).Select(v => v!).ToArray();

            string asmFile = s.Value<string>("asm_file") ?? "";
            int[] dispatchThreads = ReadNumThreadsFromAsm(asmFile);
            var entry = new CookedGpuScriptEntry(
                s.Value<string>("system") ?? "",
                s.Value<string>("handle_name") ?? "",
                s.Value<string>("script_object_path") ?? "",
                s.Value<string>("base_compile_hash") ?? "",
                s.Value<string>("shader_map_resource_hash") ?? "",
                s.Value<string>("archive_shader_hash") ?? "",
                s.Value<string>("dxil_file") ?? "",
                asmFile,
                s.Value<bool?>("bNeedsViewUniformBuffer") ?? false,
                s.Value<string>("dispatch_entry") ?? "SimulateMainComputeCS",
                dispatchThreads,
                cbSizes,
                cb0,
                ubs,
                resources,
                samplers,
                dis,
                viewMembers,
                defines);

            catalog.Register(entry);
        }
        return catalog;
    }

    private static int[] ReadNumThreadsFromAsm(string asmFile)
    {
        if (File.Exists(asmFile))
        {
            string text = File.ReadAllText(asmFile);
            Match tag = Regex.Match(text, @"i32\s+4,\s*!(\d+)");
            if (tag.Success)
            {
                Match node = Regex.Match(text, @"!" + tag.Groups[1].Value + @"\s*=\s*!\{i32\s+(\d+),\s*i32\s+(\d+),\s*i32\s+(\d+)\}");
                if (node.Success)
                {
                    return new[]
                    {
                        int.Parse(node.Groups[1].Value, CultureInfo.InvariantCulture),
                        int.Parse(node.Groups[2].Value, CultureInfo.InvariantCulture),
                        int.Parse(node.Groups[3].Value, CultureInfo.InvariantCulture)
                    };
                }
            }
            Match fallback = Regex.Match(text, @"!\d+\s*=\s*!\{i32\s+(\d+),\s*i32\s+(\d+),\s*i32\s+(\d+)\}");
            if (fallback.Success)
            {
                return new[]
                {
                    int.Parse(fallback.Groups[1].Value, CultureInfo.InvariantCulture),
                    int.Parse(fallback.Groups[2].Value, CultureInfo.InvariantCulture),
                    int.Parse(fallback.Groups[3].Value, CultureInfo.InvariantCulture)
                };
            }
        }
        return new[] { 64, 1, 1 };
    }

    internal CookedGpuScriptEntry? TryFind(string scriptObjectPath, byte[] baseCompileHash)
    {
        string hexHash = baseCompileHash.Length > 0 ? Convert.ToHexString(baseCompileHash) : "";
        foreach (string key in CandidateKeys(scriptObjectPath))
        {
            if (byObjectPath.TryGetValue(key, out var entry))
            {
                if (!string.IsNullOrEmpty(hexHash) && !string.IsNullOrEmpty(entry.BaseCompileHash)
                    && !string.Equals(hexHash, entry.BaseCompileHash, StringComparison.OrdinalIgnoreCase))
                {
                    throw new ConversionException(
                        $"Cooked GPU script compile hash mismatch for {scriptObjectPath}: asset={hexHash}, evidence={entry.BaseCompileHash}");
                }
                return entry;
            }
        }
        if (!string.IsNullOrEmpty(hexHash) && byCompileHash.TryGetValue(hexHash, out var byHash))
            return byHash ?? throw new ConversionException(
                $"Multiple cooked GPU shaders share {hexHash}; a matching script path is required for {scriptObjectPath}");
        return null;
    }

    private void Register(CookedGpuScriptEntry entry)
    {
        foreach (string key in CandidateKeys(entry.ScriptObjectPath))
        {
            if (byObjectPath.TryGetValue(key, out var existing) &&
                !string.Equals(existing.ArchiveShaderHash, entry.ArchiveShaderHash, StringComparison.OrdinalIgnoreCase))
                throw new ConversionException($"Conflicting cooked GPU archives for {key}");
            byObjectPath[key] = entry;
        }
        if (string.IsNullOrEmpty(entry.BaseCompileHash)) return;
        // A VM base hash does not include all GPU permutations. Never select the last
        // emitter in the file when the asset's exact path could not be resolved.
        if (byCompileHash.TryGetValue(entry.BaseCompileHash, out var prior) && (prior == null ||
            !string.Equals(prior.ArchiveShaderHash, entry.ArchiveShaderHash, StringComparison.OrdinalIgnoreCase)))
            byCompileHash[entry.BaseCompileHash] = null;
        else
            byCompileHash[entry.BaseCompileHash] = entry;
    }

    private static IEnumerable<string> CandidateKeys(string rawPath)
    {
        string cleaned = UnrealMountPath.StripClassPrefix(rawPath).Replace(':', '.');
        if (string.IsNullOrEmpty(cleaned)) yield break;
        yield return cleaned;
        yield return UnrealMountPath.ToMountPackagePath(cleaned);
    }
}
