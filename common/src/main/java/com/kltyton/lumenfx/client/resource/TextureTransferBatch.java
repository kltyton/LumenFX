package com.kltyton.lumenfx.client.resource;

import java.nio.ByteBuffer;
import java.util.List;

/** Limits the staging allocations retained by a single Vulkan reload submission. */
final class TextureTransferBatch {
    static final long LIMIT = 64L << 20;
    private final Runnable submit;
    private long pending;

    TextureTransferBatch(Runnable submit) {
        this.submit = submit;
    }

    void beforeUpload(List<ByteBuffer> mips) {
        long bytes = 0;
        for (ByteBuffer level : mips) {
            // The backend aligns every copy to 16 bytes. Count only the selected
            // buffer range, including all compressed layers, without reading it.
            bytes += (level.remaining() + 15L) & ~15L;
        }
        // Never split a texture or submit an empty command buffer. A single
        // oversized image owns its batch. The ordinary frame flushes the tail.
        if (pending > 0 && pending + bytes > LIMIT) flush();
        pending += bytes;
    }

    /** End only a non-empty upload submission before yielding the encoder to the host frame. */
    void flush() {
        if (pending == 0) return;
        submit.run();
        pending = 0;
    }
}
