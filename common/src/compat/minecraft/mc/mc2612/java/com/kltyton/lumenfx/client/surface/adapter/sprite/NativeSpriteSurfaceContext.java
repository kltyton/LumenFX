package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Carries entity and sprite identity across Minecraft's deferred feature submit queue. */
public final class NativeSpriteSurfaceContext {
    private static final ThreadLocal<ArrayDeque<Draw>> CURRENT = new ThreadLocal<>();

    private NativeSpriteSurfaceContext() { }

    public static @Nullable Draw currentDraw() {
        ArrayDeque<Draw> stack = CURRENT.get();
        return stack == null ? null : stack.peek();
    }

    static @Nullable Draw forSubmit(Object submit, TextureAtlasSprite sprite) {
        if (!(submit instanceof NativeSpriteSubmitAccess access)) {
            return null;
        }
        SubmitSnapshot snapshot = access.lumenfx$nativeSpriteSnapshot();
        return snapshot != null ? snapshot.draw(sprite) : null;
    }

    public static RenderType renderTypeFor(Object submit, RenderType original, TextureAtlasSprite sprite) {
        if (!(submit instanceof NativeSpriteSubmitAccess access)) {
            return original;
        }
        SubmitSnapshot snapshot = access.lumenfx$nativeSpriteSnapshot();
        if (snapshot == null) {
            return original;
        }
        return snapshot.renderTypeFor(original, sprite);
    }

    public static void captureSubmit(Object submit) {
        if (submit instanceof NativeSpriteSubmitAccess access && EntitySurfaceRenderContext.hasActiveEntity()) {
            EntityRenderState state = EntitySurfaceRenderContext.currentState();
            int entityId = EntitySurfaceRenderContext.currentEntityId();
            if (state != null && entityId >= 0) {
                access.lumenfx$setNativeSpriteSnapshot(new SubmitSnapshot(
                        state, entityId, EntitySurfaceRenderContext.currentPlayerName()));
            }
        }
    }

    public static void push(Draw draw) {
        ArrayDeque<Draw> stack = CURRENT.get();
        if (stack == null) { stack = new ArrayDeque<>(); CURRENT.set(stack); }
        stack.push(draw);
    }

    public static void pop() {
        ArrayDeque<Draw> stack = CURRENT.get();
        if (stack == null) return;
        if (!stack.isEmpty()) stack.pop();
        if (stack.isEmpty()) CURRENT.remove();
    }

    public record Draw(
            int entityId,
            @Nullable String playerName,
            Identifier spriteId,
            Identifier baseTextureId,
            Identifier atlasId,
            float u0,
            float v0,
            float u1,
            float v1,
            int width,
            int height) { }

    public static final class SubmitSnapshot {
        private final EntityRenderState state;
        private final int entityId;
        private final @Nullable String playerName;
        private @Nullable Map<VariantKey, RenderType> renderTypes;
        private @Nullable TextureAtlasSprite lastDrawSprite;
        private @Nullable Draw lastDraw;
        private @Nullable TextureAtlasSprite lastRoutedSprite;
        private @Nullable RenderType lastSource;
        private @Nullable RenderType lastResult;

        private SubmitSnapshot(EntityRenderState state, int entityId, @Nullable String playerName) {
            this.state = state;
            this.entityId = entityId;
            this.playerName = playerName;
        }

        Draw draw(TextureAtlasSprite sprite) {
            if (sprite == lastDrawSprite && lastDraw != null) return lastDraw;
            Identifier id = sprite.contents().name();
            Draw draw = new Draw(entityId, playerName, id, SurfaceSpriteTextures.resource(id), sprite.atlasLocation(),
                    sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1(),
                    sprite.contents().width(), sprite.contents().height());
            lastDrawSprite = sprite;
            lastDraw = draw;
            return draw;
        }

        RenderType renderTypeFor(RenderType original, TextureAtlasSprite sprite) {
            if (original == lastSource && sprite == lastRoutedSprite && lastResult != null) return lastResult;
            if (!sprite.atlasLocation().getPath().startsWith("textures/atlas/")) return original;

            RenderType result;
            if (lastResult == null) {
                result = resolveType(original, sprite);
            } else {
                if (renderTypes == null) {
                    renderTypes = new HashMap<>();
                    renderTypes.put(new VariantKey(lastSource, lastRoutedSprite), lastResult);
                }
                VariantKey key = new VariantKey(original, sprite);
                result = renderTypes.get(key);
                if (result == null) {
                    result = resolveType(original, sprite);
                    renderTypes.put(key, result);
                }
            }
            lastSource = original;
            lastRoutedSprite = sprite;
            lastResult = result;
            return result;
        }

        private RenderType resolveType(RenderType original, TextureAtlasSprite sprite) {
            Draw draw = draw(sprite);
            return EntitySurfaceCoordinator.observeSprite(state, entityId, playerName, draw.baseTextureId())
                    ? NativeSpriteRenderTypeAdapter.getOrCreate(entityId, original, draw) : original;
        }
    }

    private record VariantKey(RenderType original, TextureAtlasSprite sprite) { }
}
