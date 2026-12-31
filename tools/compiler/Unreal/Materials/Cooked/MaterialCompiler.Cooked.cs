using System.Text;
using LumenFx.Compiler.Unreal.Materials.Cooked;
using LumenFx.Compiler.Unreal.Parameters;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal;

public sealed partial class MaterialCompiler
{
    // Scope is part of the static parameter identity. A layer switch must
    // neither shadow a global renderer override nor disappear from the match.
    internal static string CookedSwitchKey(string name, JToken? association, int index)
    {
        string scope = ParameterAssociation(association);
        return scope == "GlobalParameter" && index == -1 ? name : $"{scope}[{index}]::{name}";
    }

    private sealed record MaterialChainNode(
        SourceAsset Asset,
        SourceObject Object,
        string ObjectPath,
        IReadOnlyDictionary<string, bool> LocalStaticSwitches,
        string? LocalBlendOverride,
        string? LocalShadingModelOverride,
        bool HasStaticPermutationResource);

    private static bool IsCookedMaterialWithoutGraph(SourceObject material, SourceObject data)
    {
        if (material.Properties["EditorOnlyData"] is not null)
            return false;
        foreach (string pin in new[] { "EmissiveColor", "BaseColor", "Opacity", "OpacityMask", "FrontMaterial", "Normal", "Refraction" })
        {
            if (Connected(data.Properties[pin])) return false;
        }
        return true;
    }

    private CompiledMaterial? TryCompileCookedMaterial(
        SourceAsset rootAsset,
        SourceObject rootMaterial,
        IReadOnlyList<MaterialChainNode> chain,
        Context context,
        string sourceObject,
        string mode,
        string shadingModel,
        bool cull,
        bool applyFogging,
        bool fogPerPixel,
        string translucencyPass,
        string sourcePass)
    {
        if (library.CookedMaterials is null)
            return null;

        string requestedVf = activeVertexFactory switch
        {
            MaterialVertexFactory.Sprite => "FNiagaraSpriteVertexFactory",
            MaterialVertexFactory.Mesh => "FNiagaraMeshVertexFactory",
            MaterialVertexFactory.Ribbon => "FNiagaraRibbonVertexFactory",
            MaterialVertexFactory.Nanite => "FLocalVertexFactory",
            _ => "FLocalVertexFactory"
        };

        string refractionMethod = (rootMaterial.Properties.Value<string>("RefractionMethod") ?? "RM_None").Split("::").Last();
        bool usesDistortion = rootMaterial.Properties.Value<bool?>("bUsesDistortion") == true
            || (!string.Equals(refractionMethod, "RM_None", StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(refractionMethod));
        string requiredPassDesc = usesDistortion ? "FDistortionMeshPS (or TBasePassPS*)" : "TBasePassPS*";

        bool depthTest = rootMaterial.Properties.Value<bool?>("bDisableDepthTest") != true
            && sourcePass != "MTP_AfterMotionBlur";

        // Compute effective static switches for the leaf (child overrides win along MI -> MT -> ... -> M),
        // then apply authored Niagara renderer static-bool overrides on top.
        Dictionary<string, bool> effectiveSwitches = MergeStaticSwitches(chain, 0);
        foreach (string swName in rendererConstants.StaticSwitches.Keys)
        {
            bool inherited = effectiveSwitches.TryGetValue(swName, out bool cur) && cur;
            if (rendererConstants.StaticSwitch(swName, inherited, out bool overridden))
                effectiveSwitches[swName] = overridden;
        }

        // Walk chain from most derived (MI) to root (M), honoring static-switch and BlendMode/ShadingModel permutation boundaries.
        CookedMaterialSpec? matchedSpec = null;
        CookedMaterialShaderEntry? matchedShader = null;
        var diagnostics = new List<string>();

        for (int i = 0; i < chain.Count; i++)
        {
            MaterialChainNode node = chain[i];
            Dictionary<string, bool> nodeEffectiveSwitches = MergeStaticSwitches(chain, i);

            bool staticMatches = DictionariesEqual(effectiveSwitches, nodeEffectiveSwitches);
            bool renderModeMatches = IsRenderModeCompatibleWithChildren(chain, i, mode, shadingModel);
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

            // Also verify the catalog report's own static_parameters match leafEffectiveSwitches.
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

            CookedMaterialShaderEntry? candidate = SelectPixelShader(spec, requestedVf, usesDistortion);
            if (candidate is not null)
            {
                matchedSpec = spec;
                matchedShader = candidate;
                break;
            }

            string available = spec.Shaders.Count == 0
                ? "none"
                : string.Join(", ", spec.Shaders
                    .Where(s => string.Equals(s.Frequency, "SF_Pixel", StringComparison.OrdinalIgnoreCase))
                    .Select(s => $"{s.VertexFactory}:{s.ShaderType}(exists={CookedDxilDisassembler.PathExists(s.DxilLlPath)})"));
            if (string.IsNullOrEmpty(available))
                available = "no SF_Pixel shaders";
            diagnostics.Add($"{spec.Name}: missing {requestedVf}/{requiredPassDesc} (available PS: [{available}])");
        }

        if (matchedSpec is null || matchedShader is null)
        {
            string chainSummary = string.Join(" -> ", chain.Select(n => n.Object.Name));
            throw new ConversionException(
                $"Missing cooked compiled pixel shader for {sourceObject}: " +
                $"chain=[{chainSummary}], static_switches={FormatSwitches(effectiveSwitches)}, " +
                $"blend={mode}, shading={shadingModel}, refraction={refractionMethod}, depth_test={depthTest}, " +
                $"requested_vf={requestedVf}, required_pass={requiredPassDesc}; " +
                $"checked=[{string.Join("; ", diagnostics)}]");
        }

        var scalars = new Dictionary<string, double>(StringComparer.OrdinalIgnoreCase);
        var vectors = new Dictionary<string, double[]>(StringComparer.OrdinalIgnoreCase);
        var textures = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

        // Renderer MaterialParameters overrides take highest precedence over MaterialInstanceConstant values.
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
            {
                // Preserve the layer identity used by the cooked texture slot. Another
                // layer or a renderer override can have the exact same parameter name.
                if (type == InstanceParameterType.Texture && token.Value<string>() is { Length: > 0 } path)
                    textures.TryAdd(CookedSwitchKey(key.Name, key.Association, key.Index), ApplyTextureAlias(path));
                continue;
            }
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
                            $"Cooked material {sourceObject} vector parameter '{key.Name}' has only a lossy Hex field without R/G/B/A float components");
                    }
                    vectors.TryAdd(key.Name, Color(token, 4));
                    break;
                case InstanceParameterType.Texture:
                    if (token.Value<string>() is { Length: > 0 } texPath)
                    {
                        textures.TryAdd(key.Name, ApplyTextureAlias(texPath));
                    }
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
            // Check SourceAsset ReferencedTextures along the chain if sibling full export wasn't present.
            foreach (MaterialChainNode node in chain)
            {
                if (node.Object.Properties["ReferencedTextures"] is JArray refs)
                {
                    if (textureIndex >= 0 && textureIndex < refs.Count
                        && refs[textureIndex].Type == JTokenType.Integer && refs[textureIndex].Value<int>() != 0)
                    {
                        return ApplyTextureAlias(node.Asset.ObjectPath(refs[textureIndex].Value<int>()));
                    }
                    foreach (JToken entry in refs)
                    {
                        if (entry.Type == JTokenType.Integer && entry.Value<int>() != 0)
                            return ApplyTextureAlias(node.Asset.ObjectPath(entry.Value<int>()));
                    }
                }
            }
            return null;
        }

        string AllocateSampler(string texPath, MaterialTextureSamplerSource samplerSource, bool isCube)
        {
            SourceAsset? loadedTex = library.TryLoad(texPath);
            if (loadedTex is not null)
            {
                string objName = texPath.Contains('.') ? texPath.Split('.').Last() : loadedTex.Name.Split('/').Last();
                texPath = $"{loadedTex.Name}.{objName}";
            }
            if (isCube)
            {
                materialTextureShapes[texPath] = MaterialTextureShape.Cube;
                bool hasEditorSource = false;
                if (loadedTex is not null)
                {
                    string canonical = texPath.Replace(':', '.');
                    SourceObject? cubeObj = loadedTex.Objects.FirstOrDefault(value =>
                        value.ClassName is "TextureCube" or "TextureRenderTargetCube"
                        && (SourceNameOrder.Equal(canonical, loadedTex.Name)
                            || SourceNameOrder.Equal(loadedTex.ObjectPath(value.Index), canonical)));
                    if (cubeObj is not null)
                    {
                        hasEditorSource = cubeObj.ClassName == "TextureRenderTargetCube"
                            || (cubeObj.Properties["Source"] is JObject srcObj && srcObj.Count > 0);
                    }
                }
                if (hasEditorSource)
                {
                    renderTargetTextures.Add(texPath);
                }
                else if (!textureSettings.ContainsKey(texPath))
                {
                    textureSettings[texPath] = new TextureSettings(
                        texPath, 0, 0, false, TextureMipMode.SimpleAverage, 0, 2, false, false, false,
                        "TMGS_FromTextureGroup", "TEXTUREGROUP_Effects", "TC_HDR", 1,
                        TextureFilterMode.Linear, TextureFilterMode.Linear,
                        TextureAddressMode.Clamp, TextureAddressMode.Clamp,
                        "PF_FloatRGBA", true, 1, "0", "0", "Default", "false", "2.9.5", false, false)
                    {
                        CookedTextureSource = true,
                        CookedCube = true
                    };
                }
            }
            else if (loadedTex is null && !textureSettings.ContainsKey(texPath))
            {
                // Cooked Material.json exports can strip CachedExpressionData so default Texture2D exports
                // were not crawled into the source closure; retain the real texture asset path with valid neutral settings.
                string leafName = (texPath.Contains('.') ? texPath.Split('.').Last() : texPath.Split('/').Last());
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

        CookedMaterialShaderEntry? companionMaskPs = string.Equals(mode, "BLEND_Masked", StringComparison.OrdinalIgnoreCase)
            ? SelectCompanionMaskPixelShader(matchedSpec, matchedShader, requestedVf, chain, effectiveSwitches, mode, shadingModel, library.CookedMaterials)
            : null;

        var mpcSearchDirList = new List<string>();
        mpcSearchDirList.AddRange(matchedSpec.EffectiveSourceDirectories);
        mpcSearchDirList.AddRange(matchedSpec.Shaders.Select(s => Path.GetDirectoryName(s.DxilLlPath) ?? ""));
        if (!string.IsNullOrWhiteSpace(matchedSpec.SourceReportPath))
            mpcSearchDirList.Add(Path.GetDirectoryName(matchedSpec.SourceReportPath) ?? "");

        // Collect MaterialParameterCollection paths from the matched cooked spec, falling back through
        // parent chain cooked specs and raw/properties CachedExpressionData (e.g. MI -> MT -> M_FX_ClipMaster_001).
        var effectiveMpcPaths = new List<string>(matchedSpec.EffectiveParameterCollections);
        foreach (MaterialChainNode node in chain)
        {
            CookedMaterialSpec? ancestorSpec = library.CookedMaterials.TryFind(node.ObjectPath, node.Asset.Name, node.Object.Name);
            if (ancestorSpec is not null)
            {
                mpcSearchDirList.AddRange(ancestorSpec.EffectiveSourceDirectories);
                if (!string.IsNullOrWhiteSpace(ancestorSpec.SourceReportPath))
                    mpcSearchDirList.Add(Path.GetDirectoryName(ancestorSpec.SourceReportPath) ?? "");
                if (effectiveMpcPaths.Count == 0 && ancestorSpec.EffectiveParameterCollections.Count > 0)
                    effectiveMpcPaths.AddRange(ancestorSpec.EffectiveParameterCollections);
            }
            if (effectiveMpcPaths.Count == 0)
            {
                JObject? ced = node.Object.Raw["CachedExpressionData"] as JObject
                    ?? node.Object.Properties["CachedExpressionData"] as JObject;
                if (ced is not null)
                {
                    if (ced["ParameterCollectionValues"] is JArray pcvArr)
                    {
                        foreach (JToken pc in pcvArr)
                        {
                            string? pcPath = ExtractCachedCollectionPath(pc);
                            if (!string.IsNullOrWhiteSpace(pcPath) && !effectiveMpcPaths.Contains(pcPath, StringComparer.OrdinalIgnoreCase))
                                effectiveMpcPaths.Add(pcPath);
                        }
                    }
                    if (ced["ParameterCollectionInfos"] is JArray pciArr)
                    {
                        foreach (JObject pci in pciArr.OfType<JObject>())
                        {
                            string? pcPath = ExtractCachedCollectionPath(pci["ParameterCollection"]);
                            if (!string.IsNullOrWhiteSpace(pcPath) && !effectiveMpcPaths.Contains(pcPath, StringComparer.OrdinalIgnoreCase))
                                effectiveMpcPaths.Add(pcPath);
                        }
                    }
                }
            }
        }

        string[] mpcSearchDirs = mpcSearchDirList
            .Where(d => !string.IsNullOrWhiteSpace(d))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToArray();

        string? ResolveMaterialCollectionUniform(int collIdx)
        {
            string? mpcPath = collIdx >= 0 && collIdx < effectiveMpcPaths.Count ? effectiveMpcPaths[collIdx] : null;
            if (string.IsNullOrWhiteSpace(mpcPath)) return null;
            MaterialParameterCollectionSource.Definition? def = MaterialParameterCollectionSource.TryReadByPath(mpcPath, library, mpcSearchDirs);
            if (def is null) return null;
            int regIdx = RegisterCollection(def);
            return $"lfxCollection{regIdx}";
        }

        CookedMaterialOverrides cookedOverrides = new(scalars, vectors, textures);

        // When a cooked material permutation ships both TBasePassPS* and FDistortionMeshPS for the same VF
        // (e.g. master materials with a static DistortionMode switch), automatically disambiguate pure-refraction
        // permutations (constant-zero BasePass -> non-zero Distortion) from emissive/translucent permutations
        // (constant-zero Distortion -> non-zero BasePass) without relying on asset-name heuristics.
        CookedMaterialShaderEntry? alternateShader = matchedShader.ShaderType.Contains("Distortion", StringComparison.OrdinalIgnoreCase)
            ? SelectPixelShader(matchedSpec, requestedVf, usesDistortion: false)
            : SelectDistortionPixelShader(matchedSpec, requestedVf);
        if (alternateShader is not null && !ReferenceEquals(alternateShader, matchedShader))
        {
            static string ProbeSampler(string _, MaterialTextureSamplerSource __, bool ___) => "Sampler0";
            CookedDxilMaterialOutput primaryProbe = CookedDxilMaterialCompiler.CompilePixelShader(
                matchedSpec, matchedShader, activeVertexFactory, mode, cookedOverrides,
                ResolveFallbackTexture, ProbeSampler, companionMaskPs, _ => "lfxCollection0");
            bool primaryIsZero = primaryProbe.IsDistortionPass ? primaryProbe.IsZeroDistortion : primaryProbe.IsZeroBasePass;
            if (primaryIsZero)
            {
                CookedDxilMaterialOutput altProbe = CookedDxilMaterialCompiler.CompilePixelShader(
                    matchedSpec, alternateShader, activeVertexFactory, mode, cookedOverrides,
                    ResolveFallbackTexture, ProbeSampler, companionMaskPs, _ => "lfxCollection0");
                bool altIsZero = altProbe.IsDistortionPass ? altProbe.IsZeroDistortion : altProbe.IsZeroBasePass;
                if (!altIsZero)
                {
                    matchedShader = alternateShader;
                    if (altProbe.IsDistortionPass && string.Equals(refractionMethod, "RM_None", StringComparison.OrdinalIgnoreCase))
                        refractionMethod = "RM_CookedDistortion";
                }
            }
        }

        CookedDxilMaterialOutput compiled = CookedDxilMaterialCompiler.CompilePixelShader(
            matchedSpec,
            matchedShader,
            activeVertexFactory,
            mode,
            cookedOverrides,
            ResolveFallbackTexture,
            AllocateSampler,
            companionMaskPs,
            ResolveMaterialCollectionUniform);

        if (compiled.UsesDynamicParam0) dynamicSlots |= 1;
        if (compiled.UsesDynamicParam1) dynamicSlots |= 2;
        if (compiled.UsesDynamicParam2) dynamicSlots |= 4;
        if (compiled.UsesDynamicParam3) dynamicSlots |= 8;
        if (compiled.UsesSceneDepth)
        {
            sceneDepthUsed = true;
            depthProjectionUsed = true;
        }
        if (compiled.UsesPixelDepth)
        {
            depthProjectionUsed = true;
        }
        if (compiled.UsesSceneColor)
        {
            sceneColorUsed = true;
            materialViewUsed |= 2;
            viewUniformUsed = true;
        }
        materialViewUsed |= compiled.MaterialViewFlags;
        if (compiled.UsesViewUniform)
        {
            viewUniformUsed = true;
        }

        // CookedDxilMaterialCompiler emits un-premultiplied emission + separate opacity for translucent passes
        // and un-premultiplied refracted scene color + opacity for FDistortionMeshPS; match MaterialCompiler.cs
        // (BLEND_TranslucentGreyTransmittance -> alpha) and force alpha blending on distortion passes so zero-alpha
        // pixels never add raw emission or double-add refracted scene color into the framebuffer.
        string blend = compiled.IsDistortionPass
            ? "alpha"
            : mode switch
            {
                "BLEND_Additive" => "additive",
                "BLEND_AlphaComposite" => "premultiplied",
                "BLEND_Translucent" or "BLEND_TranslucentColoredTransmittance" or "BLEND_TranslucentGreyTransmittance" => "alpha",
                "BLEND_AlphaHoldout" => "holdout",
                "BLEND_Modulate" or "BLEND_ColoredTransmittanceOnly" => "modulate",
                "BLEND_Opaque" or "BLEND_Masked" => "opaque",
                _ => throw new ConversionException($"Unsupported cooked material blend {mode}: {sourceObject}")
            };

        StringBuilder shader = new(MaterialShaderHeader());
        shader.AppendLine($"// CookedShader: owner={matchedSpec.Name} vf={matchedShader.VertexFactory} pass={matchedShader.ShaderType} blend={mode} depthTest={depthTest} refraction={refractionMethod} out={compiled.OutputProvenance}");
        AppendMaterialView(shader);
        shader.AppendLine("#moj_import <lumenfx:material_fog.glsl>");
        AppendNaniteInstanceMaterialData(shader, false);
        if (compiled.TranslucencyVolumeMode != "none")
        {
            shader.AppendLine("#if LFX_TRANSLUCENCY_LIGHTING && !LFX_PARTICLE_MOTION");
            shader.AppendLine("#moj_import <lumenfx:lighting/translucency_volume_material.glsl>");
            shader.AppendLine("#endif");
        }
        if (depthProjectionUsed || compiled.UsesProjectionMatrix) shader.AppendLine("#moj_import <minecraft:projection.glsl>");
        if (depthProjectionUsed || sceneDepthUsed || viewUniformUsed || sceneColorUsed)
        {
            shader.AppendLine("layout(std140) uniform EffectView { vec4 CameraRight; vec4 CameraUp; vec4 Geometry;\n#if LFX_MACRO_UV\nvec4 MacroUV;\n#endif\n#if LFX_DEPTH_PROJECTION\nvec4 DepthTransform;\n#endif\n};");
        }
        if (depthProjectionUsed)
        {
            AppendMaterialLinearDepth(shader);
            shader.AppendLine("float lfx_pixel_depth() { return ProjMat[3][3] >= 1.0 ? lfx_linear_depth(gl_FragCoord.z) : 100.0 / gl_FragCoord.w; }");
        }
        if (sceneDepthUsed)
        {
            shader.AppendLine("vec2 lfx_material_fragment_xy() { return gl_FragCoord.xy; }");
            shader.AppendLine("uniform sampler2D SceneDepthSampler;");
            shader.AppendLine("vec2 lfx_depth_viewport_uv() { vec2 uv = lfx_material_fragment_xy() * vec2(Geometry.w, CameraUp.w); return vec2(uv.x, CameraRight.w > 0.5 ? 1.0 - uv.y : uv.y); }");
            shader.AppendLine("float lfx_scene_depth_at(vec2 uv) { vec2 hostUV = vec2(uv.x, CameraRight.w > 0.5 ? 1.0 - uv.y : uv.y); return lfx_linear_depth(texture(SceneDepthSampler, clamp(hostUV, vec2(0.0005), vec2(0.9995))).r); }");
            shader.AppendLine("float lfx_scene_depth() { return lfx_linear_depth(texture(SceneDepthSampler, lfx_material_fragment_xy() * vec2(Geometry.w, CameraUp.w)).r); }");
        }
        AppendSceneColorLookup(shader);
        if (sceneColorUsed)
        {
            shader.AppendLine("vec4 lfx_raw_scene_color(vec2 uv) {\n#if LFX_SCENE_COLOR\n    return texture(LfxSceneColor, lfx_scene_color_uv(uv));\n#else\n    return vec4(0.0);\n#endif\n}");
        }
        AppendTextureSamplers(shader);
        MaterialShaderMath.Append(shader);
        if (compiled.UsesPerlinGradientLut)
        {
            shader.AppendLine("vec4 lfx_perlin_gradient_lut(vec2 uv) { vec2 cell = floor(uv * 128.0); vec3 p = fract(cell.xyx * vec3(0.1031, 0.1030, 0.0973)); p += dot(p, p.yzx + 33.33); vec3 g = normalize(fract((p.xxy + p.yzz) * p.zyx) * 2.0 - 1.0 + vec3(1.0e-4)); return vec4(g * 0.5 + 0.5, 1.0); }");
        }
        foreach (string sampler in UsedTextureSamplers()) AppendSampler(shader, sampler);
        shader.AppendLine("layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; vec4 EffectTimeData; };");
        AppendMaterialCollections(shader, false);
        AppendNanitePixelInput(shader, "vec2 effectUV");
        AppendNanitePixelInput(shader, "vec2 effectUV1");
        AppendNanitePixelInput(shader, "vec4 effectColor");
        AppendNanitePixelInput(shader, "vec4 effectParticle");
        AppendNanitePixelInput(shader, "vec4 effectCustom");
        AppendNanitePixelInput(shader, "float effectDynamicValid");
        if (meshCoordinates)
        {
            AppendNanitePixelInput(shader, "vec4 effectMeshUV01");
            AppendNanitePixelInput(shader, "vec4 effectMeshUV23");
            AppendNanitePixelInput(shader, "vec4 effectMeshUV45");
            AppendNanitePixelInput(shader, "vec4 effectMeshUV67");
            AppendNanitePixelInput(shader, "vec4 effectVertexColor");
            AppendNanitePixelInput(shader, "float effectUnmirrored");
            AppendNanitePixelInput(shader, "vec4 effectMeshVelocity");
            AppendNanitePixelInput(shader, "vec3 effectNormal");
            AppendNanitePixelInput(shader, "vec4 effectTangent");
        }
        if ((dynamicSlots & 14) != 0)
        {
            AppendNanitePixelInput(shader, "vec4 effectCustom1");
            AppendNanitePixelInput(shader, "vec4 effectCustom2");
            AppendNanitePixelInput(shader, "vec4 effectCustom3");
        }
        if (spriteCoordinates)
        {
            shader.AppendLine("in vec2 effectNextUV; in vec2 effectUnflippedUV; in vec2 effectNextUnflippedUV;");
            shader.AppendLine("in float effectSubImageLerp;");
            shader.AppendLine("flat in vec4 effectSpriteVelocity; flat in vec2 effectSpriteSize; flat in float effectSpriteRotation;");
        }
        AppendNanitePixelInput(shader, "vec3 effectParticleCenter", spriteCoordinates ? "flat " : "");
        shader.AppendLine("out vec4 fragColor;");
        shader.AppendLine("void main() {");
        AppendNaniteMeshMaterialMatrices(shader);
        AppendNanitePixelInputs(shader);
        if (naniteCoordinates)
        {
            shader.AppendLine("#if LFX_NANITE_MATERIAL");
            shader.AppendLine("    effectNormal = lfxNaniteGeometry.normal;");
            shader.AppendLine("    effectTangent = vec4(lfxNaniteGeometry.tangent, lfxNaniteGeometry.tangentSign * lfxNaniteGeometry.instanceDeterminantSign);");
            shader.AppendLine("#endif");
        }
        shader.Append(compiled.GlslBody);
        if (compiled.IsDistortionPass)
        {
            shader.AppendLine("#if !LFX_SCENE_COLOR");
            shader.AppendLine("    discard;");
            shader.AppendLine("#else");
            shader.AppendLine("    vec2 lfx_scaled_offset = clamp(lfx_distort_offset, vec2(-0.024), vec2(0.024));");
            if (spriteCoordinates)
            {
                // Use full-quad UV (effectUV1) rather than sub-image tile UV (effectUV) so flipbook
                // distortion sprites center the radial edge fade on the quad instead of a tile edge.
                shader.AppendLine("    vec2 lfx_edge_v = effectUV1 * 2.0 - 1.0;");
                shader.AppendLine("    float lfx_edge_fade = 1.0 - smoothstep(0.55, 0.96, length(lfx_edge_v));");
                shader.AppendLine("    lfx_scaled_offset *= lfx_edge_fade;");
            }
            else
            {
                shader.AppendLine("    float lfx_edge_fade = 1.0;");
            }
            shader.AppendLine("    float lfx_distort_mag = length(lfx_scaled_offset * vec2(1920.0, 1080.0));");
            shader.AppendLine("    float opacity = clamp(smoothstep(0.0, 6.0, lfx_distort_mag) * lfx_edge_fade * 0.65, 0.0, 0.65);");
            shader.AppendLine("    if (opacity <= 0.004) discard;");
            shader.AppendLine("    vec3 lfx_refract_rgb = lfx_material_scene_color(lfx_scene_color_offset_uv(lfx_scaled_offset)).rgb;");
            shader.AppendLine("    vec3 emission = max(lfx_refract_rgb, vec3(0.0));");
            shader.AppendLine("    fragColor = vec4(emission, opacity);");
            shader.AppendLine("#endif");
        }
        else
        {
            shader.AppendLine($"    vec3 emission = {compiled.EmissionExpr};");
            shader.AppendLine($"    float opacity = {compiled.OpacityExpr};");
            if (compiled.ModulateFogSquared)
            {
                shader.AppendLine("    float lfx_transmittance = lfx_material_fog().a;");
                shader.AppendLine("    fragColor = vec4(mix(vec3(1.0), emission, lfx_transmittance * lfx_transmittance), opacity);");
            }
            else shader.AppendLine("    fragColor = lfx_apply_material_fog(vec4(emission, opacity));");
        }
        shader.AppendLine("}");

        bool translucent = mode is not ("BLEND_Opaque" or "BLEND_Masked");
        return new CompiledMaterial(
            shader.ToString(),
            CompiledTextureBindings(),
            new Dictionary<string, TextureSettings>(textureSettings, StringComparer.Ordinal),
            blend,
            cull,
            depthTest,
            dynamicDefaults ?? new[] { 1d, 1d, 1d, 1d },
            compiled.IsDistortionPass ? false : applyFogging,
            compiled.IsDistortionPass ? false : fogPerPixel,
            translucencyPass,
            dynamicSlots,
            ribbonParticleData,
            depthProjectionUsed,
            sceneDepthUsed,
            macroUVUsed)
        {
            SourceObject = sourceObject,
            RenderTargetTextures = new HashSet<string>(renderTargetTextures, StringComparer.Ordinal),
            SceneColor = sceneColorUsed && translucent,
            TranslucencyVolume = translucent ? compiled.TranslucencyVolumeMode : "none",
            MaterialView = materialViewUsed,
            MaterialCollections = materialCollections.ToArray(),
            AutomaticSpriteCoverageChannels = mode == "BLEND_Additive" ? 15 : 8,
            TextureSamplerSources = new Dictionary<string, MaterialTextureSamplerSource>(textureSamplerSources, StringComparer.Ordinal),
            CookedShaderOwner = matchedSpec.Name,
            CookedVertexFactory = matchedShader.VertexFactory,
            CookedShaderPass = matchedShader.ShaderType,
            CookedShaderMapHash = string.IsNullOrWhiteSpace(matchedShader.ShaderMapHash) ? matchedSpec.ShaderMapHash : matchedShader.ShaderMapHash,
            CookedDxilLlPath = matchedShader.DxilLlPath
        };
    }

    private string ApplyTextureAlias(string texPath)
    {
        if (textureAliases is null) return texPath;
        if (textureAliases.TryGetValue(texPath, out string? replacement)) return replacement;
        string pkgOnly = texPath.Split('.')[0];
        if (textureAliases.TryGetValue(pkgOnly, out string? pkgReplacement)) return pkgReplacement;
        foreach (string key in LumenFx.Compiler.Unreal.Cooked.UnrealMountPath.CandidateKeys(texPath, pkgOnly, pkgOnly.Split('/').Last()))
        {
            if (textureAliases.TryGetValue(key, out string? candReplacement)) return candReplacement;
            string objPath = key.Contains('.') ? key : $"{key}.{key.Split('/').Last()}";
            if (textureAliases.TryGetValue(objPath, out string? objReplacement)) return objReplacement;
        }
        return texPath;
    }

    private static CookedMaterialShaderEntry? SelectPixelShader(
        CookedMaterialSpec spec,
        string requestedVf,
        bool usesDistortion)
    {
        var matchingVfPixels = spec.Shaders
            .Where(s => string.Equals(s.Frequency, "SF_Pixel", StringComparison.OrdinalIgnoreCase)
                && string.Equals(s.VertexFactory, requestedVf, StringComparison.OrdinalIgnoreCase)
                && CookedDxilDisassembler.PathExists(s.DxilLlPath))
            .ToList();
        if (matchingVfPixels.Count == 0)
            return null;

        if (usesDistortion)
        {
            return matchingVfPixels.FirstOrDefault(s =>
                    s.ShaderType.Contains("Distortion", StringComparison.OrdinalIgnoreCase))
                ?? matchingVfPixels.FirstOrDefault(s =>
                    s.ShaderType.StartsWith("TBasePassPS", StringComparison.OrdinalIgnoreCase));
        }

        return matchingVfPixels.FirstOrDefault(s =>
                s.ShaderType.StartsWith("TBasePassPS", StringComparison.OrdinalIgnoreCase));
    }

    private static CookedMaterialShaderEntry? SelectDistortionPixelShader(
        CookedMaterialSpec spec,
        string requestedVf)
    {
        return spec.Shaders.FirstOrDefault(s =>
            string.Equals(s.Frequency, "SF_Pixel", StringComparison.OrdinalIgnoreCase)
            && string.Equals(s.VertexFactory, requestedVf, StringComparison.OrdinalIgnoreCase)
            && s.ShaderType.Contains("Distortion", StringComparison.OrdinalIgnoreCase)
            && CookedDxilDisassembler.PathExists(s.DxilLlPath));
    }

    private static CookedMaterialShaderEntry? SelectCompanionMaskPixelShader(
        CookedMaterialSpec matchedSpec,
        CookedMaterialShaderEntry matchedShader,
        string requestedVf,
        IReadOnlyList<MaterialChainNode> chain,
        IReadOnlyDictionary<string, bool> effectiveSwitches,
        string mode,
        string shadingModel,
        CookedMaterialCatalog catalog)
    {
        CookedMaterialShaderEntry? direct = SelectCompanionMaskPixelShader(matchedSpec, requestedVf);
        if (direct is not null)
            return direct;

        // Walk compatible ancestor specs in the MI -> MT -> M inheritance chain when the leaf spec
        // only extracted TBasePassPS without sibling Early-Z / ShadowDepth / HitProxy passes.
        for (int i = 0; i < chain.Count; i++)
        {
            MaterialChainNode node = chain[i];
            Dictionary<string, bool> nodeEffectiveSwitches = MergeStaticSwitches(chain, i);
            if (!DictionariesEqual(effectiveSwitches, nodeEffectiveSwitches)
                || !IsRenderModeCompatibleWithChildren(chain, i, mode, shadingModel))
            {
                break;
            }
            CookedMaterialSpec? ancestorSpec = catalog.TryFind(node.ObjectPath, node.Asset.Name, node.Object.Name);
            if (ancestorSpec is null || ReferenceEquals(ancestorSpec, matchedSpec))
                continue;
            if (ancestorSpec.HasStaticParametersMetadata && !DictionariesEqual(effectiveSwitches, ancestorSpec.StaticSwitches))
                continue;
            CookedMaterialShaderEntry? inherited = SelectCompanionMaskPixelShader(ancestorSpec, requestedVf);
            if (inherited is not null)
                return inherited;
        }

        // Fall back to any catalog spec sharing the exact same ShaderMapHash (identical compiled shader permutation).
        string effectiveHash = !string.IsNullOrWhiteSpace(matchedShader.ShaderMapHash)
            ? matchedShader.ShaderMapHash
            : matchedSpec.ShaderMapHash;
        if (!string.IsNullOrWhiteSpace(effectiveHash))
        {
            foreach (CookedMaterialSpec peer in catalog.FindByShaderMapHash(effectiveHash))
            {
                if (ReferenceEquals(peer, matchedSpec)) continue;
                CookedMaterialShaderEntry? shared = SelectCompanionMaskPixelShader(peer, requestedVf);
                if (shared is not null)
                    return shared;
            }
        }

        // Fall back to any catalog spec whose BasePass PS DXIL is byte-identical (same length & SHA-256) to matchedShader.
        string? matchedBasePath = ResolveComparableDxilPath(matchedShader.DxilLlPath);
        if (!string.IsNullOrWhiteSpace(matchedBasePath))
        {
            long matchedLen = new FileInfo(matchedBasePath).Length;
            byte[]? matchedSha = null;
            foreach (CookedMaterialSpec peer in catalog.AllDistinctSpecs())
            {
                if (ReferenceEquals(peer, matchedSpec)) continue;
                CookedMaterialShaderEntry? peerBase = SelectPixelShader(peer, requestedVf, usesDistortion: false);
                if (peerBase is null) continue;
                string? peerBasePath = ResolveComparableDxilPath(peerBase.DxilLlPath);
                if (string.IsNullOrWhiteSpace(peerBasePath) || new FileInfo(peerBasePath).Length != matchedLen)
                    continue;
                matchedSha ??= System.Security.Cryptography.SHA256.HashData(File.ReadAllBytes(matchedBasePath));
                byte[] peerSha = System.Security.Cryptography.SHA256.HashData(File.ReadAllBytes(peerBasePath));
                if (!matchedSha.AsSpan().SequenceEqual(peerSha))
                    continue;
                CookedMaterialShaderEntry? identicalPeerMask = SelectCompanionMaskPixelShader(peer, requestedVf);
                if (identicalPeerMask is not null)
                    return identicalPeerMask;
            }
        }

        return null;
    }

    private static string? ResolveComparableDxilPath(string? rawPath)
    {
        if (string.IsNullOrWhiteSpace(rawPath)) return null;
        string p = CookedDxilDisassembler.ToLongPath(rawPath);
        if (p.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase))
        {
            string bin = p[..^".ll".Length];
            if (File.Exists(bin)) return bin;
        }
        return File.Exists(p) ? p : null;
    }

    private static CookedMaterialShaderEntry? SelectCompanionMaskPixelShader(
        CookedMaterialSpec spec,
        string requestedVf)
    {
        var candidates = spec.Shaders
            .Where(s => string.Equals(s.Frequency, "SF_Pixel", StringComparison.OrdinalIgnoreCase)
                && string.Equals(s.VertexFactory, requestedVf, StringComparison.OrdinalIgnoreCase)
                && !s.ShaderType.StartsWith("TBasePassPS", StringComparison.OrdinalIgnoreCase)
                && !s.ShaderType.Contains("Distortion", StringComparison.OrdinalIgnoreCase)
                && CookedDxilDisassembler.PathExists(s.DxilLlPath))
            .ToList();
        if (candidates.Count == 0) return null;

        static int Rank(string shaderType)
        {
            if (shaderType.Contains("DepthOnly", StringComparison.OrdinalIgnoreCase)) return 0;
            if (shaderType.Contains("ShadowDepth", StringComparison.OrdinalIgnoreCase)) return 1;
            if (shaderType.Contains("HitProxy", StringComparison.OrdinalIgnoreCase)) return 2;
            return 3;
        }

        foreach (CookedMaterialShaderEntry cand in candidates.OrderBy(c => Rank(c.ShaderType)))
        {
            if (File.ReadAllText(CookedDxilDisassembler.EnsureDxilLlPath(cand.DxilLlPath)).Contains("@dx.op.discard", StringComparison.Ordinal))
                return cand;
        }
        return null;
    }

    private static Dictionary<string, bool> MergeStaticSwitches(IReadOnlyList<MaterialChainNode> chain, int startIndex)
    {
        var merged = new Dictionary<string, bool>(StringComparer.OrdinalIgnoreCase);
        for (int i = startIndex; i < chain.Count; i++)
        {
            foreach (var (name, val) in chain[i].LocalStaticSwitches)
                merged.TryAdd(name, val);
        }
        return merged;
    }

    private static bool IsRenderModeCompatibleWithChildren(
        IReadOnlyList<MaterialChainNode> chain,
        int candidateIndex,
        string effectiveBlend,
        string effectiveShading)
    {
        // Check if any node strictly below candidateIndex overrode BlendMode or ShadingModel differently from candidate's lineage.
        string? candidateBlend = null;
        string? candidateShading = null;
        for (int i = candidateIndex; i < chain.Count; i++)
        {
            candidateBlend ??= chain[i].LocalBlendOverride;
            candidateShading ??= chain[i].LocalShadingModelOverride;
        }
        MaterialChainNode root = chain[^1];
        candidateBlend ??= (root.Object.Properties.Value<string>("BlendMode") ?? "BLEND_Opaque").Split("::").Last();
        candidateShading ??= (root.Object.Properties.Value<string>("ShadingModel") ?? "MSM_DefaultLit").Split("::").Last();

        return string.Equals(candidateBlend, effectiveBlend, StringComparison.OrdinalIgnoreCase)
            && string.Equals(candidateShading, effectiveShading, StringComparison.OrdinalIgnoreCase);
    }

    private static bool DictionariesEqual(IReadOnlyDictionary<string, bool> a, IReadOnlyDictionary<string, bool> b)
    {
        if (a.Count != b.Count) return false;
        foreach (var (key, val) in a)
        {
            if (!b.TryGetValue(key, out bool other) || other != val)
                return false;
        }
        return true;
    }

    private static string FormatSwitches(IReadOnlyDictionary<string, bool> switches)
    {
        if (switches.Count == 0) return "{}";
        return "{" + string.Join(", ", switches.OrderBy(kv => kv.Key, StringComparer.OrdinalIgnoreCase)
            .Select(kv => $"{kv.Key}={kv.Value}")) + "}";
    }

    private static string? ExtractCachedCollectionPath(JToken? token)
    {
        if (token is null || token.Type == JTokenType.Null) return null;
        string? raw = token.Type == JTokenType.String
            ? token.Value<string>()
            : token["AssetPathName"]?.Value<string>()
              ?? token["ObjectPath"]?.Value<string>();
        if (string.IsNullOrWhiteSpace(raw) || string.Equals(raw, "None", StringComparison.OrdinalIgnoreCase))
            return null;
        string pkg = raw.Split('.')[0];
        string obj = pkg.Split('/').Last();
        if (string.IsNullOrWhiteSpace(pkg) || string.IsNullOrWhiteSpace(obj)) return null;
        return $"{pkg}.{obj}";
    }
}
