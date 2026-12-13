package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Intercepts textured entity and item {@link RenderTypes} lookups while an entity is actively
 * submitting inside {@code EntityRenderDispatcher#submit}. Shared atlas identifiers remain
 * untouched until the queued draw exposes sprite-local UV/material data; direct texture IDs use
 * entity-owned surface slots.
 *
 * <p>This provides zero-dependency compatibility with YSM, OpenYSM ({@code CustomEntityTranslucentRenderType}),
 * GeckoLib ({@code GeoEntityRenderer}), SimpleBedrockModel, and custom player/entity renderers while
 * leaving {@code entityTranslucentEmissive} untouched so glow layers (e.g. {@code ysmGlow_*}) remain pure.</p>
 */
@Mixin(RenderTypes.class)
abstract class RenderTypesSurfaceMixin {
    @ModifyVariable(
            method = {
                    "armorCutoutNoCull(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "armorTranslucent(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entitySolid(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entitySolidZOffsetForward(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityCutoutCull(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityCutout(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityCutout(Lnet/minecraft/resources/Identifier;Z)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityCutoutZOffset(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityCutoutZOffset(Lnet/minecraft/resources/Identifier;Z)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityCutoutDissolve(Lnet/minecraft/resources/Identifier;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityTranslucentCullItemTarget(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "itemCutout(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "itemTranslucent(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityTranslucent(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                    "entityTranslucent(Lnet/minecraft/resources/Identifier;Z)Lnet/minecraft/client/renderer/rendertype/RenderType;"
            },
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private static Identifier lumenfx$redirectActiveEntityRenderTypeTexture(Identifier texture) {
        if (texture == null || !EntitySurfaceRenderContext.hasActiveEntity() || !EntitySurfaceCoordinator.isEnabled()) {
            return texture;
        }
        return EntitySurfaceCoordinator.resolveActiveContextTexture(texture);
    }
}
