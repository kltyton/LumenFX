package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Applies the local player's pooled dynamic PBR surface slot to first-person arm/sleeve rendering
 * via the loader-agnostic vanilla {@code AvatarRenderer#renderHand} method.
 */
@Mixin(AvatarRenderer.class)
abstract class AvatarRendererSurfaceMixin {
    @ModifyVariable(
            method = "renderHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Lnet/minecraft/client/model/geom/ModelPart;Z)V",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private Identifier lumenfx$redirectFirstPersonHandSkin(Identifier skinTexture) {
        if (!EntitySurfaceCoordinator.isEnabled()) {
            return skinTexture;
        }
        Minecraft mc = Minecraft.getInstance();
        Entity player = mc != null ? mc.player : null;
        return player != null ? EntitySurfaceCoordinator.resolvePlayerHandTexture(player, skinTexture) : skinTexture;
    }
}
