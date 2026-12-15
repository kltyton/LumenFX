package com.kltyton.lumenfx.client.playback.mixin;

import com.kltyton.lumenfx.effect.simulation.world.LumenWorldBlockCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Notifies LumenFX's static block geometry cache whenever client block states mutate. */
@Mixin(ClientLevel.class)
abstract class ClientWorldBlockCacheMixin {
    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void lumenfx$invalidateCachedBlockCluster(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        LumenWorldBlockCache.invalidateBlock((ClientLevel) (Object) this, pos.getX(), pos.getY(), pos.getZ());
    }
}
