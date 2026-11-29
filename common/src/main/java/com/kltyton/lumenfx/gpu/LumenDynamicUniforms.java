package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/** Per-draw DynamicTransforms uniform writer matching MC 26.2 DynamicUniforms / 26.3 DynamicGpuData. */
public final class LumenDynamicUniforms {
    private static final Matrix4fc IDENTITY = new Matrix4f();
    private static final Vector4fc WHITE = new Vector4f(1.0f, 1.0f, 1.0f, 1.0f);
    private static final Vector3fc ZERO = new Vector3f();

    public LumenGpuBufferSlice writeTransform(Matrix4fc modelView) {
        return LumenGpu.writeDynamicTransform(modelView, WHITE, ZERO, IDENTITY);
    }

    public LumenGpuBufferSlice writeTransform(Matrix4fc modelView, Vector4fc colorModulator) {
        return LumenGpu.writeDynamicTransform(modelView, colorModulator, ZERO, IDENTITY);
    }

    public LumenGpuBufferSlice writeTransform(Matrix4fc modelView, Matrix4fc textureMatrix) {
        return LumenGpu.writeDynamicTransform(modelView, WHITE, ZERO, textureMatrix);
    }

    public LumenGpuBufferSlice writeTransform(Matrix4fc modelView, Vector4fc colorModulator,
                                              Vector3fc modelOffset, Matrix4fc textureMatrix) {
        return LumenGpu.writeDynamicTransform(modelView, colorModulator, modelOffset, textureMatrix);
    }
}
