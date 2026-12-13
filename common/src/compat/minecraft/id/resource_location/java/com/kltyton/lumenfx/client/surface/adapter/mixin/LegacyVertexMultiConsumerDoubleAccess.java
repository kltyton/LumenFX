package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.mojang.blaze3d.vertex.VertexMultiConsumer$Double")
public interface LegacyVertexMultiConsumerDoubleAccess {
    @Accessor("first") VertexConsumer lumenfx$first();
    @Accessor("second") VertexConsumer lumenfx$second();
}
