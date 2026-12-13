package com.kltyton.lumenfx.client.surface.compositor;

/** Backend-owned RGBA texture exposed to the GL surface compositor through its native texture ID. */
public interface SurfaceOutputTexture extends AutoCloseable {
    int glId();
    boolean isClosed();
    @Override void close();
}
