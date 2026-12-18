package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.kltyton.lumenfx.client.surface.adapter.sprite.SpriteDrawAccess;
import com.kltyton.lumenfx.client.surface.adapter.sprite.SpriteDrawAccess.Binding;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Restores per-sprite entity identity only while deferred atlas geometry is actually drawn. */
@Mixin(PreparedRenderType.class)
abstract class PreparedSpriteDrawContextMixin implements SpriteDrawAccess {
    @Unique
    private volatile @Nullable Binding lumenfx$spriteBinding;

    @Override
    public void lumenfx$bindSprite(Binding binding) {
        lumenfx$spriteBinding = binding;
    }

    @WrapMethod(method = "draw(Lnet/minecraft/client/renderer/StagedVertexBuffer$ExecuteInfo;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;)V")
    private void lumenfx$withSpriteDrawContext(StagedVertexBuffer.ExecuteInfo info, RenderPass renderPass,
            RenderPipeline pipeline, Operation<Void> original) {
        Binding binding = lumenfx$spriteBinding;
        NativeSpriteSurfaceContext.Draw draw = binding == null ? null : binding.current();
        if (draw == null) {
            original.call(info, renderPass, pipeline);
            return;
        }
        NativeSpriteSurfaceContext.push(draw);
        try {
            original.call(info, renderPass, pipeline);
        } finally {
            NativeSpriteSurfaceContext.pop();
        }
    }
}
