package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteRenderTypeAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Clears entity-keyed RenderTypes when the owning client level is replaced or removed. */
@Mixin(Minecraft.class)
abstract class MinecraftSpriteLifecycleMixin {
    @Shadow @Nullable public ClientLevel level;

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void lumenfx$clearSpriteTypesOnLevelChange(@Nullable ClientLevel nextLevel, CallbackInfo ci) {
        if (this.level != nextLevel) {
            NativeSpriteRenderTypeAdapter.clearCache();
        }
    }

    @Inject(method = "clearClientLevel", at = @At("HEAD"))
    private void lumenfx$clearSpriteTypesOnDisconnect(CallbackInfo ci) {
        NativeSpriteRenderTypeAdapter.clearCache();
    }
}
