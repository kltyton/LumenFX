package com.kltyton.lumenfx.common.collision;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Primitive structure-of-arrays buffer storing world-space AABBs for zero-allocation collision sweeps.
 */
public final class AabbList {
    public static final byte BLOCK = 0;

    private double[] coords = new double[64 * 6];
    private byte[] kinds = new byte[64];
    private long[] keys = new long[64];
    private @Nullable Object[] payloads = new Object[64];
    private int count;

    public void clear() {
        if (count > 0) {
            Arrays.fill(payloads, 0, count, null);
            count = 0;
        }
    }

    public boolean isEmpty() {
        return count == 0;
    }

    public int size() {
        return count;
    }

    public void add(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                    byte kind, long key, @Nullable Object payload) {
        int idx = count++;
        if (idx >= kinds.length) {
            int nextCap = kinds.length << 1;
            coords = Arrays.copyOf(coords, nextCap * 6);
            kinds = Arrays.copyOf(kinds, nextCap);
            keys = Arrays.copyOf(keys, nextCap);
            payloads = Arrays.copyOf(payloads, nextCap);
        }
        int base = idx * 6;
        coords[base] = minX;
        coords[base + 1] = minY;
        coords[base + 2] = minZ;
        coords[base + 3] = maxX;
        coords[base + 4] = maxY;
        coords[base + 5] = maxZ;
        kinds[idx] = kind;
        keys[idx] = key;
        payloads[idx] = payload;
    }

    void shiftRange(int startIndex, double dx, double dy, double dz) {
        for (int i = startIndex; i < count; i++) {
            int base = i * 6;
            coords[base] += dx;
            coords[base + 1] += dy;
            coords[base + 2] += dz;
            coords[base + 3] += dx;
            coords[base + 4] += dy;
            coords[base + 5] += dz;
        }
    }

    public double minX(int i) { return coords[i * 6]; }
    public double minY(int i) { return coords[i * 6 + 1]; }
    public double minZ(int i) { return coords[i * 6 + 2]; }
    public double maxX(int i) { return coords[i * 6 + 3]; }
    public double maxY(int i) { return coords[i * 6 + 4]; }
    public double maxZ(int i) { return coords[i * 6 + 5]; }
    public byte kind(int i) { return kinds[i]; }
    public long key(int i) { return keys[i]; }
    public @Nullable Object payload(int i) { return payloads[i]; }
}
