package com.kltyton.lumenfx.gpu.blaze3d;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Blaze3dGpuBufferTest {
    @Test
    void finalFrameReleasesOnlyOutstandingOwnedBuffersOnce() {
        var owned = new HashSet<Blaze3dGpuBuffer>();
        var host = new Buffer();
        var borrowed = new Blaze3dGpuBuffer(host);
        var early = new Buffer();
        var pending = new Buffer();
        var released = new Blaze3dGpuBuffer(early, owned);
        var deferred = new Blaze3dGpuBuffer(pending, owned);
        released.close();
        assertEquals(List.of(deferred), List.copyOf(owned));
        List.copyOf(owned).forEach(Blaze3dGpuBuffer::close);
        deferred.close(); // a fence polled after terminal cleanup
        assertFalse(borrowed.isClosed());
        assertEquals(1, early.closes);
        assertEquals(1, pending.closes);
        assertTrue(owned.isEmpty());
    }

    private static final class Buffer implements GpuBuffer {
        int closes;
        public long size() { return 16; }
        public int usage() { return USAGE_VERTEX; }
        public boolean isClosed() { return closes > 0; }
        public void close() { closes++; }
        public GpuBufferSlice.MappedView map(long start, long size, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
    }
}
