package com.kltyton.lumenfx.client.compat.vibrant;

import org.jspecify.annotations.Nullable;

/**
 * Parsed representation of a Minecraft Vibrant Visuals / Bedrock PBR {@code .texture_set.json}
 * descriptor, supporting {@code color}, {@code metalness_emissive_roughness} (MER),
 * {@code metalness_emissive_roughness_subsurface} (MERS), {@code normal}, and {@code heightmap}.
 */
public record VibrantTextureSet(
        String formatVersion,
        @Nullable Channel color,
        @Nullable Channel mer,
        @Nullable Channel mers,
        @Nullable String normalTexture,
        @Nullable String heightmapTexture,
        float metalness,
        float emissive,
        float roughness,
        float subsurface
) {
    /** Either a texture path reference or a uniform RGBA/MER/MERS numeric constant (normalized 0..1). */
    public record Channel(@Nullable String textureName, float @Nullable [] uniformValues) {
        public boolean isTexture() { return textureName != null && !textureName.isBlank(); }
        public boolean isUniform() { return uniformValues != null && uniformValues.length > 0; }
        public float @Nullable [] uniformValues() {
            return uniformValues == null ? null : uniformValues.clone();
        }
    }

    public @Nullable Channel effectiveMerChannel() {
        return mers != null ? mers : mer;
    }

    public boolean hasEmissive() {
        return emissive > 0.01f || (effectiveMerChannel() != null && effectiveMerChannel().isTexture());
    }

    public boolean hasSubsurface() {
        return subsurface > 0.01f || (mers != null && mers.isTexture());
    }

    public boolean hasNormalOrHeight() {
        return (normalTexture != null && !normalTexture.isBlank())
                || (heightmapTexture != null && !heightmapTexture.isBlank());
    }
}
