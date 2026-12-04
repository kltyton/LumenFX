package com.kltyton.lumenfx.client.graphics;

/**
 * Internal state-sync bridge for {@code GlStateManager$BooleanState} on Minecraft 26.2.
 * Keeps Mojang's per-attachment boolean cache aligned with OpenGL draw-buffer blend state
 * whenever global {@code glEnable(GL_BLEND)} / {@code glDisable(GL_BLEND)} updates all draw buffers.
 */
public interface GlBooleanStateAccess {
    boolean lumenfx$isEnabled();

    void lumenfx$syncEnabledWithoutGl(boolean enabled);
}
