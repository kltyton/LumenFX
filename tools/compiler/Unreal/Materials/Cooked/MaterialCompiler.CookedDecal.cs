using System.Text;
using LumenFx.Compiler.Unreal.Decals;
using LumenFx.Compiler.Unreal.Materials.Cooked;
using LumenFx.Compiler.Unreal.Parameters;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal;

public sealed partial class MaterialCompiler
{
    private CompiledMaterial? TryCompileCookedDecalMaterial(
        SourceAsset rootAsset,
        SourceObject rootMaterial,
        IReadOnlyList<MaterialChainNode> chain,
        string sourceObject,
        string? blendOverride)
    {
        if (library.CookedMaterials is null)
            return null;

        string sourceBlend = (blendOverride ?? rootMaterial.Properties.Value<string>("BlendMode") ?? "BLEND_Translucent").Split("::").Last();
        string shadingModel = compiledShadingModel;
        string decalBlend = sourceBlend switch
        {
            "BLEND_AlphaComposite" => "alpha_composite",
            "BLEND_Modulate" => "modulate",
            "BLEND_Translucent" or "BLEND_Opaque" or "BLEND_Masked" or "BLEND_Additive" or "BLEND_AlphaHoldout"
                or "BLEND_TranslucentGreyTransmittance" or "BLEND_TranslucentColoredTransmittance"
                or "BLEND_ColoredTransmittanceOnly" => "translucent",
            _ => throw new ConversionException($"Unknown cooked decal blend mode {sourceBlend}: {sourceObject}")
        };

        // Compute effective static switches along MI -> MT -> M plus renderer constants.
        Dictionary<string, bool> effectiveSwitches = MergeStaticSwitches(chain, 0);
        foreach (string swName in rendererConstants.StaticSwitches.Keys)
        {
            bool inherited = effectiveSwitches.TryGetValue(swName, out bool cur) && cur;
            if (rendererConstants.StaticSwitch(swName, inherited, out bool overridden))
                effectiveSwitches[swName] = overridden;
        }

        CookedMaterialSpec? matchedSpec = null;
        CookedMaterialShaderEntry? dbufferPs = null;
        CookedMaterialShaderEntry? emissivePs = null;
        CookedMaterialShaderEntry? aoPs = null;
        var diagnostics = new List<string>();

        for (int i = 0; i < chain.Count; i++)
        {
            MaterialChainNode node = chain[i];
            Dictionary<string, bool> nodeEffectiveSwitches = MergeStaticSwitches(chain, i);
            bool staticMatches = DictionariesEqual(effectiveSwitches, nodeEffectiveSwitches);
            bool renderModeMatches = IsRenderModeCompatibleWithChildren(chain, i, sourceBlend, shadingModel);
            if (!staticMatches || !renderModeMatches)
            {
                string reason = !staticMatches
                    ? $"static-switch boundary differs from leaf (node={FormatSwitches(nodeEffectiveSwitches)} vs leaf={FormatSwitches(effectiveSwitches)})"
                    : "child overrides BlendMode/ShadingModel";
                diagnostics.Add($"{node.Object.Name}: skipped ({reason})");
                break;
            }

            CookedMaterialSpec? spec = library.CookedMaterials.TryFind(node.ObjectPath, node.Asset.Name, node.Object.Name);
            if (spec is null)
            {
                diagnostics.Add($"{node.Object.Name}: no catalog entry");
                continue;
            }
            if (spec.HasStaticParametersMetadata && !DictionariesEqual(effectiveSwitches, spec.StaticSwitches))
            {
                diagnostics.Add($"{spec.Name}: catalog static switches mismatch (spec={FormatSwitches(spec.StaticSwitches)} vs leaf={FormatSwitches(effectiveSwitches)})");
                continue;
            }
            if (!spec.HasStaticParametersMetadata && effectiveSwitches.Count > 0)
            {
                diagnostics.Add($"{spec.Name}: catalog lacks static_parameters metadata for non-empty leaf switches {FormatSwitches(effectiveSwitches)}");
                continue;
            }

            var (candDb, candEm, candAo) = SelectDecalStageShaders(spec);
            if (candDb is not null || candEm is not null || candAo is not null)
            {
                matchedSpec = spec;
                dbufferPs = candDb;
                emissivePs = candEm;
                aoPs = candAo;
                break;
            }

            string available = spec.Shaders.Count == 0
                ? "none"
                : string.Join(", ", spec.Shaders
                    .Where(s => string.Equals(s.Frequency, "SF_Pixel", StringComparison.OrdinalIgnoreCase))
                    .Select(s => $"{s.VertexFactory}:{s.ShaderType}(exists={CookedDxilDisassembler.PathExists(s.DxilLlPath)})"));
            diagnostics.Add($"{spec.Name}: missing FDeferredDecal*/FMeshDecals* PS (available PS: [{available}])");
        }

        if (matchedSpec is null || (dbufferPs is null && emissivePs is null && aoPs is null))
        {
            string chainSummary = string.Join(" -> ", chain.Select(n => n.Object.Name));
            throw new ConversionException(
                $"Missing cooked compiled decal pixel shader for {sourceObject}: " +
                $"chain=[{chainSummary}], static_switches={FormatSwitches(effectiveSwitches)}, " +
                $"blend={sourceBlend}, shading={shadingModel}; checked=[{string.Join("; ", diagnostics)}]");
        }

        // Gather scalar, vector, and texture overrides (renderer constants > MaterialInstanceConstant chain).
        var scalars = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
        var vectors = new Dictionary<string, double[]>(StringComparer.OrdinalIgnoreCase);
        var textures = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

        foreach (var (name, token) in rendererConstants.Scalars)
            scalars[name] = SourceAsset.Number(token);
        foreach (var (name, token) in rendererConstants.Vectors)
            vectors[name] = Color(token, 4);
        foreach (var (name, token) in rendererConstants.Textures)
        {
            if (token.Value<string>() is { Length: > 0 } texPath)
                textures[name] = ApplyTextureAlias(texPath);
        }

        foreach (var ((type, key), token) in parameters)
        {
            if (!string.Equals(key.Association, "GlobalParameter", StringComparison.OrdinalIgnoreCase) && key.Index != -1)
                continue;
            switch (type)
            {
                case InstanceParameterType.Scalar:
                    scalars.TryAdd(key.Name, SourceAsset.Number(token));
                    break;
                case InstanceParameterType.Vector:
                case InstanceParameterType.DoubleVector:
                    if (token is JObject vecObj
                        && vecObj["R"] is null && vecObj["G"] is null && vecObj["B"] is null && vecObj["A"] is null
                        && vecObj["X"] is null && vecObj["Y"] is null && vecObj["Z"] is null && vecObj["W"] is null
                        && vecObj["Hex"] is not null)
                    {
                        throw new ConversionException(
                            $"Cooked decal {sourceObject} vector parameter '{key.Name}' has only a lossy Hex field without R/G/B/A float components");
                    }
                    vectors.TryAdd(key.Name, Color(token, 4));
                    break;
                case InstanceParameterType.Texture:
                    if (token.Value<string>() is { Length: > 0 } texPath)
                        textures.TryAdd(key.Name, ApplyTextureAlias(texPath));
                    break;
            }
        }

        string? ResolveFallbackTexture(string paramName, int textureIndex)
        {
            if (!string.IsNullOrWhiteSpace(paramName)
                && !string.Equals(paramName, "None", StringComparison.OrdinalIgnoreCase)
                && matchedSpec.DefaultTextureParameters.TryGetValue(paramName, out string? specParamTex))
            {
                return ApplyTextureAlias(specParamTex);
            }
            if (textureIndex >= 0 && textureIndex < matchedSpec.DefaultReferencedTextures.Count
                && !string.IsNullOrWhiteSpace(matchedSpec.DefaultReferencedTextures[textureIndex]))
            {
                return ApplyTextureAlias(matchedSpec.DefaultReferencedTextures[textureIndex]);
            }
            foreach (MaterialChainNode node in chain)
            {
                if (node.Object.Properties["ReferencedTextures"] is JArray refs)
                {
                    if (textureIndex >= 0 && textureIndex < refs.Count
                        && refs[textureIndex].Type == JTokenType.Integer && refs[textureIndex].Value<int>() != 0)
                    {
                        return ApplyTextureAlias(node.Asset.ObjectPath(refs[textureIndex].Value<int>()));
                    }
                }
            }
            return null;
        }

        string AllocateSampler(string texPath, MaterialTextureSamplerSource samplerSource)
        {
            SourceAsset? loadedTex = library.TryLoad(texPath);
            if (loadedTex is not null)
            {
                string objName = texPath.Contains('.') ? texPath.Split('.').Last() : loadedTex.Name.Split('/').Last();
                texPath = $"{loadedTex.Name}.{objName}";
            }
            else if (!textureSettings.ContainsKey(texPath))
            {
                string leafName = texPath.Contains('.') ? texPath.Split('.').Last() : texPath.Split('/').Last();
                bool isNormalMap = leafName.EndsWith("_N", StringComparison.OrdinalIgnoreCase)
                    || leafName.EndsWith("_Normal", StringComparison.OrdinalIgnoreCase);
                textureSettings[texPath] = new TextureSettings(
                    texPath, 0, 0, !isNormalMap, TextureMipMode.SimpleAverage, 0, 2, false, false, false,
                    "TMGS_FromTextureGroup", "TEXTUREGROUP_Effects", isNormalMap ? "TC_Normalmap" : "TC_Default", 1,
                    TextureFilterMode.Linear, TextureFilterMode.Linear,
                    TextureAddressMode.Wrap, TextureAddressMode.Wrap,
                    "DXT5", false, 1, "0", "0", "Default", "false", "2.9.5", false, false)
                {
                    CookedTextureSource = true
                };
            }
            SamplerKey key = new(texPath, null, "", -1, samplerSource);
            string sampler = RegisterTextureSampler(key);
            usedTextureSamplers.Add(sampler);
            return sampler;
        }

        var overrides = new CookedMaterialOverrides(scalars, vectors, textures);
        CookedDxilDecalStageOutput? dbOut = dbufferPs is not null
            ? CookedDxilMaterialCompiler.CompileDecalStagePixelShader(
                matchedSpec, dbufferPs, CookedDecalStageKind.DBuffer, overrides, ResolveFallbackTexture, AllocateSampler)
            : null;
        CookedDxilDecalStageOutput? emOut = emissivePs is not null
            ? CookedDxilMaterialCompiler.CompileDecalStagePixelShader(
                matchedSpec, emissivePs, CookedDecalStageKind.Emissive, overrides, ResolveFallbackTexture, AllocateSampler)
            : null;
        CookedDxilDecalStageOutput? aoOut = aoPs is not null
            ? CookedDxilMaterialCompiler.CompileDecalStagePixelShader(
                matchedSpec, aoPs, CookedDecalStageKind.AmbientOcclusion, overrides, ResolveFallbackTexture, AllocateSampler)
            : null;

        int outputs = 0;
        if (dbOut?.WritesBaseColor == true) outputs |= 1;
        if (dbOut?.WritesNormal == true) outputs |= 2;
        if (dbOut?.WritesMaterial == true) outputs |= 4;
        if (emOut?.WritesEmissive == true) outputs |= 8;
        if (aoOut?.WritesAmbientOcclusion == true) outputs |= 16;
        if (decalBlend == "alpha_composite") outputs &= ~2;

        StringBuilder shader = new(MaterialShaderHeader());
        shader.AppendLine($"// CookedDecalShader: owner={matchedSpec.Name} blend={sourceBlend} outputs={outputs}"
            + $" db={dbOut?.OutputProvenance ?? "none"} em={emOut?.OutputProvenance ?? "none"} ao={aoOut?.OutputProvenance ?? "none"}");
        shader.AppendLine("#moj_import <minecraft:projection.glsl>");
        shader.AppendLine("layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; vec4 EffectTimeData; };");
        AppendMaterialCollections(shader, false);
        shader.AppendLine("layout(std140) uniform EffectView { vec4 CameraRight; vec4 CameraUp; vec4 Geometry; vec4 DepthTransform; };");
        AppendMaterialView(shader);
        shader.AppendLine("#define LFX_DECAL_TEXCOORDS 0");
        shader.AppendLine("#moj_import <lumenfx:decal_material.glsl>");
        AppendTextureSamplers(shader);
        MaterialShaderMath.Append(shader);
        foreach (string sampler in UsedTextureSamplers()) AppendSampler(shader, sampler);

        shader.AppendLine("void main() {");
        shader.AppendLine("    lfx_initialize_decal();");
        shader.AppendLine("#if LFX_DECAL_STAGE == 0");
        if (dbOut is not null && (outputs & 7) != 0)
        {
            shader.Append(dbOut.GlslBody);
            shader.AppendLine(dbOut.WritesBaseColor
                ? $"    decalBaseColor = vec4(clamp(vec3({dbOut.Target0Exprs[0]}, {dbOut.Target0Exprs[1]}, {dbOut.Target0Exprs[2]}), 0.0, 1.0), clamp({dbOut.Target0Exprs[3]}, 0.0, 1.0));"
                : "    decalBaseColor = vec4(0.0);");
            shader.AppendLine(dbOut.WritesNormal && decalBlend != "alpha_composite"
                ? $"    decalNormal = vec4(clamp(vec3({dbOut.Target1Exprs[0]}, {dbOut.Target1Exprs[1]}, {dbOut.Target1Exprs[2]}), 0.0, 1.0), clamp({dbOut.Target1Exprs[3]}, 0.0, 1.0));"
                : "    decalNormal = vec4(0.0);");
            shader.AppendLine(dbOut.WritesMaterial
                ? $"    decalSurface = vec4(clamp(vec3({dbOut.Target2Exprs[0]}, {dbOut.Target2Exprs[1]}, {dbOut.Target2Exprs[2]}), 0.0, 1.0), clamp({dbOut.Target2Exprs[3]}, 0.0, 1.0));"
                : "    decalSurface = vec4(0.0);");
        }
        else
        {
            shader.AppendLine("    decalBaseColor = vec4(0.0);");
            shader.AppendLine("    decalNormal = vec4(0.0);");
            shader.AppendLine("    decalSurface = vec4(0.0);");
        }
        shader.AppendLine("#elif LFX_DECAL_STAGE == 1");
        if (emOut is not null && emOut.WritesEmissive)
        {
            shader.Append(emOut.GlslBody);
            shader.AppendLine($"    fragColor = vec4(max(vec3({emOut.Target0Exprs[0]}, {emOut.Target0Exprs[1]}, {emOut.Target0Exprs[2]}), vec3(0.0)), clamp({emOut.Target0Exprs[3]}, 0.0, 1.0));");
        }
        else
        {
            shader.AppendLine("    fragColor = vec4(0.0);");
        }
        shader.AppendLine("#elif LFX_DECAL_STAGE == 2");
        if (aoOut is not null && aoOut.WritesAmbientOcclusion)
        {
            shader.Append(aoOut.GlslBody);
            shader.AppendLine($"    fragColor = vec4(clamp(vec3({aoOut.Target0Exprs[0]}, {aoOut.Target0Exprs[1]}, {aoOut.Target0Exprs[2]}), 0.0, 1.0), clamp({aoOut.Target0Exprs[3]}, 0.0, 1.0));");
        }
        else
        {
            shader.AppendLine("    fragColor = vec4(1.0, 1.0, 1.0, 0.0);");
        }
        shader.AppendLine("#endif");
        shader.AppendLine("}");

        CookedMaterialShaderEntry primaryPs = dbufferPs ?? emissivePs ?? aoPs!;
        return new CompiledMaterial(
            shader.ToString(),
            CompiledTextureBindings(),
            new Dictionary<string, TextureSettings>(textureSettings, StringComparer.Ordinal),
            decalBlend == "alpha_composite" ? "premultiplied" : "alpha",
            false,
            false,
            dynamicDefaults ?? new[] { 1d, 1d, 1d, 1d },
            false,
            false,
            "before_dof",
            dynamicSlots,
            false,
            true,
            true,
            false)
        {
            SourceObject = sourceObject,
            MaterialView = materialViewUsed,
            RuntimeParameters = runtimeParameters.ToArray(),
            RuntimeTextures = CompiledRuntimeTextures(),
            TextureSamplerSources = new Dictionary<string, MaterialTextureSamplerSource>(textureSamplerSources, StringComparer.Ordinal),
            MaterialCollections = materialCollections.ToArray(),
            Decal = new CompiledDecalMaterial(outputs, decalBlend),
            CookedShaderOwner = matchedSpec.Name,
            CookedVertexFactory = primaryPs.VertexFactory,
            CookedShaderPass = primaryPs.ShaderType,
            CookedShaderMapHash = string.IsNullOrWhiteSpace(primaryPs.ShaderMapHash) ? matchedSpec.ShaderMapHash : primaryPs.ShaderMapHash,
            CookedDxilLlPath = primaryPs.DxilLlPath
        };
    }

    private static (CookedMaterialShaderEntry? DBuffer, CookedMaterialShaderEntry? Emissive, CookedMaterialShaderEntry? AmbientOcclusion)
        SelectDecalStageShaders(CookedMaterialSpec spec)
    {
        var pixelShaders = spec.Shaders
            .Where(s => string.Equals(s.Frequency, "SF_Pixel", StringComparison.OrdinalIgnoreCase)
                && CookedDxilDisassembler.PathExists(s.DxilLlPath))
            .ToList();

        CookedMaterialShaderEntry? Pick(string deferredType, string meshDecalType)
        {
            // Prefer authoritative TopLevel / MaterialRoot FDeferredDecal* over FLocalVertexFactory FMeshDecals*.
            return pixelShaders.FirstOrDefault(s =>
                    string.Equals(s.ShaderType, deferredType, StringComparison.OrdinalIgnoreCase)
                    && (string.Equals(s.VertexFactory, "MaterialRoot", StringComparison.OrdinalIgnoreCase)
                        || string.Equals(s.VertexFactory, "TopLevel", StringComparison.OrdinalIgnoreCase)
                        || string.IsNullOrWhiteSpace(s.VertexFactory)))
                ?? pixelShaders.FirstOrDefault(s =>
                    string.Equals(s.ShaderType, deferredType, StringComparison.OrdinalIgnoreCase))
                ?? pixelShaders.FirstOrDefault(s =>
                    string.Equals(s.ShaderType, meshDecalType, StringComparison.OrdinalIgnoreCase)
                    && string.Equals(s.VertexFactory, "FLocalVertexFactory", StringComparison.OrdinalIgnoreCase))
                ?? pixelShaders.FirstOrDefault(s =>
                    string.Equals(s.ShaderType, meshDecalType, StringComparison.OrdinalIgnoreCase));
        }

        return (
            Pick("FDeferredDecalPS", "FMeshDecalsPS"),
            Pick("FDeferredDecalEmissivePS", "FMeshDecalsEmissivePS"),
            Pick("FDeferredDecalAmbientOcclusionPS", "FMeshDecalsAmbientOcclusionPS"));
    }
}
