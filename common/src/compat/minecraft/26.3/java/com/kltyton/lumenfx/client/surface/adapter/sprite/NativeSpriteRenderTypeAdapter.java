package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.kltyton.lumenfx.client.surface.adapter.CustomGeometryMaterials;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderSetupSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderSetupTextureBindingAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderTypeSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderTypeFactoryInvoker;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import net.minecraft.resources.Identifier;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext.Draw;
import java.util.LinkedHashMap;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/** Creates per-sprite draw identities while preserving the vanilla atlas texture and sampler. */
public final class NativeSpriteRenderTypeAdapter {
    private static final int MAX_CACHED_TYPES = 2048;
    private static final AtomicInteger NEXT_VARIANT = new AtomicInteger(1);
    private static final Map<RenderType, Draw> BY_RENDER_TYPE = new WeakHashMap<>();
    private static final Map<Object, Draw> BY_PREPARED_TYPE = new WeakHashMap<>();
    private static final LinkedHashMap<SpriteRenderTypeKey, RenderType> CACHED_TYPES =
            new LinkedHashMap<>(256, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<SpriteRenderTypeKey, RenderType> eldest) {
                    return this.size() > MAX_CACHED_TYPES;
                }
            };

    private NativeSpriteRenderTypeAdapter() { }

    public static synchronized RenderType getOrCreate(int entityId, RenderType source, Draw draw) {
        SpriteRenderTypeKey key = new SpriteRenderTypeKey(entityId, source, draw.spriteId(), draw.atlasId());
        RenderType cached = CACHED_TYPES.get(key);
        if (cached != null) {
            return cached;
        }
        RenderType created = create(source, draw);
        CACHED_TYPES.put(key, created);
        return created;
    }

    /** Preserve custom sorting and every secondary binding, including the original UV transform. */
    public static RenderType withBaseTexture(RenderType source, Identifier texture) {
        RenderSetup state = ((RenderTypeSurfaceAccess) (Object) source).lumenfx$getState();
        RenderSetupSurfaceAccess access = (RenderSetupSurfaceAccess) (Object) state;
        var builder = copySetup(source, access, texture);
        builder.setTextureTransform(access.lumenfx$getTextureTransform());
        return RenderTypeFactoryInvoker.lumenfx$create("lumenfx_entity_" + NEXT_VARIANT.getAndIncrement(), builder.createRenderSetup());
    }

    private static RenderSetup.RenderSetupBuilder copySetup(RenderType source, RenderSetupSurfaceAccess access,
            @Nullable Identifier replacement) {
        RenderSetup.RenderSetupBuilder builder = RenderSetup.builder(access.lumenfx$getPipeline());
        if (access.lumenfx$getOitPipelineSet() != null) {
            builder.setOitPipelines(access.lumenfx$getOitPipelineSet());
        }
        for (var entry : access.lumenfx$getTextures().entrySet()) {
            RenderSetupTextureBindingAccess binding = (RenderSetupTextureBindingAccess)(Object)entry.getValue();
            @SuppressWarnings("unchecked") Supplier<@Nullable GpuSampler> sampler =
                    (Supplier<@Nullable GpuSampler>)binding.lumenfx$getSampler();
            Identifier location = replacement != null && "Sampler0".equals(entry.getKey())
                    ? replacement : binding.lumenfx$getLocation();
            builder.withTexture(entry.getKey(), location, sampler);
        }
        if (access.lumenfx$usesLightmap()) builder.useLightmap();
        if (access.lumenfx$usesOverlay()) builder.useOverlay();
        if (access.lumenfx$affectsCrumbling()) builder.affectsCrumbling();
        if (replacement == null ? access.lumenfx$sortOnUpload() : source.sortOnUpload()) builder.sortOnUpload();
        builder.setLayeringTransform(access.lumenfx$getLayeringTransform());
        String outlineTextureName = access.lumenfx$getOutlineTextureName();
        if (outlineTextureName == null) {
            builder.setOutline(access.lumenfx$getOutlineProperty());
        } else {
            builder.setOutline(access.lumenfx$getOutlineProperty(), outlineTextureName);
        }
        if (access.lumenfx$forcesSolidModelPhase()) builder.withForcedSolidModelPhase();
        return builder;
    }

    public static synchronized RenderType create(RenderType source, Draw draw) {
        RenderSetup state = ((RenderTypeSurfaceAccess)(Object)source).lumenfx$getState();
        RenderSetupSurfaceAccess access = (RenderSetupSurfaceAccess)(Object)state;
        var builder = copySetup(source, access, null);
        TextureTransform sourceTransform = access.lumenfx$getTextureTransform();
        int variant = NEXT_VARIANT.getAndIncrement();
        TextureTransform spriteTransform = new TextureTransform("lumenfx_sprite_" + variant, () -> {
            Matrix4f matrix = sourceTransform.createMatrix();
            // Vanilla UVs are transformed as vec4(u, v, 0, 1), and the shader samples xy.
            // Keep the source transform's sampled rows intact; only tag the unused z output
            // so PreparedRenderType equality cannot merge different entity/sprite draw scopes.
            matrix.m22(variant);
            return matrix;
        });
        builder.setTextureTransform(spriteTransform);
        RenderType result = RenderTypeFactoryInvoker.lumenfx$create("lumenfx_sprite_" + variant, builder.createRenderSetup());
        BY_RENDER_TYPE.put(result, draw);
        return result;
    }

    public static synchronized @Nullable Draw drawFor(RenderType renderType) {
        return BY_RENDER_TYPE.get(renderType);
    }

    public static synchronized void associate(Object preparedType, Draw draw) {
        BY_PREPARED_TYPE.put(preparedType, draw);
    }

    public static synchronized @Nullable Draw drawForPrepared(Object preparedType) {
        return BY_PREPARED_TYPE.get(preparedType);
    }

    public static synchronized void clearCache() {
        CustomGeometryMaterials.clear();
        CACHED_TYPES.clear();
        BY_RENDER_TYPE.clear();
        BY_PREPARED_TYPE.clear();
    }

    private record SpriteRenderTypeKey(int entityId, RenderType source, Identifier spriteId, Identifier atlasId) { }
}
