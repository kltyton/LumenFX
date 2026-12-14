package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.util.Objects;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import org.jspecify.annotations.Nullable;

public record IrisSceneColor(
        int glTextureId,
        int glTarget,
        int width,
        int height,
        InternalTextureFormat physicalFormat,
        boolean altSide,
        @Nullable LumenGpuTexture gpuTexture
) {
    public IrisSceneColor(
            int glTextureId,
            int glTarget,
            int width,
            int height,
            InternalTextureFormat physicalFormat,
            boolean altSide
    ) {
        this(glTextureId, glTarget, width, height, physicalFormat, altSide, null);
    }

    public IrisSceneColor {
        Objects.requireNonNull(physicalFormat, "physicalFormat");
        if (width <= 0 || height <= 0 || (gpuTexture == null && (glTextureId <= 0 || glTarget <= 0))) {
            throw new IllegalArgumentException("Invalid Iris scene colour target");
        }
    }

    public int glInternalFormat() {
        return this.physicalFormat.getGlFormat();
    }
}
