package com.kltyton.lumenfx.client.surface.adapter.sprite;

import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.resources.Identifier;

/** Maps atlas sprite names to resource paths. The lookup retains identifiers, never atlas contents. */
public final class SurfaceSpriteTextures {
    private static final int CAPACITY = 256;
    private static final AtomicReferenceArray<Entry> PATHS = new AtomicReferenceArray<>(CAPACITY);

    private SurfaceSpriteTextures() { }

    public static Identifier resource(Identifier sprite) {
        int hash = sprite.hashCode();
        int index = (hash ^ (hash >>> 16)) & (CAPACITY - 1);
        Entry cached = PATHS.get(index);
        if (cached != null && cached.sprite.equals(sprite)) return cached.resource;
        String path = sprite.getPath();
        boolean hasExtension = path.endsWith(".png");
        Identifier resource = hasExtension && path.startsWith("textures/") ? sprite
                : Identifier.fromNamespaceAndPath(sprite.getNamespace(), "textures/" + path + (hasExtension ? "" : ".png"));
        PATHS.set(index, new Entry(sprite, resource));
        return resource;
    }

    private record Entry(Identifier sprite, Identifier resource) { }
}
