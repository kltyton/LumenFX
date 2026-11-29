/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.lowdragmc.photon.client.render.PhotonRenderKey;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@code PhotonMaterial} std140 block (the 1.21 per-material uniforms). Values are part of the PhotonRenderKey
 * identity, so each distinct combination gets one immutable buffer, bound per draw by {@code PhotonWorldRenderState}.
 */
public final class PhotonMaterialUniforms {

    public static final String UBO_NAME = "PhotonMaterial";

    /** std140 layout mirrors the fsh PhotonMaterial block (1.21 member names): vec4 HDR;
     *  vec4 U_SpriteUV (RAW corners u0,v0,u1,v1 — 1.21 semantics); float DiscardThreshold;
     *  int HDRMode; float Bits; float LitIntensity; vec4 SoftParticleParams = 64 B.
     *  <p>
     *  {@code SoftParticleParams} is {@code (distance, power, alphaOnly, enabled)}. {@code LitIntensity} is
     *  {@code LitParticles.blockIntensity()}: above 0 the material is lit, which also compiles {@code PHOTON_LIT}
     *  into its pipeline. */
    public record Values(float hdrR, float hdrG, float hdrB, float hdrA,
                         float spriteU, float spriteV, float spriteUScale, float spriteVScale,
                         float discardThreshold, float hdrMode, float pixelBits,
                         float softDistance, float softPower, float softAlphaOnly, float softEnabled,
                         float litIntensity) {
        public static final Values DEFAULT = new Values(0, 0, 0, 1, 0, 0, 1, 1, 0.1f, 0, 0,
                1, 1, 0, 0, 0);

        /** The 11-arg form, for callers with no soft-particle settings (wireframe, tests). */
        public Values(float hdrR, float hdrG, float hdrB, float hdrA,
                      float spriteU, float spriteV, float spriteUScale, float spriteVScale,
                      float discardThreshold, float hdrMode, float pixelBits) {
            this(hdrR, hdrG, hdrB, hdrA, spriteU, spriteV, spriteUScale, spriteVScale,
                    discardThreshold, hdrMode, pixelBits, 1, 1, 0, 0, 0);
        }

        public static Values of(Vector4f hdr, float discardThreshold, float hdrMode, float pixelBits,
                                float[] soft, float litIntensity) {
            return new Values(hdr.x, hdr.y, hdr.z, hdr.w, 0, 0, 1, 1, discardThreshold, hdrMode, pixelBits,
                    soft[0], soft[1], soft[2], soft[3], litIntensity);
        }

        /** Sprite-atlas variant: [0,1] particle UVs remap into the sprite's atlas window. */
        public static Values ofSprite(Vector4f hdr, float discardThreshold, float hdrMode,
                                      float u0, float v0, float u1, float v1, float[] soft, float litIntensity) {
            return new Values(hdr.x, hdr.y, hdr.z, hdr.w, u0, v0, u1, v1, discardThreshold, hdrMode, 0,
                    soft[0], soft[1], soft[2], soft[3], litIntensity);
        }

        /** Whether the fade is on, which is what makes the material declare the scene-depth sampler. */
        public boolean usesSoftParticles() {
            return softEnabled > 0.5f;
        }

        /** Whether the dynamic lights reach it, which is what makes the material declare them. */
        public boolean usesLitParticles() {
            return litIntensity > 0f;
        }
    }

    private static final int STD140_SIZE = 64;
    private static final Map<Values, LumenGpuBufferSlice> BUFFERS = new ConcurrentHashMap<>();
    /** PhotonRenderKey identity → its material uniform slice; entries live as long as the PhotonRenderKey cache. */
    private static final Map<PhotonRenderKey, LumenGpuBufferSlice> BY_RENDER_TYPE = new ConcurrentHashMap<>();

    private PhotonMaterialUniforms() {
    }

    /** Associate a freshly created PhotonRenderKey with its (already or lazily uploaded) uniform buffer.
     *  Must run on the render thread outside an open render pass (extraction qualifies). */
    public static void associate(PhotonRenderKey renderType, Values values) {
        BY_RENDER_TYPE.put(renderType, BUFFERS.computeIfAbsent(values, PhotonMaterialUniforms::upload));
    }

    /** The slice to bind as {@code PhotonMaterial} for this PhotonRenderKey's draw, or null for foreign types. */
    @Nullable
    public static LumenGpuBufferSlice sliceFor(PhotonRenderKey renderType) {
        return BY_RENDER_TYPE.get(renderType);
    }

    /** The (lazily uploaded) slice for raw values — instanced draws bind without a PhotonRenderKey. */
    public static LumenGpuBufferSlice sliceFor(Values values) {
        return BUFFERS.computeIfAbsent(values, PhotonMaterialUniforms::upload);
    }

    private static LumenGpuBufferSlice upload(Values v) {
        LumenGpu.assertOnRenderThread();
        LumenGpuBuffer buffer = LumenGpu.getDevice().createBuffer(
                () -> "PhotonMaterial UBO",
                LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST,
                STD140_SIZE);
        var bytes = MemoryUtil.memAlloc(STD140_SIZE);
        try {
            LumenStd140Builder.intoBuffer(bytes)
                    .putVec4(v.hdrR(), v.hdrG(), v.hdrB(), v.hdrA())
                    .putVec4(v.spriteU(), v.spriteV(), v.spriteUScale(), v.spriteVScale())
                    .putFloat(v.discardThreshold())
                    .putInt((int) v.hdrMode())
                    .putFloat(v.pixelBits())
                    .putFloat(v.litIntensity())
                    // 16-aligned already: lands at 48 and the block ends at 64
                    .putVec4(v.softDistance(), v.softPower(), v.softAlphaOnly(), v.softEnabled());
            bytes.rewind();
            LumenGpu.getDevice().createCommandEncoder().writeToBuffer(buffer.slice(), bytes);
        } finally {
            MemoryUtil.memFree(bytes);
        }
        return buffer.slice();
    }
}
