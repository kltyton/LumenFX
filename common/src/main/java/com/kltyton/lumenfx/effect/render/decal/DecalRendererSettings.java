package com.kltyton.lumenfx.effect.render.decal;


import java.util.Objects;
import org.jspecify.annotations.Nullable;
public record DecalRendererSettings(float screenSizeFade, @Nullable String materialBinding,
                                   @Nullable String invalidDomainMaterial, String materialVariant) {
    public static final DecalRendererSettings DEFAULT = new DecalRendererSettings(0);
    public DecalRendererSettings(float screenSizeFade) { this(screenSizeFade, null, null); }
    public DecalRendererSettings(float screenSizeFade, @Nullable String materialBinding,
                                @Nullable String invalidDomainMaterial) {
        this(screenSizeFade, materialBinding, invalidDomainMaterial, "decal");
    }

    public DecalRendererSettings {
        if (!Float.isFinite(screenSizeFade)) throw new IllegalArgumentException("Invalid Niagara decal screen fade");
        Objects.requireNonNull(materialVariant);
        if (materialBinding != null && invalidDomainMaterial == null)
            throw new IllegalArgumentException("A bound decal material requires the engine default for invalid material domains");
    }
}
