package com.kltyton.lumenfx.effect.render.material;

import com.kltyton.lumenfx.api.client.EffectHandle;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/**
 * Immutable per-instance override for the standard 4-float {@code MaterialParameters} uniform
 * carried inside {@code EffectFrame}.
 */
public record MaterialParametersOverride(float x, float y, float z, float w) {
    public MaterialParametersOverride {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(w)) {
            throw new IllegalArgumentException("MaterialParameters override values must be finite");
        }
    }

    public void write(ByteBuffer destination) {
        destination.putFloat(x).putFloat(y).putFloat(z).putFloat(w);
    }

    public float[] toArray() {
        return new float[] { x, y, z, w };
    }

    public static @Nullable MaterialParametersOverride fromParameterValue(EffectHandle.@Nullable ParameterValue value) {
        if (value == null) return null;
        var type = value.type();
        if (type.storage() != 0) return null; // Only float/float2/float3/float4
        long[] words = value.words();
        float x = words.length > 0 ? Float.intBitsToFloat((int) words[0]) : 0f;
        float y = words.length > 1 ? Float.intBitsToFloat((int) words[1]) : 0f;
        float z = words.length > 2 ? Float.intBitsToFloat((int) words[2]) : 0f;
        float w = words.length > 3 ? Float.intBitsToFloat((int) words[3]) : 0f;
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(w)) {
            return null;
        }
        return new MaterialParametersOverride(x, y, z, w);
    }
}
