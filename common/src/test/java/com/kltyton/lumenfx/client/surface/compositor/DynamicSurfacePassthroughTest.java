package com.kltyton.lumenfx.client.surface.compositor;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.RenderPipelines;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicSurfacePassthroughTest {
    @Test
    void vanillaBlitKeepsAllFourUnormChannelsWithoutBlending() {
        var pipeline = RenderPipelines.TRACY_BLIT;
        assertEquals("minecraft:core/screenquad", pipeline.getVertexShader().toString());
        assertEquals("minecraft:core/blit_screen", pipeline.getFragmentShader().toString());
        var color = pipeline.getColorTargetState();
        assertEquals(GpuFormat.RGBA8_UNORM, color.format());
        assertEquals(15, color.writeMask());
        assertTrue(color.blendFunction().isEmpty());
    }

    @Test
    void renderPearlProxyRejectsDetachedOrClosedImagesAndNeverOwnsTheHostTexture() {
        var proxy = new NonOwningSurfaceTexture();
        assertFalse(proxy.isAttached());
        // RenderPearl exposes these as interfaces. Earlier Blaze3D uses concrete GL classes.
        if (!GpuTexture.class.isInterface() || !GpuTextureView.class.isInterface()) return;
        var textureClosed = new AtomicBoolean();
        var viewClosed = new AtomicBoolean();
        var texture = tracked(GpuTexture.class, textureClosed);
        var view = tracked(GpuTextureView.class, viewClosed);
        proxy.attach(texture, null);
        assertFalse(proxy.isAttached());
        proxy.attach(texture, view);
        assertTrue(proxy.isAttached());
        proxy.close();
        assertTrue(proxy.isAttached());
        viewClosed.set(true);
        assertFalse(proxy.isAttached());
        viewClosed.set(false);
        textureClosed.set(true);
        assertFalse(proxy.isAttached());
        proxy.attach(null, null);
        assertFalse(proxy.isAttached());
    }

    private static <T> T tracked(Class<T> type, AtomicBoolean closed) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (method.getName().equals("isClosed")) return closed.get();
                    throw new AssertionError("Unexpected access to borrowed image: " + method);
                }));
    }
}
