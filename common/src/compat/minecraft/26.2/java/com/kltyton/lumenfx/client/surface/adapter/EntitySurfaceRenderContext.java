package com.kltyton.lumenfx.client.surface.adapter;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.jspecify.annotations.Nullable;

/**
 * Lightweight render-thread stack tracking the currently submitting entity inside
 * {@code EntityRenderDispatcher#submit}. Enables zero-dependency compatibility with custom entity
 * and player model renderers (such as YSM, OpenYSM, GeckoLib, and SimpleBedrockModel) that submit
 * standard {@code RenderTypes} outside vanilla {@code LivingEntityRenderer#getRenderType}.
 */
public final class EntitySurfaceRenderContext {
    private static final int MAX_DEPTH = 16;

    private static final EntityRenderState[] STATES = new EntityRenderState[MAX_DEPTH];
    private static final int[] ENTITY_IDS = new int[MAX_DEPTH];
    private static final String[] PLAYER_NAMES = new String[MAX_DEPTH];
    private static int depth = 0;

    private EntitySurfaceRenderContext() { }

    public static void push(EntityRenderState state, int entityId, @Nullable String playerName) {
        if (depth < MAX_DEPTH) {
            STATES[depth] = state;
            ENTITY_IDS[depth] = entityId;
            PLAYER_NAMES[depth] = playerName;
        }
        depth++;
    }

    public static void pop() {
        if (depth <= 0) {
            return;
        }
        depth--;
        if (depth < MAX_DEPTH) {
            STATES[depth] = null;
            ENTITY_IDS[depth] = -1;
            PLAYER_NAMES[depth] = null;
        }
    }

    public static boolean hasActiveEntity() {
        return depth > 0 && depth <= MAX_DEPTH && STATES[depth - 1] != null && ENTITY_IDS[depth - 1] >= 0;
    }

    public static @Nullable EntityRenderState currentState() {
        return (depth > 0 && depth <= MAX_DEPTH) ? STATES[depth - 1] : null;
    }

    public static int currentEntityId() {
        return (depth > 0 && depth <= MAX_DEPTH) ? ENTITY_IDS[depth - 1] : -1;
    }

    public static @Nullable String currentPlayerName() {
        return (depth > 0 && depth <= MAX_DEPTH) ? PLAYER_NAMES[depth - 1] : null;
    }
}
