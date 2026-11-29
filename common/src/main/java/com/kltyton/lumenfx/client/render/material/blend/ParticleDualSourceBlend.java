package com.kltyton.lumenfx.client.render.material.blend;

import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import java.lang.ref.WeakReference;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;

/** Selects the native dual-source blend only where the current device can provide it. */
public final class ParticleDualSourceBlend {
    // Identity marks just the LumenFX blend state whose destination factor is sourced from output index 1.
    public static final LumenBlendFunction SCENE = new LumenBlendFunction(LumenBlendFactor.ONE, LumenBlendFactor.SRC_COLOR,
            LumenBlendFactor.ONE, LumenBlendFactor.SRC_ALPHA);
    public static final LumenBlendFunction SEPARATE = new LumenBlendFunction(LumenBlendFactor.ONE, LumenBlendFactor.SRC_COLOR,
            LumenBlendFactor.ZERO, LumenBlendFactor.ONE);
    private static WeakReference<LumenGpuDevice> lastDevice = new WeakReference<>(null);
    private static boolean lastSupport;

    private ParticleDualSourceBlend() { }

    public static boolean supported(LumenGpuDevice device) {
        if (lastDevice.get() != device) {
            lastSupport = query(device);
            lastDevice = new WeakReference<>(device);
        }
        return lastSupport;
    }

    private static boolean query(LumenGpuDevice device) {
        if (device.isOpenGl()) {
            return GL.getCapabilities().OpenGL33 && GL33C.glGetInteger(GL33C.GL_MAX_DUAL_SOURCE_DRAW_BUFFERS) > 0;
        }
        if (device.isVulkan()) {
            var bridge = LumenVulkanBridge.get();
            return bridge != null && bridge.supportsDualSourceBlend(device);
        }
        return false;
    }
}
