package com.kltyton.lumenfx.client.render.scene.material;

import com.kltyton.lumenfx.client.render.pass.TextureSnapshotCopy;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Objects;

/** Saves the actual opaque scene values for later material passes that may write to the scene target. */
public final class OpaqueSceneColor implements AutoCloseable {
    private final TextureSnapshotCopy snapshot = new TextureSnapshotCopy("LumenFX opaque scene color");

    public LumenGpuTextureView capture(LumenCommandEncoder encoder, LumenRenderTarget source) {
        var color = Objects.requireNonNull(source.getColorTextureView(), "Particle materials require a scene color attachment");
        return Objects.requireNonNull(snapshot.copyOf(encoder, color), "Particle materials cannot sample the opaque scene color");
    }

    @Override public void close() {
        snapshot.close();
    }
}
