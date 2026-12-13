package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteRenderTypeAdapter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Releases cached atlas variants when their resource generation or owning client level changes. */
@Mixin(TextureManager.class)
abstract class NativeSpriteResourceLifecycleMixin {
    @Inject(method = "reload", at = @At("HEAD"))
    private void lumenfx$clearSpriteTypesOnReload(
            PreparableReloadListener.SharedState sharedState,
            Executor backgroundExecutor,
            PreparableReloadListener.PreparationBarrier barrier,
            Executor gameExecutor,
            CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        NativeSpriteRenderTypeAdapter.clearCache();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void lumenfx$clearSpriteTypesOnTextureManagerClose(CallbackInfo ci) {
        NativeSpriteRenderTypeAdapter.clearCache();
    }
}
