package com.kltyton.lumenfx.client.resource;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TextureTransferBatchTest {
    private final AtomicInteger submits = new AtomicInteger();
    private final TextureTransferBatch batch = new TextureTransferBatch(submits::incrementAndGet);
    private final ByteBuffer tile = ByteBuffer.allocate(1 << 16);
    private final int tiles = Math.toIntExact(TextureTransferBatch.LIMIT / tile.capacity());

    @Test
    void exactFitAndSmallTailWaitForNextTransfer() {
        for (int i = 0; i < tiles; i++) batch.beforeUpload(List.of(tile));
        assertEquals(0, submits.get());
        batch.beforeUpload(List.of(tile));
        assertEquals(1, submits.get());
        batch.beforeUpload(List.of(tile));
        assertEquals(1, submits.get());
    }

    @Test
    void oversizedTextureIsNotSplitOrPrecededByEmptySubmit() {
        batch.beforeUpload(Collections.nCopies(tiles + 1, tile));
        assertEquals(0, submits.get());
        batch.beforeUpload(List.of(tile));
        assertEquals(1, submits.get());
    }

    @Test
    void countsEachMipAndPreservesReadOnlyViews() {
        batch.beforeUpload(Collections.nCopies(tiles - 1, tile));
        var level = tile.asReadOnlyBuffer().position(16).limit(tile.capacity() - 1);
        var tiny = ByteBuffer.allocate(1);
        batch.beforeUpload(List.of(level, tiny));
        assertEquals(0, submits.get());
        assertEquals(16, level.position());
        assertEquals(tile.capacity() - 1, level.limit());
        batch.beforeUpload(List.of(tiny));
        assertEquals(1, submits.get());
    }

    @Test
    void submitFailureAbortsTheUpload() {
        var failure = new IllegalStateException("transfer failed");
        var broken = new TextureTransferBatch(() -> { throw failure; });
        broken.beforeUpload(Collections.nCopies(tiles, tile));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> broken.beforeUpload(List.of(tile))));
    }
}
