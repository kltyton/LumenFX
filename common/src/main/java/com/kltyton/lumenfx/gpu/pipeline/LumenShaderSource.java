package com.kltyton.lumenfx.gpu.pipeline;

import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

@FunctionalInterface
public interface LumenShaderSource {
    @Nullable String get(Identifier id, LumenShaderType type);
}
