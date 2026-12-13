package com.kltyton.lumenfx.effect.simulation.shape;

/**
 * Traversal mode along an emission arc, edge, or mesh domain.
 */
public enum EmissionArcMode {
    Random,
    Loop,
    PingPong,
    BurstSpread;

    public boolean usesArcSpeed() {
        return this == Loop || this == PingPong;
    }

    public static float applySpread(float value, float spread) {
        if (!(spread > 0.0f)) return value;
        float clamped = Math.max(0.0f, Math.min(1.0f, value));
        return (float) (Math.floor(clamped / spread) * spread);
    }

    public float samplePhase(float spread, float phase, int batchIndex, int batchCount, double randomValue) {
        float raw = switch (this) {
            case Random -> (float) randomValue;
            case Loop -> wrap01(phase);
            case PingPong -> {
                float wrapped = wrap01(phase * 0.5f) * 2.0f;
                yield wrapped <= 1.0f ? wrapped : 2.0f - wrapped;
            }
            case BurstSpread -> batchCount > 0 ? (float) batchIndex / (float) batchCount : 0.0f;
        };
        return applySpread(raw, spread);
    }

    private static float wrap01(float v) {
        float f = v - (float) Math.floor(v);
        return f < 0.0f ? f + 1.0f : f;
    }
}
