package com.kltyton.lumenfx.client.simulation.niagara;

/** One invocation's XORWOW state; all chunks consume the same four lanes. */
public final class BatchRandom {
    private final int[] words;

    public BatchRandom() {
        NativeVectorMath.initialize();
        words = new int[24];
        initialize(words);
    }

    public BatchRandom(int[] initialState) {
        if (initialState.length != 24) throw new IllegalArgumentException("A vector random state needs 24 words");
        words = initialState.clone();
    }

    /** Creates a deterministic 4-lane XORWOW state derived purely from the given 64-bit seed. */
    public static BatchRandom fromSeed(long seed) {
        int[] state = new int[24];
        long s = seed;
        for (int i = 0; i < 24; i += 2) {
            s = NiagaraSeed.mix64(s + 0x9E3779B97F4A7C15L * (i + 1));
            state[i] = (int) s;
            state[i + 1] = (int) (s >>> 32);
        }
        // Guarantee every XORWOW lane has non-zero shift-register state (words[0..19]).
        for (int lane = 0; lane < 4; lane++) {
            if ((state[lane] | state[4 + lane] | state[8 + lane] | state[12 + lane] | state[16 + lane]) == 0) {
                state[lane] = 0x6D2B79F5 ^ (lane + 1);
            }
        }
        return new BatchRandom(state);
    }

    public void next(float[] destination) {
        for (int lane = 0; lane < 4; lane++) {
            int t = words[16 + lane], s = words[lane];
            words[16 + lane] = words[12 + lane];
            words[12 + lane] = words[8 + lane];
            words[8 + lane] = words[4 + lane];
            words[4 + lane] = s;
            t ^= t >>> 2;
            t ^= t << 1;
            t ^= s << 4;
            words[lane] = t;
            words[20 + lane] += 362437;
            int bits = t + words[20 + lane];
            destination[lane] = Float.intBitsToFloat(bits >>> 9 | 0x3f800000) - 1f;
        }
    }

    int[] stateWords() { return words; }

    private static native void initialize(int[] words);
}
