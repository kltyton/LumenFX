package com.kltyton.lumenfx.loader.fabric.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fabric's level events run inside world rendering. Prepare queued maps before Iris starts its world passes. */
@Mixin(GameRenderer.class)
abstract class SurfaceFrameMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void lumenfx$prepareEntitySurfaceMaps(CallbackInfo ci) {
        EntitySurfaceCoordinator.onFrameStart();
    }
}
