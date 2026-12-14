package com.kltyton.lumenfx.client.compat.sodium.mixin;

import com.kltyton.lumenfx.client.compat.sodium.SodiumVertexWriters;
import com.kltyton.lumenfx.client.render.motion.MotionIntrinsicTarget;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;

/** Preserves Sodium's fast intrinsic vertex-buffer writes across both 0.9.2 and 0.9.4+ ABIs on MC 26.2. */
@Mixin(targets = "com.kltyton.lumenfx.client.render.motion.MotionVertexConsumer", remap = false)
abstract class MotionVertexConsumerMixin implements VertexBufferWriter {
    @Override
    public boolean sodium$canUseIntrinsics() {
        return canUseIntrinsics();
    }

    public boolean canUseIntrinsics() {
        return SodiumVertexWriters.tryOf(((MotionIntrinsicTarget) this).lumenfx$delegate()) != null;
    }

    @Override
    public void sodium$push(MemoryStack stack, long ptr, int count, VertexFormat format) {
        push(stack, ptr, count, format);
    }

    public void push(MemoryStack stack, long ptr, int count, VertexFormat format) {
        var self = (MotionIntrinsicTarget) this;
        var writer = SodiumVertexWriters.of(self.lumenfx$delegate());
        var pos = format.getElement("Position");
        if (pos != null) {
            int offset = pos.offset();
            int stride = format.getVertexSize();
            for (int i = 0; i < count; i++) {
                long addr = ptr + (long) i * stride + offset;
                self.lumenfx$recordIntrinsicVertex(
                        MemoryUtil.memGetFloat(addr),
                        MemoryUtil.memGetFloat(addr + 4L),
                        MemoryUtil.memGetFloat(addr + 8L));
            }
        }
        SodiumVertexWriters.push(writer, stack, ptr, count, format);
    }
}
