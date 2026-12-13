package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.EntityRenderStateSurfaceAccess;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Stores the originating entity's numeric id and optional player name on {@link EntityRenderState}
 * so the dynamic PBR surface coordinator can isolate per-instance dry/wet states across entities
 * sharing the same base texture.
 */
@Mixin(EntityRenderState.class)
abstract class EntityRenderStateSurfaceMixin implements EntityRenderStateSurfaceAccess {
    @Unique
    private int lumenfx$surfaceEntityId = -1;

    @Unique
    private @Nullable String lumenfx$surfacePlayerName;

    @Unique
    private @Nullable UUID lumenfx$surfaceUuid;

    @Override
    public @Nullable UUID lumenfx$getSurfaceUuid() { return lumenfx$surfaceUuid; }

    @Override
    public void lumenfx$setSurfaceUuid(@Nullable UUID uuid) { lumenfx$surfaceUuid = uuid; }

    @Override
    public int lumenfx$getSurfaceEntityId() {
        return this.lumenfx$surfaceEntityId;
    }

    @Override
    public void lumenfx$setSurfaceEntityId(int entityId) {
        this.lumenfx$surfaceEntityId = entityId;
    }

    @Override
    public @Nullable String lumenfx$getSurfacePlayerName() {
        return this.lumenfx$surfacePlayerName;
    }

    @Override
    public void lumenfx$setSurfacePlayerName(@Nullable String playerName) {
        this.lumenfx$surfacePlayerName = playerName;
    }
}
