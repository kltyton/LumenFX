package com.kltyton.lumenfx.client.compat.sodium;

import com.kltyton.lumenfx.platform.LumenPlatform;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.util.VersionNumber;

/** Dispatches between Sodium 0.9.2 and 0.9.4+ writer ABIs on Minecraft 26.2. */
public final class SodiumVertexWriters {
    private static final boolean NAMESPACED_PUSH = usesNamespacedPush();

    private static boolean usesNamespacedPush() {
        String version = LumenPlatform.modVersion("sodium");
        if (version == null) return false;
        int suffix = version.indexOf('+');
        String release = suffix < 0 ? version : version.substring(0, suffix);
        return VersionNumber.parse(release).compareTo(VersionNumber.parse("0.9.4")) >= 0;
    }

    public static VertexBufferWriter tryOf(VertexConsumer consumer) {
        return VertexBufferWriter.tryOf(consumer);
    }

    public static VertexBufferWriter of(VertexConsumer consumer) {
        return VertexBufferWriter.of(consumer);
    }

    public static void push(VertexBufferWriter writer, MemoryStack stack, long address, int count, VertexFormat format) {
        if (NAMESPACED_PUSH) writer.sodium$push(stack, address, count, format);
        else LegacyVertexWriter.push(writer, stack, address, count, format);
    }
}
