package com.kltyton.lumenfx.api.client.parameter;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentEvent;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.Association;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.SlotKey;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Generic {@link NiagaraComponentEvent} listener that bridges Niagara Component Renderer scalar and
 * vector4 property bindings across {@code ACTIVATED} / {@code UPDATED} / {@code DEACTIVATED} into
 * {@link MaterialSlotParameters}.
 */
public final class NiagaraComponentMaterialDriver implements Consumer<NiagaraComponentEvent> {
    public static final String DEFAULT_SLOT_INDEX_FIELD = "SlotIndex";
    public static final String DEFAULT_LAYER_INDEX_FIELD = "LayerIndex";
    public static final String DEFAULT_ASSOCIATION_FIELD = "Association";
    public static final String DEFAULT_PARAMETER_NAME_FIELD = "ParameterName";
    private static final String FALLBACK_PARAMETER_NAME_FIELD = "ParamName";
    public static final String DEFAULT_START_PROPERTY = "ParamVal_Start";
    public static final String DEFAULT_TICK_PROPERTY = "ParamVal";
    public static final String DEFAULT_END_PROPERTY = "ParamVal_End";

    private final Object targetKey;
    private final int defaultSlotIndex;
    private final String slotIndexField;
    private final int defaultLayerIndex;
    private final String layerIndexField;
    private final Association defaultAssociation;
    private final String associationField;
    private final String parameterNameField;
    private final boolean fallbackToShortParamName;
    private final String startProperty;
    private final String tickProperty;
    private final String endProperty;
    private final boolean persistOnDeactivate;
    private final @Nullable String requiredSourceClass;
    private final @Nullable String requiredSourceClassCanonical;
    private final @Nullable BiConsumer<SlotKey, Float> onScalarChanged;
    private final Set<SlotKey> writtenKeys = ConcurrentHashMap.newKeySet();

    private NiagaraComponentMaterialDriver(Builder builder) {
        this.targetKey = builder.targetKey;
        this.defaultSlotIndex = builder.defaultSlotIndex;
        this.slotIndexField = builder.slotIndexField;
        this.defaultLayerIndex = builder.defaultLayerIndex;
        this.layerIndexField = builder.layerIndexField;
        this.defaultAssociation = builder.defaultAssociation;
        this.associationField = builder.associationField;
        this.parameterNameField = builder.parameterNameField;
        this.fallbackToShortParamName = builder.fallbackToShortParamName;
        this.startProperty = builder.startProperty;
        this.tickProperty = builder.tickProperty;
        this.endProperty = builder.endProperty;
        this.persistOnDeactivate = builder.persistOnDeactivate;
        this.requiredSourceClass = builder.requiredSourceClass;
        this.requiredSourceClassCanonical = requiredSourceClass == null
                ? null : SourceNames.canonical(requiredSourceClass.trim());
        this.onScalarChanged = builder.onScalarChanged;
    }

    public static NiagaraComponentMaterialDriver bind(Object targetKey) {
        return builder(targetKey).build();
    }

    public static NiagaraComponentMaterialDriver bind(Object targetKey, int slotIndex, int layerIndex) {
        return builder(targetKey)
                .defaultSlotIndex(slotIndex)
                .defaultLayerIndex(layerIndex)
                .build();
    }

    public static NiagaraComponentMaterialDriver bind(Object targetKey, int slotIndex, int layerIndex,
                                                      Association association) {
        return builder(targetKey)
                .defaultSlotIndex(slotIndex)
                .defaultLayerIndex(layerIndex)
                .defaultAssociation(association)
                .build();
    }

    public static Builder builder(Object targetKey) {
        return new Builder(targetKey);
    }

    public Object targetKey() {
        return targetKey;
    }

    public boolean persistOnDeactivate() {
        return persistOnDeactivate;
    }

    @Override
    public void accept(@Nullable NiagaraComponentEvent event) {
        if (event == null || !matchesSourceClass(event.sourceClass())) {
            return;
        }
        String parameterName = resolveParameterName(event);
        if (parameterName == null) {
            return;
        }
        int slotIndex = resolveInt(event, slotIndexField, defaultSlotIndex);
        int layerIndex = resolveInt(event, layerIndexField, defaultLayerIndex);
        Association association = resolveAssociation(event);
        SlotKey key = new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName);

        switch (event.phase()) {
            case ACTIVATED -> applyProperty(event, key, startProperty, true);
            case UPDATED -> applyProperty(event, key, tickProperty, true);
            case DEACTIVATED -> {
                if (persistOnDeactivate) {
                    if (!applyProperty(event, key, endProperty, true)) {
                        boolean includeTemplateFallback = !writtenKeys.contains(key);
                        applyProperty(event, key, tickProperty, includeTemplateFallback);
                    }
                } else {
                    removeParameter(key);
                }
            }
            case DESTROYED -> {
                if (!persistOnDeactivate) {
                    removeParameter(key);
                }
            }
        }
    }

    private boolean matchesSourceClass(String sourceClass) {
        if (requiredSourceClassCanonical == null) {
            return true;
        }
        String candidate = SourceNames.canonical(sourceClass);
        return candidate.equals(requiredSourceClassCanonical) || candidate.contains(requiredSourceClassCanonical);
    }

    private @Nullable String resolveParameterName(NiagaraComponentEvent event) {
        String name = extractName(event.templateField(parameterNameField));
        if (isInvalidParameterName(name) && fallbackToShortParamName) {
            name = extractName(event.templateField(FALLBACK_PARAMETER_NAME_FIELD));
        }
        return isInvalidParameterName(name) ? null : name.trim();
    }

    private static boolean isInvalidParameterName(@Nullable String name) {
        return name == null || name.isBlank() || SourceNames.equal(name.trim(), "None");
    }

    private int resolveInt(NiagaraComponentEvent event, String fieldName, int fallback) {
        ComponentValue bound = event.property(fieldName);
        if (bound != null && bound.kind().components() == 1) {
            double number = bound.kind() == ComponentValue.Kind.BOOL
                    ? (bound.word(0) != 0 ? 1.0 : 0.0)
                    : bound.number(0);
            if (Double.isFinite(number)) {
                return (int) Math.round(number);
            }
        }
        JsonElement templateValue = event.templateField(fieldName);
        if (templateValue != null && templateValue.isJsonPrimitive()) {
            JsonPrimitive primitive = templateValue.getAsJsonPrimitive();
            if (primitive.isNumber()) {
                double number = primitive.getAsDouble();
                if (Double.isFinite(number)) {
                    return (int) Math.round(number);
                }
            } else if (primitive.isString()) {
                try {
                    return Integer.parseInt(primitive.getAsString().trim());
                } catch (NumberFormatException ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private Association resolveAssociation(NiagaraComponentEvent event) {
        ComponentValue bound = event.property(associationField);
        if (bound != null && bound.kind().components() == 1) {
            double number = bound.number(0);
            if (Double.isFinite(number)) {
                Association parsed = associationFromUnrealIndex((int) Math.round(number));
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        JsonElement templateValue = event.templateField(associationField);
        if (templateValue != null) {
            if (templateValue.isJsonPrimitive()) {
                JsonPrimitive primitive = templateValue.getAsJsonPrimitive();
                if (primitive.isString()) {
                    return Association.parse(primitive.getAsString(), defaultAssociation);
                }
                if (primitive.isNumber()) {
                    double number = primitive.getAsDouble();
                    if (Double.isFinite(number)) {
                        Association parsed = associationFromUnrealIndex((int) Math.round(number));
                        if (parsed != null) {
                            return parsed;
                        }
                    }
                }
            } else {
                String extracted = extractName(templateValue);
                if (extracted != null) {
                    return Association.parse(extracted, defaultAssociation);
                }
            }
        }
        return defaultAssociation;
    }

    private static @Nullable Association associationFromUnrealIndex(int ordinal) {
        return switch (ordinal) {
            case 0 -> Association.LAYER;
            case 1 -> Association.BLEND;
            case 2 -> Association.GLOBAL;
            default -> null;
        };
    }

    private boolean applyProperty(NiagaraComponentEvent event, SlotKey key, String propertyName,
                                  boolean checkTemplate) {
        ComponentValue bound = event.property(propertyName);
        if (bound != null) {
            return applyComponentValue(key, bound);
        }
        if (!checkTemplate) {
            return false;
        }
        JsonElement templateValue = event.templateField(propertyName);
        if (templateValue == null || templateValue.isJsonNull()) {
            return false;
        }
        return applyJsonValue(key, templateValue);
    }

    private boolean applyComponentValue(SlotKey key, ComponentValue value) {
        int components = value.kind().components();
        if (components == 1) {
            float scalar = value.kind() == ComponentValue.Kind.BOOL
                    ? (value.word(0) != 0 ? 1.0f : 0.0f)
                    : (float) value.number(0);
            if (!Float.isFinite(scalar)) {
                return false;
            }
            writeScalar(key, scalar);
            return true;
        }
        if (components == 4) {
            float scale = value.kind() == ComponentValue.Kind.BYTE_COLOR ? (1.0f / 255.0f) : 1.0f;
            float x = (float) value.number(0) * scale;
            float y = (float) value.number(1) * scale;
            float z = (float) value.number(2) * scale;
            float w = (float) value.number(3) * scale;
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(w)) {
                return false;
            }
            writeVector4(key, x, y, z, w);
            return true;
        }
        return false;
    }

    private boolean applyJsonValue(SlotKey key, JsonElement element) {
        if (element.isJsonPrimitive()) {
            JsonPrimitive primitive = element.getAsJsonPrimitive();
            if (primitive.isNumber()) {
                float scalar = (float) primitive.getAsDouble();
                if (!Float.isFinite(scalar)) {
                    return false;
                }
                writeScalar(key, scalar);
                return true;
            }
            if (primitive.isBoolean()) {
                writeScalar(key, primitive.getAsBoolean() ? 1.0f : 0.0f);
                return true;
            }
            return false;
        }
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            if (array.size() == 4) {
                float[] values = new float[4];
                for (int i = 0; i < 4; i++) {
                    JsonElement item = array.get(i);
                    if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isNumber()) {
                        return false;
                    }
                    values[i] = (float) item.getAsDouble();
                    if (!Float.isFinite(values[i])) {
                        return false;
                    }
                }
                writeVector4(key, values[0], values[1], values[2], values[3]);
                return true;
            }
            return false;
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            float[] rgba = extractVector4(object, "R", "G", "B", "A");
            if (rgba != null) {
                writeVector4(key, rgba[0], rgba[1], rgba[2], rgba[3]);
                return true;
            }
            float[] xyzw = extractVector4(object, "X", "Y", "Z", "W");
            if (xyzw != null) {
                writeVector4(key, xyzw[0], xyzw[1], xyzw[2], xyzw[3]);
                return true;
            }
        }
        return false;
    }

    private void writeScalar(SlotKey key, float scalar) {
        MaterialSlotParameters.setScalar(
                key.targetKey(), key.slotIndex(), key.layerIndex(), key.association(), key.parameterName(), scalar);
        writtenKeys.add(key);
        if (onScalarChanged != null) {
            onScalarChanged.accept(key, scalar);
        }
    }

    private void writeVector4(SlotKey key, float x, float y, float z, float w) {
        MaterialSlotParameters.setVector4(
                key.targetKey(), key.slotIndex(), key.layerIndex(), key.association(), key.parameterName(), x, y, z, w);
        writtenKeys.add(key);
    }

    private void removeParameter(SlotKey key) {
        MaterialSlotParameters.removeScalar(
                key.targetKey(), key.slotIndex(), key.layerIndex(), key.association(), key.parameterName());
        MaterialSlotParameters.removeVector4(
                key.targetKey(), key.slotIndex(), key.layerIndex(), key.association(), key.parameterName());
        writtenKeys.remove(key);
    }

    private static @Nullable String extractName(@Nullable JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive()) {
            return element.getAsString();
        }
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            for (String candidate : new String[] {"Name", "Value", "ParameterName", "ParamName", "Text", "String"}) {
                JsonElement child = findField(object, candidate);
                if (child != null && child.isJsonPrimitive()) {
                    return child.getAsString();
                }
            }
        }
        return null;
    }

    private static float @Nullable [] extractVector4(JsonObject object, String c0, String c1, String c2, String c3) {
        Float v0 = findFloat(object, c0);
        Float v1 = findFloat(object, c1);
        Float v2 = findFloat(object, c2);
        if (v0 == null || v1 == null || v2 == null) {
            return null;
        }
        Float v3 = findFloat(object, c3);
        float w = v3 != null ? v3 : 1.0f;
        if (!Float.isFinite(v0) || !Float.isFinite(v1) || !Float.isFinite(v2) || !Float.isFinite(w)) {
            return null;
        }
        return new float[] {v0, v1, v2, w};
    }

    private static @Nullable Float findFloat(JsonObject object, String name) {
        JsonElement element = findField(object, name);
        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            return (float) element.getAsDouble();
        }
        return null;
    }

    private static @Nullable JsonElement findField(JsonObject object, String name) {
        if (object.has(name)) {
            return object.get(name);
        }
        for (var entry : object.entrySet()) {
            if (SourceNames.equal(entry.getKey(), name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String requireNonBlank(String value, String label) {
        Objects.requireNonNull(value, label);
        if (value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value;
    }

    public static final class Builder {
        private final Object targetKey;
        private int defaultSlotIndex = 0;
        private String slotIndexField = DEFAULT_SLOT_INDEX_FIELD;
        private int defaultLayerIndex = 0;
        private String layerIndexField = DEFAULT_LAYER_INDEX_FIELD;
        private Association defaultAssociation = Association.LAYER;
        private String associationField = DEFAULT_ASSOCIATION_FIELD;
        private String parameterNameField = DEFAULT_PARAMETER_NAME_FIELD;
        private boolean fallbackToShortParamName = true;
        private String startProperty = DEFAULT_START_PROPERTY;
        private String tickProperty = DEFAULT_TICK_PROPERTY;
        private String endProperty = DEFAULT_END_PROPERTY;
        private boolean persistOnDeactivate = true;
        private @Nullable String requiredSourceClass;
        private @Nullable BiConsumer<SlotKey, Float> onScalarChanged;

        private Builder(Object targetKey) {
            this.targetKey = Objects.requireNonNull(targetKey, "Target key");
        }

        public Builder defaultSlotIndex(int defaultSlotIndex) {
            this.defaultSlotIndex = defaultSlotIndex;
            return this;
        }

        public Builder slotIndexField(String slotIndexField) {
            this.slotIndexField = requireNonBlank(slotIndexField, "Slot index field");
            return this;
        }

        public Builder defaultLayerIndex(int defaultLayerIndex) {
            this.defaultLayerIndex = defaultLayerIndex;
            return this;
        }

        public Builder layerIndexField(String layerIndexField) {
            this.layerIndexField = requireNonBlank(layerIndexField, "Layer index field");
            return this;
        }

        public Builder defaultAssociation(Association defaultAssociation) {
            this.defaultAssociation = Objects.requireNonNull(defaultAssociation, "Default association");
            return this;
        }

        public Builder associationField(String associationField) {
            this.associationField = requireNonBlank(associationField, "Association field");
            return this;
        }

        public Builder parameterNameField(String parameterNameField) {
            this.parameterNameField = requireNonBlank(parameterNameField, "Parameter name field");
            this.fallbackToShortParamName = SourceNames.equal(this.parameterNameField, DEFAULT_PARAMETER_NAME_FIELD);
            return this;
        }

        public Builder startProperty(String startProperty) {
            this.startProperty = requireNonBlank(startProperty, "Start property");
            return this;
        }

        public Builder tickProperty(String tickProperty) {
            this.tickProperty = requireNonBlank(tickProperty, "Tick property");
            return this;
        }

        public Builder endProperty(String endProperty) {
            this.endProperty = requireNonBlank(endProperty, "End property");
            return this;
        }

        public Builder persistOnDeactivate(boolean persistOnDeactivate) {
            this.persistOnDeactivate = persistOnDeactivate;
            return this;
        }

        public Builder requiredSourceClass(@Nullable String requiredSourceClass) {
            this.requiredSourceClass = requiredSourceClass != null && !requiredSourceClass.isBlank()
                    ? requiredSourceClass : null;
            return this;
        }

        public Builder onScalarChanged(@Nullable BiConsumer<SlotKey, Float> onScalarChanged) {
            this.onScalarChanged = onScalarChanged;
            return this;
        }

        public NiagaraComponentMaterialDriver build() {
            return new NiagaraComponentMaterialDriver(this);
        }
    }
}
