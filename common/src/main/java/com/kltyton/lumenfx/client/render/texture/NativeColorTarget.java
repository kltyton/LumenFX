package com.kltyton.lumenfx.client.render.texture;

import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureCreation;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;

/** Owns an uncompressed physical color attachment and its host-managed view. */
public final class NativeColorTarget implements AutoCloseable {
    private final NativeTextureStorage storage;
    private final LumenGpuTexture texture;
    private final LumenGpuTextureView view;

    public NativeColorTarget(String label, int width, int height, boolean srgb) {
        LumenGpu.assertOnRenderThread();
        storage = new NativeTextureStorage(TextureStorageFormat.BGRA8, srgb);
        var device = LumenGpu.getDevice();
        if (!device.isOpenGl() && !device.isVulkan())
            throw new IllegalStateException("Native color storage has no backend adapter for " + device.getClass().getName());
        int usage = LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST;
        texture = NativeTextureCreation.colorTarget(storage, () -> device.createTexture(label, usage, LumenGpuFormat.RGBA8_UNORM, width, height, 1, 1));
        try { view = NativeTextureCreation.colorTarget(storage, () -> device.createTextureView(texture)); }
        catch (RuntimeException | Error error) { texture.close(); throw error; }
    }

    public LumenGpuTexture texture() { return texture; }
    public LumenGpuTextureView view() { return view; }
    public NativeTextureStorage storage() { return storage; }
    @Override public void close() { view.close(); texture.close(); }
}
