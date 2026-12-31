package com.kltyton.lumenfx.client.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.resource.texture.PreparedTexture;
import com.kltyton.lumenfx.client.resource.texture.TextureMetadata;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import net.minecraft.resources.Identifier;

final class EffectTexturePrepareBatchTest {
    private static TextureMetadata metadata(TextureMetadata.MipMode mode, String mipData) {
        return new TextureMetadata(512, 512, true, mode, 0, 0, true, false, true,
                TextureMetadata.Address.WRAP, TextureMetadata.Address.WRAP,
                TextureMetadata.FilterMode.LINEAR, TextureMetadata.FilterMode.LINEAR, 1,
                "test", "native", "BC7", "", mipData, false,
                new TextureMetadata.SourceInput("test:source", "0".repeat(64)));
    }

    private static PreparedTexture texture(String id, TextureMetadata.MipMode mode, String mipData, byte fill) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(1024 * 1024).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        while (bytes.hasRemaining()) bytes.put(fill);
        bytes.flip();
        return new PreparedTexture(Identifier.parse(id), metadata(mode, mipData), List.of(bytes));
    }

    @Test
    void sharesOnlyByteIdenticalNativeMipStorageAndKeepsPerTextureViews() {
        var first = texture("test:first.png", TextureMetadata.MipMode.NATIVE_BUILD, "test:first.lftr", (byte) 7);
        var duplicate = texture("test:duplicate.png", TextureMetadata.MipMode.NATIVE_BUILD, "test:duplicate.lftr", (byte) 7);
        var different = texture("test:different.png", TextureMetadata.MipMode.NATIVE_BUILD, "test:different.lftr", (byte) 8);
        var ordinary = texture("test:ordinary.png", TextureMetadata.MipMode.SIMPLE_AVERAGE, "test:ordinary.lftr", (byte) 7);

        var result = EffectResources.shareNativeMipStorage(List.of(
                new EffectResources.TexturePrepareResult(first, null),
                new EffectResources.TexturePrepareResult(duplicate, null),
                new EffectResources.TexturePrepareResult(different, null),
                new EffectResources.TexturePrepareResult(ordinary, null)), new HashMap<>());

        var preparedFirst = result.get(0).texture();
        var preparedDuplicate = result.get(1).texture();
        assertEquals(Identifier.parse("test:first.png"), preparedFirst.id());
        assertEquals("test:duplicate.lftr", preparedDuplicate.metadata().mipData());
        assertNotSame(preparedFirst.mips().get(0), preparedDuplicate.mips().get(0));
        assertTrue(preparedFirst.mips().get(0).isReadOnly());
        assertTrue(preparedDuplicate.mips().get(0).isReadOnly());
        assertEquals(java.nio.ByteOrder.LITTLE_ENDIAN, preparedFirst.mips().get(0).order());
        assertEquals(java.nio.ByteOrder.LITTLE_ENDIAN, preparedDuplicate.mips().get(0).order());
        assertThrows(java.nio.ReadOnlyBufferException.class, () -> preparedFirst.mips().get(0).put(0, (byte) 1));
        preparedFirst.mips().get(0).position(32);
        assertEquals(0, preparedDuplicate.mips().get(0).position(), "each ID gets an independent cursor");
        assertTrue(result.get(2).texture().mips().get(0).isReadOnly(), "native mip storage is immutable after preparation");
        assertEquals((byte) 8, result.get(2).texture().mips().get(0).get(0), "different bytes remain distinct");
        assertFalse(result.get(3).texture().mips().get(0).isReadOnly(), "non-native mips are not deduplicated");
    }

    @Test
    void materializesOnlyUniqueHeapNativeMipStorageAndKeepsNonEligibleUploadsDirect() {
        var first = heapTexture("test:heap-first.png", TextureMetadata.MipMode.NATIVE_BUILD,
                "test:heap-first.lftr", (byte) 11, 1024 * 1024);
        var duplicate = heapTexture("test:heap-duplicate.png", TextureMetadata.MipMode.NATIVE_BUILD,
                "test:heap-duplicate.lftr", (byte) 11, 1024 * 1024);
        var small = heapTexture("test:heap-small.png", TextureMetadata.MipMode.NATIVE_BUILD,
                "test:heap-small.lftr", (byte) 12, 64);

        var result = EffectResources.shareNativeMipStorage(List.of(
                new EffectResources.TexturePrepareResult(first, null),
                new EffectResources.TexturePrepareResult(duplicate, null),
                new EffectResources.TexturePrepareResult(small, null)), new HashMap<>());

        assertTrue(result.get(0).texture().mips().get(0).isDirect());
        assertTrue(result.get(0).texture().mips().get(0).isReadOnly());
        assertTrue(result.get(1).texture().mips().get(0).isDirect());
        assertTrue(result.get(1).texture().mips().get(0).isReadOnly());
        assertTrue(result.get(2).texture().mips().get(0).isDirect());
        assertEquals((byte) 11, result.get(1).texture().mips().get(0).get(0));
        assertEquals((byte) 12, result.get(2).texture().mips().get(0).get(0));
    }

    private static PreparedTexture heapTexture(String id, TextureMetadata.MipMode mode, String mipData,
                                               byte fill, int size) {
        byte[] bytes = new byte[size];
        java.util.Arrays.fill(bytes, fill);
        ByteBuffer view = ByteBuffer.wrap(bytes).asReadOnlyBuffer().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        return new PreparedTexture(Identifier.parse(id), metadata(mode, mipData), List.of(view));
    }

    private static PreparedTexture chain(String name, int first, int second, byte last) {
        var a = ByteBuffer.wrap(new byte[first]);
        var b = ByteBuffer.wrap(new byte[second]);
        b.put(second - 1, last);
        return new PreparedTexture(Identifier.parse("test:" + name + ".png"),
                metadata(TextureMetadata.MipMode.NATIVE_BUILD, "test:" + name + ".lftr"), List.of(a, b));
    }

    @Test
    void sharesAt64KiBOfSelectedLevelsAndKeepsTinyAndLayeredPathsSeparate() {
        var candidates = new HashMap<String, List<PreparedTexture>>();
        var exact = chain("exact", 48 * 1024, 16 * 1024, (byte) 1);
        var below = chain("below", 48 * 1024, 16 * 1024, (byte) 1);
        below.mips().get(0).position(1);
        var array = new PreparedTexture(exact.id(), exact.metadata(), exact.mips(), 2);
        var results = EffectResources.shareNativeMipStorage(List.of(
                new EffectResources.TexturePrepareResult(below, null),
                new EffectResources.TexturePrepareResult(exact, null),
                new EffectResources.TexturePrepareResult(array, null)), candidates);
        assertEquals(1, candidates.size());
        assertEquals(exact.id(), candidates.values().iterator().next().get(0).id());
        assertEquals(48 * 1024 - 1, results.get(0).texture().mips().get(0).remaining());
        assertEquals(1, below.mips().get(0).position());
        assertEquals(2, results.get(2).texture().arrayLayers());
        for (int i = 0; i < results.size(); i++) {
            for (var mip : results.get(i).texture().mips()) {
                assertTrue(mip.isDirect());
                assertEquals(i == 1, mip.isReadOnly());
            }
        }
    }

    @Test
    void sameFingerprintStillRequiresMatchingBytesAndLevelBoundaries() {
        var candidates = new HashMap<String, List<PreparedTexture>>();
        var first = chain("first", 57344, 8192, (byte) 3);
        var lastByte = chain("different", 57344, 8192, (byte) 7);
        var split = chain("split", 57345, 8191, (byte) 3);
        for (var texture : List.of(first, lastByte, split, first)) {
            var result = EffectResources.shareNativeMipStorage(
                    new EffectResources.TexturePrepareResult(texture, null, "forced"), candidates).texture();
            assertEquals(texture.mips(), result.mips());
        }
        assertEquals(3, candidates.getOrDefault("forced", List.of()).size());
    }

    @Test
    void workersShareWithinOnePreparationWithoutSharingCursorsOrResourceIds() throws Exception {
        var candidates = new HashMap<String, List<PreparedTexture>>();
        var pool = Executors.newFixedThreadPool(4);
        var jobs = new ArrayList<Future<PreparedTexture>>();
        try {
            for (int i = 0; i < 16; i++) {
                String name = "worker-" + i;
                jobs.add(pool.submit(() -> EffectResources.shareNativeMipStorage(
                        new EffectResources.TexturePrepareResult(chain(name, 65536, 21844, (byte) 1), null),
                        candidates).texture()));
            }
            // Upload begins only after all workers have finished consulting the shared candidate map.
            var prepared = new ArrayList<PreparedTexture>();
            for (var job : jobs) prepared.add(job.get());
            for (int i = 0; i < prepared.size(); i++) {
                var texture = prepared.get(i);
                assertEquals("test:worker-" + i + ".lftr", texture.metadata().mipData());
                for (var mip : texture.mips()) {
                    assertTrue(mip.isDirect() && mip.isReadOnly());
                    assertEquals(0, mip.position());
                    mip.position(1);
                }
            }
            assertEquals(1, candidates.size());
            assertEquals(1, candidates.values().iterator().next().size());
            var next = new HashMap<String, List<PreparedTexture>>();
            var reloaded = EffectResources.shareNativeMipStorage(new EffectResources.TexturePrepareResult(
                    chain("worker-0", 65536, 21844, (byte) 7), null), next);
            assertEquals((byte) 7, reloaded.texture().mips().get(1).get(21843));
            assertEquals(1, next.size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void workerErrorsAreRethrownWithoutWrapping() {
        var failure = new AssertionError("worker failure");
        var observed = org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> EffectResources.rethrowTexturePrepareFailure(failure));
        assertSame(failure, observed);
    }
}
