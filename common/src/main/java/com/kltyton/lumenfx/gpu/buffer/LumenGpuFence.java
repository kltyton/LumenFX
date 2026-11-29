package com.kltyton.lumenfx.gpu.buffer;

/** Backend-agnostic GPU execution fence. */
public interface LumenGpuFence extends AutoCloseable {
    boolean awaitCompletion(long timeoutNanos);

    @Override
    void close();
}
