package com.kltyton.lumenfx.client.simulation.niagara;

import java.util.concurrent.ThreadLocalRandom;

final class NiagaraSeed {
    private NiagaraSeed() { }

    static int next() { return ThreadLocalRandom.current().nextInt() & 0x7fff; }

    static long mix64(long value) {
        long z = value + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    static int fromSeed(long seed) {
        return (int) (mix64(seed) & 0x7fffL);
    }

    static int derive(int baseSeed, int salt) {
        return (int) (mix64((((long) baseSeed) << 32) ^ (salt * 0x9E3779B9L)) & 0x7fffL);
    }

    /** UE adds the component offset to the source seed in a 32-bit word. */
    static int offset(int source, int componentOffset) { return source + componentOffset; }
}
