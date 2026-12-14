package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.kltyton.lumenfx.client.surface.adapter.mixin.LegacyRenderTypeAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.LegacyRenderTypePropertiesAccess;
import com.kltyton.lumenfx.client.surface.LegacyEntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.mixin.LegacyVertexMultiConsumerDoubleAccess;
import com.kltyton.lumenfx.client.surface.adapter.mixin.LegacyVertexMultiConsumerMultipleAccess;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import com.kltyton.lumenfx.client.surface.adapter.deferred.DeferredModelMaterial;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.registries.BuiltInRegistries;

/** Splits shared atlas batches into equivalent render types with an entity/sprite draw identity. */
public final class LegacySpriteRenderTypeAdapter {
    private static final int MAX_TYPES = 2048;
    private static final Map<Key, RenderType> TYPES = new HashMap<>();
    private static final Map<RenderType, Draw> DRAWS = new WeakHashMap<>();

    public static synchronized RenderType route(Entity entity, RenderType source, TextureAtlasSprite sprite) {
        ResourceLocation spriteId = sprite.contents().name();
        ResourceLocation baseTexture = textureResource(spriteId);
        if (!isAtlas(sprite.atlasLocation()) || !LegacyEntitySurfaceCoordinator.observeSprite(entity.getId(),
                BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()), entity.getUUID(),
                EntitySurfaceRenderContext.currentPlayerName(),
                entity.distanceToSqr(Minecraft.getInstance().gameRenderer.getMainCamera().getPosition()),
                baseTexture)) {
            return source;
        }

        Draw draw = new Draw(entity.getId(), spriteId, baseTexture, sprite.getU0(), sprite.getV0(),
                sprite.getU1(), sprite.getV1());
        Key key = new Key(entity.getId(), source, spriteId, sprite.atlasLocation());
        RenderType cached = TYPES.get(key);
        if (cached != null) return cached;
        String name = "lumenfx_sprite_" + entity.getId() + "_" + Integer.toUnsignedString(spriteId.hashCode());
        RenderType created;
        if (source instanceof LegacyRenderTypeAccess access) {
            created = RenderType.create(name, source.format(), source.mode(),
                    source.bufferSize(), source.affectsCrumbling(),
                    ((LegacyRenderTypePropertiesAccess) source).lumenfx$sortOnUpload(), access.lumenfx$getCompositeState());
        } else {
            // A custom draw layer owns its blend and shader callbacks. Keep those on the original layer.
            var state = new RenderStateShard(name, () -> LegacySpriteSurfaceContext.push(draw), LegacySpriteSurfaceContext::pop) { };
            created = DeferredModelMaterial.withDrawState(name, source, state);
        }
        TYPES.put(key, created);
        DRAWS.put(created, draw);
        if (TYPES.size() > MAX_TYPES) {
            var iterator = TYPES.entrySet().iterator();
            Key eldest = iterator.next().getKey();
            TYPES.remove(eldest);
        }
        return created;
    }

    public static synchronized boolean isRouted(RenderType type) { return DRAWS.containsKey(type); }
    public static synchronized Draw drawFor(RenderType type) { return DRAWS.get(type); }

    public static VertexConsumer routeConsumer(VertexConsumer consumer,
            BakedQuad quad) {
        if (consumer instanceof SpriteRoutingVertexConsumer spriteConsumer) return spriteConsumer.forQuad(quad);
        if (consumer instanceof LegacyVertexMultiConsumerDoubleAccess access) {
            return VertexMultiConsumer.create(routeConsumer(access.lumenfx$first(), quad),
                    routeConsumer(access.lumenfx$second(), quad));
        }
        if (consumer instanceof LegacyVertexMultiConsumerMultipleAccess access) {
            VertexConsumer[] delegates = access.lumenfx$delegates();
            VertexConsumer[] routed = new VertexConsumer[delegates.length];
            for (int i = 0; i < delegates.length; i++) routed[i] = routeConsumer(delegates[i], quad);
            return VertexMultiConsumer.create(routed);
        }
        return consumer;
    }

    public record Draw(int entityId, ResourceLocation spriteId, ResourceLocation baseTextureId,
            float u0, float v0, float u1, float v1) { }
    private record Key(int entityId, RenderType source, ResourceLocation spriteId, ResourceLocation atlasId) { }

    private static boolean isAtlas(ResourceLocation atlas) {
        return atlas != null && atlas.getPath().startsWith("textures/atlas/");
    }

    private static ResourceLocation textureResource(ResourceLocation sprite) {
        String path = sprite.getPath();
        if (path.startsWith("textures/") && path.endsWith(".png")) return sprite;
        return Identifier.fromNamespaceAndPath(sprite.getNamespace(),
                "textures/" + path + (path.endsWith(".png") ? "" : ".png"));
    }
}
