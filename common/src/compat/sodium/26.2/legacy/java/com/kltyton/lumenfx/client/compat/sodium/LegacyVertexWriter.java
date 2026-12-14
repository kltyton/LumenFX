package com.kltyton.lumenfx.client.compat.sodium;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;

/** Calls the pre-0.9.4 Sodium VertexBufferWriter push method on Minecraft 26.2. */
public final class LegacyVertexWriter {
    public static void push(VertexBufferWriter writer, MemoryStack stack, long address, int count, VertexFormat format) {
        writer.push(stack, address, count, format);
    }
}
