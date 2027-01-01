package com.kltyton.lumenfx.client.render.gpu.json;

import java.util.TreeMap;
import java.util.TreeSet;

/** Best fit and contiguous range coalescing. Touched only at emitter birth, retirement or compaction. */
final class JsonParticleArena {
    private final TreeMap<Integer, Integer> free = new TreeMap<>();
    private final TreeMap<Integer, TreeSet<Integer>> byLength = new TreeMap<>();
    private int end;

    int size() { return end; }

    void clear() {
        end = 0;
        free.clear();
        byLength.clear();
    }

    private void insert(int base, int length) {
        free.put(base, length);
        byLength.computeIfAbsent(length, ignored -> new TreeSet<>()).add(base);
    }

    private void remove(int base, int length) {
        free.remove(base);
        var ranges = byLength.get(length);
        ranges.remove(base);
        if (ranges.isEmpty()) byLength.remove(length);
    }

    int allocate(int count) {
        if (count <= 0) throw new IllegalArgumentException("invalid particle count");
        var match = byLength.ceilingEntry(count);
        if (match == null) {
            int base = end;
            end = Math.addExact(end, count);
            return base;
        }
        int length = match.getKey();
        int base = match.getValue().first();
        remove(base, length);
        if (length > count) insert(base + count, length - count);
        return base;
    }

    void release(int base, int count) {
        if (base < 0 || count <= 0 || base > end - count) throw new IllegalArgumentException("invalid particle range");
        var left = free.floorEntry(base);
        var right = free.ceilingEntry(base);
        if ((left != null && left.getKey() + left.getValue() > base)
                || (right != null && right.getKey() < base + count))
            throw new IllegalStateException("overlapping free particle slots");
        if (left != null && left.getKey() + left.getValue() == base) {
            remove(left.getKey(), left.getValue());
            base = left.getKey();
            count += left.getValue();
        }
        if (right != null && right.getKey() == base + count) {
            remove(right.getKey(), right.getValue());
            count += right.getValue();
        }
        if (base + count == end) end = base;
        else insert(base, count);
    }
}
