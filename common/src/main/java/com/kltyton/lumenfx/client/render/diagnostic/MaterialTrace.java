package com.kltyton.lumenfx.client.render.diagnostic;

import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.Locale;
import org.slf4j.Logger;

/** Opt-in CPU timings. The monotonic timestamps also identify work outside a render frame. */
public final class MaterialTrace {
    private static final String FILTER = System.getProperty("lumenfx.profile.material", "").trim().toLowerCase(Locale.ROOT);
    public static final boolean ENABLED = !FILTER.isEmpty();
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile long frame;
    // Updated only on the render thread. Report once at the following frame boundary.
    private static long frameStart, depthCompileNs;
    private static int depthHits, depthCreated;

    private MaterialTrace() { }

    public static void beginFrame(long sequence) {
        long now = System.nanoTime();
        if (frameStart != 0 && (depthHits != 0 || depthCreated != 0)) {
            LOGGER.info("LumenFX material frame={} endNs={} stage=decalDepthFrame intervalNs={} hits={} created={} compileNs={}",
                    frame, now, now - frameStart, depthHits, depthCreated, depthCompileNs);
        }
        frameStart = now;
        depthHits = depthCreated = 0;
        depthCompileNs = 0;
        frame = sequence;
    }

    public static void depthHit(Object shader) {
        if (matches(shader)) depthHits++;
    }

    public static void depthCreated(Object shader, Object base, Object pipeline, boolean receives, boolean prewarm,
                                    long start, long compileStart, long compileEnd) {
        if (!matches(shader)) return;
        if (!prewarm) {
            depthCreated++;
            depthCompileNs += compileEnd - compileStart;
        }
        LOGGER.info("LumenFX material frame={} endNs={} stage=decalDepthCreate resource={} base={} pipeline={} "
                        + "receivesDecals={} prewarm={} createStartNs={} compileStartNs={} compileEndNs={} compileNs={}",
                frame, compileEnd, shader, base, pipeline, receives, prewarm, start, compileStart, compileEnd,
                compileEnd - compileStart);
    }

    public static boolean matches(Object resource) {
        return ENABLED && resource != null && resource.toString().toLowerCase(Locale.ROOT).contains(FILTER);
    }

    public static long start(Object resource) {
        return matches(resource) ? System.nanoTime() : 0;
    }

    public static void finish(String stage, Object resource, long start) {
        if (start == 0) return;
        long end = System.nanoTime();
        LOGGER.info("LumenFX material frame={} endNs={} stage={} resource={} cpuNs={}",
                frame, end, stage, resource, end - start);
    }

    public static void collision(String identity, int channel, boolean async, int count, long nanos) {
        LOGGER.info("LumenFX material frame={} endNs={} stage=trace resource={} channel={} async={} calls={} cpuNs={}",
                frame, System.nanoTime(), identity, channel, async, count, nanos);
    }

    public static void draw(Object shader, Object pipeline, String pass, int instances,
                            long start, long resolved, long bound, long ready, boolean switched) {
        long end = System.nanoTime();
        LOGGER.info("LumenFX material frame={} endNs={} stage={} resource={} pipeline={} instances={} setPipelineCalled={} "
                        + "resolveNs={} setPipelineNs={} bindingsNs={} submitNs={}",
                frame, end, pass, shader, pipeline, instances, switched, resolved - start,
                bound - resolved, ready - bound, end - ready);
    }

    public static void sprite(Object shader, int row, float age, float[] packed, int offset,
                              double forwardX, double forwardY, double forwardZ) {
        double x = packed[offset], y = packed[offset + 1], z = packed[offset + 2];
        double distance = Math.sqrt(x * x + y * y + z * z);
        double centerDepth = (x * forwardX + y * forwardY + z * forwardZ)
                * (1 - packed[offset + 42] / Math.max(distance, 1e-8));
        LOGGER.info("LumenFX sprite frame={} atNs={} resource={} row={} ageSeconds={} centerViewCm={} center={} size={} color={} "
                        + "dynamic={} mask={} cameraOffset={}",
                frame, System.nanoTime(), shader, row, age, centerDepth * 100,
                Arrays.copyOfRange(packed, offset, offset + 3), Arrays.copyOfRange(packed, offset + 3, offset + 5),
                Arrays.copyOfRange(packed, offset + 10, offset + 14), Arrays.copyOfRange(packed, offset + 18, offset + 22),
                (int) packed[offset + 30], packed[offset + 42]);
    }
}
