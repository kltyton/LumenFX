package com.kltyton.lumenfx.api.client.material;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Immutable evaluated shader payload for a single active {@link MaterialSlotOverlayProfile} draw.
 * Encoded as 7 {@code vec4}s ({@value #STD140_BYTES} bytes) in {@code std140} layout.
 */
public record MaterialSlotOverlayState(
        float strength,
        float normalStrength,
        float normalFresnelPower,
        float vertexFresnelPower,
        float emissiveR,
        float emissiveG,
        float emissiveB,
        float lightmapMix,
        float detailScaleU,
        float detailScaleV,
        float detailScrollU,
        float detailScrollV,
        float dissolveMin,
        float dissolveMax,
        float lightmapFloor,
        float detailChannelR,
        float detailChannelG,
        float detailChannelB,
        float detailChannelA,
        float areaMaskChannelR,
        float areaMaskChannelG,
        float areaMaskChannelB,
        float areaMaskChannelA,
        boolean invertAreaMask,
        boolean translucentAlpha) {

    /** Byte size of the {@code LumenMaterialOverlay} uniform block in {@code std140} layout. */
    public static final int STD140_BYTES = 7 * 4 * Float.BYTES;

    /** Writes the 7 {@code vec4} members of {@code LumenMaterialOverlay} into {@code buffer}. */
    public void writeStd140(ByteBuffer buffer, float timeSeconds) {
        Objects.requireNonNull(buffer, "Uniform byte buffer");
        float safeTime = Float.isFinite(timeSeconds) ? timeSeconds : 0.0f;
        // OverlayStrengthAndFresnel
        buffer.putFloat(Math.max(0.0f, strength));
        buffer.putFloat(normalStrength);
        buffer.putFloat(Math.max(0.01f, normalFresnelPower));
        buffer.putFloat(Math.max(0.01f, vertexFresnelPower));
        // OverlayEmissiveColor
        buffer.putFloat(emissiveR);
        buffer.putFloat(emissiveG);
        buffer.putFloat(emissiveB);
        buffer.putFloat(clamp01(lightmapMix));
        // OverlayDetailUv
        buffer.putFloat(detailScaleU);
        buffer.putFloat(detailScaleV);
        buffer.putFloat(detailScrollU);
        buffer.putFloat(detailScrollV);
        // OverlayDissolveAndFlags
        buffer.putFloat(dissolveMin);
        buffer.putFloat(dissolveMax);
        buffer.putFloat(clamp01(lightmapFloor));
        buffer.putFloat(safeTime);
        // OverlayDetailChannel
        buffer.putFloat(detailChannelR);
        buffer.putFloat(detailChannelG);
        buffer.putFloat(detailChannelB);
        buffer.putFloat(detailChannelA);
        // OverlayAreaMaskChannel
        buffer.putFloat(areaMaskChannelR);
        buffer.putFloat(areaMaskChannelG);
        buffer.putFloat(areaMaskChannelB);
        buffer.putFloat(areaMaskChannelA);
        // OverlayFlags
        buffer.putFloat(invertAreaMask ? 1.0f : 0.0f);
        buffer.putFloat(translucentAlpha ? 1.0f : 0.0f);
        buffer.putFloat(0.0f);
        buffer.putFloat(0.0f);
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
