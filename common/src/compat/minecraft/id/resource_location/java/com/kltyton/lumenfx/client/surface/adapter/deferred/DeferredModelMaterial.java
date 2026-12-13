package com.kltyton.lumenfx.client.surface.adapter.deferred;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry;
import com.kltyton.lumenfx.client.surface.adapter.mixin.LegacyRenderTypeAccess;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;
import net.irisshaders.batchedentityrendering.impl.WrappableRenderType;
import net.irisshaders.iris.layer.OuterWrappedRenderType;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/** Keeps the entity identity on draw layers that choose their texture during a deferred state callback. */
public final class DeferredModelMaterial {
    private static final Map<Entity, Layers> OWNERS = new WeakHashMap<>();

    private DeferredModelMaterial() { }

    public static RenderType route(Entity owner, RenderType type) {
        RenderType base = type;
        while (base instanceof WrappableRenderType wrapped) {
            if (base instanceof OwnedLayer) return type;
            RenderType next = wrapped.unwrap();
            if (next == base) break;
            base = next;
        }
        if (type.isOutline()) return type;
        if (!EntitySurfaceProfileRegistry.mayMatchEntityType(BuiltInRegistries.ENTITY_TYPE.getKey(owner.getType()),
                owner instanceof Player, owner.getUUID())) return type;
        if (base instanceof LegacyRenderTypeAccess access) {
            // A custom renderer may create a composite directly instead of using a vanilla texture factory.
            var diffuse = access.lumenfx$getCompositeState().textureState.cutoutTexture();
            if (diffuse.isEmpty()) return type;
            var texture = diffuse.get();
            if (EntitySurfaceCoordinator.resolveTextureForEntity(owner, texture).equals(texture)) return type;
        }
        Layers layers = OWNERS.get(owner);
        if (layers == null || layers.owner.get() != owner) {
            layers = new Layers(owner);
            OWNERS.put(owner, layers);
        }
        WeakReference<RenderType> entry = layers.byType.get(type);
        RenderType existing = entry == null ? null : entry.get();
        if (existing != null) return existing;
        RenderType owned = new OwnedLayer(type, layers.state);
        layers.byType.put(type, new WeakReference<>(owned));
        return owned;
    }

    /** Called only after an active Iris sprite profile has claimed a non-composite source layer. */
    public static RenderType withDrawState(String name, RenderType source, RenderStateShard state) {
        return new OuterWrappedRenderType(name, source, state);
    }

    private static final class Layers {
        final WeakReference<Entity> owner;
        final RenderStateShard state;
        final Map<RenderType, WeakReference<RenderType>> byType = new WeakHashMap<>();

        Layers(Entity entity) {
            owner = new WeakReference<>(entity);
            state = new RenderStateShard("lumenfx_deferred_material",
                    () -> DeferredTextureScope.push(owner.get()), DeferredTextureScope::pop) { };
        }
    }

    private static final class OwnedLayer extends OuterWrappedRenderType {
        OwnedLayer(RenderType source, RenderStateShard state) {
            super("lumenfx_deferred_material", source, state);
        }

        @Override
        public void setupRenderState() {
            int parent = DeferredTextureScope.depth();
            try {
                super.setupRenderState();
            } catch (RuntimeException | Error failure) {
                DeferredTextureScope.restore(parent);
                throw failure;
            }
        }

        @Override
        public void clearRenderState() {
            int parent = Math.max(0, DeferredTextureScope.depth() - 1);
            try {
                super.clearRenderState();
            } finally {
                DeferredTextureScope.restore(parent);
            }
        }
    }
}
