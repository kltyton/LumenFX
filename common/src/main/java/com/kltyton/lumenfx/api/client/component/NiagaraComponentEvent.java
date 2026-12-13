package com.kltyton.lumenfx.api.client.component;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import org.jspecify.annotations.Nullable;

/** Client-thread lifecycle and property snapshot published by a Niagara Component Renderer. */
public record NiagaraComponentEvent(Phase phase, EffectHandle host, String sourceClass, String templateKey,
                                    int particleId, JsonObject template, Map<String, ComponentValue> properties,
                                    EffectComponent component) {
    public enum Phase { ACTIVATED, UPDATED, DEACTIVATED, DESTROYED }

    public NiagaraComponentEvent {
        Objects.requireNonNull(phase, "Component event phase");
        Objects.requireNonNull(host, "Component event host");
        Objects.requireNonNull(sourceClass, "Component source class");
        Objects.requireNonNull(templateKey, "Component template key");
        Objects.requireNonNull(template, "Component template");
        Objects.requireNonNull(properties, "Component properties");
        Objects.requireNonNull(component, "Effect component");
        template = template.deepCopy();
        properties = properties.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    @Override public JsonObject template() { return template.deepCopy(); }

    public @Nullable ComponentValue property(String name) {
        if (name == null || name.isBlank()) return null;
        ComponentValue exact = properties.get(name);
        if (exact != null) return exact;
        for (var entry : properties.entrySet()) {
            if (SourceNames.equal(entry.getKey(), name)) return entry.getValue();
        }
        return null;
    }

    public OptionalDouble numberProperty(String name) {
        ComponentValue value = property(name);
        return value == null ? OptionalDouble.empty() : OptionalDouble.of(value.number(0));
    }

    public double numberProperty(String name, double fallback) {
        ComponentValue value = property(name);
        return value == null ? fallback : value.number(0);
    }

    public @Nullable JsonElement templateField(String name) {
        if (name == null || name.isBlank()) return null;
        if (template.has(name)) return template.get(name);
        for (var entry : template.entrySet()) {
            if (SourceNames.equal(entry.getKey(), name)) return entry.getValue();
        }
        return null;
    }

    public @Nullable String templateString(String name) {
        JsonElement element = templateField(name);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    public double templateNumber(String name, double fallback) {
        JsonElement element = templateField(name);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? element.getAsDouble() : fallback;
    }

    public boolean templateBoolean(String name, boolean fallback) {
        JsonElement element = templateField(name);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
                ? element.getAsBoolean() : fallback;
    }
}
