package com.kltyton.lumenfx.api.client.material;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.Association;
import java.util.Objects;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Immutable generic configuration describing how a mesh overlay pass reads runtime scalar and
 * vector parameters from {@link MaterialSlotParameters} and shades an existing Minecraft entity or
 * item mesh (preserving first-person and third-person transforms, lighting, and depth occlusion).
 */
public final class MaterialSlotOverlayProfile {
    public static final Identifier DEFAULT_FLAT_NORMAL_MAP = LumenFx.id("textures/misc/flat_normal.png");
    public static final Identifier DEFAULT_WHITE_TEXTURE = LumenFx.id("textures/misc/white.png");
    public static final String DEFAULT_STRENGTH_PARAMETER = "EffectOverallStrength";

    private final int slotIndex;
    private final int layerIndex;
    private final Association association;
    private final String strengthParameter;
    private final float defaultStrength;
    private final float minActiveStrength;

    private final @Nullable String emissiveColorParameter;
    private final @Nullable String normalStrengthParameter;
    private final @Nullable String normalFresnelPowerParameter;
    private final @Nullable String vertexFresnelPowerParameter;
    private final @Nullable String dissolveMinParameter;
    private final @Nullable String dissolveMaxParameter;

    private final Identifier normalMap;
    private final Identifier detailNoiseMap;
    private final Identifier areaMaskMap;

    private final float normalStrength;
    private final float normalFresnelPower;
    private final float vertexFresnelPower;
    private final float emissiveR;
    private final float emissiveG;
    private final float emissiveB;
    private final float emissiveScale;
    private final float detailScaleU;
    private final float detailScaleV;
    private final float detailScrollU;
    private final float detailScrollV;
    private final float dissolveMin;
    private final float dissolveMax;
    private final float detailChannelR;
    private final float detailChannelG;
    private final float detailChannelB;
    private final float detailChannelA;
    private final float areaMaskChannelR;
    private final float areaMaskChannelG;
    private final float areaMaskChannelB;
    private final float areaMaskChannelA;
    private final boolean invertAreaMask;
    private final boolean additive;
    private final boolean doubleSided;
    private final float lightmapMix;
    private final float lightmapFloor;
    private final boolean depthOffset;

    private MaterialSlotOverlayProfile(Builder b) {
        this.slotIndex = b.slotIndex;
        this.layerIndex = b.layerIndex;
        this.association = b.association;
        this.strengthParameter = b.strengthParameter;
        this.defaultStrength = b.defaultStrength;
        this.minActiveStrength = b.minActiveStrength;
        this.emissiveColorParameter = b.emissiveColorParameter;
        this.normalStrengthParameter = b.normalStrengthParameter;
        this.normalFresnelPowerParameter = b.normalFresnelPowerParameter;
        this.vertexFresnelPowerParameter = b.vertexFresnelPowerParameter;
        this.dissolveMinParameter = b.dissolveMinParameter;
        this.dissolveMaxParameter = b.dissolveMaxParameter;
        this.normalMap = b.normalMap != null ? b.normalMap : DEFAULT_FLAT_NORMAL_MAP;
        this.detailNoiseMap = b.detailNoiseMap != null ? b.detailNoiseMap : DEFAULT_WHITE_TEXTURE;
        this.areaMaskMap = b.areaMaskMap != null ? b.areaMaskMap : DEFAULT_WHITE_TEXTURE;
        this.normalStrength = b.normalStrength;
        this.normalFresnelPower = b.normalFresnelPower;
        this.vertexFresnelPower = b.vertexFresnelPower;
        this.emissiveR = b.emissiveR;
        this.emissiveG = b.emissiveG;
        this.emissiveB = b.emissiveB;
        this.emissiveScale = b.emissiveScale;
        this.detailScaleU = b.detailScaleU;
        this.detailScaleV = b.detailScaleV;
        this.detailScrollU = b.detailScrollU;
        this.detailScrollV = b.detailScrollV;
        this.dissolveMin = b.dissolveMin;
        this.dissolveMax = b.dissolveMax;
        this.detailChannelR = b.detailChannelR;
        this.detailChannelG = b.detailChannelG;
        this.detailChannelB = b.detailChannelB;
        this.detailChannelA = b.detailChannelA;
        this.areaMaskChannelR = b.areaMaskChannelR;
        this.areaMaskChannelG = b.areaMaskChannelG;
        this.areaMaskChannelB = b.areaMaskChannelB;
        this.areaMaskChannelA = b.areaMaskChannelA;
        this.invertAreaMask = b.invertAreaMask;
        this.additive = b.additive;
        this.doubleSided = b.doubleSided;
        this.lightmapMix = b.lightmapMix;
        this.lightmapFloor = b.lightmapFloor;
        this.depthOffset = b.depthOffset;
    }

    public static Builder builder() {
        return new Builder();
    }

    public int slotIndex() { return slotIndex; }
    public int layerIndex() { return layerIndex; }
    public Association association() { return association; }
    public String strengthParameter() { return strengthParameter; }
    public float defaultStrength() { return defaultStrength; }
    public float minActiveStrength() { return minActiveStrength; }
    public @Nullable String emissiveColorParameter() { return emissiveColorParameter; }
    public @Nullable String normalStrengthParameter() { return normalStrengthParameter; }
    public @Nullable String normalFresnelPowerParameter() { return normalFresnelPowerParameter; }
    public @Nullable String vertexFresnelPowerParameter() { return vertexFresnelPowerParameter; }
    public @Nullable String dissolveMinParameter() { return dissolveMinParameter; }
    public @Nullable String dissolveMaxParameter() { return dissolveMaxParameter; }
    public Identifier normalMap() { return normalMap; }
    public Identifier detailNoiseMap() { return detailNoiseMap; }
    public Identifier areaMaskMap() { return areaMaskMap; }
    public float normalStrength() { return normalStrength; }
    public float normalFresnelPower() { return normalFresnelPower; }
    public float vertexFresnelPower() { return vertexFresnelPower; }
    public float emissiveR() { return emissiveR; }
    public float emissiveG() { return emissiveG; }
    public float emissiveB() { return emissiveB; }
    public float emissiveScale() { return emissiveScale; }
    public float detailScaleU() { return detailScaleU; }
    public float detailScaleV() { return detailScaleV; }
    public float detailScrollU() { return detailScrollU; }
    public float detailScrollV() { return detailScrollV; }
    public float dissolveMin() { return dissolveMin; }
    public float dissolveMax() { return dissolveMax; }
    public float detailChannelR() { return detailChannelR; }
    public float detailChannelG() { return detailChannelG; }
    public float detailChannelB() { return detailChannelB; }
    public float detailChannelA() { return detailChannelA; }
    public float areaMaskChannelR() { return areaMaskChannelR; }
    public float areaMaskChannelG() { return areaMaskChannelG; }
    public float areaMaskChannelB() { return areaMaskChannelB; }
    public float areaMaskChannelA() { return areaMaskChannelA; }
    public boolean invertAreaMask() { return invertAreaMask; }
    public boolean additive() { return additive; }
    public boolean doubleSided() { return doubleSided; }
    public float lightmapMix() { return lightmapMix; }
    public float lightmapFloor() { return lightmapFloor; }
    public boolean depthOffset() { return depthOffset; }

    /**
     * Reads the current active strength for {@code targetKey} from {@link MaterialSlotParameters},
     * returning {@code 0.0f} when unset, non-finite, or at/below {@link #minActiveStrength()}.
     */
    public float resolveStrength(@Nullable Object targetKey) {
        if (targetKey == null) {
            return isActiveStrength(defaultStrength) ? defaultStrength : 0.0f;
        }
        float raw = MaterialSlotParameters.getScalar(
                targetKey, slotIndex, layerIndex, association, strengthParameter, defaultStrength);
        return isActiveStrength(raw) ? raw : 0.0f;
    }

    /**
     * Evaluates this profile against live {@link MaterialSlotParameters} for {@code targetKey}.
     * Returns {@code null} when the effective strength is not active (zero, negative, or NaN),
     * allowing callers to skip overlay geometry submission entirely.
     */
    public @Nullable MaterialSlotOverlayState evaluate(@Nullable Object targetKey) {
        float strength = resolveStrength(targetKey);
        if (strength <= 0.0f) {
            return null;
        }
        float r = emissiveR * emissiveScale;
        float g = emissiveG * emissiveScale;
        float b = emissiveB * emissiveScale;
        if (targetKey != null && emissiveColorParameter != null) {
            float[] vec = new float[4];
            if (MaterialSlotParameters.getVector4(
                    targetKey, slotIndex, layerIndex, association, emissiveColorParameter, vec)) {
                float scale = (Float.isFinite(vec[3]) && vec[3] > 0.0f) ? vec[3] * emissiveScale : emissiveScale;
                r = safeFinite(vec[0], emissiveR) * scale;
                g = safeFinite(vec[1], emissiveG) * scale;
                b = safeFinite(vec[2], emissiveB) * scale;
            }
        }
        float nStr = readOptionalScalar(targetKey, normalStrengthParameter, normalStrength);
        float nPow = readOptionalScalar(targetKey, normalFresnelPowerParameter, normalFresnelPower);
        float vPow = readOptionalScalar(targetKey, vertexFresnelPowerParameter, vertexFresnelPower);
        float dMin = readOptionalScalar(targetKey, dissolveMinParameter, dissolveMin);
        float dMax = readOptionalScalar(targetKey, dissolveMaxParameter, dissolveMax);
        return new MaterialSlotOverlayState(
                strength,
                nStr,
                nPow,
                vPow,
                r,
                g,
                b,
                lightmapMix,
                detailScaleU,
                detailScaleV,
                detailScrollU,
                detailScrollV,
                dMin,
                dMax,
                lightmapFloor,
                detailChannelR,
                detailChannelG,
                detailChannelB,
                detailChannelA,
                areaMaskChannelR,
                areaMaskChannelG,
                areaMaskChannelB,
                areaMaskChannelA,
                invertAreaMask,
                !additive);
    }

    /**
     * Evaluates this profile with an explicit strength value instead of reading {@link MaterialSlotParameters}.
     * Returns {@code null} when {@code strength} is non-finite or at/below {@link #minActiveStrength()}.
     */
    public @Nullable MaterialSlotOverlayState evaluate(float strength) {
        if (!isActiveStrength(strength)) {
            return null;
        }
        return new MaterialSlotOverlayState(
                strength,
                normalStrength,
                normalFresnelPower,
                vertexFresnelPower,
                emissiveR * emissiveScale,
                emissiveG * emissiveScale,
                emissiveB * emissiveScale,
                lightmapMix,
                detailScaleU,
                detailScaleV,
                detailScrollU,
                detailScrollV,
                dissolveMin,
                dissolveMax,
                lightmapFloor,
                detailChannelR,
                detailChannelG,
                detailChannelB,
                detailChannelA,
                areaMaskChannelR,
                areaMaskChannelG,
                areaMaskChannelB,
                areaMaskChannelA,
                invertAreaMask,
                !additive);
    }

    private boolean isActiveStrength(float value) {
        return Float.isFinite(value) && value > minActiveStrength;
    }

    private float readOptionalScalar(@Nullable Object targetKey, @Nullable String paramName, float fallback) {
        if (targetKey == null || paramName == null) {
            return fallback;
        }
        float value = MaterialSlotParameters.getScalar(
                targetKey, slotIndex, layerIndex, association, paramName, fallback);
        return Float.isFinite(value) ? value : fallback;
    }

    private static float safeFinite(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }

    /** Key describing the static pipeline and texture bindings shared across draws of compatible profiles. */
    public record BindingKey(
            Identifier normalMap,
            Identifier detailNoiseMap,
            Identifier areaMaskMap,
            boolean additive,
            boolean doubleSided,
            boolean depthOffset) {
    }

    public BindingKey bindingKey() {
        return new BindingKey(normalMap, detailNoiseMap, areaMaskMap, additive, doubleSided, depthOffset);
    }

    public static final class Builder {
        private int slotIndex = 0;
        private int layerIndex = 0;
        private Association association = Association.BLEND;
        private String strengthParameter = DEFAULT_STRENGTH_PARAMETER;
        private float defaultStrength = 0.0f;
        private float minActiveStrength = 1.0e-4f;

        private @Nullable String emissiveColorParameter;
        private @Nullable String normalStrengthParameter;
        private @Nullable String normalFresnelPowerParameter;
        private @Nullable String vertexFresnelPowerParameter;
        private @Nullable String dissolveMinParameter;
        private @Nullable String dissolveMaxParameter;

        private @Nullable Identifier normalMap;
        private @Nullable Identifier detailNoiseMap;
        private @Nullable Identifier areaMaskMap;

        private float normalStrength = 1.0f;
        private float normalFresnelPower = 3.0f;
        private float vertexFresnelPower = 3.0f;
        private float emissiveR = 1.0f;
        private float emissiveG = 1.0f;
        private float emissiveB = 1.0f;
        private float emissiveScale = 1.0f;
        private float detailScaleU = 1.0f;
        private float detailScaleV = 1.0f;
        private float detailScrollU = 0.0f;
        private float detailScrollV = 0.0f;
        private float dissolveMin = 0.0f;
        private float dissolveMax = 1.0f;
        private float detailChannelR = 1.0f;
        private float detailChannelG = 0.0f;
        private float detailChannelB = 0.0f;
        private float detailChannelA = 0.0f;
        private float areaMaskChannelR = 1.0f;
        private float areaMaskChannelG = 0.0f;
        private float areaMaskChannelB = 0.0f;
        private float areaMaskChannelA = 0.0f;
        private boolean invertAreaMask = false;
        private boolean additive = true;
        private boolean doubleSided = true;
        private float lightmapMix = 0.0f;
        private float lightmapFloor = 0.0f;
        private boolean depthOffset = false;

        private Builder() { }

        public Builder slot(int slotIndex, int layerIndex, Association association) {
            this.slotIndex = slotIndex;
            this.layerIndex = layerIndex;
            this.association = Objects.requireNonNull(association, "Material parameter association");
            return this;
        }

        public Builder slotIndex(int slotIndex) { this.slotIndex = slotIndex; return this; }
        public Builder layerIndex(int layerIndex) { this.layerIndex = layerIndex; return this; }
        public Builder association(Association association) {
            this.association = Objects.requireNonNull(association, "Material parameter association");
            return this;
        }

        public Builder strengthParameter(String parameterName) {
            Objects.requireNonNull(parameterName, "Strength parameter name");
            String trimmed = parameterName.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("Strength parameter name must not be blank");
            }
            this.strengthParameter = trimmed;
            return this;
        }

        public Builder defaultStrength(float defaultStrength) { this.defaultStrength = defaultStrength; return this; }
        public Builder minActiveStrength(float minActiveStrength) {
            this.minActiveStrength = Math.max(0.0f, minActiveStrength);
            return this;
        }

        public Builder emissiveColorParameter(@Nullable String parameterName) {
            this.emissiveColorParameter = sanitizeOptional(parameterName);
            return this;
        }
        public Builder normalStrengthParameter(@Nullable String parameterName) {
            this.normalStrengthParameter = sanitizeOptional(parameterName);
            return this;
        }
        public Builder normalFresnelPowerParameter(@Nullable String parameterName) {
            this.normalFresnelPowerParameter = sanitizeOptional(parameterName);
            return this;
        }
        public Builder vertexFresnelPowerParameter(@Nullable String parameterName) {
            this.vertexFresnelPowerParameter = sanitizeOptional(parameterName);
            return this;
        }
        public Builder dissolveMinParameter(@Nullable String parameterName) {
            this.dissolveMinParameter = sanitizeOptional(parameterName);
            return this;
        }
        public Builder dissolveMaxParameter(@Nullable String parameterName) {
            this.dissolveMaxParameter = sanitizeOptional(parameterName);
            return this;
        }

        public Builder normalMap(@Nullable Identifier normalMap) { this.normalMap = normalMap; return this; }
        public Builder detailNoiseMap(@Nullable Identifier detailNoiseMap) { this.detailNoiseMap = detailNoiseMap; return this; }
        public Builder areaMaskMap(@Nullable Identifier areaMaskMap) { this.areaMaskMap = areaMaskMap; return this; }

        public Builder normalStrength(float normalStrength) { this.normalStrength = normalStrength; return this; }
        public Builder normalFresnelPower(float power) { this.normalFresnelPower = power; return this; }
        public Builder vertexFresnelPower(float power) { this.vertexFresnelPower = power; return this; }

        public Builder emissiveColor(float r, float g, float b) {
            this.emissiveR = r;
            this.emissiveG = g;
            this.emissiveB = b;
            return this;
        }

        public Builder emissiveScale(float scale) { this.emissiveScale = scale; return this; }

        public Builder detailScale(float u, float v) {
            this.detailScaleU = u;
            this.detailScaleV = v;
            return this;
        }

        public Builder detailScroll(float u, float v) {
            this.detailScrollU = u;
            this.detailScrollV = v;
            return this;
        }

        public Builder dissolveRange(float min, float max) {
            this.dissolveMin = min;
            this.dissolveMax = max;
            return this;
        }

        public Builder detailChannel(float r, float g, float b, float a) {
            this.detailChannelR = r;
            this.detailChannelG = g;
            this.detailChannelB = b;
            this.detailChannelA = a;
            return this;
        }

        public Builder areaMaskChannel(float r, float g, float b, float a) {
            this.areaMaskChannelR = r;
            this.areaMaskChannelG = g;
            this.areaMaskChannelB = b;
            this.areaMaskChannelA = a;
            return this;
        }

        public Builder invertAreaMask(boolean invertAreaMask) { this.invertAreaMask = invertAreaMask; return this; }
        public Builder additive(boolean additive) { this.additive = additive; return this; }
        public Builder doubleSided(boolean doubleSided) { this.doubleSided = doubleSided; return this; }
        public Builder lightmapMix(float lightmapMix) { this.lightmapMix = lightmapMix; return this; }
        public Builder lightmapFloor(float lightmapFloor) { this.lightmapFloor = lightmapFloor; return this; }
        public Builder depthOffset(boolean depthOffset) { this.depthOffset = depthOffset; return this; }

        public MaterialSlotOverlayProfile build() {
            return new MaterialSlotOverlayProfile(this);
        }

        private static @Nullable String sanitizeOptional(@Nullable String raw) {
            if (raw == null) {
                return null;
            }
            String trimmed = raw.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }
}
