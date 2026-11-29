package com.kltyton.lumenfx.client.render.light.shadow;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import java.util.OptionalDouble;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;

/** Source cubemap PCF uses bilinear clamp and a strict-less comparison with reverse-Z depths. */
public final class PointShadowSampler {
    private static final ThreadLocal<Boolean> CREATION = new ThreadLocal<>();
    private PointShadowSampler() { }

    public static LumenGpuSampler create() {
        LumenGpu.assertOnRenderThread();
        Boolean previous = CREATION.get();
        CREATION.set(true);
        LumenGpuSampler sampler;
        try {
            sampler = LumenGpu.getDevice().createSampler(LumenAddressMode.CLAMP_TO_EDGE, LumenAddressMode.CLAMP_TO_EDGE,
                    LumenFilterMode.LINEAR, LumenFilterMode.LINEAR, 1, OptionalDouble.of(0));
        } finally {
            if (previous == null) CREATION.remove();
            else CREATION.set(previous);
        }
        int glId = sampler.glHandle();
        if (glId != 0) {
            try {
                GL33C.glSamplerParameteri(glId, GL14C.GL_TEXTURE_COMPARE_MODE, GL30C.GL_COMPARE_REF_TO_TEXTURE);
                GL33C.glSamplerParameteri(glId, GL14C.GL_TEXTURE_COMPARE_FUNC, GL11C.GL_LESS);
                GL33C.glSamplerParameteri(glId, GL12C.GL_TEXTURE_WRAP_R, GL12C.GL_CLAMP_TO_EDGE);
                GL33C.glSamplerParameteri(glId, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
            } catch (RuntimeException | Error failure) {
                sampler.close();
                throw failure;
            }
        }
        return sampler;
    }

    public static boolean isCreating() {
        return Boolean.TRUE.equals(CREATION.get());
    }
}
