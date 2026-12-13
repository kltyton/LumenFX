package com.kltyton.lumenfx.common.collision;

import com.kltyton.lumenfx.host.LumenMcCompat;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Per-level cached chunk-section collision index implementing {@link WorldBoxQuery}.
 * Populates compact primitive AABB snapshots on the owning game thread and serves lock-free
 * reads to particle simulation workers with instant block- and chunk-change invalidation.
 */
public final class VoxelWorldIndex implements WorldBoxQuery {
    private static final Map<Level, VoxelWorldIndex> BY_LEVEL = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile BooleanSupplier clientOwnerThreadCheck = () -> true;

    private record SectionSnapshot(double[] bounds, long[] posKeys, BlockState[] states, int count) {
        static final SectionSnapshot EMPTY = new SectionSnapshot(new double[0], new long[0], new BlockState[0], 0);
    }

    private final Level level;
    private final ConcurrentHashMap<Long, SectionSnapshot> sections = new ConcurrentHashMap<>();
    private final AtomicInteger version = new AtomicInteger(1);

    private VoxelWorldIndex(Level level) {
        this.level = level;
    }

    public static void clientOwnerCheck(BooleanSupplier check) {
        clientOwnerThreadCheck = check != null ? check : () -> true;
    }

    public static VoxelWorldIndex of(Level level) {
        synchronized (BY_LEVEL) {
            return BY_LEVEL.computeIfAbsent(level, VoxelWorldIndex::new);
        }
    }

    public static void blockChanged(Level level, int x, int y, int z) {
        VoxelWorldIndex index;
        synchronized (BY_LEVEL) {
            index = BY_LEVEL.get(level);
        }
        if (index == null) return;
        long secKey = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
        index.sections.remove(secKey);
        index.version.incrementAndGet();
    }

    public static void chunkChanged(Level level, int chunkX, int chunkZ) {
        VoxelWorldIndex index;
        synchronized (BY_LEVEL) {
            index = BY_LEVEL.get(level);
        }
        if (index == null) return;
        int minSec = LumenMcCompat.minSection(level);
        int maxSec = LumenMcCompat.maxSectionExclusive(level);
        for (int sy = minSec; sy < maxSec; sy++) {
            index.sections.remove(SectionPos.asLong(chunkX, sy, chunkZ));
        }
        index.version.incrementAndGet();
    }

    public static void levelUnloaded(Level level) {
        VoxelWorldIndex removed;
        synchronized (BY_LEVEL) {
            removed = BY_LEVEL.remove(level);
        }
        if (removed != null) {
            removed.sections.clear();
            removed.version.incrementAndGet();
        }
    }

    public int version() {
        return version.get();
    }

    private boolean isOwningThread() {
        if (level.isClientSide()) {
            return clientOwnerThreadCheck.getAsBoolean();
        }
        var server = level.getServer();
        return server == null || server.isSameThread();
    }

    public void prefetch(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!isOwningThread()) return;
        int minSx = (int) Math.floor(minX) >> 4;
        int maxSx = (int) Math.floor(maxX) >> 4;
        int minSy = Math.max(LumenMcCompat.minSection(level), (int) Math.floor(minY) >> 4);
        int maxSy = Math.min(LumenMcCompat.maxSectionInclusive(level), (int) Math.floor(maxY) >> 4);
        int minSz = (int) Math.floor(minZ) >> 4;
        int maxSz = (int) Math.floor(maxZ) >> 4;
        for (int cx = minSx; cx <= maxSx; cx++) {
            for (int cz = minSz; cz <= maxSz; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (int sy = minSy; sy <= maxSy; sy++) {
                    long key = SectionPos.asLong(cx, sy, cz);
                    if (!sections.containsKey(key)) {
                        sections.put(key, bakeSection(chunk, cx, sy, cz));
                    }
                }
            }
        }
    }

    @Override
    public boolean collect(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           int mask, @Nullable BlockSelectorFilter filter, AabbList out) {
        if ((mask & BLOCKS) == 0) return false;
        int minSx = (int) Math.floor(minX) >> 4;
        int maxSx = (int) Math.floor(maxX) >> 4;
        int minSy = Math.max(LumenMcCompat.minSection(level), (int) Math.floor(minY) >> 4);
        int maxSy = Math.min(LumenMcCompat.maxSectionInclusive(level), (int) Math.floor(maxY) >> 4);
        int minSz = (int) Math.floor(minZ) >> 4;
        int maxSz = (int) Math.floor(maxZ) >> 4;

        boolean owner = isOwningThread();
        boolean allReadable = true;
        for (int cx = minSx; cx <= maxSx; cx++) {
            for (int cz = minSz; cz <= maxSz; cz++) {
                LevelChunk chunk = null;
                for (int sy = minSy; sy <= maxSy; sy++) {
                    long key = SectionPos.asLong(cx, sy, cz);
                    SectionSnapshot snapshot = sections.get(key);
                    if (snapshot == null) {
                        if (owner) {
                            if (chunk == null) {
                                chunk = level.getChunkSource().getChunkNow(cx, cz);
                            }
                            if (chunk != null) {
                                snapshot = bakeSection(chunk, cx, sy, cz);
                                sections.put(key, snapshot);
                            } else {
                                allReadable = false;
                                continue;
                            }
                        } else {
                            allReadable = false;
                            continue;
                        }
                    }
                    if (snapshot.count == 0) continue;

                    double[] b = snapshot.bounds;
                    for (int i = 0, n = snapshot.count; i < n; i++) {
                        int base = i * 6;
                        if (b[base + 3] <= minX || b[base] >= maxX
                                || b[base + 4] <= minY || b[base + 1] >= maxY
                                || b[base + 5] <= minZ || b[base + 2] >= maxZ) {
                            continue;
                        }
                        BlockState state = snapshot.states[i];
                        if (filter != null && !filter.matches(state)) continue;
                        out.add(b[base], b[base + 1], b[base + 2], b[base + 3], b[base + 4], b[base + 5],
                                AabbList.BLOCK, snapshot.posKeys[i], state);
                    }
                }
            }
        }
        return allReadable;
    }

    private SectionSnapshot bakeSection(LevelChunk chunk, int cx, int sy, int cz) {
        int secIdx = sy - LumenMcCompat.minSection(level);
        LevelChunkSection[] allSections = chunk.getSections();
        if (secIdx < 0 || secIdx >= allSections.length) return SectionSnapshot.EMPTY;
        LevelChunkSection section = allSections[secIdx];
        if (section == null || section.hasOnlyAir()) return SectionSnapshot.EMPTY;

        int originX = cx << 4;
        int originY = sy << 4;
        int originZ = cz << 4;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        double[] bounds = new double[64 * 6];
        long[] posKeys = new long[64];
        BlockState[] states = new BlockState[64];
        int[] countHolder = new int[1];

        for (int ly = 0; ly < 16; ly++) {
            int wy = originY + ly;
            for (int lz = 0; lz < 16; lz++) {
                int wz = originZ + lz;
                for (int lx = 0; lx < 16; lx++) {
                    BlockState state = section.getBlockState(lx, ly, lz);
                    if (state.isAir()) continue;
                    int wx = originX + lx;
                    cursor.set(wx, wy, wz);
                    VoxelShape shape = state.getCollisionShape(level, cursor);
                    if (shape.isEmpty()) continue;
                    long posKey = cursor.asLong();
                    final double[][] boundsRef = { bounds };
                    final long[][] keysRef = { posKeys };
                    final BlockState[][] statesRef = { states };
                    shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
                        int idx = countHolder[0]++;
                        if (idx >= keysRef[0].length) {
                            int next = keysRef[0].length << 1;
                            boundsRef[0] = java.util.Arrays.copyOf(boundsRef[0], next * 6);
                            keysRef[0] = java.util.Arrays.copyOf(keysRef[0], next);
                            statesRef[0] = java.util.Arrays.copyOf(statesRef[0], next);
                        }
                        int base = idx * 6;
                        boundsRef[0][base] = wx + x0;
                        boundsRef[0][base + 1] = wy + y0;
                        boundsRef[0][base + 2] = wz + z0;
                        boundsRef[0][base + 3] = wx + x1;
                        boundsRef[0][base + 4] = wy + y1;
                        boundsRef[0][base + 5] = wz + z1;
                        keysRef[0][idx] = posKey;
                        statesRef[0][idx] = state;
                    });
                    bounds = boundsRef[0];
                    posKeys = keysRef[0];
                    states = statesRef[0];
                }
            }
        }

        int count = countHolder[0];
        if (count == 0) return SectionSnapshot.EMPTY;
        return new SectionSnapshot(
                java.util.Arrays.copyOf(bounds, count * 6),
                java.util.Arrays.copyOf(posKeys, count),
                java.util.Arrays.copyOf(states, count),
                count);
    }
}
