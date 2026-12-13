package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSubmitAccess;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BlockModelFeatureRenderer.Submit.class)
abstract class BlockModelSpriteSubmitAccessMixin implements NativeSpriteSubmitAccess {
    @Unique private NativeSpriteSurfaceContext.SubmitSnapshot lumenfx$spriteSnapshot;
    @Override public NativeSpriteSurfaceContext.SubmitSnapshot lumenfx$nativeSpriteSnapshot() { return lumenfx$spriteSnapshot; }
    @Override public void lumenfx$setNativeSpriteSnapshot(NativeSpriteSurfaceContext.SubmitSnapshot snapshot) { lumenfx$spriteSnapshot = snapshot; }
}
