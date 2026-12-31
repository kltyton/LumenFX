package com.kltyton.lumenfx.client.compat.shaderpack;

import com.kltyton.lumenfx.client.render.hdr.external.GlSceneTransfer;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.util.Objects;

/** Maps a unit of linear albedo into the pack's HDR scene using its current GPU light meter. */
public record SceneRadiance(float multiplier, Meter meter) {
    public SceneRadiance {
        if (!Float.isFinite(multiplier) || multiplier <= 0) throw new IllegalArgumentException("Invalid radiance scale");
        Objects.requireNonNull(meter);
    }

    @FunctionalInterface
    public interface Meter {
        /** Copy the pack's adaptation texel into an owned one-pixel RG16F snapshot. */
        void capture(LumenGpuTexture destination, GlSceneTransfer transfer);
    }
}
