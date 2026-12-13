package com.kltyton.lumenfx.client.surface.adapter.sprite;

import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext.SubmitSnapshot;

/** Entity identity captured while a deferred vanilla feature submit is queued. */
public interface NativeSpriteSubmitAccess {
    @Nullable SubmitSnapshot lumenfx$nativeSpriteSnapshot();

    void lumenfx$setNativeSpriteSnapshot(@Nullable SubmitSnapshot snapshot);
}
