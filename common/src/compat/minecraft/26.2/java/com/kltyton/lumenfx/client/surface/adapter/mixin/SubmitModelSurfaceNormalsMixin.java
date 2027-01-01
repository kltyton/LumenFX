package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.compat.interop.ModelTextures;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderSetupSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderSetupTextureBindingAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.sprite.RenderTypeSurfaceAccess;
import com.kltyton.lumenfx.client.surface.merge.NativeModelSurfaceNormals;
import java.util.Map;
import java.util.Locale;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import com.mojang.blaze3d.vertex.PoseStack;

/** Collects eligible standard model submissions before their deferred feature nodes are queued. */
@Mixin(SubmitNodeCollection.class)
abstract class SubmitModelSurfaceNormalsMixin {
    @Inject(
            method = "submitModel(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IIILnet/minecraft/client/renderer/texture/TextureAtlasSprite;ILnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
            at = @At("HEAD"))
    private <S> void lumenfx$observeModelSurface(
            Model<? super S> model,
            S renderState,
            PoseStack pose,
            RenderType renderType,
            int light,
            int overlay,
            int outlineColor,
            TextureAtlasSprite sprite,
            int outlineColor2,
            ModelFeatureRenderer.CrumblingOverlay crumbling,
            CallbackInfo ci) {
        if (!EntitySurfaceRenderContext.hasActiveEntity() || model == null) {
            return;
        }
        int entityId = EntitySurfaceRenderContext.currentEntityId();
        if (entityId < 0 || renderType == null || renderType.isOutline()) {
            return;
        }
        RenderSetup setup = ((RenderTypeSurfaceAccess)(Object)renderType).lumenfx$getState();
        Map<String, Object> bindings = ((RenderSetupSurfaceAccess)(Object)setup).lumenfx$getTextures();
        Object sampler0 = bindings.get("Sampler0");
        if (!(sampler0 instanceof RenderSetupTextureBindingAccess binding)) {
            return;
        }
        Identifier drawTexture = binding.lumenfx$getLocation();
        if (isEmissive(renderType, drawTexture)) {
            return;
        }
        Identifier override = ModelTextures.override(model.root());
        Identifier base = EntitySurfaceCoordinator.universalModelBase(entityId, override == null ? drawTexture : override);
        if (base != null) {
            NativeModelSurfaceNormals.observe(entityId, base, model);
        }
    }

    private static boolean isEmissive(RenderType renderType, Identifier drawTexture) {
        String pipeline = renderType.pipeline().getLocation().getPath().toLowerCase(Locale.ROOT);
        String texture = drawTexture.getPath().toLowerCase(Locale.ROOT);
        return pipeline.contains("emissive") || pipeline.contains("glow")
                || texture.contains("emissive") || texture.contains("glow");
    }
}
