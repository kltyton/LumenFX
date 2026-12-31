package com.kltyton.lumenfx.gpu.blaze3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import org.junit.jupiter.api.Test;

class Blaze3dFormatTableTest {
    private enum Vanilla { D32_FLOAT, RGBA8_UNORM }
    private enum Extended {
        IRIS_RGB565_UNORM, RGBA8_UNORM, UNRELATED_EXTENSION, IRIS_RGB5A1_UNORM,
        IRIS_RGBA4_UNORM, IRIS_RGB9E5_FLOAT, D32_FLOAT
    }

    @Test
    void ordinaryColorAndDepthWorkWithoutTheOptionalFormats() {
        var table = new Blaze3dFormatTable<>(Vanilla.values());
        assertSame(LumenGpuFormat.RGBA8_UNORM, table.fromNative(Vanilla.RGBA8_UNORM));
        assertSame(Vanilla.D32_FLOAT, table.toNative(LumenGpuFormat.D32_FLOAT));
        assertThrows(IllegalArgumentException.class, () -> table.toNative(LumenGpuFormat.RGB565_UNORM));
    }

    @Test
    void onlyAnActualRequestForAnUnknownExtensionFails() {
        var table = new Blaze3dFormatTable<>(Extended.values());
        assertSame(Extended.RGBA8_UNORM, table.toNative(LumenGpuFormat.RGBA8_UNORM));
        assertThrows(IllegalArgumentException.class, () -> table.fromNative(Extended.UNRELATED_EXTENSION));
        assertSame(LumenGpuFormat.D32_FLOAT, table.fromNative(Extended.D32_FLOAT));
        verify(table, Extended.IRIS_RGB565_UNORM, LumenGpuFormat.RGB565_UNORM, 2, 36194, 6407, 33635);
        verify(table, Extended.IRIS_RGB5A1_UNORM, LumenGpuFormat.RGB5A1_UNORM, 2, 32855, 32993, 33638);
        verify(table, Extended.IRIS_RGBA4_UNORM, LumenGpuFormat.RGBA4_UNORM, 2, 32854, 6408, 32819);
        verify(table, Extended.IRIS_RGB9E5_FLOAT, LumenGpuFormat.RGB9E5_FLOAT, 4, 35901, 6407, 35902);
    }

    // Expected packed pixel layout from the Iris 1.12.3 MixinGlConst callbacks.
    private static void verify(Blaze3dFormatTable<Extended> table, Extended host, LumenGpuFormat format,
            int bytes, int internal, int external, int type) {
        assertSame(format, table.fromNative(host));
        assertSame(host, table.toNative(format));
        assertEquals(bytes, format.blockSize());
        assertEquals(internal, format.glInternalFormat());
        assertEquals(external, format.glExternalFormat());
        assertEquals(type, format.glType());
    }
}
