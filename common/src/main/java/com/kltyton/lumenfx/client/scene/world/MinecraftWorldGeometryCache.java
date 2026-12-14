package com.kltyton.lumenfx.client.scene.world;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.host.LumenServerCompat;

/**
 * Chunk-section-indexed world collision and surface material cache for CPU particle simulation (L37/L38/L40/L41).
 *
 * <p>Caches per-section {@link VoxelShape} AABBs, fluid presence, and classified {@link SurfaceMaterial}
 * tags with bounded LRU eviction and automatic invalidation when chunks change or worlds unload.</p>
 */
public final class MinecraftWorldGeometryCache {
    public static final int DEFAULT_MAX_SECTIONS_PER_LEVEL = 256;

    public enum SurfaceMaterial {
        AIR,
        STONE,
        WOOD,
        METAL,
        DIRT_SAND,
        FOLIAGE,
        ICE_SNOW,
        GLASS,
        WATER,
        LAVA,
        OTHER
    }

    public enum FluidKind {
        NONE,
        WATER,
        LAVA,
        OTHER
    }

    public record BlockCell(
            List<AABB> collisionBoxes,
            SurfaceMaterial material,
            FluidKind fluid,
            float fluidHeight
    ) {
        public static final BlockCell EMPTY = new BlockCell(List.of(), SurfaceMaterial.AIR, FluidKind.NONE, 0f);
        public boolean isSolid() { return !collisionBoxes.isEmpty(); }
        public boolean isFluid() { return fluid != FluidKind.NONE; }
    }

    public record RayHit(
            Vec3 position,
            Vec3 normal,
            BlockPos blockPos,
            SurfaceMaterial material,
            double fraction
    ) { }

    public record Stats(long hits, long misses, long invalidations, int cachedSections) { }

    public static final MinecraftWorldGeometryCache INSTANCE = new MinecraftWorldGeometryCache(DEFAULT_MAX_SECTIONS_PER_LEVEL);

    private static final class SectionData {
        final @Nullable BlockCell[] cells = new BlockCell[4096];
        boolean empty;
    }

    private final int maxSectionsPerLevel;
    private final Map<Level, Map<Long, SectionData>> perLevel = new WeakHashMap<>();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong invalidations = new AtomicLong();

    public MinecraftWorldGeometryCache(int maxSectionsPerLevel) {
        this.maxSectionsPerLevel = Math.max(16, maxSectionsPerLevel);
    }

    /** Queries the cached collision AABBs, surface material, and fluid data for one block position. */
    public BlockCell queryBlock(Level level, BlockPos pos) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(pos, "pos");
        long sectionKey = SectionPos.asLong(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
        int localIdx = ((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15);
        SectionData section = getOrCreateSection(level, sectionKey);
        synchronized (section) {
            BlockCell cached = section.cells[localIdx];
            if (cached != null) {
                hits.incrementAndGet();
                return cached;
            }
        }
        misses.incrementAndGet();
        BlockCell sampled = sampleBlock(level, pos);
        synchronized (section) {
            section.cells[localIdx] = sampled;
        }
        return sampled;
    }

    /**
     * Performs a fast VoxelShape-accurate segment sweep from {@code start} to {@code end} using
     * cached section collision geometry.
     */
    public @Nullable RayHit raycastSegment(Level level, Vec3 start, Vec3 end) {
        Objects.requireNonNull(level, "level");
        Vec3 delta = end.subtract(start);
        double distSq = delta.lengthSqr();
        if (distSq <= 1e-12) return null;
        int minX = (int) Math.floor(Math.min(start.x, end.x));
        int minY = (int) Math.floor(Math.min(start.y, end.y));
        int minZ = (int) Math.floor(Math.min(start.z, end.z));
        int maxX = (int) Math.floor(Math.max(start.x, end.x));
        int maxY = (int) Math.floor(Math.max(start.y, end.y));
        int maxZ = (int) Math.floor(Math.max(start.z, end.z));

        RayHit closest = null;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int bx = minX; bx <= maxX; bx++) {
            for (int by = minY; by <= maxY; by++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    cursor.set(bx, by, bz);
                    BlockCell cell = queryBlock(level, cursor);
                    if (!cell.isSolid()) continue;
                    for (AABB localBox : cell.collisionBoxes()) {
                        AABB worldBox = localBox.move(bx, by, bz);
                        Optional<Vec3> hitPos = worldBox.clip(start, end);
                        if (hitPos.isEmpty()) continue;
                        Vec3 p = hitPos.get();
                        double frac = start.distanceToSqr(p) / distSq;
                        if (closest == null || frac < closest.fraction()) {
                            Vec3 normal = estimateBoxNormal(worldBox, p, delta);
                            closest = new RayHit(p, normal, cursor.immutable(), cell.material(), Math.sqrt(Math.max(0.0, frac)));
                        }
                    }
                }
            }
        }
        return closest;
    }

    /**
     * Invalidates the cached section containing {@code pos} as well as any directly adjacent
     * section when {@code pos} lies on a 16-block section boundary (where neighbor-dependent
     * shapes such as fences, panes, stairs, and flowing fluids depend on adjacent blocks).
     */
    public synchronized void invalidateBlock(@Nullable Level level, @Nullable BlockPos pos) {
        if (level == null || pos == null) return;
        Map<Long, SectionData> sections = perLevel.get(level);
        if (sections == null || sections.isEmpty()) return;
        int sx = pos.getX() >> 4;
        int sy = pos.getY() >> 4;
        int sz = pos.getZ() >> 4;
        removeSection(sections, sx, sy, sz);
        int lx = pos.getX() & 15;
        int ly = pos.getY() & 15;
        int lz = pos.getZ() & 15;
        if (lx == 0) removeSection(sections, sx - 1, sy, sz);
        else if (lx == 15) removeSection(sections, sx + 1, sy, sz);
        if (ly == 0) removeSection(sections, sx, sy - 1, sz);
        else if (ly == 15) removeSection(sections, sx, sy + 1, sz);
        if (lz == 0) removeSection(sections, sx, sy, sz - 1);
        else if (lz == 15) removeSection(sections, sx, sy, sz + 1);
    }

    private void removeSection(Map<Long, SectionData> sections, int sx, int sy, int sz) {
        if (sections.remove(SectionPos.asLong(sx, sy, sz)) != null) {
            invalidations.incrementAndGet();
        }
    }

    /** Invalidates all cached vertical sections belonging to {@code chunkPos} in {@code level}. */
    public synchronized void invalidateChunk(@Nullable Level level, @Nullable ChunkPos chunkPos) {
        if (level == null || chunkPos == null) return;
        Map<Long, SectionData> sections = perLevel.get(level);
        if (sections == null || sections.isEmpty()) return;
        int cx = LumenServerCompat.chunkX(chunkPos);
        int cz = LumenServerCompat.chunkZ(chunkPos);
        var it = sections.keySet().iterator();
        while (it.hasNext()) {
            long key = it.next();
            if (SectionPos.x(key) == cx && SectionPos.z(key) == cz) {
                it.remove();
                invalidations.incrementAndGet();
            }
        }
    }

    /** Clears all cached geometry belonging to {@code level}. */
    public synchronized void clearLevel(@Nullable Level level) {
        if (level == null) return;
        Map<Long, SectionData> removed = perLevel.remove(level);
        if (removed != null) {
            invalidations.addAndGet(removed.size());
        }
    }

    public synchronized void clearAll() {
        for (var map : perLevel.values()) {
            invalidations.addAndGet(map.size());
        }
        perLevel.clear();
    }

    public synchronized Stats stats() {
        int count = 0;
        for (var map : perLevel.values()) count += map.size();
        return new Stats(hits.get(), misses.get(), invalidations.get(), count);
    }

    private synchronized SectionData getOrCreateSection(Level level, long sectionKey) {
        Map<Long, SectionData> sections = perLevel.computeIfAbsent(level, ignored ->
                new LinkedHashMap<>(64, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, SectionData> eldest) {
                        return size() > maxSectionsPerLevel;
                    }
                });
        return sections.computeIfAbsent(sectionKey, ignored -> new SectionData());
    }

    public static BlockCell sampleBlock(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        FluidState fluidState = state.getFluidState();
        FluidKind fluid = classifyFluid(fluidState);
        float fluidHeight = fluid == FluidKind.NONE ? 0f : fluidState.getOwnHeight();
        if (state.isAir() && fluid == FluidKind.NONE) {
            return BlockCell.EMPTY;
        }
        VoxelShape shape = state.getCollisionShape(level, pos);
        List<AABB> boxes = shape.isEmpty() ? List.of() : List.copyOf(shape.toAabbs());
        SurfaceMaterial material = classifySurfaceMaterial(state, fluid);
        return new BlockCell(boxes, material, fluid, fluidHeight);
    }

    public static FluidKind classifyFluid(@Nullable FluidState fluidState) {
        if (fluidState == null || fluidState.isEmpty()) return FluidKind.NONE;
        if (fluidState.is(FluidTags.WATER)) return FluidKind.WATER;
        if (fluidState.is(FluidTags.LAVA)) return FluidKind.LAVA;
        return FluidKind.OTHER;
    }

    public static SurfaceMaterial classifySurfaceMaterial(BlockState state, FluidKind fluid) {
        if (fluid == FluidKind.WATER) return SurfaceMaterial.WATER;
        if (fluid == FluidKind.LAVA) return SurfaceMaterial.LAVA;
        if (state.isAir()) return SurfaceMaterial.AIR;
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.FLOWERS)) {
            return SurfaceMaterial.FOLIAGE;
        }
        if (state.is(BlockTags.ICE) || state.is(BlockTags.SNOW)) return SurfaceMaterial.ICE_SNOW;
        if (state.is(BlockTags.LOGS) || state.is(BlockTags.PLANKS) || state.is(BlockTags.WOODEN_SLABS)) {
            return SurfaceMaterial.WOOD;
        }
        if (state.is(BlockTags.SAND) || state.is(BlockTags.DIRT)) return SurfaceMaterial.DIRT_SAND;
        if (state.is(BlockTags.IMPERMEABLE)) return SurfaceMaterial.GLASS;
        if (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.STONE_BRICKS)) {
            return SurfaceMaterial.STONE;
        }
        if (state.is(BlockTags.ANVIL) || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.GOLD_ORES)) {
            return SurfaceMaterial.METAL;
        }
        return SurfaceMaterial.OTHER;
    }

    private static Vec3 estimateBoxNormal(AABB box, Vec3 p, Vec3 rayDir) {
        double dMinX = Math.abs(p.x - box.minX);
        double dMaxX = Math.abs(p.x - box.maxX);
        double dMinY = Math.abs(p.y - box.minY);
        double dMaxY = Math.abs(p.y - box.maxY);
        double dMinZ = Math.abs(p.z - box.minZ);
        double dMaxZ = Math.abs(p.z - box.maxZ);
        double min = dMinX;
        Direction face = Direction.WEST;
        if (dMaxX < min) { min = dMaxX; face = Direction.EAST; }
        if (dMinY < min) { min = dMinY; face = Direction.DOWN; }
        if (dMaxY < min) { min = dMaxY; face = Direction.UP; }
        if (dMinZ < min) { min = dMinZ; face = Direction.NORTH; }
        if (dMaxZ < min) { face = Direction.SOUTH; }
        Vec3 n = new Vec3(face.getStepX(), face.getStepY(), face.getStepZ());
        return n.dot(rayDir) > 0.0 ? n.scale(-1.0) : n;
    }
}
