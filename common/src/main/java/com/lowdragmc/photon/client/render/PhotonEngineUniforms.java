/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.util.Objects;

/**
 * The {@code PhotonEngine} block ({@code include/engine.glsl}): the 1.21 {@code U_*} uniforms plus depth conventions.
 * One shared buffer re-uploaded per view; {@code writeToBuffer} is ordered with the recorded commands on both
 * backends, so each view's draws see its own values. Uploads must happen outside a render pass.
 */
public final class PhotonEngineUniforms {

    public static final String UBO_NAME = "PhotonEngine";

    /** mat4 + mat4 + vec4 + vec4 + vec4. */
    private static final int STD140_SIZE = 176;
    private static LumenGpuBuffer buffer;
    private static LumenGpuBuffer legacyBuffer;
    private static final Matrix4f FORWARD_PROJECTION = new Matrix4f();
    private static final Matrix4f INVERSE_FORWARD_PROJECTION = new Matrix4f();

    private static final Matrix4f INVERSE_PROJECTION = new Matrix4f();
    private static final Matrix4f INVERSE_VIEW = new Matrix4f();
    private static final Vector4f SCRATCH = new Vector4f();

    private static float zNear = 0.05f;
    private static float zFar = 1000f;

    private PhotonEngineUniforms() {
    }

    /** Near plane of the current view, for effects that linearise depth. */
    public static float zNear() {
        return zNear;
    }

    public static float zFar() {
        return zFar;
    }

    /** {@code ndcZ = depth * scale + bias}: (1, 0) for a [0,1] clip range, else (2, -1). */
    public static float depthZScale() {
        return LumenGpu.getDevice().getDeviceInfo().isZZeroToOne() ? 1f : 2f;
    }

    public static float depthZBias() {
        return LumenGpu.getDevice().getDeviceInfo().isZZeroToOne() ? 0f : -1f;
    }

    /**
     * Unprojects both ends of the depth range, which holds for reverse-Z, either NDC range and orthographic views
     * (JOML's {@code perspectiveNear/Far} assume forward-Z GL).
     */
    private static void captureDepthRange(Matrix4fc inverseProjection) {
        var a = eyeDistance(inverseProjection, 0f);
        var b = eyeDistance(inverseProjection, 1f);
        var near = Math.min(a, b);
        var far = Math.max(a, b);
        if (Float.isFinite(near) && Float.isFinite(far) && far > near && near >= 0f) {
            zNear = near;
            zFar = far;
        }
    }

    private static float eyeDistance(Matrix4fc inverseProjection, float depth) {
        var ndcZ = depth * depthZScale() + depthZBias();
        inverseProjection.transform(SCRATCH.set(0f, 0f, ndcZ, 1f));
        return -SCRATCH.z / SCRATCH.w;
    }

    public static LumenGpuBufferSlice currentSlice() {
        return Objects.requireNonNull(buffer, "Particle camera has not been prepared").slice();
    }

    /**
     * The block for legacy (forward-Z) custom shaders: {@code U_InverseProjectionMatrix} inverts the forward GL
     * projection, matching the {@code 1 - depth} of {@code PhotonSceneCapture.legacyDepth}.
     */
    public static LumenGpuBufferSlice legacySlice() {
        return Objects.requireNonNull(legacyBuffer, "Legacy particle camera has not been prepared").slice();
    }

    /** {@code viewRotation} is camera-relative, as the 1.21 shaders expect. */
    public static void update(Matrix4fc projection, Matrix4fc viewRotation, Vector3fc cameraPos,
                              float viewportWidth, float viewportHeight) {
        LumenGpu.assertOnRenderThread();
        if (buffer == null) {
            buffer = LumenGpu.getDevice().createBuffer(
                    () -> "PhotonEngine UBO",
                    LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST,
                    STD140_SIZE);
            legacyBuffer = LumenGpu.getDevice().createBuffer(
                    () -> "PhotonEngine UBO (legacy depth)",
                    LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST,
                    STD140_SIZE);
        }
        projection.invert(INVERSE_PROJECTION);
        viewRotation.invert(INVERSE_VIEW);
        captureDepthRange(INVERSE_PROJECTION);
        DepthConventions.forwardProjection(projection, LumenGpu.getDevice().getDeviceInfo().isZZeroToOne(),
                FORWARD_PROJECTION).invert(INVERSE_FORWARD_PROJECTION);
        write(buffer, INVERSE_PROJECTION, depthZScale(), depthZBias(), cameraPos, viewportWidth, viewportHeight);
        // the legacy convention is GL's whatever the device's clip range: NDC z = depth * 2 - 1
        write(legacyBuffer, INVERSE_FORWARD_PROJECTION, 2f, -1f, cameraPos, viewportWidth, viewportHeight);
    }

    private static void write(LumenGpuBuffer target, Matrix4fc inverseProjection, float zScale, float zBias,
                              Vector3fc cameraPos, float viewportWidth, float viewportHeight) {
        var bytes = MemoryUtil.memAlloc(STD140_SIZE);
        try {
            LumenStd140Builder.intoBuffer(bytes)
                    .putMat4f(inverseProjection)
                    .putMat4f(INVERSE_VIEW)
                    .putVec4(cameraPos.x(), cameraPos.y(), cameraPos.z(), 1)
                    .putVec4(0, 0, viewportWidth, viewportHeight)
                    .putVec4(zScale, zBias, zNear, zFar);
            bytes.rewind();
            LumenGpu.getDevice().createCommandEncoder().writeToBuffer(target.slice(), bytes);
        } finally {
            MemoryUtil.memFree(bytes);
        }
    }
}
