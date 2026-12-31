package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.SodiumTerrainMaterial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Bind once per terrain pass, after Sodium selects its program and before it releases it. */
@Pseudo
@Mixin(targets = {
        "net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer",
        "me.jellysquid.mods.sodium.client.render.chunk.ShaderChunkRenderer"
}, remap = false)
abstract class SodiumTerrainPassMixin {
    @Unique private final SodiumTerrainMaterial lumenfx$terrain = new SodiumTerrainMaterial();

    @Inject(method = "begin", at = @At("RETURN"), require = 0)
    private void lumenfx$begin(CallbackInfo ci) {
        lumenfx$terrain.bind();
    }

    @Inject(method = "end", at = @At("HEAD"), require = 0)
    private void lumenfx$end(CallbackInfo ci) {
        lumenfx$terrain.restore();
    }
}
