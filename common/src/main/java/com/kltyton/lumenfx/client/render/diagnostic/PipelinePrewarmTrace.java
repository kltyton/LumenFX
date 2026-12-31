package com.kltyton.lumenfx.client.render.diagnostic;

import com.kltyton.lumenfx.gpu.pipeline.LumenCompiledPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Optional aggregate timing for particle-pipeline prewarm, excluding work between render slices. */
public final class PipelinePrewarmTrace {
    public static final boolean ENABLED = Boolean.getBoolean("lumenfx.profile.pipeline-prewarm");
    private static final Logger LOGGER = LoggerFactory.getLogger(PipelinePrewarmTrace.class);
    private static final ThreadLocal<Accumulator> ACTIVE = new ThreadLocal<>();

    private PipelinePrewarmTrace() { }

    public record Summary(long generation, long wallNanos, long pipelineCalls, long pipelineNanos,
                          long invalidPipelines, long thrownFailures, int semanticGroups,
                          long semanticRepeatedCalls, int distinctPipelineObjects,
                          int shaderGroups, long shaderRepeatedCalls) {
        public long outsidePrecompileNanos() { return Math.max(0L, wallNanos - pipelineNanos); }
    }

    private static final class Accumulator {
        final long generation;
        final long startNanos;
        long calls;
        long pipelineNanos;
        long invalid;
        long failures;
        int compileDepth;
        final Map<SemanticKey, Group> semanticGroups = new HashMap<>();
        final Map<ShaderKey, Group> shaderGroups = new HashMap<>();
        final IdentityHashMap<LumenRenderPipeline, Boolean> pipelineObjects = new IdentityHashMap<>();

        Accumulator(long generation) {
            this.generation = generation;
            this.startNanos = System.nanoTime();
        }

        void record(LumenRenderPipeline pipeline, Object shaderSource) {
            pipelineObjects.put(pipeline, Boolean.TRUE);
            Object source = shaderSource == null ? null : new IdentityToken(shaderSource);
            SemanticKey key = semanticKey(pipeline, source);
            Group group = semanticGroups.computeIfAbsent(key, ignored -> new Group());
            group.calls++;
            group.objects.put(pipeline, Boolean.TRUE);
            shaderGroups.computeIfAbsent(new ShaderKey(source, pipeline.getVertexShader(), "VERTEX",
                    pipeline.getShaderDefines()), ignored -> new Group()).calls++;
            shaderGroups.computeIfAbsent(new ShaderKey(source, pipeline.getFragmentShader(), "FRAGMENT",
                    pipeline.getShaderDefines()), ignored -> new Group()).calls++;
        }

        void recordDuration(LumenRenderPipeline pipeline, Object shaderSource, long nanos) {
            if (pipeline == null) return;
            Object source = shaderSource == null ? null : new IdentityToken(shaderSource);
            semanticGroups.get(semanticKey(pipeline, source)).nanos += nanos;
        }

        long repeatedSemanticCalls() {
            return semanticGroups.values().stream().mapToLong(group -> Math.max(0L, group.calls - 1L)).sum();
        }

        long repeatedShaderCalls() {
            return shaderGroups.values().stream().mapToLong(group -> Math.max(0L, group.calls - 1L)).sum();
        }
    }

    public static Scope begin(long generation) {
        return begin(generation, ENABLED);
    }

    static Scope begin(long generation, boolean enabled) {
        if (!enabled || ACTIVE.get() != null) return Scope.disabled();
        Accumulator accumulator = new Accumulator(generation);
        ACTIVE.set(accumulator);
        return new Scope(accumulator);
    }

    /** Called only from a compile adapter's diagnostics-enabled branch. */
    public static <T extends LumenCompiledPipeline> T measure(Supplier<T> operation) {
        return measure(null, null, operation);
    }

    /** Records a conservative semantic key while preserving exact object identity as separate evidence. */
    public static <T extends LumenCompiledPipeline> T measure(LumenRenderPipeline pipeline, Object shaderSource,
                                                               Supplier<T> operation) {
        Accumulator accumulator = ACTIVE.get();
        if (accumulator == null) return operation.get();
        if (pipeline != null) accumulator.record(pipeline, shaderSource);
        boolean outermost = accumulator.compileDepth++ == 0;
        long start = outermost ? System.nanoTime() : 0L;
        try {
            T compiled = operation.get();
            if (compiled == null || !compiled.isValid()) accumulator.invalid++;
            return compiled;
        } catch (RuntimeException | Error failure) {
            accumulator.failures++;
            throw failure;
        } finally {
            accumulator.calls++;
            if (outermost) {
                long elapsed = System.nanoTime() - start;
                accumulator.pipelineNanos += elapsed;
                accumulator.recordDuration(pipeline, shaderSource, elapsed);
            }
            accumulator.compileDepth--;
        }
    }

    private record SemanticKey(Object shaderSource, Object vertexShader, Object fragmentShader, Object defines,
                               Object layouts, Object colorTargets, Object depthStencil, Object polygonMode,
                               boolean cull, Object vertexFormats, Object topology) { }
    private record ShaderKey(Object shaderSource, Object shader, String stage, Object defines) { }
    private static final class Group {
        long calls;
        long nanos;
        final IdentityHashMap<LumenRenderPipeline, Boolean> objects = new IdentityHashMap<>();
    }
    private static final class IdentityToken {
        final Object value;
        IdentityToken(Object value) { this.value = value; }
        @Override public boolean equals(Object other) { return other instanceof IdentityToken token && token.value == value; }
        @Override public int hashCode() { return System.identityHashCode(value); }
        @Override public String toString() { return value.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(value)); }
    }

    private static SemanticKey semanticKey(LumenRenderPipeline pipeline, Object shaderSource) {
        return new SemanticKey(shaderSource,
                pipeline.getVertexShader(), pipeline.getFragmentShader(), pipeline.getShaderDefines(),
                pipeline.getBindGroupLayouts(), java.util.Arrays.asList(pipeline.getColorTargetStates()),
                pipeline.getDepthStencilState(), pipeline.getPolygonMode(), pipeline.isCull(),
                java.util.Arrays.asList(pipeline.getVertexFormatBindings()), pipeline.getPrimitiveTopology());
    }

    public static final class Scope implements AutoCloseable {
        private final Accumulator accumulator;
        private Summary summary;
        private boolean paused;
        private long pausedAt, suspendedNanos;

        /** Never leave a thread-local collector installed while unrelated frames can run. */
        public void pause() {
            if (accumulator == null || summary != null || paused) return;
            if (ACTIVE.get() != accumulator) throw new IllegalStateException("Wrong pipeline trace owner");
            ACTIVE.remove();
            pausedAt = System.nanoTime();
            paused = true;
        }

        public void resume() {
            if (accumulator == null || summary != null || !paused) return;
            if (ACTIVE.get() != null) throw new IllegalStateException("Overlapping pipeline trace");
            suspendedNanos += System.nanoTime() - pausedAt;
            paused = false;
            ACTIVE.set(accumulator);
        }

        private Scope(Accumulator accumulator) { this.accumulator = accumulator; }
        private static Scope disabled() { return new Scope(null); }

        @Override
        public void close() {
            if (accumulator == null || summary != null) return;
            long end = paused ? pausedAt : System.nanoTime();
            long wallNanos = end - accumulator.startNanos - suspendedNanos;
            if (ACTIVE.get() == accumulator) ACTIVE.remove();
            summary = new Summary(accumulator.generation, wallNanos, accumulator.calls,
                    accumulator.pipelineNanos, accumulator.invalid, accumulator.failures,
                    accumulator.semanticGroups.size(), accumulator.repeatedSemanticCalls(),
                    accumulator.pipelineObjects.size(), accumulator.shaderGroups.size(),
                    accumulator.repeatedShaderCalls());
            LOGGER.info("LumenFX pipeline prewarm [particle_timing]: generation={} wallMs={} precompileCalls={} "
                            + "precompileCallMs={} invalid={} thrown={} outsidePrecompileMs={} semanticGroups={} "
                            + "semanticRepeatedCalls={} distinctPipelineObjects={} shaderGroups={} shaderRepeatedCalls={}",
                    summary.generation(), millis(summary.wallNanos()), summary.pipelineCalls(),
                    millis(summary.pipelineNanos()), summary.invalidPipelines(), summary.thrownFailures(),
                    millis(summary.outsidePrecompileNanos()), accumulator.semanticGroups.size(),
                    accumulator.repeatedSemanticCalls(), accumulator.pipelineObjects.size(),
                    accumulator.shaderGroups.size(), accumulator.repeatedShaderCalls());
            accumulator.semanticGroups.forEach((key, group) -> {
                if (group.calls > 1 || group.objects.size() > 1) {
                    LOGGER.info("LumenFX pipeline prewarm [particle_semantic]: calls={} objects={} callMs={} "
                                    + "vertexShader={} fragmentShader={} defines={} targets={} depthStencil={} polygon={} cull={} "
                                    + "vertexFormats={} topology={} layouts={} source={} locations={}",
                            group.calls, group.objects.size(), millis(group.nanos), key.vertexShader(),
                            key.fragmentShader(), key.defines(), key.colorTargets(), key.depthStencil(), key.polygonMode(),
                            key.cull(), key.vertexFormats(), key.topology(), key.layouts(), key.shaderSource(),
                            group.objects.keySet().stream().map(pipeline -> pipeline.getLocation().toString()).distinct().toList());
                }
            });
            accumulator.shaderGroups.forEach((key, group) -> {
                if (group.calls > 1) {
                    LOGGER.info("LumenFX pipeline prewarm [particle_shader]: requests={} shader={} stage={} defines={} source={}",
                            group.calls, key.shader(), key.stage(), key.defines(), key.shaderSource());
                }
            });
        }

        Summary summary() { return summary; }
    }

    private static String millis(long nanos) {
        return String.format(java.util.Locale.ROOT, "%.2f", nanos / 1_000_000.0);
    }
}
