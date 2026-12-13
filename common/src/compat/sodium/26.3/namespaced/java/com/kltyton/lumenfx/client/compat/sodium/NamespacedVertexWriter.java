package com.kltyton.lumenfx.client.compat.sodium;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;

/** Direct calls to the public Sodium 0.9.3+ writer API on Minecraft 26.3. */
public final class NamespacedVertexWriter {
    private NamespacedVertexWriter() { }

    public static VertexBufferWriter tryOf(VertexConsumer consumer) {
        return VertexBufferWriter.sodium$tryOf(consumer);
    }

    public static VertexBufferWriter of(VertexConsumer consumer) {
        return VertexBufferWriter.sodium$of(consumer);
    }

    public static void push(VertexBufferWriter writer, MemoryStack stack, long address, int count, VertexFormat format) {
        writer.sodium$push(stack, address, count, format);
    }
}
