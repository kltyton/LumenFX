package com.kltyton.lumenfx.gpu.pipeline;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Immutable set of GLSL preprocessor macro definitions and flags. */
public record LumenShaderDefines(Map<String, String> values, Set<String> flags) {
    public static final LumenShaderDefines EMPTY = new LumenShaderDefines(Map.of(), Set.of());

    public LumenShaderDefines {
        values = values.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        flags = flags.isEmpty() ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(flags));
    }

    public static Builder builder() {
        return new Builder();
    }

    public LumenShaderDefines withOverrides(LumenShaderDefines other) {
        if (other.isEmpty()) return this;
        if (this.isEmpty()) return other;
        Map<String, String> mergedValues = new LinkedHashMap<>(this.values);
        mergedValues.putAll(other.values);
        Set<String> mergedFlags = new LinkedHashSet<>(this.flags);
        mergedFlags.addAll(other.flags);
        return new LumenShaderDefines(mergedValues, mergedFlags);
    }

    public String asSourceDirectives() {
        if (isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            sb.append("#define ").append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
        }
        for (String flag : flags) {
            sb.append("#define ").append(flag).append('\n');
        }
        return sb.toString();
    }

    public boolean isEmpty() {
        return values.isEmpty() && flags.isEmpty();
    }

    public static final class Builder {
        private final Map<String, String> values = new LinkedHashMap<>();
        private final Set<String> flags = new LinkedHashSet<>();

        public Builder define(String key) {
            flags.add(key);
            return this;
        }

        public Builder define(String key, String value) {
            values.put(key, value);
            return this;
        }

        public Builder define(String key, int value) {
            values.put(key, Integer.toString(value));
            return this;
        }

        public Builder define(String key, float value) {
            values.put(key, Float.toString(value));
            return this;
        }

        public Builder addAll(LumenShaderDefines other) {
            values.putAll(other.values);
            flags.addAll(other.flags);
            return this;
        }

        public LumenShaderDefines build() {
            if (values.isEmpty() && flags.isEmpty()) return EMPTY;
            return new LumenShaderDefines(values, flags);
        }
    }
}
