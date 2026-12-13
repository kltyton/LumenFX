package com.kltyton.lumenfx.client.surface.adapter;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/** Render-thread identity scope for legacy entity renderers that receive live entities. */
public final class EntitySurfaceRenderContext {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();

    private EntitySurfaceRenderContext() { }

    public static void push(Entity entity) {
        CURRENT.set(new Scope(entity, CURRENT.get()));
    }

    public static void pop() {
        Scope current = CURRENT.get();
        if (current == null || current.previous == null) CURRENT.remove();
        else CURRENT.set(current.previous);
    }

    public static boolean hasActiveEntity() { return CURRENT.get() != null; }

    public static @Nullable Entity currentEntity() {
        Scope scope = CURRENT.get();
        return scope == null ? null : scope.entity;
    }

    public static int currentEntityId() {
        Entity entity = currentEntity();
        return entity == null ? -1 : entity.getId();
    }

    public static @Nullable String currentPlayerName() {
        Entity entity = currentEntity();
        return entity instanceof Player player ? player.getGameProfile().getName() : null;
    }

    private static final class Scope {
        final Entity entity;
        final @Nullable Scope previous;

        Scope(Entity entity, @Nullable Scope previous) {
            this.entity = entity;
            this.previous = previous;
        }
    }
}
