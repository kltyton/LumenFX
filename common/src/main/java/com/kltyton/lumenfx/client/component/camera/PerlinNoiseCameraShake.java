package com.kltyton.lumenfx.client.component.camera;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;

/**
 * Exact UE5.9 Perlin-noise camera shake pattern and state evaluator.
 *
 * <p>Implements {@code FMathPerlinHelpers::Permutation[512]}, {@code FMath::PerlinNoise1D},
 * {@code FPerlinNoiseShaker}, {@code UPerlinNoiseCameraShakePattern} defaults, and
 * {@code FCameraShakeState} linear blend-in / blend-out envelope evaluation.
 */
public final class PerlinNoiseCameraShake {
    /** Standard Ken Perlin 256-entry permutation table repeated twice to 512 entries (UE5.9 FMathPerlinHelpers). */
    static final int[] PERMUTATION = new int[512];

    private static final int[] PERMUTATION_BASE = {
        151, 160, 137,  91,  90,  15, 131,  13, 201,  95,  96,  53, 194, 233,   7, 225,
        140,  36, 103,  30,  69, 142,   8,  99,  37, 240,  21,  10,  23, 190,   6, 148,
        247, 120, 234,  75,   0,  26, 197,  62,  94, 252, 219, 203, 117,  35,  11,  32,
         57, 177,  33,  88, 237, 149,  56,  87, 174,  20, 125, 136, 171, 168,  68, 175,
         74, 165,  71, 134, 139,  48,  27, 166,  77, 146, 158, 231,  83, 111, 229, 122,
         60, 211, 133, 230, 220, 105,  92,  41,  55,  46, 245,  40, 244, 102, 143,  54,
         65,  25,  63, 161,   1, 216,  80,  73, 209,  76, 132, 187, 208,  89,  18, 169,
        200, 196, 135, 130, 116, 188, 159,  86, 164, 100, 109, 198, 173, 186,   3,  64,
         52, 217, 226, 250, 124, 123,   5, 202,  38, 147, 118, 126, 255,  82,  85, 212,
        207, 206,  59, 227,  47,  16,  58,  17, 182, 189,  28,  42, 223, 183, 170, 213,
        119, 248, 152,   2,  44, 154, 163,  70, 221, 153, 101, 155, 167,  43, 172,   9,
        129,  22,  39, 253,  19,  98, 108, 110,  79, 113, 224, 232, 178, 185, 112, 104,
        218, 246,  97, 228, 251,  34, 242, 193, 238, 210, 144,  12, 191, 179, 162, 241,
         81,  51, 145, 235, 249,  14, 239, 107,  49, 192, 214,  31, 181, 199, 106, 157,
        184,  84, 204, 176, 115, 121,  50,  45, 127,   4, 150, 254, 138, 236, 205,  93,
        222, 114,  67,  29,  24,  72, 243, 141, 128, 195,  78,  66, 215,  61, 156, 180
    };

    private static final float[] GRAD1_SCALES = {
        -8.0f / 8.0f, -7.0f / 8.0f, -6.0f / 8.0f, -5.0f / 8.0f,
        -4.0f / 8.0f, -3.0f / 8.0f, -2.0f / 8.0f, -1.0f / 8.0f,
         1.0f / 8.0f,  2.0f / 8.0f,  3.0f / 8.0f,  4.0f / 8.0f,
         5.0f / 8.0f,  6.0f / 8.0f,  7.0f / 8.0f,  8.0f / 8.0f
    };

    static {
        System.arraycopy(PERMUTATION_BASE, 0, PERMUTATION, 0, 256);
        System.arraycopy(PERMUTATION_BASE, 0, PERMUTATION, 256, 256);
    }

    /** Single-axis Perlin noise shaker parameters ({@code FPerlinNoiseShaker}). */
    public record Shaker(float amplitude, float frequency) {
        public static final Shaker DEFAULT_AXIS = new Shaker(1.0f, 1.0f);
        public static final Shaker DEFAULT_FOV = new Shaker(0.0f, 1.0f);
    }

    /** Immutable configuration matching {@code UPerlinNoiseCameraShakePattern}. */
    public record Pattern(
            float locationAmplitudeMultiplier,
            float locationFrequencyMultiplier,
            Shaker x,
            Shaker y,
            Shaker z,
            float rotationAmplitudeMultiplier,
            float rotationFrequencyMultiplier,
            Shaker pitch,
            Shaker yaw,
            Shaker roll,
            Shaker fov,
            float duration,
            float blendInTime,
            float blendOutTime) {

        public static final Pattern DEFAULTS = new Pattern(
                1.0f,
                1.0f,
                Shaker.DEFAULT_AXIS,
                Shaker.DEFAULT_AXIS,
                Shaker.DEFAULT_AXIS,
                0.0f,
                1.0f,
                Shaker.DEFAULT_AXIS,
                Shaker.DEFAULT_AXIS,
                Shaker.DEFAULT_AXIS,
                Shaker.DEFAULT_FOV,
                1.0f,
                0.2f,
                0.2f);

        public Pattern {
            Objects.requireNonNull(x, "x");
            Objects.requireNonNull(y, "y");
            Objects.requireNonNull(z, "z");
            Objects.requireNonNull(pitch, "pitch");
            Objects.requireNonNull(yaw, "yaw");
            Objects.requireNonNull(roll, "roll");
            Objects.requireNonNull(fov, "fov");
        }

        public boolean isInfinite() {
            return duration <= 0.0f;
        }

        /** Parses both PascalCase UE native property names and snake_case keys, applying UE5.9 constructor defaults. */
        public static Pattern fromJson(@Nullable JsonObject json) {
            if (json == null) {
                return DEFAULTS;
            }
            float locAmp = floatField(json, "LocationAmplitudeMultiplier", "location_amplitude_multiplier", 1.0f);
            float locFreq = floatField(json, "LocationFrequencyMultiplier", "location_frequency_multiplier", 1.0f);
            Shaker x = shakerField(json, "X", "x", 1.0f, 1.0f);
            Shaker y = shakerField(json, "Y", "y", 1.0f, 1.0f);
            Shaker z = shakerField(json, "Z", "z", 1.0f, 1.0f);
            float rotAmp = floatField(json, "RotationAmplitudeMultiplier", "rotation_amplitude_multiplier", 0.0f);
            float rotFreq = floatField(json, "RotationFrequencyMultiplier", "rotation_frequency_multiplier", 1.0f);
            Shaker pitch = shakerField(json, "Pitch", "pitch", 1.0f, 1.0f);
            Shaker yaw = shakerField(json, "Yaw", "yaw", 1.0f, 1.0f);
            Shaker roll = shakerField(json, "Roll", "roll", 1.0f, 1.0f);
            Shaker fov = shakerField(json, "FOV", "fov", 0.0f, 1.0f);
            float duration = floatField(json, "Duration", "duration", 1.0f);
            float blendIn = Math.max(0.0f, floatField(json, "BlendInTime", "blend_in_time", 0.2f));
            float blendOut = Math.max(0.0f, floatField(json, "BlendOutTime", "blend_out_time", 0.2f));
            return new Pattern(locAmp, locFreq, x, y, z, rotAmp, rotFreq, pitch, yaw, roll, fov, duration, blendIn, blendOut);
        }
    }

    /** Evaluated camera-local offset for one update step; channel outputs are already scaled by {@code envelopeWeight}. */
    public record Offset(
            float localForwardCm,
            float localRightCm,
            float localUpCm,
            float pitchDeg,
            float yawDeg,
            float rollDeg,
            float fovDeg,
            float envelopeWeight) {
        public static final Offset ZERO = new Offset(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
    }

    private final Pattern pattern;
    private float xOffset;
    private float yOffset;
    private float zOffset;
    private float pitchOffset;
    private float yawOffset;
    private float rollOffset;
    private float fovOffset;
    private float elapsed;
    private float stopElapsed;
    private boolean stopping;
    private boolean finished;

    public PerlinNoiseCameraShake(Pattern pattern) {
        this(pattern, ThreadLocalRandom.current().nextLong());
    }

    public PerlinNoiseCameraShake(Pattern pattern, long seed) {
        this.pattern = Objects.requireNonNull(pattern, "pattern");
        SplittableRandom random = new SplittableRandom(seed);
        this.xOffset = randomInitialOffset(random);
        this.yOffset = randomInitialOffset(random);
        this.zOffset = randomInitialOffset(random);
        this.pitchOffset = randomInitialOffset(random);
        this.yawOffset = randomInitialOffset(random);
        this.rollOffset = randomInitialOffset(random);
        this.fovOffset = randomInitialOffset(random);
    }

    public Pattern pattern() {
        return pattern;
    }

    public boolean isInfinite() {
        return pattern.isInfinite();
    }

    public boolean isFinished() {
        return finished;
    }

    public float elapsed() {
        return elapsed;
    }

    /** Stops the shake immediately or initiates a linear blend-out over {@code pattern.blendOutTime()}. */
    public void stop(boolean immediately) {
        if (finished) {
            return;
        }
        if (immediately || pattern.blendOutTime() <= 0.0f) {
            finished = true;
            return;
        }
        if (!stopping) {
            stopping = true;
            stopElapsed = 0.0f;
        }
    }

    /** Advances this shake by {@code dt} seconds and returns the envelope-weighted UE camera-local offset. */
    public Offset update(float dt) {
        if (finished) {
            return Offset.ZERO;
        }
        float safeDt = Float.isFinite(dt) && dt > 0.0f ? dt : 0.0f;
        elapsed += safeDt;
        if (stopping) {
            stopElapsed += safeDt;
        }

        if (pattern.duration() > 0.0f && elapsed >= pattern.duration()) {
            finished = true;
            return Offset.ZERO;
        }
        if (stopping && (pattern.blendOutTime() <= 0.0f || stopElapsed >= pattern.blendOutTime())) {
            finished = true;
            return Offset.ZERO;
        }

        float envelope = evaluateEnvelope();
        if (envelope <= 0.0f) {
            // Advance noise phases even at t = 0 or zero-weight boundary to stay continuous with UE5.
            advancePhases(safeDt);
            return new Offset(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
        }

        advancePhases(safeDt);
        float locAmp = pattern.locationAmplitudeMultiplier() * envelope;
        float rotAmp = pattern.rotationAmplitudeMultiplier() * envelope;

        float locX = pattern.x().amplitude() * locAmp * perlinNoise1D(xOffset);
        float locY = pattern.y().amplitude() * locAmp * perlinNoise1D(yOffset);
        float locZ = pattern.z().amplitude() * locAmp * perlinNoise1D(zOffset);

        float pitch = pattern.pitch().amplitude() * rotAmp * perlinNoise1D(pitchOffset);
        float yaw = pattern.yaw().amplitude() * rotAmp * perlinNoise1D(yawOffset);
        float roll = pattern.roll().amplitude() * rotAmp * perlinNoise1D(rollOffset);

        float fov = pattern.fov().amplitude() * envelope * perlinNoise1D(fovOffset);

        return new Offset(locX, locY, locZ, pitch, yaw, roll, fov, envelope);
    }

    /** Evaluates the current envelope weight in {@code [0, 1]} without advancing time. */
    public float evaluateEnvelope() {
        if (finished) {
            return 0.0f;
        }
        float duration = pattern.duration();
        if (duration > 0.0f && elapsed >= duration) {
            return 0.0f;
        }

        float blendInTime = pattern.blendInTime();
        float blendInWeight = (blendInTime > 0.0f && elapsed < blendInTime)
                ? clamp01(elapsed / blendInTime)
                : 1.0f;

        float blendOutTime = pattern.blendOutTime();
        float blendOutWeight = 1.0f;
        if (duration > 0.0f && blendOutTime > 0.0f) {
            float blendOutStart = Math.max(0.0f, duration - blendOutTime);
            if (elapsed > blendOutStart) {
                blendOutWeight = clamp01((duration - elapsed) / blendOutTime);
            }
        }

        float weight = Math.min(blendInWeight, blendOutWeight);
        if (stopping) {
            float stopWeight = blendOutTime > 0.0f
                    ? clamp01(1.0f - (stopElapsed / blendOutTime))
                    : 0.0f;
            weight = Math.min(weight, stopWeight);
        }
        return weight;
    }

    private void advancePhases(float dt) {
        float locFreq = pattern.locationFrequencyMultiplier();
        xOffset += pattern.x().frequency() * locFreq * dt;
        yOffset += pattern.y().frequency() * locFreq * dt;
        zOffset += pattern.z().frequency() * locFreq * dt;

        float rotFreq = pattern.rotationFrequencyMultiplier();
        pitchOffset += pattern.pitch().frequency() * rotFreq * dt;
        yawOffset += pattern.yaw().frequency() * rotFreq * dt;
        rollOffset += pattern.roll().frequency() * rotFreq * dt;

        fovOffset += pattern.fov().frequency() * dt;
    }

    /** Exact UE5.9 {@code FMath::PerlinNoise1D(float Value)}. */
    public static float perlinNoise1D(float x) {
        if (!Float.isFinite(x)) {
            return 0.0f;
        }
        int intX = (int) Math.floor(x);
        float fracX = x - intX;
        int a = PERMUTATION[intX & 255];
        int b = PERMUTATION[(intX + 1) & 255];
        float u = smoothCurve(fracX);
        float gA = grad1(a, fracX);
        float gB = grad1(b, fracX - 1.0f);
        return 2.0f * (gA + u * (gB - gA));
    }

    /** Quintic Hermite fade {@code 6t^5 - 15t^4 + 10t^3}. */
    static float smoothCurve(float t) {
        return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
    }

    private static float grad1(int hash, float x) {
        return GRAD1_SCALES[hash & 15] * x;
    }

    private static float randomInitialOffset(SplittableRandom random) {
        return (float) (random.nextDouble() * 255.0);
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private static Shaker shakerField(JsonObject obj, String pascalKey, String snakeKey,
                                      float defaultAmplitude, float defaultFrequency) {
        JsonObject sub = objectField(obj, pascalKey, snakeKey);
        if (sub == null) {
            return new Shaker(defaultAmplitude, defaultFrequency);
        }
        float amplitude = floatField(sub, "Amplitude", "amplitude", defaultAmplitude);
        float frequency = floatField(sub, "Frequency", "frequency", defaultFrequency);
        return new Shaker(amplitude, frequency);
    }

    private static @Nullable JsonObject objectField(JsonObject obj, String pascalKey, String snakeKey) {
        JsonElement el = obj.has(pascalKey) ? obj.get(pascalKey) : (obj.has(snakeKey) ? obj.get(snakeKey) : null);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static float floatField(JsonObject obj, String pascalKey, String snakeKey, float fallback) {
        JsonElement el = obj.has(pascalKey) ? obj.get(pascalKey) : (obj.has(snakeKey) ? obj.get(snakeKey) : null);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            float v = el.getAsFloat();
            return Float.isFinite(v) ? v : fallback;
        }
        return fallback;
    }
}
