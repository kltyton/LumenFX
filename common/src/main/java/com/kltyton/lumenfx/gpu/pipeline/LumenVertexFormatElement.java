package com.kltyton.lumenfx.gpu.pipeline;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.Objects;

public record LumenVertexFormatElement(String name, int offset, LumenGpuFormat format) {
    public LumenVertexFormatElement {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(format, "format");
    }
}
