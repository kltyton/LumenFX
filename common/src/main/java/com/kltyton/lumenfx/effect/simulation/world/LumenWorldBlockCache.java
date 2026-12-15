package com.kltyton.lumenfx.effect.simulation.world;

import com.kltyton.lumenfx.effect.simulation.unity.UnityParticleContacts.SolidBox;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Per-level 4x4x4 micro-cluster cache of static block collision boxes with revision tracking
 * for immediate invalidation on client block edits, chunk reloads, and level unloads.
 */
public final class LumenWorldBlockCache {
    private static final int CLUSTER_SHIFT = 2;
    private static final int CLUSTER_SIZE = 1 << CLUSTER_SHIFT;
    private static final int MAX_CACHED_CLUSTERS = 4096;
    private static final SolidBox[] EMPTY_CLUSTER = new SolidBox[0];

    private static final class LevelState {
        final AtomicInteger revision = new AtomicInteger(1);
        final ConcurrentHashMap<Long, SolidBox[]> clusters = new ConcurrentHashMap<>();
        final ConcurrentHashMap<Long, Set<Long>> chunkClusters = new ConcurrentHashMap<>();

        void clearClusters() {
            clusters.clear();
            chunkClusters.clear();
            revision.incrementAndGet();
        }
    }

    private static final Map<Level, LevelState> LEVEL_STATES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private LumenWorldBlockCache() { }

    private static LevelState stateFor(Level level) {
        synchronized (LEVEL_STATES) {
            return LEVEL_STATES.computeIfAbsent(level, ignored -> new LevelState());
        }
    }

    private static @Nullable LevelState peekState(Level level) {
        synchronized (LEVEL_STATES) {
            return LEVEL_STATES.get(level);
        }
    }

    public static int revision(Level level) {
        return stateFor(level).revision.get();
    }

    public static void invalidateBlock(Level level, int blockX, int blockY, int blockZ) {
        LevelState state = peekState(level);
        if (state == null) return;
        long clusterKey = BlockPos.asLong(blockX >> CLUSTER_SHIFT, blockY >> CLUSTER_SHIFT, blockZ >> CLUSTER_SHIFT);
        state.clusters.remove(clusterKey);
        state.revision.incrementAndGet();
    }

    public static void invalidateChunk(Level level, int chunkX, int chunkZ) {
        LevelState state = peekState(level);
        if (state == null) return;
        Set<Long> owned = state.chunkClusters.remove(packChunkKey(chunkX, chunkZ));
        if (owned != null) {
            for (Long clusterKey : owned) {
                state.clusters.remove(clusterKey);
            }
        }
        state.revision.incrementAndGet();
    }

    public static void evictLevel(Level level) {
        synchronized (LEVEL_STATES) {
            LevelState removed = LEVEL_STATES.remove(level);
            if (removed != null) {
                removed.clearClusters();
            }
        }
    }

    /**
     * Collects all static block collision boxes intersecting {@code region}.
     * Returns {@code false} if any intersected chunk is not currently loaded.
     */
    public static boolean queryBoxes(Level level, AABB region,
                                     @Nullable Predicate<BlockState> blockRule,
                                     BlockPos.MutableBlockPos scratchPos,
                                     List<SolidBox> out) {
        if (blockRule != null) {
            return queryFilteredDirect(level, region, blockRule, scratchPos, out);
        }
        LevelState state = stateFor(level);
        int cx0 = ((int) Math.floor(region.minX)) >> CLUSTER_SHIFT;
        int cy0 = ((int) Math.floor(region.minY)) >> CLUSTER_SHIFT;
        int cz0 = ((int) Math.floor(region.minZ)) >> CLUSTER_SHIFT;
        int cx1 = ((int) Math.floor(region.maxX)) >> CLUSTER_SHIFT;
        int cy1 = ((int) Math.floor(region.maxY)) >> CLUSTER_SHIFT;
        int cz1 = ((int) Math.floor(region.maxZ)) >> CLUSTER_SHIFT;
        boolean complete = true;

        for (int cx = cx0; cx <= cx1; cx++) {
            int chunkX = cx >> 2;
            for (int cz = cz0; cz <= cz1; cz++) {
                int chunkZ = cz >> 2;
                if (!level.hasChunk(chunkX, chunkZ)) {
                    complete = false;
                    continue;
                }
                for (int cy = cy0; cy <= cy1; cy++) {
                    long key = BlockPos.asLong(cx, cy, cz);
                    SolidBox[] boxes = state.clusters.get(key);
                    if (boxes == null) {
                        boxes = bakeCluster(level, cx, cy, cz, scratchPos);
                        if (state.clusters.size() >= MAX_CACHED_CLUSTERS) {
                            state.clusters.clear();
                            state.chunkClusters.clear();
                        }
                        state.clusters.put(key, boxes);
                        state.chunkClusters
                                .computeIfAbsent(packChunkKey(chunkX, chunkZ), ignored -> ConcurrentHashMap.newKeySet())
                                .add(key);
                    }
                    for (int i = 0; i < boxes.length; i++) {
                        SolidBox b = boxes[i];
                        if (b.maxX() >= region.minX && b.minX() <= region.maxX
                                && b.maxY() >= region.minY && b.minY() <= region.maxY
                                && b.maxZ() >= region.minZ && b.minZ() <= region.maxZ) {
                            out.add(b);
                        }
                    }
                }
            }
        }
        return complete;
    }

    private static long packChunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    private static SolidBox[] bakeCluster(Level level, int cx, int cy, int cz,
                                          BlockPos.MutableBlockPos pos) {
        int baseX = cx << CLUSTER_SHIFT;
        int baseY = cy << CLUSTER_SHIFT;
        int baseZ = cz << CLUSTER_SHIFT;
        ArrayList<SolidBox> collected = null;
        for (int dx = 0; dx < CLUSTER_SIZE; dx++) {
            int bx = baseX + dx;
            for (int dz = 0; dz < CLUSTER_SIZE; dz++) {
                int bz = baseZ + dz;
                for (int dy = 0; dy < CLUSTER_SIZE; dy++) {
                    int by = baseY + dy;
                    pos.set(bx, by, bz);
                    BlockState blockState = level.getBlockState(pos);
                    if (blockState.isAir()) continue;
                    VoxelShape shape = blockState.getCollisionShape(level, pos);
                    if (shape.isEmpty()) continue;
                    if (collected == null) collected = new ArrayList<>(16);
                    final ArrayList<SolidBox> target = collected;
                    final long blockKey = BlockPos.asLong(bx, by, bz);
                    final double ox = bx, oy = by, oz = bz;
                    shape.forAllBoxes((x0, y0, z0, x1, y1, z1) ->
                            target.add(new SolidBox(ox + x0, oy + y0, oz + z0, ox + x1, oy + y1, oz + z1, blockKey)));
                }
            }
        }
        return collected == null ? EMPTY_CLUSTER : collected.toArray(SolidBox[]::new);
    }

    private static boolean queryFilteredDirect(Level level, AABB region,
                                               Predicate<BlockState> blockRule,
                                               BlockPos.MutableBlockPos pos,
                                               List<SolidBox> out) {
        int minX = (int) Math.floor(region.minX);
        int minY = (int) Math.floor(region.minY);
        int minZ = (int) Math.floor(region.minZ);
        int maxX = (int) Math.floor(region.maxX);
        int maxY = (int) Math.floor(region.maxY);
        int maxZ = (int) Math.floor(region.maxZ);
        boolean complete = true;
        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                if (!level.hasChunk(bx >> 4, bz >> 4)) {
                    complete = false;
                    continue;
                }
                for (int by = minY; by <= maxY; by++) {
                    pos.set(bx, by, bz);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir() || !blockRule.test(state)) continue;
                    VoxelShape shape = state.getCollisionShape(level, pos);
                    if (shape.isEmpty()) continue;
                    final long key = BlockPos.asLong(bx, by, bz);
                    final double ox = bx, oy = by, oz = bz;
                    shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
                        double ax0 = ox + x0, ay0 = oy + y0, az0 = oz + z0;
                        double ax1 = ox + x1, ay1 = oy + y1, az1 = oz + z1;
                        if (ax1 >= region.minX && ax0 <= region.maxX
                                && ay1 >= region.minY && ay0 <= region.maxY
                                && az1 >= region.minZ && az0 <= region.maxZ) {
                            out.add(new SolidBox(ax0, ay0, az0, ax1, ay1, az1, key));
                        }
                    });
                }
            }
        }
        return complete;
    }
}
