package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.client.surface.adapter.EntityRenderStateSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry.ResolvedProfile;
import net.minecraft.world.entity.Entity;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.jspecify.annotations.Nullable;

/** Render-state entry points for Minecraft 26.1.2; entity lifecycle work stays in the shared coordinator. */
public final class EntitySurfaceCoordinator extends LegacyEntitySurfaceCoordinator {
    private EntitySurfaceCoordinator() { }

    public static Identifier resolveEntityTexture(EntityRenderState state, int entityId,
            @Nullable String playerName, Identifier originalTexture) {
        if (state == null || entityId < 0) return originalTexture;
        Identifier typeId = state.entityType == null ? null : BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType);
        return resolveForEntity(entityId, typeId, ((EntityRenderStateSurfaceAccess) state).lumenfx$getSurfaceUuid(),
                playerName, originalTexture, state.distanceToCameraSq, null);
    }

    private static @Nullable ResolvedProfile resolveSpriteProfile(EntityRenderState state, int entityId,
            @Nullable String playerName, Identifier baseTexture) {
        if (state == null || entityId < 0 || baseTexture == null) return null;
        Identifier typeId = state.entityType == null ? null : BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType);
        return EntitySurfaceProfileRegistry.resolve(typeId, baseTexture, playerName,
                ((EntityRenderStateSurfaceAccess) state).lumenfx$getSurfaceUuid());
    }

    public static boolean observeSprite(EntityRenderState state, int entityId,
            @Nullable String playerName, Identifier baseTexture) {
        if (resolveSpriteProfile(state, entityId, playerName, baseTexture) == null) return false;
        Identifier typeId = state.entityType == null ? null : BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType);
        return LegacyEntitySurfaceCoordinator.observeSprite(entityId, typeId,
                ((EntityRenderStateSurfaceAccess) state).lumenfx$getSurfaceUuid(), playerName,
                state.distanceToCameraSq, baseTexture);
    }

    public static Identifier resolveActiveContextTexture(Identifier originalTexture) {
        EntityRenderState state = EntitySurfaceRenderContext.currentState();
        if (state == null || EntitySurfaceRenderContext.currentEntityId() < 0) return originalTexture;
        return resolveEntityTexture(state, EntitySurfaceRenderContext.currentEntityId(),
                EntitySurfaceRenderContext.currentPlayerName(), originalTexture);
    }

    public static Identifier resolvePlayerHandTexture(Entity avatar, Identifier originalSkinTexture) {
        if (avatar == null || !isEnabled()) return originalSkinTexture;
        return resolveTextureForEntity(avatar, originalSkinTexture);
    }
}
