package com.kltyton.lumenfx.client.compat.sodium;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;

/** Calls the pre-0.9.3 Sodium VertexBufferWriter API on Minecraft 26.3. */
public final class LegacyVertexWriter {
    public static VertexBufferWriter tryOf(VertexConsumer consumer) {
        return VertexBufferWriter.tryOf(consumer);
    }

    public static VertexBufferWriter of(VertexConsumer consumer) {
        return VertexBufferWriter.of(consumer);
    }

    public static void push(VertexBufferWriter writer, MemoryStack stack, long address, int count, VertexFormat format) {
        writer.push(stack, address, count, format);
    }
}
