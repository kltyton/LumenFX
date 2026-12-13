package com.kltyton.lumenfx.client.component.postprocess;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.ComponentValue.Kind;
import com.kltyton.lumenfx.client.component.SceneEffectComponent;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Standard Unreal PostProcessComponent runtime state, override settings, and manager lifecycle. */
public final class PostProcessEffectComponent extends SceneEffectComponent {
    public record Settings(
            boolean overrideColorGamma,
            float colorGammaR,
            float colorGammaG,
            float colorGammaB,
            float colorGammaA,
            boolean overrideSceneFringeIntensity,
            float sceneFringeIntensity,
            boolean overrideVignetteIntensity,
            float vignetteIntensity,
            boolean overrideFilmGrainIntensity,
            float filmGrainIntensity,
            boolean overrideFilmGrainTexelSize,
            float filmGrainTexelSize) {
        public static final Settings DEFAULT = new Settings(
                false, 1.0f, 1.0f, 1.0f, 1.0f,
                false, 0.0f,
                false, 0.4f,
                false, 0.0f,
                false, 1.0f);
    }

    public record PreparedTemplate(
            Template base,
            float priority,
            float blendWeight,
            boolean enabled,
            boolean unbound,
            Settings settings) { }

    private final PreparedTemplate postProcessTemplate;

    public static ComponentFactory.Prepared prepare(JsonObject template) {
        PreparedTemplate prepared = preparePostProcessTemplate(template);
        return context -> new PostProcessEffectComponent(context, prepared);
    }

    private static PreparedTemplate preparePostProcessTemplate(JsonObject template) {
        float priority = floatField(template, "Priority", 0.0f);
        float blendWeight = floatField(template, "BlendWeight", 1.0f);
        boolean enabled = boolField(template, "bEnabled", true);
        boolean unbound = boolField(template, "bUnbound", true);
        JsonObject settingsObj = objectField(template, "Settings");
        Settings settings = parseSettings(settingsObj);
        return new PreparedTemplate(prepareTemplate(template), priority, blendWeight, enabled, unbound, settings);
    }

    private static Settings parseSettings(@Nullable JsonObject settings) {
        if (settings == null) {
            return Settings.DEFAULT;
        }
        boolean overrideColorGamma = boolField(settings, "bOverride_ColorGamma", false);
        JsonObject gammaObj = objectField(settings, "ColorGamma");
        float gammaR = vectorComponent(gammaObj, "X", "R", 1.0f);
        float gammaG = vectorComponent(gammaObj, "Y", "G", 1.0f);
        float gammaB = vectorComponent(gammaObj, "Z", "B", 1.0f);
        float gammaA = vectorComponent(gammaObj, "W", "A", 1.0f);

        boolean overrideSceneFringe = boolField(settings, "bOverride_SceneFringeIntensity", false);
        float sceneFringe = floatField(settings, "SceneFringeIntensity", 0.0f);

        boolean overrideVignette = boolField(settings, "bOverride_VignetteIntensity", false);
        float vignette = floatField(settings, "VignetteIntensity", 0.4f);

        boolean overrideFilmGrain = boolField(settings, "bOverride_FilmGrainIntensity", false);
        float filmGrain = floatField(settings, "FilmGrainIntensity", 0.0f);

        boolean overrideFilmGrainTexel = boolField(settings, "bOverride_FilmGrainTexelSize", false);
        float filmGrainTexel = floatField(settings, "FilmGrainTexelSize", 1.0f);

        return new Settings(
                overrideColorGamma, gammaR, gammaG, gammaB, gammaA,
                overrideSceneFringe, sceneFringe,
                overrideVignette, vignette,
                overrideFilmGrain, filmGrain,
                overrideFilmGrainTexel, filmGrainTexel);
    }

    public PostProcessEffectComponent(ComponentFactory.Context context, JsonObject template) {
        this(context, preparePostProcessTemplate(template));
    }

    private PostProcessEffectComponent(ComponentFactory.Context context, PreparedTemplate template) {
        super(context, template.base());
        this.postProcessTemplate = template;
        define("BlendWeight", ComponentValue.floating(Kind.FLOAT, template.blendWeight(), 0, 0, 0),
                this::onPostProcessPropertyChanged);
        define("Priority", ComponentValue.floating(Kind.FLOAT, template.priority(), 0, 0, 0),
                this::onPostProcessPropertyChanged);
        define("bEnabled", ComponentValue.bool(template.enabled()), this::onPostProcessPropertyChanged);
        define("bUnbound", ComponentValue.bool(template.unbound()), this::onPostProcessPropertyChanged);
        setter("SetBlendWeight", Kind.FLOAT, (value, defaults) -> apply("BlendWeight", value));
        setter("SetPriority", Kind.FLOAT, (value, defaults) -> apply("Priority", value));
        setter("SetEnabled", Kind.BOOL, (value, defaults) -> apply("bEnabled", value));
        setter("SetUnbound", Kind.BOOL, (value, defaults) -> apply("bUnbound", value));
    }

    @Override
    public @Nullable Property property(String path) {
        Property property = super.property(path);
        if (property == null) {
            return null;
        }
        return switch (path.toLowerCase(Locale.ROOT)) {
            case "blendweight", "priority", "benabled", "bunbound" -> new Property() {
                @Override public Kind type() { return property.type(); }
                @Override public void set(ComponentValue value) { apply(path, value); }
            };
            default -> property;
        };
    }

    @Override
    public void activate(boolean reset) {
        super.activate(reset);
        syncManager();
    }

    @Override
    public void deactivate() {
        super.deactivate();
        LumenPostProcessManager.INSTANCE.remove(this);
    }

    @Override
    public void close() {
        try {
            super.close();
        } finally {
            LumenPostProcessManager.INSTANCE.remove(this);
        }
    }

    public float priority() {
        return (float) value("Priority").number(0);
    }

    public float blendWeight() {
        return (float) value("BlendWeight").number(0);
    }

    public boolean enabled() {
        return value("bEnabled").number(0) != 0;
    }

    public boolean unbound() {
        return value("bUnbound").number(0) != 0;
    }

    public Settings settings() {
        return postProcessTemplate.settings();
    }

    private void onPostProcessPropertyChanged() {
        changed(Change.PROPERTY);
        syncManager();
    }

    private void syncManager() {
        if (alive() && active() && enabled()) {
            LumenPostProcessManager.INSTANCE.upsert(this);
        } else {
            LumenPostProcessManager.INSTANCE.remove(this);
        }
    }

    private static @Nullable JsonObject objectField(@Nullable JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        JsonElement element = obj.get(key);
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static float floatField(@Nullable JsonObject obj, String key, float fallback) {
        if (obj == null || !obj.has(key)) {
            return fallback;
        }
        JsonElement element = obj.get(key);
        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            float parsed = (float) element.getAsDouble();
            return Float.isFinite(parsed) ? parsed : fallback;
        }
        return fallback;
    }

    private static float vectorComponent(@Nullable JsonObject obj, String primaryKey, String alternateKey,
                                         float fallback) {
        if (obj == null) {
            return fallback;
        }
        if (obj.has(primaryKey)) {
            return floatField(obj, primaryKey, fallback);
        }
        if (obj.has(alternateKey)) {
            return floatField(obj, alternateKey, fallback);
        }
        return fallback;
    }

    private static boolean boolField(@Nullable JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key)) {
            return fallback;
        }
        JsonElement element = obj.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean()
                ? element.getAsBoolean() : fallback;
    }
}
