package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext.Draw;
import org.jspecify.annotations.Nullable;

/** Only routed atlas variants carry a binding. Preparing geometry shares it without a global map. */
public interface SpriteDrawAccess {
    void lumenfx$bindSprite(Binding binding);

    record Binding(Draw draw, Object generation) {
        public @Nullable Draw current() {
            return generation == NativeSpriteRenderTypeAdapter.generation() ? draw : null;
        }
    }
}
