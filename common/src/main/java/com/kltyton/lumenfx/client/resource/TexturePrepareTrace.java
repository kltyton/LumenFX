package com.kltyton.lumenfx.client.resource;

import java.lang.management.ManagementFactory;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Default-off aggregate diagnostics for the effect-texture reload path. */
public final class TexturePrepareTrace {
    static final boolean ENABLED = Boolean.getBoolean("lumenfx.profile.texture-prepare");
    private static final Logger LOGGER = LoggerFactory.getLogger(TexturePrepareTrace.class);

    public enum Stage { RESOURCE_LOOKUP, METADATA_READ_PARSE, SOURCE_READ_HASH, MIP_READ_DECODE, RAW_PNG_DECODE,
        PREPARE_TOTAL, QUEUE_WAIT, DEDUPLICATE, TRANSFER_BATCH, UPLOAD }

    private final long startNanos = System.nanoTime();
    private final EnumMap<Stage, LongAdder> nanos = new EnumMap<>(Stage.class);
    private final EnumMap<Stage, LongAdder> cpuNanos = new EnumMap<>(Stage.class);
    private final ThreadLocal<Map<Long, Long>> cpuStarts = ThreadLocal.withInitial(HashMap::new);
    private final java.lang.management.ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
    private final LongAdder completed = new LongAdder();
    private final LongAdder failed = new LongAdder();
    private final LongAdder sourceBytes = new LongAdder();
    private final LongAdder mipBytes = new LongAdder();
    private final LongAdder decodedMipBytes = new LongAdder();
    private final LongAdder dedupEligible = new LongAdder();
    private final LongAdder dedupHits = new LongAdder();
    private final Memory startMemory = memory();
    private volatile Memory lastBatchMemory = startMemory;
    private volatile int expected;

    TexturePrepareTrace() {
        for (Stage stage : Stage.values()) {
            nanos.put(stage, new LongAdder());
            cpuNanos.put(stage, new LongAdder());
        }
    }

    public static TexturePrepareTrace begin() { return ENABLED ? new TexturePrepareTrace() : null; }

    public long start(Stage stage) {
        long started = System.nanoTime();
        cpuStarts.get().put(started, currentThreadCpuTime());
        return started;
    }

    public void add(Stage stage, long started) {
        nanos.get(stage).add(System.nanoTime() - started);
        Long cpuStarted = cpuStarts.get().remove(started);
        if (cpuStarted != null) {
            long cpuEnded = currentThreadCpuTime();
            if (cpuStarted >= 0 && cpuEnded >= cpuStarted) cpuNanos.get(stage).add(cpuEnded - cpuStarted);
        }
    }

    public void expected(int value) { expected = value; }

    public void prepared(long outputMipBytes, boolean error) {
        if (error) failed.increment(); else completed.increment();
        decodedMipBytes.add(outputMipBytes);
        long count = completed.sum() + failed.sum();
        if (count % 64 == 0) {
            lastBatchMemory = memory();
            LOGGER.info("LumenFX texture prepare [batch]: completed={} failed={} sourceBytes={} mipBytes={} decodedMipBytes={} heapUsedMiB={} heapCommittedMiB={} heapMaxMiB={} systemFreeMiB={}",
                    completed.sum(), failed.sum(), sourceBytes.sum(), mipBytes.sum(), decodedMipBytes.sum(),
                    lastBatchMemory.heapUsedMiB, lastBatchMemory.heapCommittedMiB, lastBatchMemory.heapMaxMiB,
                    lastBatchMemory.systemFreeMiB);
        }
    }

    public void item(Identifier id, Object texture, long prepareNanos, boolean error, String failure) {
        if (texture instanceof com.kltyton.lumenfx.client.resource.texture.PreparedTexture prepared) {
            var metadata = prepared.metadata();
            long decodedBytes = prepared.mips().stream().mapToLong(java.nio.ByteBuffer::remaining).sum();
            LOGGER.info("LumenFX texture prepare [item]: id={} status={} wallMs={} width={} height={} layers={} depth={} mips={} decodedBytes={} thread={}",
                    id, error ? "failed" : "ready", ms(prepareNanos), metadata.width(), metadata.height(),
                    prepared.layers(), prepared.volumeDepth(), prepared.mips().size(), decodedBytes,
                    Thread.currentThread().getName());
        } else {
            LOGGER.info("LumenFX texture prepare [item]: id={} status={} wallMs={} thread={} failure={}", id,
                    error ? "failed" : "metadata_missing", ms(prepareNanos), Thread.currentThread().getName(), failure);
        }
    }

    public void sourceBytes(long bytes) { sourceBytes.add(bytes); }
    public void mipBytes(long bytes) { mipBytes.add(bytes); }
    public void deduplicated(boolean hit) { dedupEligible.increment(); if (hit) dedupHits.increment(); }

    record Snapshot(int expected, long completed, long failed, long sourceBytes, long mipBytes,
                    long decodedMipBytes, long dedupEligible, long dedupHits, Map<Stage, Long> stageNanos,
                    Map<Stage, Long> stageCpuNanos) { }

    Snapshot snapshot() {
        var values = new EnumMap<Stage, Long>(Stage.class);
        nanos.forEach((stage, duration) -> values.put(stage, duration.sum()));
        var cpuValues = new EnumMap<Stage, Long>(Stage.class);
        cpuNanos.forEach((stage, duration) -> cpuValues.put(stage, duration.sum()));
        return new Snapshot(expected, completed.sum(), failed.sum(), sourceBytes.sum(), mipBytes.sum(),
                decodedMipBytes.sum(), dedupEligible.sum(), dedupHits.sum(), Map.copyOf(values), Map.copyOf(cpuValues));
    }

    public void finish() {
        Memory end = memory();
        LOGGER.info("LumenFX texture prepare [summary]: wallMs={} expected={} completed={} failed={} resourceLookupMs={} resourceLookupCpuMs={} metadataReadParseMs={} metadataReadParseCpuMs={} sourceReadHashMs={} sourceReadHashCpuMs={} mipReadDecodeMs={} mipReadDecodeCpuMs={} rawPngDecodeMs={} rawPngDecodeCpuMs={} prepareTotalMs={} prepareTotalCpuMs={} queueWaitMs={} queueWaitCpuMs={} deduplicateMs={} deduplicateCpuMs={} dedupEligible={} dedupHits={} transferBatchSubmitMs={} transferBatchSubmitCpuMs={} uploadMs={} uploadCpuMs={} sourceBytes={} mipBytes={} decodedMipBytes={} heapStartUsedMiB={} heapEndUsedMiB={} heapEndCommittedMiB={} heapMaxMiB={} systemFreeStartMiB={} systemFreeEndMiB={}",
                ms(System.nanoTime() - startNanos), expected, completed.sum(), failed.sum(), ms(Stage.RESOURCE_LOOKUP),
                cpuMs(Stage.RESOURCE_LOOKUP), ms(Stage.METADATA_READ_PARSE), cpuMs(Stage.METADATA_READ_PARSE),
                ms(Stage.SOURCE_READ_HASH), cpuMs(Stage.SOURCE_READ_HASH), ms(Stage.MIP_READ_DECODE), cpuMs(Stage.MIP_READ_DECODE),
                ms(Stage.RAW_PNG_DECODE), cpuMs(Stage.RAW_PNG_DECODE), ms(Stage.PREPARE_TOTAL), cpuMs(Stage.PREPARE_TOTAL),
                ms(Stage.QUEUE_WAIT), cpuMs(Stage.QUEUE_WAIT), ms(Stage.DEDUPLICATE), cpuMs(Stage.DEDUPLICATE),
                dedupEligible.sum(), dedupHits.sum(),
                ms(Stage.TRANSFER_BATCH), cpuMs(Stage.TRANSFER_BATCH), ms(Stage.UPLOAD), cpuMs(Stage.UPLOAD),
                sourceBytes.sum(), mipBytes.sum(), decodedMipBytes.sum(),
                startMemory.heapUsedMiB, end.heapUsedMiB, end.heapCommittedMiB, end.heapMaxMiB,
                startMemory.systemFreeMiB, end.systemFreeMiB);
    }

    private double ms(Stage stage) { return ms(nanos.get(stage).sum()); }
    private double cpuMs(Stage stage) { return ms(cpuNanos.get(stage).sum()); }
    private static double ms(long value) { return value / 1_000_000.0; }

    private record Memory(long heapUsedMiB, long heapCommittedMiB, long heapMaxMiB, long systemFreeMiB) { }

    private static Memory memory() {
        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        long freePhysical = -1;
        try {
            var bean = ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean extended)
                freePhysical = extended.getFreeMemorySize();
        } catch (RuntimeException ignored) { }
        return new Memory(mib(used), mib(runtime.totalMemory()), mib(runtime.maxMemory()),
                freePhysical < 0 ? -1 : mib(freePhysical));
    }

    private static long mib(long bytes) { return bytes / (1024L * 1024L); }

    private long currentThreadCpuTime() {
        if (!threadBean.isCurrentThreadCpuTimeSupported()) return -1L;
        try {
            if (!threadBean.isThreadCpuTimeEnabled()) return -1L;
            return threadBean.getCurrentThreadCpuTime();
        } catch (SecurityException | UnsupportedOperationException ignored) {
            return -1L;
        }
    }
}
