package com.kltyton.lumenfx.host;

import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe MC 26.1.2 host compatibility helpers (C09).
 * Must never reference any {@code net.minecraft.client.*}, Blaze3D, or LWJGL type.
 */
public final class LumenServerCompat {
    private LumenServerCompat() { }

    public static int chunkX(ChunkPos pos) { return pos.x(); }
    public static int chunkZ(ChunkPos pos) { return pos.z(); }
    public static int chunkMinY(ChunkAccess chunk) { return chunk.getMinY(); }
    public static int chunkMaxY(ChunkAccess chunk) { return chunk.getMaxY(); }
    public static int minSection(Level level) { return level.getMinSectionY(); }
    public static int maxSectionExclusive(Level level) { return level.getMaxSectionY() + 1; }
    public static int maxSectionInclusive(Level level) { return level.getMaxSectionY(); }
    public static Direction nearestDirection(Vec3 vec) { return Direction.getApproximateNearest(vec); }

    public static float tickRate(Level level) {
        return level.tickRateManager().tickrate();
    }

    public static boolean isTickFrozen(Level level) {
        return level.tickRateManager().isFrozen();
    }

    public static boolean isTickStepping(Level level) {
        return level.tickRateManager().isSteppingForward();
    }
}
