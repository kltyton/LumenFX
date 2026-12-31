package com.kltyton.lumenfx.client.resource.texture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

final class EncodedTextureDataTest {
    private static TextureMetadata metadata() {
        return new TextureMetadata(4, 4, true, TextureMetadata.MipMode.NATIVE_BUILD, 0, 0, true, false, true,
                TextureMetadata.Address.WRAP, TextureMetadata.Address.WRAP,
                TextureMetadata.FilterMode.LINEAR, TextureMetadata.FilterMode.LINEAR, 1,
                "test", "native", "BC7", "", "test:mip", false,
                new TextureMetadata.SourceInput("test:source", "0".repeat(64)));
    }

    private static ByteBuffer encoded(byte[] digest, boolean trailing) {
        ByteBuffer data = ByteBuffer.allocate(4 + 4 + 32 + 4 + 4 + 3 + 4 + 4 + 4 + 4 + 12 + 16 + (trailing ? 1 : 0))
                .order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(0x5254464c).putInt(3).put(digest).putInt(1);
        data.putInt(3).put(new byte[]{'B', 'C', '7'}).putInt(1).putInt(1).putInt(1).putInt(1);
        data.putInt(4).putInt(4).putInt(16);
        for (int i = 0; i < 16; i++) data.put((byte) i);
        if (trailing) data.put((byte) 99);
        return data.flip();
    }

    @Test
    void deferredStorageReturnsReadOnlyHeapMipSliceAfterFullValidation() {
        byte[] digest = new byte[32];
        var deferred = EncodedTextureData.read(encoded(digest, false), metadata(), digest, 1, false, false);
        var direct = EncodedTextureData.read(encoded(digest, false), metadata(), digest, 1, false);

        assertFalse(deferred.mips().getFirst().isDirect());
        assertTrue(deferred.mips().getFirst().isReadOnly());
        assertEquals(ByteOrder.LITTLE_ENDIAN, deferred.mips().getFirst().order());
        assertTrue(direct.mips().getFirst().isDirect());
        assertEquals(16, deferred.mips().getFirst().remaining());
        assertEquals((byte) 15, deferred.mips().getFirst().get(15));
        assertThrows(IllegalArgumentException.class,
                () -> EncodedTextureData.read(encoded(digest, true), metadata(), digest, 1, false, false));
    }
}
