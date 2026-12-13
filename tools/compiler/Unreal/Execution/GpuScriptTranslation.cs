using LumenFx.Compiler.Unreal.Execution.Cooked;
using LumenFx.Compiler.Unreal.Parameters;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Execution;

/** Filtered packages retain native GPU shader code, while the portable compiler consumes the original Niagara translation or cooked SM6 DXIL. */
internal sealed record GpuScriptTranslation(SourceAsset Asset, JObject Executable, string Hlsl, JArray Defines)
{
    internal bool IsCookedStandalone { get; init; }
    internal CookedGpuScriptEntry? CookedEntry { get; init; }

    internal static GpuScriptTranslation Read(SourceAsset asset, SourceObject script, JObject executable, AssetLibrary? library,
        string emitterName = "", IReadOnlyDictionary<string, string>? shaderKeywords = null)
    {
        JObject? id = script.Properties["CachedScriptVMId"] as JObject;
        string hlsl = executable.Value<string>("LastHlslTranslationGPU") ?? "";
        if (!string.IsNullOrWhiteSpace(hlsl)) return new(asset, executable, hlsl, DefinesOf(id));

        string path = asset.ObjectPath(script.Index);
        AssetLibrary? activeLibrary = library ?? asset.Library;
        byte[] hash = HashOf(id);

        if (activeLibrary?.CookedGpuScripts?.TryFind(path, hash) is { } cooked)
        {
            string liftedHlsl = CookedDxilComputeLifter.LiftToHlsl(
                cooked,
                string.IsNullOrEmpty(emitterName) ? cooked.HandleName : emitterName,
                shaderKeywords ?? new Dictionary<string, string>(StringComparer.Ordinal));
            JArray defines = DefinesOf(id);
            foreach (string def in cooked.AdditionalDefines)
                if (!defines.Values<string>().Contains(def, StringComparer.Ordinal))
                    defines.Add(def);
            return new GpuScriptTranslation(asset, executable, liftedHlsl, defines)
            {
                IsCookedStandalone = true,
                CookedEntry = cooked
            };
        }

        SourceAsset? source = activeLibrary?.NiagaraGpuSource?.TryLoad(asset.Name);
        SourceObject? sourceScript = source?.Objects.SingleOrDefault(candidate => candidate.ClassName == script.ClassName
            && SourceNameOrder.Equal(source.ObjectPath(candidate.Index), path));
        if (source is null || sourceScript is null)
            throw new ConversionException($"GPU package has no saved HLSL. Supply its matching editor export with --niagara-gpu-source or cooked SM6 evidence with --niagara-gpu-cooked: {path}");
        JObject properties = sourceScript.Properties;
        JObject? sourceId = properties["CachedScriptVMId"] as JObject;
        JObject sourceExecutable = properties["CachedScriptVM"] as JObject
            ?? throw new ConversionException($"GPU companion export lacks a saved executable: {path}");
        if (hash.Length != 20 || !hash.AsSpan().SequenceEqual(HashOf(sourceId))
                || !TryReadCompilerGuid(id, out Guid compiler)
                || !TryReadCompilerGuid(sourceId, out Guid sourceCompiler)
                || compiler != sourceCompiler
                || !JToken.DeepEquals(executable["SimulationStageMetaData"], sourceExecutable["SimulationStageMetaData"]))
            throw new ConversionException($"GPU companion export has a different compiled script identity or stage layout: {path}");
        ScriptCompilationState.RequireCurrent(sourceExecutable, path);
        hlsl = sourceExecutable.Value<string>("LastHlslTranslationGPU") ?? "";
        if (string.IsNullOrWhiteSpace(hlsl)) throw new ConversionException($"GPU companion export lacks saved HLSL: {path}");
        return new(source, sourceExecutable, hlsl, DefinesOf(sourceId));

        static byte[] HashOf(JObject? value) => NumericParameterStoreSource.Bytes(value?["BaseScriptCompileHash"]?["DataHash"]);
        static JArray DefinesOf(JObject? value) => value?["AdditionalDefines"] as JArray ?? new();
        static bool TryReadCompilerGuid(JObject? value, out Guid guid)
        {
            guid = default;
            JToken? token = value?["CompilerVersionID"];
            return token is { Type: JTokenType.String } && Guid.TryParse(token.Value<string>(), out guid);
        }
    }
}
