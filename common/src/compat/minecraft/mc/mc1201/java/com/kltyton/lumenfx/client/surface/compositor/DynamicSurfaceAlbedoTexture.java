package com.kltyton.lumenfx.client.surface.compositor;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import java.io.IOException;

/** TextureManager and Iris PBR handle for a slot-owned composited LabPBR texture triple. */
public final class DynamicSurfaceAlbedoTexture extends AbstractTexture {
    private final NonOwningSurfaceTexture normalProxy = new NonOwningSurfaceTexture();
    private final NonOwningSurfaceTexture specularProxy = new NonOwningSurfaceTexture();

    public void attach(int albedoId, int normalId, int specularId) {
        this.id = albedoId > 0 ? albedoId : NOT_ASSIGNED;
        normalProxy.attach(normalId, true);
        specularProxy.attach(specularId, false);
        if (albedoId > 0) setFilter(false, false);
    }

    public void setFiltering(boolean crispPixelAlbedo) {
        if (this.id != NOT_ASSIGNED) setFilter(!crispPixelAlbedo, !crispPixelAlbedo);
    }

    public NonOwningSurfaceTexture normalProxy() { return normalProxy; }
    public NonOwningSurfaceTexture specularProxy() { return specularProxy; }
    public boolean isAttached() { return this.id != NOT_ASSIGNED; }

    @Override public void load(ResourceManager manager) throws IOException { }
    @Override public void close() {
        this.id = NOT_ASSIGNED;
        normalProxy.attach(0, true);
        specularProxy.attach(0, false);
    }
}
