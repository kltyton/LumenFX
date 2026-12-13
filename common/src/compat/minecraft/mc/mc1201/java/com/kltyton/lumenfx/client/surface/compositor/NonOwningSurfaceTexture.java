package com.kltyton.lumenfx.client.surface.compositor;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import java.io.IOException;

/** Iris PBR proxy exposing a slot-owned GL texture without transferring its lifetime. */
public final class NonOwningSurfaceTexture extends AbstractTexture {
    public void attach(int textureId, boolean linear) {
        this.id = textureId > 0 ? textureId : NOT_ASSIGNED;
        if (textureId > 0) setFilter(linear, linear);
    }

    @Override public void load(ResourceManager manager) throws IOException { }
    @Override public void close() { }
}
