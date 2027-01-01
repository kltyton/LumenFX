package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.physics.GpuPhysicsBudget;
import com.kltyton.lumenfx.effect.GpuPhysics;
import net.minecraft.world.phys.Vec3;

/** Same key for submission admission and collision packing. No world or entity references. */
final class JsonWorldWindows {
    private final int[] entries = new int[5 * GpuPhysicsBudget.MAX_WINDOWS];
    private int used;

    static int kind(GpuPhysics physics) {
        return physics.entityCollisions() ? -physics.worldRadius() : physics.worldRadius();
    }

    int find(int x, int y, int z, int kind) {
        for (int i = 0; i < used; i += 5) {
            if (entries[i] == x && entries[i+1] == y && entries[i+2] == z && entries[i+3] == kind)
                return entries[i+4];
        }
        return -1;
    }

    void add(int x, int y, int z, int kind, int marker) {
        if (full()) throw new IllegalStateException("Collision window budget exceeded");
        entries[used++] = x;
        entries[used++] = y;
        entries[used++] = z;
        entries[used++] = kind;
        entries[used++] = marker;
    }

    int size() { return used / 5; }

    boolean full() { return used == entries.length; }

    boolean contains(Vec3 center, GpuPhysics physics) {
        return find((int) Math.floor(center.x), (int) Math.floor(center.y),
                (int) Math.floor(center.z), kind(physics)) >= 0;
    }

    void reserve(Vec3 center, GpuPhysics physics) {
        if (!contains(center, physics)) add((int) Math.floor(center.x), (int) Math.floor(center.y),
                (int) Math.floor(center.z), kind(physics), 0);
    }

    void clear() { used = 0; }
}
