package com.kltyton.lumenfx.client.render.depth;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Far depth and zero integer stencil for source scene slots without a produced texture. */
public final class SceneDepthDefaults implements AutoCloseable {
    private record Owned(LumenGpuTexture texture, LumenGpuTextureView view) implements AutoCloseable {
        @Override public void close() {
            try { view.close(); }
            finally { texture.close(); }
        }
    }

    private final Map<LumenGpuFormat, Owned> depths = new LinkedHashMap<>();
    private @Nullable Owned stencil;

    public LumenGpuTextureView depth(LumenGpuFormat format) {
        LumenGpu.assertOnRenderThread();
        if (!format.hasDepthAspect()) throw new IllegalArgumentException("Scene depth requires a depth format");
        return depths.computeIfAbsent(format, key -> {
            var device = LumenGpu.getDevice();
            var texture = device.createTexture("LumenFX far scene depth",
                    LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_DST,
                    key, 1, 1, 1, 1);
            try {
                device.createCommandEncoder().clearDepthTexture(texture, 0.0);
                return new Owned(texture, device.createTextureView(texture));
            } catch (RuntimeException | Error failure) {
                texture.close();
                throw failure;
            }
        }).view();
    }

    public LumenGpuTextureView stencil() {
        LumenGpu.assertOnRenderThread();
        if (stencil == null) {
            var device = LumenGpu.getDevice();
            var texture = device.createTexture("LumenFX zero custom stencil",
                    LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_COPY_DST, LumenGpuFormat.RG8_UINT, 1, 1, 1, 1);
            try {
                device.createCommandEncoder().writeToTexture(texture, ByteBuffer.allocateDirect(2), 0, 0, 0, 0, 1, 1);
                stencil = new Owned(texture, device.createTextureView(texture));
            } catch (RuntimeException | Error failure) {
                texture.close();
                throw failure;
            }
        }
        return stencil.view();
    }

    @Override public void close() {
        depths.values().forEach(Owned::close);
        depths.clear();
        if (stencil != null) { stencil.close(); stencil = null; }
    }
}
