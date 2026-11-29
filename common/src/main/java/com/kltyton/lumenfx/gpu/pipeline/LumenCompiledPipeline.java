package com.kltyton.lumenfx.gpu.pipeline;

public interface LumenCompiledPipeline extends AutoCloseable {
    boolean isValid();

    @Override
    default void close() { }
}
