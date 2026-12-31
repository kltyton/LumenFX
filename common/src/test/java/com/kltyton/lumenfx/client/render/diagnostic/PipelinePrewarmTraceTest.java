package com.kltyton.lumenfx.client.render.diagnostic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.gpu.pipeline.LumenCompiledPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import net.minecraft.resources.Identifier;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

final class PipelinePrewarmTraceTest {
    @Test
    void reportsCompileCallsAndResidualWithoutNestedDoubleCounting() {
        var scope = PipelinePrewarmTrace.begin(42, true);
        PipelinePrewarmTrace.measure(() -> {
            LockSupport.parkNanos(1_000_000L);
            return (LumenCompiledPipeline) () -> true;
        });
        PipelinePrewarmTrace.measure(() -> PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> true));
        scope.close();
        var summary = scope.summary();
        assertEquals(42, summary.generation());
        assertEquals(3, summary.pipelineCalls());
        assertTrue(summary.wallNanos() >= summary.pipelineNanos());
        assertTrue(summary.pipelineNanos() > 0);
        assertTrue(summary.outsidePrecompileNanos() >= 0);
    }

    @Test
    void disabledScopeDoesNotMeasureCalls() {
        var scope = PipelinePrewarmTrace.begin(44, false);
        PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> true);
        scope.close();
        assertNull(scope.summary());
    }

    @Test
    void recordsInvalidResultsAndThrownFailures() {
        PipelinePrewarmTrace.Summary summary;
        var scope = PipelinePrewarmTrace.begin(45, true);
        PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> false);
        try {
            PipelinePrewarmTrace.measure(() -> { throw new IllegalStateException("compile failed"); });
        } catch (IllegalStateException expected) { }
        scope.close();
        summary = scope.summary();
        assertEquals(2, summary.pipelineCalls());
        assertEquals(1, summary.invalidPipelines());
        assertEquals(1, summary.thrownFailures());
    }

    @Test
    void groupsEquivalentPipelineSemanticsButKeepsRenderStateAndSourceIdentityDistinct() {
        var first = pipeline("test:first", false);
        var second = pipeline("test:second", false);
        var changedState = pipeline("test:third", true);
        Object shaderSource = (com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource) (id, type) -> "shader";
        var scope = PipelinePrewarmTrace.begin(46, true);
        PipelinePrewarmTrace.measure(first, null, () -> (LumenCompiledPipeline) () -> true);
        PipelinePrewarmTrace.measure(second, null, () -> (LumenCompiledPipeline) () -> true);
        PipelinePrewarmTrace.measure(changedState, null, () -> (LumenCompiledPipeline) () -> true);
        PipelinePrewarmTrace.measure(pipeline("test:fourth", false), shaderSource,
                () -> (LumenCompiledPipeline) () -> true);
        scope.close();
        var summary = scope.summary();
        assertEquals(4, summary.pipelineCalls());
        assertEquals(3, summary.semanticGroups());
        assertEquals(1, summary.semanticRepeatedCalls());
        assertEquals(4, summary.distinctPipelineObjects());
        assertEquals(4, summary.shaderGroups());
        assertEquals(4, summary.shaderRepeatedCalls());
    }

    @Test
    void suspendedTraceDoesNotCollectOtherRenderFramesOrEraseTheirScope() {
        var scope = PipelinePrewarmTrace.begin(56, true);
        PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> true);
        scope.pause();
        var other = PipelinePrewarmTrace.begin(57, true);
        PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> false);
        other.close();
        scope.resume();
        PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> true);
        scope.pause();
        var next = PipelinePrewarmTrace.begin(58, true);
        scope.close();
        PipelinePrewarmTrace.measure(() -> (LumenCompiledPipeline) () -> true);
        next.close();
        assertEquals(2, scope.summary().pipelineCalls());
        assertEquals(0, scope.summary().invalidPipelines());
        assertEquals(1, other.summary().invalidPipelines());
        assertEquals(1, next.summary().pipelineCalls());
        assertTrue(scope.summary().wallNanos() >= scope.summary().pipelineNanos());
    }

    private static LumenRenderPipeline pipeline(String location, boolean cull) {
        return LumenRenderPipeline.builder()
                .withLocation(Identifier.parse(location))
                .withVertexShader(Identifier.parse("lumenfx:test_vertex"))
                .withFragmentShader(Identifier.parse("lumenfx:test_fragment"))
                .withCull(cull)
                .build();
    }
}
