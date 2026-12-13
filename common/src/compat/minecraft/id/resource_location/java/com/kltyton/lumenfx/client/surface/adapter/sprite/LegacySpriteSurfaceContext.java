package com.kltyton.lumenfx.client.surface.adapter.sprite;

import java.util.ArrayDeque;
import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteRenderTypeAdapter.Draw;
import org.jspecify.annotations.Nullable;

/** Scoped per-sprite identity active only while the identity-separated RenderType is drawn. */
public final class LegacySpriteSurfaceContext {
    private static final ThreadLocal<ArrayDeque<Draw>> CURRENT = new ThreadLocal<>();
    private LegacySpriteSurfaceContext() { }

    public static @Nullable Draw current() {
        ArrayDeque<Draw> stack = CURRENT.get();
        return stack == null ? null : stack.peek();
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
}
