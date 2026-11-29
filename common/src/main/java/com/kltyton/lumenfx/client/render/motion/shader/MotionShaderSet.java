package com.kltyton.lumenfx.client.render.motion.shader;

import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import java.util.Objects;
import net.minecraft.resources.Identifier;

public record MotionShaderSet(Identifier vertexShader, Identifier fragmentShader, LumenShaderSource source) {
    public MotionShaderSet {
        Objects.requireNonNull(vertexShader, "vertexShader");
        Objects.requireNonNull(fragmentShader, "fragmentShader");
        Objects.requireNonNull(source, "source");
    }
}
