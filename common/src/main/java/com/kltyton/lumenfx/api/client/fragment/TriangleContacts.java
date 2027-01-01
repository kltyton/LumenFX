package com.kltyton.lumenfx.api.client.fragment;

import java.util.Objects;

/**
 * Optional surface narrow phase for moving and fixed meshes, including open shells. The budget counts
 * unordered triangle pairs before culling. Each movable endpoint may evaluate the pair.
 * Voxel boxes use triangle/AABB tests. Their separate worst-case cost is exposed by candidateBoxPairs.
 */
public record TriangleContacts(int maxTrianglePairs) {
    public static final int MAX_TRIANGLES_PER_BODY = 512;
    public static final int MAX_PAIRS = 65_536;
    public static final TriangleContacts DEFAULT = new TriangleContacts(16_384);

    public TriangleContacts {
        if (maxTrianglePairs < 1 || maxTrianglePairs > MAX_PAIRS)
            throw new IllegalArgumentException("Triangle contact budget must be 1–65536 pairs");
    }

    /** Count possible pairs, including links that can break. Fixed/fixed pairs have no solver lane. */
    public static long candidatePairs(PreparedFragments data) {
        Objects.requireNonNull(data);
        long total = 0, moving = 0, pairs = 0;
        for (int i = 0; i < data.fragments().size(); i++) {
            int count = data.triangleCount(i);
            boolean fixed = data.fragments().get(i).fixed();
            pairs += count * (fixed ? moving : total);
            if (!fixed) moving += count;
            total += count;
        }
        return pairs;
    }

    /** Triangle/box pairs per sweep, before swept bounds rejection. Excludes immovable fragments. */
    public static long candidateBoxPairs(PreparedFragments data, int boxes) {
        if (boxes < 0 || boxes > 64) throw new IllegalArgumentException("Expected 0–64 obstacle boxes");
        long count = 0;
        for (int i = 0; i < data.fragments().size(); i++)
            if (!data.fragments().get(i).fixed()) count += data.triangleCount(i);
        return count * boxes;
    }

    /** Optional worker-side preflight. Upload repeats this O(body count) check before GPU allocation. */
    public void validate(PreparedFragments data) {
        long pairs = candidatePairs(data);
        for (int i = 0; i < data.fragments().size(); i++) {
            int count = data.triangleCount(i);
            int minimum = data.fragments().get(i).solid() instanceof TriangleShell ? 1 : 4;
            if (count < minimum || count > MAX_TRIANGLES_PER_BODY)
                throw new IllegalArgumentException("Triangle contact body " + i + " has " + count
                        + " triangles (limit " + minimum + "–512)");
        }
        if (pairs > maxTrianglePairs)
            throw new IllegalArgumentException("Triangle contacts require " + pairs + " pairs, budget " + maxTrianglePairs);
    }
}
