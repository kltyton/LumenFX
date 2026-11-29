package com.kltyton.lumenfx.client.render.texture;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;

/** Color-only target that releases partially allocated attachments if creation fails. */
public final class OwnedColorTarget extends LumenTextureTarget {
    public OwnedColorTarget(String label, int width, int height, LumenGpuFormat format) {
        super(label, width, height, false, format);
    }

    public void closeOnFailure(Throwable failure) {
        try { destroyBuffers(); }
        catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
    }

    @Override public void close() { destroyBuffers(); }
}
