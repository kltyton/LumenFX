package com.kltyton.lumenfx.client.component;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.ComponentValue.Kind;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import com.kltyton.lumenfx.effect.render.component.ComponentRendererSettings;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Generic SceneComponent host for custom or Blueprint component classes without a bespoke native factory. */
public final class DynamicSceneEffectComponent extends SceneEffectComponent {
    private final String sourceClass;
    private final String templateKey;
    private final JsonObject template;
    private final Map<String, Kind> dynamicKinds;

    public DynamicSceneEffectComponent(ComponentFactory.Context context, String sourceClass, String templateKey,
                                       JsonObject template, Map<String, Kind> declaredBindings) {
        super(context, template);
        this.sourceClass = Objects.requireNonNull(sourceClass);
        this.templateKey = Objects.requireNonNull(templateKey);
        this.template = template.deepCopy();
        var kinds = new LinkedHashMap<String, Kind>();
        for (var entry : declaredBindings.entrySet()) {
            String name = entry.getKey();
            Kind kind = entry.getValue();
            if (name == null || name.isBlank() || kind == null) continue;
            if (super.property(name) != null) continue;
            boolean already = false;
            for (String existing : kinds.keySet()) {
                if (SourceNames.equal(existing, name)) {
                    already = true;
                    break;
                }
            }
            if (already) continue;
            kinds.put(name, kind);
            define(name, initialValue(this.template, name, kind), () -> changed(Change.PROPERTY));
        }
        this.dynamicKinds = Collections.unmodifiableMap(kinds);
    }

    public String sourceClass() { return sourceClass; }
    public String templateKey() { return templateKey; }
    public JsonObject template() { return template.deepCopy(); }

    public @Nullable ComponentValue dynamicProperty(String name) {
        for (String declared : dynamicKinds.keySet()) {
            if (SourceNames.equal(declared, name)) return value(declared);
        }
        return null;
    }

    public Map<String, ComponentValue> dynamicProperties() {
        if (dynamicKinds.isEmpty()) return Map.of();
        var result = new LinkedHashMap<String, ComponentValue>(dynamicKinds.size());
        for (String name : dynamicKinds.keySet()) result.put(name, value(name));
        return Collections.unmodifiableMap(result);
    }

    static Map<String, Kind> collectBindingKinds(ComponentRendererSettings settings) {
        var result = new LinkedHashMap<String, Kind>();
        for (var binding : settings.bindings()) {
            Kind kind = binding.propertyType() != null ? binding.propertyType() : binding.sourceType();
            if (kind == null) continue;
            boolean present = false;
            for (String existing : result.keySet()) {
                if (SourceNames.equal(existing, binding.property())) {
                    present = true;
                    break;
                }
            }
            if (!present) result.put(binding.property(), kind);
        }
        return Collections.unmodifiableMap(result);
    }

    private static ComponentValue initialValue(JsonObject template, String name, Kind kind) {
        JsonElement raw = null;
        if (template.has(name)) {
            raw = template.get(name);
        } else {
            for (var entry : template.entrySet()) {
                if (SourceNames.equal(entry.getKey(), name)) {
                    raw = entry.getValue();
                    break;
                }
            }
        }
        return switch (kind) {
            case FLOAT -> ComponentValue.floating(Kind.FLOAT, (float) primitiveNumber(raw, 0.0), 0, 0, 0);
            case DOUBLE -> ComponentValue.doubles(Kind.DOUBLE, primitiveNumber(raw, 0.0), 0, 0, 0);
            case INT -> ComponentValue.integer((int) primitiveNumber(raw, 0.0));
            case BOOL -> ComponentValue.bool(primitiveBool(raw, false));
            case BYTE_COLOR -> ComponentValue.color(0, 0, 0, 0);
            case FLOAT2, FLOAT3, FLOAT4, LINEAR_COLOR, QUAT_FLOAT, POSITION -> ComponentValue.floating(kind, 0, 0, 0, 0);
            case DOUBLE2, DOUBLE3, DOUBLE4, QUAT_DOUBLE, ROTATOR -> ComponentValue.doubles(kind, 0, 0, 0, 0);
        };
    }

    private static double primitiveNumber(@Nullable JsonElement raw, double fallback) {
        return raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber() ? raw.getAsDouble() : fallback;
    }

    private static boolean primitiveBool(@Nullable JsonElement raw, boolean fallback) {
        return raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isBoolean() ? raw.getAsBoolean() : fallback;
    }
}
