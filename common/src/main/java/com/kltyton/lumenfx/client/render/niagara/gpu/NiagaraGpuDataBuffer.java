package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** One GPU particle dataset, with the scratch instance required by Niagara output compaction. */
public final class NiagaraGpuDataBuffer implements AutoCloseable {
    private static final int THREADGROUP_ALIGNMENT = 64;
    private final int stride;
    private final @Nullable NiagaraGpuBufferPool pool;
    private final @Nullable LumenGpuBuffer floats;
    private final @Nullable LumenGpuBuffer integers;
    private final @Nullable LumenGpuBuffer halves;
    private final long floatBytes;
    private final long integerBytes;
    private final long halfBytes;
    private boolean closed;

    public NiagaraGpuDataBuffer(String name, int maximumParticles, List<NiagaraDefinition.Attribute> attributes) {
        this(name, maximumParticles, attributes, null);
    }

    public NiagaraGpuDataBuffer(String name, int maximumParticles, List<NiagaraDefinition.Attribute> attributes,
                                @Nullable NiagaraGpuBufferPool pool) {
        LumenGpu.assertOnRenderThread();
        this.pool = pool;
        if (maximumParticles < 0) throw new IllegalArgumentException("Negative Niagara GPU particle capacity");
        stride = bucketStride(maximumParticles);
        int floatComponents = 0, integerComponents = 0, halfComponents = 0;
        for (var attribute : attributes) {
            int end = Math.addExact(attribute.component(), attribute.count());
            switch (attribute.type()) {
                case 0 -> floatComponents = Math.max(floatComponents, end);
                case 1 -> integerComponents = Math.max(integerComponents, end);
                case 2 -> halfComponents = Math.max(halfComponents, end);
                default -> throw new IllegalArgumentException("Unknown Niagara GPU component type " + attribute.type());
            }
        }
        long fBytes = floatComponents == 0 ? 0L : Math.multiplyExact(Math.multiplyExact((long) stride, floatComponents), 4L);
        long iBytes = integerComponents == 0 ? 0L : Math.multiplyExact(Math.multiplyExact((long) stride, integerComponents), 4L);
        long hBytes = halfComponents == 0 ? 0L : Math.multiplyExact(Math.multiplyExact((long) stride, halfComponents), 2L);
        LumenGpuBuffer floatBuffer = null, intBuffer = null, halfBuffer = null;
        try {
            floatBuffer = allocate(name + ".Float", name, fBytes, pool);
            intBuffer = allocate(name + ".Int", name, iBytes, pool);
            halfBuffer = allocate(name + ".Half", name, hBytes, pool);
            floats = floatBuffer;
            integers = intBuffer;
            halves = halfBuffer;
            floatBytes = fBytes;
            integerBytes = iBytes;
            halfBytes = hBytes;
        } catch (RuntimeException | Error error) {
            release(halfBuffer, hBytes, pool);
            release(intBuffer, iBytes, pool);
            release(floatBuffer, fBytes, pool);
            throw error;
        }
    }

    private static @Nullable LumenGpuBuffer allocate(String label, String emitter, long bytes,
                                                     @Nullable NiagaraGpuBufferPool pool) {
        if (bytes == 0L) return null;
        if (pool != null) return pool.acquireParticleData(label, bytes, emitter);
        return LumenGpu.getDevice().createBuffer(() -> label, NiagaraGpuBufferPool.PARTICLE_DATA_USAGE, bytes);
    }

    private static void release(@Nullable LumenGpuBuffer buffer, long bytes, @Nullable NiagaraGpuBufferPool pool) {
        if (buffer == null) return;
        if (pool != null) pool.releaseParticleData(buffer, bytes);
        else buffer.close();
    }

    /**
     * Rounds particle capacity (including the 1-instance compaction scratch slot) up to a coarse
     * 64-aligned power-of-two bucket ({@code 64, 128, 256, 512, 1024, ...}) so buffer pool keys
     * stay compact and prewarmed slots match runtime growth without repeated synchronous reallocations.
     */
    public static int bucketStride(int maximumParticles) {
        if (maximumParticles < 0) throw new IllegalArgumentException("Negative Niagara GPU particle capacity");
        long withScratch = Math.addExact((long) maximumParticles, 1L);
        long aligned = Math.multiplyExact((withScratch + THREADGROUP_ALIGNMENT - 1) / THREADGROUP_ALIGNMENT,
                THREADGROUP_ALIGNMENT);
        if (aligned <= THREADGROUP_ALIGNMENT) return THREADGROUP_ALIGNMENT;
        if (aligned <= 1L << 24) {
            long pow2 = Long.highestOneBit(aligned - 1L) << 1;
            if (pow2 > 0L) aligned = pow2;
        }
        return Math.toIntExact(aligned);
    }

    /** Returns the initial {@code maximumParticles = 0} byte sizes (float, int, half; 0 if absent). */
    public static long[] initialBufferSizes(List<NiagaraDefinition.Attribute> attributes) {
        return bufferSizesForCapacity(attributes, 0);
    }

    /** Returns the bucketed byte sizes (float, int, half; 0 if absent) for a target particle capacity. */
    public static long[] bufferSizesForCapacity(List<NiagaraDefinition.Attribute> attributes, int maximumParticles) {
        int floatComponents = 0, integerComponents = 0, halfComponents = 0;
        for (var attribute : attributes) {
            int end = Math.addExact(attribute.component(), attribute.count());
            switch (attribute.type()) {
                case 0 -> floatComponents = Math.max(floatComponents, end);
                case 1 -> integerComponents = Math.max(integerComponents, end);
                case 2 -> halfComponents = Math.max(halfComponents, end);
                default -> throw new IllegalArgumentException("Unknown Niagara GPU component type " + attribute.type());
            }
        }
        long stride = bucketStride(maximumParticles);
        return new long[] {
                floatComponents == 0 ? 0L : stride * floatComponents * 4L,
                integerComponents == 0 ? 0L : stride * integerComponents * 4L,
                halfComponents == 0 ? 0L : stride * halfComponents * 2L
        };
    }

    public static int maximumParticleCapacity(ComputeRuntime runtime, List<NiagaraDefinition.Attribute> attributes) {
        int floats = 0, integers = 0, halves = 0;
        for (var attribute : attributes) {
            int end = Math.addExact(attribute.component(), attribute.count());
            switch (attribute.type()) {
                case 0 -> floats = Math.max(floats, end);
                case 1 -> integers = Math.max(integers, end);
                case 2 -> halves = Math.max(halves, end);
                default -> throw new IllegalArgumentException("Unknown Niagara GPU component type " + attribute.type());
            }
        }
        long bytesPerInstance = Math.max(Math.max((long) floats * 4, (long) integers * 4), (long) halves * 2);
        if (bytesPerInstance == 0) return Integer.MAX_VALUE - THREADGROUP_ALIGNMENT;
        long maxBytes = Math.min(runtime.maxStorageBufferBytes(), runtime.maxTexelBufferElements() * Integer.BYTES);
        long instances = Math.min(Integer.MAX_VALUE, maxBytes / bytesPerInstance);
        long padded = instances / THREADGROUP_ALIGNMENT * THREADGROUP_ALIGNMENT;
        if (padded < THREADGROUP_ALIGNMENT) throw new IllegalStateException("Device storage limit cannot fit one Niagara GPU group");
        return Math.toIntExact(padded - 1);
    }

    public int stride() { return stride; }
    boolean hasExpandedStorage() {
        return stride > THREADGROUP_ALIGNMENT && (floats != null || integers != null || halves != null);
    }
    public @Nullable LumenGpuBuffer floats() { return floats; }
    public @Nullable LumenGpuBuffer integers() { return integers; }
    public @Nullable LumenGpuBuffer halves() { return halves; }

    void copyTo(LumenCommandEncoder encoder, NiagaraGpuDataBuffer destination) {
        if (destination.stride != stride) throw new IllegalArgumentException("Niagara dataset copies require an equal stride");
        if (floats != null) encoder.copyToBuffer(floats.slice(), java.util.Objects.requireNonNull(destination.floats).slice());
        if (integers != null) encoder.copyToBuffer(integers.slice(), java.util.Objects.requireNonNull(destination.integers).slice());
        if (halves != null) encoder.copyToBuffer(halves.slice(), java.util.Objects.requireNonNull(destination.halves).slice());
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        if (closed) return;
        closed = true;
        release(halves, halfBytes, pool);
        release(integers, integerBytes, pool);
        release(floats, floatBytes, pool);
    }
}
