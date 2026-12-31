package com.kltyton.lumenfx.client.resource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TexturePrepareBatchTest {
    @Test
    void successfulUploadConsumesEveryEntryInOrder() {
        Map<String, Integer> prepared = new LinkedHashMap<>();
        prepared.put("first", 1);
        prepared.put("second", 2);
        var uploaded = new java.util.ArrayList<String>();

        TexturePrepareBatch.consume(prepared, (id, ignored) -> uploaded.add(id));

        assertEquals(List.of("first", "second"), uploaded);
        assertTrue(prepared.isEmpty(), "Uploaded prepared payloads must no longer be strongly held by the candidate map");
    }

    @Test
    void failedUploadConsumesTheAttemptedEntryAndPropagatesFailure() {
        Map<String, Integer> prepared = new LinkedHashMap<>();
        prepared.put("first", 1);
        prepared.put("second", 2);
        var failure = new IllegalStateException("upload failed");

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> TexturePrepareBatch.consume(prepared, (id, ignored) -> { throw failure; })));
        assertEquals(Map.of("second", 2), prepared,
                "A failed apply discards the candidate; entries after the failed attempt remain untouched");
    }
}
