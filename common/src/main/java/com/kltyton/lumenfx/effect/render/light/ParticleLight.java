package com.kltyton.lumenfx.effect.render.light;

import com.kltyton.lumenfx.effect.HighlightMapping;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;

/** Source simple-light data; radius remains in centimeters and position is in host world coordinates. */
public record ParticleLight(long sourcePrimitive, int lightId, Vec3 position, float radius, Vec3 color,
                            float exponent, float inverseExposureBlend, boolean affectsTranslucency,
                            boolean allowMegaLights, boolean megaLightsCastShadows,
                            float volumetricScattering, float specularScale, float diffuseScale,
                            HighlightMapping highlightMapping) {
    public ParticleLight {
        highlightMapping = Objects.requireNonNullElse(highlightMapping, HighlightMapping.OFF);
    }

    public ParticleLight(long sourcePrimitive, int lightId, Vec3 position, float radius, Vec3 color,
                         float exponent, float inverseExposureBlend, boolean affectsTranslucency,
                         boolean allowMegaLights, boolean megaLightsCastShadows,
                         float volumetricScattering, float specularScale, float diffuseScale) {
        this(sourcePrimitive, lightId, position, radius, color, exponent, inverseExposureBlend,
                affectsTranslucency, allowMegaLights, megaLightsCastShadows, volumetricScattering,
                specularScale, diffuseScale, HighlightMapping.OFF);
    }

    public ParticleLight withHighlightMapping(HighlightMapping mapping) {
        HighlightMapping resolved = Objects.requireNonNullElse(mapping, HighlightMapping.OFF);
        if (resolved.equals(highlightMapping)) return this;
        return new ParticleLight(sourcePrimitive, lightId, position, radius, color, exponent, inverseExposureBlend,
                affectsTranslucency, allowMegaLights, megaLightsCastShadows, volumetricScattering,
                specularScale, diffuseScale, resolved);
    }
}
