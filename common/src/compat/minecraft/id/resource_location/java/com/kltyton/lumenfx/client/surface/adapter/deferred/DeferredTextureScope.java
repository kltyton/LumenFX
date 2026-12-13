package com.kltyton.lumenfx.client.surface.adapter.deferred;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import java.util.Arrays;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/** Render-thread scope. The original layer still selects its own texture, shader and blend state. */
public final class DeferredTextureScope {
    private static Entity[] owners = new Entity[4];
    private static int depth;

    private DeferredTextureScope() { }

    static void push(@Nullable Entity owner) {
        if (depth == owners.length) owners = Arrays.copyOf(owners, depth * 2);
        owners[depth++] = owner;
    }

    static int depth() { return depth; }

    static void restore(int previousDepth) {
        while (depth > previousDepth) pop();
    }

    static void pop() {
        if (depth > 0) owners[--depth] = null;
    }

    public static ResourceLocation diffuse(int sampler, ResourceLocation original) {
        if (sampler != 0 || depth == 0) return original;
        Entity owner = owners[depth - 1];
        return owner == null || owner.isRemoved() ? original : EntitySurfaceCoordinator.resolveTextureForEntity(owner, original);
    }
}
