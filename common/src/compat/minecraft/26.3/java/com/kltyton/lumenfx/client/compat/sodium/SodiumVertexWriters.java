package com.kltyton.lumenfx.client.compat.sodium;

import com.kltyton.lumenfx.platform.LumenPlatform;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.util.VersionNumber;

/** Selects the installed Sodium writer ABI once, preserving bulk buffer writes on 0.9.2 and 0.9.3+. */
public final class SodiumVertexWriters {
    private static final boolean NAMESPACED = usesNamespacedWriter();

    private static boolean usesNamespacedWriter() {
        String version = LumenPlatform.modVersion("sodium");
        if (version == null) return false;
        int suffix = version.indexOf('+');
        String release = suffix < 0 ? version : version.substring(0, suffix);
        return VersionNumber.parse(release).compareTo(VersionNumber.parse("0.9.3")) >= 0;
    }

    public static VertexBufferWriter tryOf(VertexConsumer consumer) {
        return NAMESPACED ? VertexBufferWriter.sodium$tryOf(consumer) : LegacyVertexWriter.tryOf(consumer);
    }

    public static VertexBufferWriter of(VertexConsumer consumer) {
        return NAMESPACED ? VertexBufferWriter.sodium$of(consumer) : LegacyVertexWriter.of(consumer);
    }

    public static void push(VertexBufferWriter writer, MemoryStack stack, long address, int count, VertexFormat format) {
        if (NAMESPACED) writer.sodium$push(stack, address, count, format);
        else LegacyVertexWriter.push(writer, stack, address, count, format);
    }
}
