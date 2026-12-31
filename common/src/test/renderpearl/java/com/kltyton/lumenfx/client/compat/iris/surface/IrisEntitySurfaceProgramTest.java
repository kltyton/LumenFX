package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;

class IrisEntitySurfaceProgramTest {
    @Test
    void firstHandDrawBorrowsOnlyItsOwnPipelinesWhitePixelWithoutAnyDeviceCommands() {
        // There is no RenderSystem or frame-start callback on the cold path in this test.
        var first = view(false);
        var second = view(false);
        for (int slot = 0; slot < 4; slot++) {
            assertSame(first, IrisEntitySurfaceProgram.resolveView(null, slot, () -> first));
            assertSame(second, IrisEntitySurfaceProgram.resolveView(null, slot, () -> second));
        }
        IrisEntitySurfaceProgram.beginFrame(1);
        IrisEntitySurfaceProgram.releaseResources();
    }

    @Test
    void onlyMissingOrClosedMapsUseTheBorrowedWhitePixel() {
        var maps = new GpuTextureView[]{view(false), view(false), view(false), view(false)};
        var binding = new DynamicSurfaceRenderBinding();
        binding.setGpuViews(null, maps[0], maps[1], maps[2], maps[3]);
        for (int slot = 0; slot < maps.length; slot++) {
            assertSame(maps[slot], IrisEntitySurfaceProgram.resolveView(binding, slot,
                    () -> { throw new AssertionError("Unexpected fallback for a live texture"); }));
        }
        var white = view(false);
        binding.setGpuViews(null, null, view(true), maps[2], maps[3]);
        assertSame(white, IrisEntitySurfaceProgram.resolveView(binding, 0, () -> white));
        assertSame(white, IrisEntitySurfaceProgram.resolveView(binding, 1, () -> white));
        assertSame(maps[2], IrisEntitySurfaceProgram.resolveView(binding, 2, () -> white));
        assertSame(maps[3], IrisEntitySurfaceProgram.resolveView(binding, 3, () -> white));
    }

    private static GpuTextureView view(boolean closed) {
        return (GpuTextureView) Proxy.newProxyInstance(GpuTextureView.class.getClassLoader(),
                new Class<?>[]{GpuTextureView.class}, (proxy, method, args) -> {
                    if (method.getName().equals("isClosed")) return closed;
                    throw new AssertionError(method);
                });
    }
}
