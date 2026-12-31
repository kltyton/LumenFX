package com.kltyton.lumenfx.client.resource.texture.mixin;

import com.kltyton.lumenfx.client.resource.texture.VanillaImageDecode;
import com.kltyton.lumenfx.client.resource.texture.VanillaTextureWarmup;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Public texture APIs do not expose the backing reload generation. Never reuse a previous pack stack. */
@Mixin(TextureManager.class)
abstract class TextureDecodeLifecycleMixin implements VanillaTextureWarmup.Host {
    @Unique private volatile @Nullable ResourceManager lumenfx$imageGeneration;

    @Inject(method = "reload", at = @At("HEAD"))
    private void lumenfx$beginImageGeneration(PreparableReloadListener.SharedState state, Executor background,
            PreparableReloadListener.PreparationBarrier barrier, Executor render,
            CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        lumenfx$imageGeneration = state.resourceManager();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void lumenfx$endImageGeneration(CallbackInfo callback) {
        lumenfx$imageGeneration = null;
    }

    @Override public @Nullable VanillaTextureWarmup lumenfx$beginImageDecode(ResourceManager generation, Executor worker) {
        if (generation != lumenfx$imageGeneration) return null;
        return new VanillaImageDecode((TextureManager)(Object)this, generation, worker,
                () -> generation == lumenfx$imageGeneration);
    }
}
