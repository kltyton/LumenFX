package com.kltyton.lumenfx.host;

import net.minecraft.resources.ResourceLocation;

/** Java 17 helper supplying MC 1.21+ ResourceLocation static factories on MC 1.20.1. */
public final class LumenIdCompat {
    private LumenIdCompat() { }

    public static ResourceLocation fromNamespaceAndPath(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }

    public static ResourceLocation parse(String raw) {
        return new ResourceLocation(raw);
    }

    public static ResourceLocation withDefaultNamespace(String path) {
        return new ResourceLocation("minecraft", path);
    }
}
