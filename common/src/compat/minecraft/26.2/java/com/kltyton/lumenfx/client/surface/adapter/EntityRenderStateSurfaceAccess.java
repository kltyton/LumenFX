package com.kltyton.lumenfx.client.surface.adapter;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Duck interface implemented on {@code EntityRenderState} to carry per-entity identity into
 * {@code LivingEntityRenderer.getRenderType} without allocating extra maps per frame.
 */
public interface EntityRenderStateSurfaceAccess {
    int lumenfx$getSurfaceEntityId();

    void lumenfx$setSurfaceEntityId(int entityId);

    @Nullable UUID lumenfx$getSurfaceUuid();

    void lumenfx$setSurfaceUuid(@Nullable UUID uuid);

    @Nullable String lumenfx$getSurfacePlayerName();

    void lumenfx$setSurfacePlayerName(@Nullable String playerName);
}
