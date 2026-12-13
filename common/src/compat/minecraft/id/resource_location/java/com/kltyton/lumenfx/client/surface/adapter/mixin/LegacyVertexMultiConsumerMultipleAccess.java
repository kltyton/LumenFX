package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.mojang.blaze3d.vertex.VertexMultiConsumer$Multiple")
public interface LegacyVertexMultiConsumerMultipleAccess {
    @Accessor("delegates") VertexConsumer[] lumenfx$delegates();
}
