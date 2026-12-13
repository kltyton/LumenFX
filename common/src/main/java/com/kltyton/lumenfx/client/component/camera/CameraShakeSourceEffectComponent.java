package com.kltyton.lumenfx.client.component.camera;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.ComponentValue.Kind;
import com.kltyton.lumenfx.client.component.SceneEffectComponent;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Standard Unreal CameraShakeSourceComponent runtime state, attenuation parameters, and shake lifecycle. */
public final class CameraShakeSourceEffectComponent extends SceneEffectComponent {
    private static final AtomicLong INSTANCE_SEQUENCE = new AtomicLong(1L);

    public record PreparedTemplate(Template base, String shakeClass, String attenuation, float innerAttenuationRadius,
                                   float outerAttenuationRadius, boolean autoStart, boolean singleInstance,
                                   @Nullable JsonObject rootShakePattern,
                                   PerlinNoiseCameraShake.@Nullable Pattern parsedPattern) {
        public PreparedTemplate(Template base, String shakeClass, String attenuation, float innerAttenuationRadius,
                                float outerAttenuationRadius, boolean autoStart, boolean singleInstance,
                                @Nullable JsonObject rootShakePattern) {
            this(base, shakeClass, attenuation, innerAttenuationRadius, outerAttenuationRadius, autoStart, singleInstance,
                    rootShakePattern, rootShakePattern == null ? null : PerlinNoiseCameraShake.Pattern.fromJson(rootShakePattern));
        }

        public @Nullable JsonObject rootShakePattern() {
            return rootShakePattern == null ? null : rootShakePattern.deepCopy();
        }
    }

    private final PreparedTemplate shakeTemplate;
    private final long seedBase;
    private long activationCount;

    public static ComponentFactory.Prepared prepare(JsonObject template) {
        PreparedTemplate prepared = prepareShakeTemplate(template);
        return context -> new CameraShakeSourceEffectComponent(context, prepared);
    }

    private static PreparedTemplate prepareShakeTemplate(JsonObject template) {
        JsonObject source = template.has("camera_shake_source") && template.get("camera_shake_source").isJsonObject()
                ? template.getAsJsonObject("camera_shake_source") : null;
        String shakeClass = stringField(source, "camera_shake_class", stringField(template, "CameraShake", ""));
        String attenuation = stringField(source, "attenuation", stringField(template, "Attenuation", "Quadratic"));
        int sep = attenuation.lastIndexOf("::");
        if (sep >= 0) attenuation = attenuation.substring(sep + 2);
        float inner = (float) numberField(source, "inner_attenuation_radius", number(template, "InnerAttenuationRadius", 100.0));
        float outer = (float) numberField(source, "outer_attenuation_radius", number(template, "OuterAttenuationRadius", 1000.0));
        boolean autoStart = boolField(source, "auto_start", boolField(template, "bAutoStart", false));
        boolean singleInstance = boolField(source, "single_instance", boolField(template, "bSingleInstance", false));
        JsonObject pattern = extractPatternObject(source, template);
        PerlinNoiseCameraShake.Pattern parsedPattern = pattern == null ? null : PerlinNoiseCameraShake.Pattern.fromJson(pattern);
        return new PreparedTemplate(prepareTemplate(template), shakeClass, attenuation, inner, outer, autoStart,
                singleInstance, pattern, parsedPattern);
    }

    private static @Nullable JsonObject extractPatternObject(@Nullable JsonObject source, JsonObject template) {
        if (source != null && source.has("root_shake_pattern") && source.get("root_shake_pattern").isJsonObject()) {
            return source.getAsJsonObject("root_shake_pattern").deepCopy();
        }
        if (template.has("root_shake_pattern") && template.get("root_shake_pattern").isJsonObject()) {
            return template.getAsJsonObject("root_shake_pattern").deepCopy();
        }
        if (template.has("RootShakePattern") && template.get("RootShakePattern").isJsonObject()) {
            return template.getAsJsonObject("RootShakePattern").deepCopy();
        }
        return null;
    }

    public CameraShakeSourceEffectComponent(ComponentFactory.Context context, JsonObject template) {
        this(context, prepareShakeTemplate(template));
    }

    private CameraShakeSourceEffectComponent(ComponentFactory.Context context, PreparedTemplate template) {
        super(context, template.base());
        this.shakeTemplate = template;
        this.seedBase = computeSeedBase(context, template);
        define("InnerAttenuationRadius", ComponentValue.floating(Kind.FLOAT, template.innerAttenuationRadius(), 0, 0, 0),
                () -> changed(Change.PROPERTY));
        define("OuterAttenuationRadius", ComponentValue.floating(Kind.FLOAT, template.outerAttenuationRadius(), 0, 0, 0),
                () -> changed(Change.PROPERTY));
        define("bAutoStart", ComponentValue.bool(template.autoStart()), () -> changed(Change.PROPERTY));
        define("bSingleInstance", ComponentValue.bool(template.singleInstance()), () -> changed(Change.PROPERTY));
        setter("SetInnerAttenuationRadius", Kind.FLOAT, (value, defaults) -> apply("InnerAttenuationRadius", value));
        setter("SetOuterAttenuationRadius", Kind.FLOAT, (value, defaults) -> apply("OuterAttenuationRadius", value));
    }

    @Override
    public void activate(boolean reset) {
        boolean shouldStart = reset || !active();
        super.activate(reset);
        if (shouldStart && autoStart() && shakeTemplate.parsedPattern() != null) {
            LumenCameraShakeManager.INSTANCE.start(this, shakeTemplate.parsedPattern(), nextSeed());
        }
    }

    @Override
    public void deactivate() {
        super.deactivate();
        LumenCameraShakeManager.INSTANCE.stopGracefully(this);
    }

    @Override
    public void close() {
        try {
            super.close();
        } finally {
            LumenCameraShakeManager.INSTANCE.stopImmediately(this);
        }
    }

    public void startShake() {
        startShake(nextSeed());
    }

    public void startShake(long seed) {
        requireAlive();
        if (shakeTemplate.parsedPattern() != null) {
            LumenCameraShakeManager.INSTANCE.start(this, shakeTemplate.parsedPattern(), seed);
        }
    }

    public void stopShake(boolean immediately) {
        if (immediately) {
            LumenCameraShakeManager.INSTANCE.stopImmediately(this);
        } else {
            LumenCameraShakeManager.INSTANCE.stopGracefully(this);
        }
    }

    public String shakeClass() { return shakeTemplate.shakeClass(); }
    public String attenuation() { return shakeTemplate.attenuation(); }
    public float innerAttenuationRadius() { return (float) value("InnerAttenuationRadius").number(0); }
    public float outerAttenuationRadius() { return (float) value("OuterAttenuationRadius").number(0); }
    public boolean autoStart() { return value("bAutoStart").number(0) != 0; }
    public boolean singleInstance() { return value("bSingleInstance").number(0) != 0; }
    public @Nullable JsonObject rootShakePattern() { return shakeTemplate.rootShakePattern(); }
    public PerlinNoiseCameraShake.@Nullable Pattern parsedPattern() { return shakeTemplate.parsedPattern(); }

    private long nextSeed() {
        return mix64(seedBase ^ (++activationCount * 0x9E3779B97F4A7C15L));
    }

    private static long computeSeedBase(ComponentFactory.Context context, PreparedTemplate template) {
        long h = 0x9E3779B97F4A7C15L;
        h ^= template.shakeClass().hashCode();
        h = mix64(h);
        Vec3 origin = context.simulationOrigin();
        if (origin != null) {
            h ^= Double.doubleToLongBits(origin.x) * 31L
                    ^ Double.doubleToLongBits(origin.y) * 131L
                    ^ Double.doubleToLongBits(origin.z) * 521L;
        }
        h ^= INSTANCE_SEQUENCE.getAndIncrement() * 0x94D049BB133111EBL;
        return mix64(h);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static String stringField(@Nullable JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key)) return fallback;
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : fallback;
    }

    private static double numberField(@Nullable JsonObject obj, String key, double fallback) {
        if (obj == null || !obj.has(key)) return fallback;
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber() ? el.getAsDouble() : fallback;
    }

    private static boolean boolField(@Nullable JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key)) return fallback;
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() ? el.getAsBoolean() : fallback;
    }
}
