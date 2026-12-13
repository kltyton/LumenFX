package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import org.lwjgl.opengl.GL32C;

/** Direct OpenGL 3.2+ {@code GLsync} fence implementation of {@link LumenGpuFence}. */
public final class DirectGlFence implements LumenGpuFence {
    private long sync;

    public DirectGlFence() {
        this.sync = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    /** Non-blocking poll of fence completion without flushing or stalling the GL command stream. */
    public boolean isSignaled() {
        if (sync == 0L) return true;
        int status = GL32C.glClientWaitSync(sync, 0, 0L);
        return status == GL32C.GL_ALREADY_SIGNALED || status == GL32C.GL_CONDITION_SATISFIED;
    }

    @Override
    public boolean awaitCompletion(long timeoutNanos) {
        if (sync == 0L) return true;
        int status = GL32C.glClientWaitSync(sync, GL32C.GL_SYNC_FLUSH_COMMANDS_BIT, Math.max(0L, timeoutNanos));
        return status == GL32C.GL_ALREADY_SIGNALED || status == GL32C.GL_CONDITION_SATISFIED;
    }

    @Override
    public void close() {
        if (sync != 0L) {
            GL32C.glDeleteSync(sync);
            sync = 0L;
        }
    }
}
