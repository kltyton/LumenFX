package com.kltyton.lumenfx.client.surface.adapter;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderSetupSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderSetupTextureBindingAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderTypeSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteRenderTypeAdapter;
import java.util.LinkedHashMap;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

/** Render-thread variants for cached entity pipelines. Never change the shared source type. */
public final class CustomGeometryMaterials {
    private static final int CAPACITY = 512;
    private static final LinkedHashMap<Variant, RenderType> VARIANTS = new LinkedHashMap<>(64, 0.75F, true);

    private CustomGeometryMaterials() { }

    public static RenderType resolve(RenderType source) {
        if (!EntitySurfaceRenderContext.hasActiveEntity() || source == null || source.isOutline()
                || !EntitySurfaceCoordinator.isEnabled()) return source;
        var setup = ((RenderTypeSurfaceAccess) (Object) source).lumenfx$getState();
        var textures = ((RenderSetupSurfaceAccess) (Object) setup).lumenfx$getTextures();
        if (!(textures.get("Sampler0") instanceof RenderSetupTextureBindingAccess binding)) return source;
        Identifier original = binding.lumenfx$getLocation();
        if (original == null || original.getPath().startsWith("textures/atlas/")) return source;
        String pipeline = source.pipeline().getLocation().getPath();
        if (isLightLayer(pipeline) || isLightLayer(original.getPath()) || pipeline.contains("shadow")
                || pipeline.contains("glint") || pipeline.endsWith("/eyes")) return source;

        Identifier slot = EntitySurfaceCoordinator.resolveActiveContextTexture(original);
        if (original.equals(slot)) return source;
        Variant key = new Variant(source, slot);
        RenderType variant = VARIANTS.get(key);
        if (variant == null) {
            variant = NativeSpriteRenderTypeAdapter.withBaseTexture(source, slot);
            VARIANTS.put(key, variant);
            if (VARIANTS.size() > CAPACITY) VARIANTS.pollFirstEntry();
        }
        return variant;
    }

    private static boolean isLightLayer(String path) {
        return path.contains("emissive") || path.contains("glow");
    }

    public static void clear() {
        VARIANTS.clear();
    }

    private record Variant(RenderType source, Identifier slot) { }
}
