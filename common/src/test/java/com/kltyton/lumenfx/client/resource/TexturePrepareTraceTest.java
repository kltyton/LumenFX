package com.kltyton.lumenfx.client.resource;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TexturePrepareTraceTest {
    @Test
    void aggregatesPreparationStagesBytesAndFailuresWithoutChangingPreparedCounts() {
        var trace = new TexturePrepareTrace();
        trace.expected(2);
        long read = trace.start(TexturePrepareTrace.Stage.SOURCE_READ_HASH);
        trace.sourceBytes(128);
        trace.add(TexturePrepareTrace.Stage.SOURCE_READ_HASH, read);
        trace.mipBytes(64);
        trace.deduplicated(false);
        trace.deduplicated(true);
        trace.prepared(256, false);
        trace.prepared(0, true);

        var snapshot = trace.snapshot();
        assertEquals(2, snapshot.expected());
        assertEquals(1, snapshot.completed());
        assertEquals(1, snapshot.failed());
        assertEquals(128, snapshot.sourceBytes());
        assertEquals(64, snapshot.mipBytes());
        assertEquals(256, snapshot.decodedMipBytes());
        assertEquals(2, snapshot.dedupEligible());
        assertEquals(1, snapshot.dedupHits());
        assertTrue(snapshot.stageNanos().get(TexturePrepareTrace.Stage.SOURCE_READ_HASH) >= 0);
        assertTrue(snapshot.stageCpuNanos().get(TexturePrepareTrace.Stage.SOURCE_READ_HASH) >= 0);
    }
}
