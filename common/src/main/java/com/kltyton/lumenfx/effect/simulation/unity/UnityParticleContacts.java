package com.kltyton.lumenfx.effect.simulation.unity;

import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.api.client.UnityParticleCollisionEvent.Collider;
import com.kltyton.lumenfx.api.client.UnityParticleCollisionEvent.Hit;
import com.kltyton.lumenfx.api.client.UnityParticleCollisionEvent.Kind;
import com.kltyton.lumenfx.api.client.parameter.UnityCollisionLayers;
import com.kltyton.lumenfx.compat.LumenMath;
import com.kltyton.lumenfx.effect.simulation.world.LumenWorldBlockCache;
import com.kltyton.lumenfx.effect.unity.UnityCollision;
import com.kltyton.lumenfx.host.LumenMcCompat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Self-contained Unity Shuriken particle collision evaluator operating directly against
 * vanilla Minecraft block collision shapes, entity AABBs, and analytical collision planes.
 */
public final class UnityParticleContacts {
    public record Impact(double time, Vec3 position, Vec3 velocity, double lifeLost,
                         @Nullable Collider collider, @Nullable Hit hit) { }

    public record StepOutcome(double dx, double dy, double dz,
                              double velocityX, double velocityY, double velocityZ,
                              boolean collided, boolean expired,
                              double deathOffsetSeconds, double lifeFractionLost,
                              boolean incomplete) { }

    public record SolidBox(double minX, double minY, double minZ,
                           double maxX, double maxY, double maxZ,
                           long key) { }

    public record MovingEntityBox(int entityId,
                                  double minX, double minY, double minZ,
                                  double maxX, double maxY, double maxZ,
                                  double velX, double velY, double velZ) { }

    @FunctionalInterface
    public interface BlockBoxCollector {
        boolean query(AABB region, @Nullable Predicate<BlockState> blockRule, List<SolidBox> out);
    }

    @FunctionalInterface
    public interface EntityVolumeSource {
        List<MovingEntityBox> query(AABB bounds, int limit, double now, double hostSecondsPerSimSecond);
    }

    private record PlaneSurface(int slotKey, Vec3 point, Vec3 normal) { }
    private record VoxelCell(long x, long y, long z) { }

    private static final AtomicInteger BLOCK_TAG_EPOCH = new AtomicInteger(1);
    private static final double TICKS_PER_SECOND = 20.0;
    private static final double ENTITY_BROADPHASE_PAD = 2.5;
    private static final double KINEMATIC_COHERENCE_LIMIT = 1.75;
    private static final double MAX_TRANSFER_STEP = 3.25;
    private static final double PLANE_2D_THICKNESS = 1e-4;
    private static final double SWEEP_EPS = 1e-9;
    private static final double SEPARATION_EPS = 1e-5;
    private static final int ENTITY_CELL_SHIFT = 4;

    public static void notifyBlockTagsReloaded() {
        BLOCK_TAG_EPOCH.incrementAndGet();
    }

    public static int blockTagEpoch() {
        return BLOCK_TAG_EPOCH.get();
    }

    private final UnityCollision settings;
    private final boolean local;
    private final Quaterniond tmpRot = new Quaterniond(), tmpInvRot = new Quaterniond();
    private final Vector3d tmpPos = new Vector3d(), tmpMove = new Vector3d(), tmpVel = new Vector3d();
    private final Vector3d tmpEndPos = new Vector3d(), tmpFrameVel = new Vector3d(), tmpScale = new Vector3d();
    private final HashMap<VoxelCell, List<SolidBox>> voxelCache = new HashMap<>();
    private final HashMap<Long, List<MovingEntityBox>> entityCellCache = new HashMap<>();
    private final ArrayList<SolidBox> scratchBoxes = new ArrayList<>(64);
    private final ArrayList<SolidBox> probeBoxes = new ArrayList<>(32);
    private final BlockPos.MutableBlockPos cursorPos = new BlockPos.MutableBlockPos();

    private @Nullable Level cachedLevel;
    private int cachedWorldEpoch = Integer.MIN_VALUE;
    private int voxelProbeBudget;
    private int prepareCount;
    private int maxBounceLimit = 8;
    private int maxContactLimit = 4;

    private @Nullable Pose currentPose;
    private @Nullable Pose previousPose;
    private @Nullable Pose cachedPlanePose;
    private List<PlaneSurface> activePlanes = List.of();
    private @Nullable BlockBoxCollector activeBlocks;
    private @Nullable EntityVolumeSource activeEntities;
    private boolean resolveInWorldSpace;
    private double invScaleX, invScaleY, invScaleZ;
    private double frameStartSec, frameEndSec;
    private double entitySampleTime;
    private double hostSecPerSimSec = 1.0;
    private boolean worldFrozen;
    private boolean collectAllEntityContacts;

    private @Nullable UnityCollisionLayers cachedLayerConfig;
    private int cachedLayerMask = -1;
    private int cachedTagEpoch;
    private @Nullable Predicate<BlockState> blockPredicate;
    private boolean hasBlockLayerSelectors;
    private Set<Identifier> allowedEntityIds = Set.of();
    private List<TagKey<EntityType<?>>> allowedEntityTags = List.of();

    public UnityParticleContacts(UnityCollision settings, boolean local) {
        this.settings = settings;
        this.local = local;
        if (local && settings.world() == null) {
            activePlanes = buildPlanes(null);
        }
    }

    public boolean usesWorld() { return settings.world() != null; }
    public void collectAllEntityContacts() { collectAllEntityContacts = true; }
    public boolean sendsCollisionMessages() { return settings.sendCollisionMessages(); }

    public void prepare(@Nullable Level level, Pose previous, Pose next, double previousTime, double now,
                        double worldTime, double simulationSpeed, boolean frozenWorld, @Nullable Pose geometryPose,
                        UnityCollisionLayers layers) {
        var world = settings.world();
        resolveInWorldSpace = world != null || !local || geometryPose != null;
        if (world == null) {
            Pose nextPlanePose = resolveInWorldSpace ? (geometryPose == null ? next : geometryPose) : null;
            if (!Objects.equals(nextPlanePose, cachedPlanePose)) {
                activePlanes = buildPlanes(nextPlanePose);
                cachedPlanePose = nextPlanePose;
            }
            activeBlocks = null;
            activeEntities = null;
        } else if (level != null) {
            activePlanes = List.of();
            if (world.layerMask() != -1) {
                configureLayers(world.layerMask(), layers, UnityParticleContacts::compileBlockRule);
            } else if (cachedLayerMask != -1) {
                clearLayerSelection();
            }
            entitySampleTime = worldTime;
            this.worldFrozen = frozenWorld || simulationSpeed == 0.0;
            hostSecPerSimSec = this.worldFrozen ? 0.0 : 1.0 / simulationSpeed;
            boolean allLayers = world.layerMask() == -1;
            var quality = world.quality();
            applyQualityLimits(quality);

            boolean dynamicEnabled = world.dynamicColliders() && quality != UnityCollision.Quality.LOW
                    && (allLayers || !allowedEntityIds.isEmpty() || !allowedEntityTags.isEmpty());
            activeEntities = dynamicEnabled
                    ? (bounds, max, t, scale) -> sampleWorldEntities(level, bounds, max, t, scale)
                    : null;
            if (!dynamicEnabled) entityCellCache.clear();

            int levelRev = LumenWorldBlockCache.revision(level);
            if (quality != UnityCollision.Quality.HIGH && (cachedLevel != level || cachedWorldEpoch != levelRev)) {
                voxelCache.clear();
                cachedLevel = level;
                cachedWorldEpoch = levelRev;
            }
            boolean staticEnabled = allLayers || hasBlockLayerSelectors;
            if (!staticEnabled) {
                activeBlocks = null;
            } else {
                BlockBoxCollector raw = (region, rule, out) ->
                        LumenWorldBlockCache.queryBoxes(level, region, rule, cursorPos, out);
                activeBlocks = quality == UnityCollision.Quality.HIGH ? raw : wrapVoxelCache(raw, quality);
            }
        } else {
            activePlanes = List.of();
            activeBlocks = null;
            activeEntities = null;
            entityCellCache.clear();
            cachedLevel = null;
        }
        currentPose = next;
        previousPose = previous;
        frameStartSec = previousTime;
        frameEndSec = now;
    }

    /** Offline test entry point providing custom block geometry directly. */
    public void prepareBlockSource(BlockBoxCollector rawBlocks, int worldEpoch, Pose pose,
                                   double previousTime, double now) {
        prepareSources(rawBlocks, null, worldEpoch, pose, previousTime, now, UnityCollisionLayers.EMPTY);
    }

    /** Offline test entry point providing custom block/entity sources and layer config directly. */
    public void prepareSources(@Nullable BlockBoxCollector rawBlocks, @Nullable EntityVolumeSource rawEntities,
                               int worldEpoch, Pose pose, double previousTime, double now,
                               UnityCollisionLayers layers) {
        prepareSources(rawBlocks, rawEntities, worldEpoch, pose, previousTime, now, layers,
                UnityParticleContacts::compileBlockRule);
    }

    /** Offline test entry point with custom block-selector compiler (usable without MC registries). */
    public void prepareSources(@Nullable BlockBoxCollector rawBlocks, @Nullable EntityVolumeSource rawEntities,
                               int worldEpoch, Pose pose, double previousTime, double now,
                               UnityCollisionLayers layers,
                               Function<List<String>, @Nullable Predicate<BlockState>> ruleCompiler) {
        var world = Objects.requireNonNull(settings.world());
        resolveInWorldSpace = true;
        activePlanes = List.of();
        if (world.layerMask() != -1) {
            configureLayers(world.layerMask(), layers, ruleCompiler);
        } else if (cachedLayerMask != -1) {
            clearLayerSelection();
        }
        var quality = world.quality();
        applyQualityLimits(quality);
        entitySampleTime = now;
        worldFrozen = false;
        hostSecPerSimSec = 1.0;
        boolean allLayers = world.layerMask() == -1;
        boolean dynamicEnabled = world.dynamicColliders() && rawEntities != null && quality != UnityCollision.Quality.LOW
                && (allLayers || !allowedEntityIds.isEmpty() || !allowedEntityTags.isEmpty());
        activeEntities = dynamicEnabled ? rawEntities : null;
        if (!dynamicEnabled) entityCellCache.clear();
        if (quality != UnityCollision.Quality.HIGH && (cachedLevel != null || cachedWorldEpoch != worldEpoch)) {
            voxelCache.clear();
            cachedLevel = null;
            cachedWorldEpoch = worldEpoch;
        }
        boolean staticEnabled = rawBlocks != null && (allLayers || hasBlockLayerSelectors);
        activeBlocks = !staticEnabled ? null
                : quality == UnityCollision.Quality.HIGH ? rawBlocks : wrapVoxelCache(rawBlocks, quality);
        currentPose = pose;
        previousPose = pose;
        frameStartSec = previousTime;
        frameEndSec = now;
    }

    private void applyQualityLimits(UnityCollision.Quality quality) {
        prepareCount++;
        if (quality == UnityCollision.Quality.HIGH) {
            maxBounceLimit = 8;
            maxContactLimit = 4;
            entityCellCache.clear();
        } else if (quality == UnityCollision.Quality.MEDIUM) {
            maxBounceLimit = 1;
            maxContactLimit = 2;
            voxelProbeBudget = 4;
            if ((prepareCount & 1) != 0) entityCellCache.clear();
        } else {
            maxBounceLimit = 1;
            maxContactLimit = 1;
            voxelProbeBudget = 1;
            entityCellCache.clear();
        }
    }

    private void clearLayerSelection() {
        voxelCache.clear();
        cachedLayerConfig = null;
        cachedLayerMask = -1;
        cachedTagEpoch = 0;
        blockPredicate = null;
        hasBlockLayerSelectors = false;
        allowedEntityIds = Set.of();
        allowedEntityTags = List.of();
    }

    private void configureLayers(int mask, UnityCollisionLayers inputs,
                                 Function<List<String>, @Nullable Predicate<BlockState>> ruleCompiler) {
        int epoch = BLOCK_TAG_EPOCH.get();
        if (inputs == cachedLayerConfig && epoch == cachedTagEpoch && mask == cachedLayerMask) return;
        voxelCache.clear();
        entityCellCache.clear();
        List<String> blockSelectors = new ArrayList<>();
        Set<Identifier> entIds = new HashSet<>();
        Set<TagKey<EntityType<?>>> entTags = new HashSet<>();
        inputs.layers().forEach((index, layer) -> {
            if ((mask & (1 << index)) == 0) return;
            blockSelectors.addAll(layer.blocks());
            for (String selector : layer.entities()) {
                if (selector.startsWith("#")) {
                    entTags.add(TagKey.create(Registries.ENTITY_TYPE, Identifier.parse(selector.substring(1))));
                } else {
                    entIds.add(Identifier.parse(selector));
                }
            }
        });
        hasBlockLayerSelectors = !blockSelectors.isEmpty();
        blockPredicate = ruleCompiler.apply(blockSelectors);
        allowedEntityIds = Set.copyOf(entIds);
        allowedEntityTags = List.copyOf(entTags);
        cachedLayerConfig = inputs;
        cachedLayerMask = mask;
        cachedTagEpoch = epoch;
    }

    private static @Nullable Predicate<BlockState> compileBlockRule(List<String> selectors) {
        if (selectors == null || selectors.isEmpty()) return null;
        Set<Identifier> ids = new HashSet<>();
        List<TagKey<Block>> tags = new ArrayList<>();
        for (String raw : selectors) {
            if (raw == null || raw.isBlank()) continue;
            String trimmed = raw.trim();
            if (trimmed.startsWith("#")) {
                Identifier tagId = Identifier.tryParse(trimmed.substring(1));
                if (tagId != null) tags.add(TagKey.create(Registries.BLOCK, tagId));
            } else {
                Identifier blockId = Identifier.tryParse(trimmed);
                if (blockId != null) ids.add(blockId);
            }
        }
        if (ids.isEmpty() && tags.isEmpty()) return null;
        Set<Identifier> frozenIds = Set.copyOf(ids);
        List<TagKey<Block>> frozenTags = List.copyOf(tags);
        return state -> {
            if (frozenIds.contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()))) return true;
            for (TagKey<Block> tag : frozenTags) {
                if (state.is(tag)) return true;
            }
            return false;
        };
    }

    private BlockBoxCollector wrapVoxelCache(BlockBoxCollector raw, UnityCollision.Quality quality) {
        final double vs = Objects.requireNonNull(settings.world()).voxelSize();
        return (region, rule, out) -> {
            long vx0 = (long) Math.floor(region.minX / vs);
            long vy0 = (long) Math.floor(region.minY / vs);
            long vz0 = (long) Math.floor(region.minZ / vs);
            long vx1 = (long) Math.floor((region.maxX - SWEEP_EPS) / vs);
            long vy1 = (long) Math.floor((region.maxY - SWEEP_EPS) / vs);
            long vz1 = (long) Math.floor((region.maxZ - SWEEP_EPS) / vs);
            boolean readable = true;
            for (long vx = vx0; vx <= vx1; vx++) {
                for (long vy = vy0; vy <= vy1; vy++) {
                    for (long vz = vz0; vz <= vz1; vz++) {
                        VoxelCell cell = new VoxelCell(vx, vy, vz);
                        List<SolidBox> cached = voxelCache.get(cell);
                        if (cached == null) {
                            if (voxelProbeBudget <= 0) continue;
                            voxelProbeBudget--;
                            probeBoxes.clear();
                            double cminX = vx * vs, cminY = vy * vs, cminZ = vz * vs;
                            double cmaxX = (vx + 1) * vs, cmaxY = (vy + 1) * vs, cmaxZ = (vz + 1) * vs;
                            boolean ready = raw.query(new AABB(cminX, cminY, cminZ, cmaxX, cmaxY, cmaxZ), rule, probeBoxes);
                            if (!ready) {
                                readable = false;
                                continue;
                            }
                            if (probeBoxes.isEmpty()) {
                                cached = List.of();
                            } else if (quality == UnityCollision.Quality.LOW) {
                                SolidBox nearest = probeBoxes.get(0);
                                double cx = (cminX + cmaxX) * 0.5, cy = (cminY + cmaxY) * 0.5, cz = (cminZ + cmaxZ) * 0.5;
                                double bestSq = Double.POSITIVE_INFINITY;
                                for (SolidBox b : probeBoxes) {
                                    double dx = (b.minX + b.maxX) * 0.5 - cx;
                                    double dy = (b.minY + b.maxY) * 0.5 - cy;
                                    double dz = (b.minZ + b.maxZ) * 0.5 - cz;
                                    double dSq = dx * dx + dy * dy + dz * dz;
                                    if (dSq < bestSq) {
                                        bestSq = dSq;
                                        nearest = b;
                                    }
                                }
                                cached = List.of(new SolidBox(cminX, cminY, cminZ, cmaxX, cmaxY, cmaxZ, nearest.key));
                            } else {
                                List<SolidBox> clipped = new ArrayList<>(probeBoxes.size());
                                for (SolidBox b : probeBoxes) {
                                    double x0 = Math.max(cminX, b.minX), y0 = Math.max(cminY, b.minY), z0 = Math.max(cminZ, b.minZ);
                                    double x1 = Math.min(cmaxX, b.maxX), y1 = Math.min(cmaxY, b.maxY), z1 = Math.min(cmaxZ, b.maxZ);
                                    if (x1 > x0 + SWEEP_EPS && y1 > y0 + SWEEP_EPS && z1 > z0 + SWEEP_EPS) {
                                        clipped.add(new SolidBox(x0, y0, z0, x1, y1, z1, b.key));
                                    }
                                }
                                cached = clipped.isEmpty() ? List.of() : List.copyOf(clipped);
                            }
                            voxelCache.put(cell, cached);
                        }
                        if (!cached.isEmpty()) out.addAll(cached);
                    }
                }
            }
            return readable;
        };
    }

    private List<PlaneSurface> buildPlanes(@Nullable Pose transform) {
        var planes = settings.planes();
        if (planes.isEmpty()) return List.of();
        List<PlaneSurface> result = new ArrayList<>(planes.size());
        for (int idx = 0; idx < planes.size(); idx++) {
            var p = planes.get(idx);
            Vec3 pt = p.point();
            Vec3 n = p.normal();
            if (transform != null) {
                pt = transform.transformPosition(pt);
                n = transformNormal(transform, n);
            }
            double len = n.length();
            Vec3 unitN = len > 1e-12 ? n.scale(1.0 / len) : new Vec3(0.0, 1.0, 0.0);
            int key = p.slot() >= 0 ? p.slot() : idx;
            result.add(new PlaneSurface(key, pt, unitN));
        }
        return List.copyOf(result);
    }

    private boolean matchesEntityLayer(Entity entity) {
        if (Objects.requireNonNull(settings.world()).layerMask() == -1) return true;
        var type = entity.getType();
        if (allowedEntityIds.contains(EntityType.getKey(type))) return true;
        for (var tag : allowedEntityTags) {
            if (type.builtInRegistryHolder().is(tag)) return true;
        }
        return false;
    }

    private List<MovingEntityBox> sampleWorldEntities(Level level, AABB bounds, int limit,
                                                      double now, double hostSecScale) {
        var found = level.getEntities((Entity) null, bounds.inflate(ENTITY_BROADPHASE_PAD), entity ->
                entity.isAlive() && !entity.isSpectator()
                        && (entity.isPickable() || LumenMcCompat.canBeCollidedWith(entity))
                        && matchesEntityLayer(entity));
        if (found.isEmpty()) return List.of();
        if (found.size() > limit) {
            Vec3 center = bounds.getCenter();
            found.sort(Comparator.comparingDouble((Entity e) -> e.position().distanceToSqr(center))
                    .thenComparingInt(Entity::getId));
        }
        int count = Math.min(limit, found.size());
        List<MovingEntityBox> result = new ArrayList<>(count);
        double backStep = LumenMath.clamp(now * TICKS_PER_SECOND - level.getGameTime(), 0.0, 1.0) - 1.0;
        double velScale = TICKS_PER_SECOND * hostSecScale;
        double maxTransferSq = MAX_TRANSFER_STEP * MAX_TRANSFER_STEP;
        for (int i = 0; i < count; i++) {
            Entity e = found.get(i);
            Vec3 kinematic = e.getDeltaMovement();
            double stepX = e.getX() - e.xo;
            double stepY = e.getY() - e.yo;
            double stepZ = e.getZ() - e.zo;
            double stepSq = stepX * stepX + stepY * stepY + stepZ * stepZ;
            double coherentBound = kinematic.length() + KINEMATIC_COHERENCE_LIMIT;
            boolean teleported = stepSq > coherentBound * coherentBound;

            AABB box = teleported
                    ? e.getBoundingBox()
                    : e.getBoundingBox().move(stepX * backStep, stepY * backStep, stepZ * backStep);
            double vx = teleported ? kinematic.x : stepX;
            double vy = teleported ? kinematic.y : stepY;
            double vz = teleported ? kinematic.z : stepZ;
            double speedSq = vx * vx + vy * vy + vz * vz;
            if (speedSq > maxTransferSq) {
                double clampScale = MAX_TRANSFER_STEP / Math.sqrt(speedSq);
                vx *= clampScale;
                vy *= clampScale;
                vz *= clampScale;
            }
            result.add(new MovingEntityBox(e.getId(), box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
                    vx * velScale, vy * velScale, vz * velScale));
        }
        return result;
    }

    private List<MovingEntityBox> queryCachedEntities(EntityVolumeSource source, AABB bounds, int cap) {
        int cellSize = 1 << ENTITY_CELL_SHIFT;
        int cx0 = (int) Math.floor(bounds.minX) >> ENTITY_CELL_SHIFT;
        int cy0 = (int) Math.floor(bounds.minY) >> ENTITY_CELL_SHIFT;
        int cz0 = (int) Math.floor(bounds.minZ) >> ENTITY_CELL_SHIFT;
        int cx1 = (int) Math.floor(bounds.maxX) >> ENTITY_CELL_SHIFT;
        int cy1 = (int) Math.floor(bounds.maxY) >> ENTITY_CELL_SHIFT;
        int cz1 = (int) Math.floor(bounds.maxZ) >> ENTITY_CELL_SHIFT;
        HashMap<Integer, MovingEntityBox> dedup = null;
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cy = cy0; cy <= cy1; cy++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    long cellKey = BlockPos.asLong(cx, cy, cz);
                    List<MovingEntityBox> cellEntries = entityCellCache.get(cellKey);
                    if (cellEntries == null) {
                        double x0 = cx * (double) cellSize, y0 = cy * (double) cellSize, z0 = cz * (double) cellSize;
                        AABB cellBox = new AABB(x0, y0, z0, x0 + cellSize, y0 + cellSize, z0 + cellSize)
                                .inflate(ENTITY_BROADPHASE_PAD);
                        cellEntries = source.query(cellBox, Integer.MAX_VALUE, entitySampleTime, hostSecPerSimSec);
                        entityCellCache.put(cellKey, cellEntries);
                    }
                    for (MovingEntityBox e : cellEntries) {
                        if (e.maxX + ENTITY_BROADPHASE_PAD >= bounds.minX && e.minX - ENTITY_BROADPHASE_PAD <= bounds.maxX
                                && e.maxY + ENTITY_BROADPHASE_PAD >= bounds.minY && e.minY - ENTITY_BROADPHASE_PAD <= bounds.maxY
                                && e.maxZ + ENTITY_BROADPHASE_PAD >= bounds.minZ && e.minZ - ENTITY_BROADPHASE_PAD <= bounds.maxZ) {
                            if (dedup == null) dedup = new HashMap<>();
                            dedup.putIfAbsent(e.entityId, e);
                        }
                    }
                }
            }
        }
        if (dedup == null || dedup.isEmpty()) return List.of();
        if (dedup.size() <= cap) return new ArrayList<>(dedup.values());
        Vec3 c = bounds.getCenter();
        List<MovingEntityBox> sorted = new ArrayList<>(dedup.values());
        sorted.sort(Comparator.comparingDouble((MovingEntityBox e) -> {
            double mx = (e.minX + e.maxX) * 0.5 - c.x;
            double my = (e.minY + e.maxY) * 0.5 - c.y;
            double mz = (e.minZ + e.maxZ) * 0.5 - c.z;
            return mx * mx + my * my + mz * mz;
        }).thenComparingInt(MovingEntityBox::entityId));
        return sorted.subList(0, cap);
    }

    public StepOutcome move(double x, double y, double z, double dx, double dy, double dz,
                            double speedX, double speedY, double speedZ, double time, double step,
                            double radius, double age, double remainingLife, double startLifetime,
                            double random, @Nullable Consumer<Impact> onImpact) {
        return move(x, y, z, dx, dy, dz, speedX, speedY, speedZ, time, step, radius, age,
                remainingLife, startLifetime, random, false, onImpact);
    }

    public StepOutcome move(double x, double y, double z, double dx, double dy, double dz,
                            double speedX, double speedY, double speedZ, double time, double step,
                            double radius, double age, double remainingLife, double startLifetime,
                            double random, boolean holdAtLifetimeEnd, @Nullable Consumer<Impact> onImpact) {
        if (activeBlocks == null && activeEntities == null && activePlanes.isEmpty() || !(step > SWEEP_EPS)) {
            return new StepOutcome(dx, dy, dz, speedX, speedY, speedZ, false, false, step, 0.0, false);
        }

        tmpPos.set(x, y, z);
        tmpMove.set(dx, dy, dz);
        tmpVel.set(speedX, speedY, speedZ);
        tmpFrameVel.zero();

        double worldRadius = radius;
        boolean needsTransform = resolveInWorldSpace && local;
        if (needsTransform) {
            worldRadius = toWorldMotion(time, step, radius);
        }

        double scaledR = Math.max(0.0, worldRadius * settings.radiusScale());
        double diameter = scaledR * 2.0;
        double hx = scaledR, hy = scaledR, hz = scaledR;
        double vx = tmpMove.x / step, vy = tmpMove.y / step, vz = tmpMove.z / step;
        double svx = tmpVel.x, svy = tmpVel.y, svz = tmpVel.z;

        int freeAxis = settings.world() != null ? settings.world().plane2d().freeAxis() : -1;
        boolean mode2d = freeAxis >= 0;
        double savedFreeD = freeAxis == 0 ? tmpMove.x : freeAxis == 1 ? tmpMove.y : tmpMove.z;
        double savedFreeV = freeAxis == 0 ? tmpVel.x : freeAxis == 1 ? tmpVel.y : tmpVel.z;
        if (mode2d) {
            switch (freeAxis) {
                case 0 -> { hx = Math.min(hx, PLANE_2D_THICKNESS); vx = 0.0; svx = 0.0; }
                case 1 -> { hy = Math.min(hy, PLANE_2D_THICKNESS); vy = 0.0; svy = 0.0; }
                case 2 -> { hz = Math.min(hz, PLANE_2D_THICKNESS); vz = 0.0; svz = 0.0; }
            }
        }

        double dampen = LumenMath.clamp(settings.dampen().sample(age, random), 0.0, 1.0);
        double bounce = Math.max(0.0, settings.bounce().sample(age, random));
        double lifeLossPerHit = LumenMath.clamp(settings.lifetimeLoss().sample(age, random), 0.0, 1.0);
        double remLifeFrac = remainingLife / startLifetime;
        double lifeRatePerSec = 1.0 / startLifetime;
        double minKillSpeed = settings.minimumSpeed();
        double maxKillSpeed = settings.maximumSpeed();
        double entityEndOffset = worldFrozen ? 0.0 : (time + step - frameEndSec);

        // Gather dynamic entity candidates for this particle's sweep envelope
        List<MovingEntityBox> entities = List.of();
        if (activeEntities != null) {
            var world = Objects.requireNonNull(settings.world());
            int cap = world.quality() == UnityCollision.Quality.MEDIUM
                    ? Math.max(1, world.maxDynamicShapes() / 2)
                    : world.maxDynamicShapes();
            double activeTravel = switch (freeAxis) {
                case 0 -> Math.hypot(tmpMove.y, tmpMove.z);
                case 1 -> Math.hypot(tmpMove.x, tmpMove.z);
                case 2 -> Math.hypot(tmpMove.x, tmpMove.y);
                default -> tmpMove.length();
            };
            double planarR = switch (freeAxis) {
                case 0 -> Math.max(hy, hz);
                case 1 -> Math.max(hx, hz);
                default -> Math.max(hx, hy);
            };
            double reach = activeTravel * Math.max(1.0, bounce) + planarR
                    + Math.abs(entityEndOffset) * hostSecPerSimSec * TICKS_PER_SECOND * MAX_TRANSFER_STEP;
            double rx = freeAxis == 0 ? hx : reach;
            double ry = freeAxis == 1 ? hy : reach;
            double rz = freeAxis == 2 ? hz : reach;
            AABB queryBounds = new AABB(tmpPos.x - rx, tmpPos.y - ry, tmpPos.z - rz,
                    tmpPos.x + rx, tmpPos.y + ry, tmpPos.z + rz);
            entities = world.quality() == UnityCollision.Quality.MEDIUM
                    ? queryCachedEntities(activeEntities, queryBounds, cap)
                    : activeEntities.query(queryBounds, cap, entitySampleTime, hostSecPerSimSec);
        }

        double curX = tmpPos.x, curY = tmpPos.y, curZ = tmpPos.z;
        double remTime = step;
        double elapsed = 0.0;
        double totalLifeLost = 0.0;
        boolean collided = false;
        boolean expired = false;
        boolean incomplete = false;
        double deathOffset = step;
        int maxIter = Math.max(1, Math.min(maxBounceLimit, maxContactLimit));

        for (int iter = 0; iter < maxIter && remTime > SWEEP_EPS; iter++) {
            double segX = vx * remTime, segY = vy * remTime, segZ = vz * remTime;

            double bestT = Double.POSITIVE_INFINITY;
            Kind bestKind = Kind.BLOCK;
            long bestKey = 0L;
            double bestNx = 0.0, bestNy = 1.0, bestNz = 0.0;
            double hitPx = curX, hitPy = curY, hitPz = curZ;
            double surfVx = 0.0, surfVy = 0.0, surfVz = 0.0;

            // 1. Static block boxes
            if (activeBlocks != null) {
                AABB sweepBox = new AABB(
                        Math.min(curX, curX + segX) - hx - SEPARATION_EPS,
                        Math.min(curY, curY + segY) - hy - SEPARATION_EPS,
                        Math.min(curZ, curZ + segZ) - hz - SEPARATION_EPS,
                        Math.max(curX, curX + segX) + hx + SEPARATION_EPS,
                        Math.max(curY, curY + segY) + hy + SEPARATION_EPS,
                        Math.max(curZ, curZ + segZ) + hz + SEPARATION_EPS);
                scratchBoxes.clear();
                if (!activeBlocks.query(sweepBox, blockPredicate, scratchBoxes)) {
                    incomplete = true;
                }
                for (int i = 0; i < scratchBoxes.size(); i++) {
                    SolidBox b = scratchBoxes.get(i);
                    double[] res = sweepExpandedBox(curX, curY, curZ, segX, segY, segZ,
                            b.minX - hx, b.minY - hy, b.minZ - hz,
                            b.maxX + hx, b.maxY + hy, b.maxZ + hz);
                    if (res != null && res[0] < bestT) {
                        bestT = res[0];
                        bestKind = Kind.BLOCK;
                        bestKey = b.key;
                        bestNx = res[1]; bestNy = res[2]; bestNz = res[3];
                        hitPx = curX + segX * bestT - bestNx * hx;
                        hitPy = curY + segY * bestT - bestNy * hy;
                        hitPz = curZ + segZ * bestT - bestNz * hz;
                        surfVx = surfVy = surfVz = 0.0;
                    }
                }
            }

            // 2. Dynamic moving entity boxes
            for (int i = 0; i < entities.size(); i++) {
                MovingEntityBox e = entities.get(i);
                double dtStart = entityEndOffset - remTime;
                double eMinX = e.minX + e.velX * dtStart;
                double eMinY = e.minY + e.velY * dtStart;
                double eMinZ = e.minZ + e.velZ * dtStart;
                double eMaxX = e.maxX + e.velX * dtStart;
                double eMaxY = e.maxY + e.velY * dtStart;
                double eMaxZ = e.maxZ + e.velZ * dtStart;
                double relDx = (vx - e.velX) * remTime;
                double relDy = (vy - e.velY) * remTime;
                double relDz = (vz - e.velZ) * remTime;
                double[] res = sweepExpandedBox(curX, curY, curZ, relDx, relDy, relDz,
                        eMinX - hx, eMinY - hy, eMinZ - hz,
                        eMaxX + hx, eMaxY + hy, eMaxZ + hz);
                if (res != null && res[0] < bestT) {
                    bestT = res[0];
                    bestKind = Kind.ENTITY;
                    bestKey = e.entityId;
                    bestNx = res[1]; bestNy = res[2]; bestNz = res[3];
                    hitPx = curX + segX * bestT - bestNx * hx;
                    hitPy = curY + segY * bestT - bestNy * hy;
                    hitPz = curZ + segZ * bestT - bestNz * hz;
                    surfVx = e.velX; surfVy = e.velY; surfVz = e.velZ;
                }
            }

            // 3. Analytical collision planes
            for (int i = 0; i < activePlanes.size(); i++) {
                PlaneSurface p = activePlanes.get(i);
                double signed0 = (curX - p.point.x) * p.normal.x
                        + (curY - p.point.y) * p.normal.y
                        + (curZ - p.point.z) * p.normal.z;
                double vn = segX * p.normal.x + segY * p.normal.y + segZ * p.normal.z;
                double radiusAlong = Math.abs(p.normal.x) * hx + Math.abs(p.normal.y) * hy + Math.abs(p.normal.z) * hz;
                if (signed0 >= radiusAlong - SEPARATION_EPS && vn < -SWEEP_EPS) {
                    double t = (radiusAlong - signed0) / vn;
                    if (t >= 0.0 && t <= 1.0 && t < bestT) {
                        bestT = t;
                        bestKind = Kind.PLANE;
                        bestKey = p.slotKey;
                        bestNx = p.normal.x; bestNy = p.normal.y; bestNz = p.normal.z;
                        hitPx = curX + segX * t - bestNx * radiusAlong;
                        hitPy = curY + segY * t - bestNy * radiusAlong;
                        hitPz = curZ + segZ * t - bestNz * radiusAlong;
                        surfVx = surfVy = surfVz = 0.0;
                    }
                }
            }

            if (!(bestT <= 1.0)) {
                curX += segX;
                curY += segY;
                curZ += segZ;
                remTime = 0.0;
                break;
            }

            collided = true;
            double dtHit = remTime * bestT;
            curX += segX * bestT + bestNx * SEPARATION_EPS;
            curY += segY * bestT + bestNy * SEPARATION_EPS;
            curZ += segZ * bestT + bestNz * SEPARATION_EPS;
            elapsed += dtHit;
            remTime -= dtHit;
            remLifeFrac -= dtHit * lifeRatePerSec;

            double incidentVx = vx, incidentVy = vy, incidentVz = vz;

            // Reflect persistent and step velocities with Unity bounce & dampen semantics
            double relSvx = svx - surfVx, relSvy = svy - surfVy, relSvz = svz - surfVz;
            double sDot = relSvx * bestNx + relSvy * bestNy + relSvz * bestNz;
            if (sDot < 0.0) {
                double keepTan = 1.0 - dampen;
                double nScale = -(1.0 + bounce) * sDot;
                double tanX = relSvx - bestNx * sDot;
                double tanY = relSvy - bestNy * sDot;
                double tanZ = relSvz - bestNz * sDot;
                svx = surfVx + tanX * keepTan + bestNx * (-sDot * bounce);
                svy = surfVy + tanY * keepTan + bestNy * (-sDot * bounce);
                svz = surfVz + tanZ * keepTan + bestNz * (-sDot * bounce);
                // Keep step velocity consistent with bounced velocity
                double relVx = vx - surfVx, relVy = vy - surfVy, relVz = vz - surfVz;
                double vDot = relVx * bestNx + relVy * bestNy + relVz * bestNz;
                if (vDot < 0.0) {
                    double vTanX = relVx - bestNx * vDot;
                    double vTanY = relVy - bestNy * vDot;
                    double vTanZ = relVz - bestNz * vDot;
                    vx = surfVx + vTanX * keepTan + bestNx * (-vDot * bounce);
                    vy = surfVy + vTanY * keepTan + bestNy * (-vDot * bounce);
                    vz = surfVz + vTanZ * keepTan + bestNz * (-vDot * bounce);
                } else {
                    vx = svx; vy = svy; vz = svz;
                }
                // unused helper guard
                if (Double.isNaN(nScale)) { svx = svy = svz = 0.0; }
            }

            if (lifeLossPerHit > 0.0) {
                totalLifeLost += lifeLossPerHit;
                remLifeFrac -= lifeLossPerHit;
            }

            double exitSpeed = Math.sqrt(
                    (svx - tmpFrameVel.x) * (svx - tmpFrameVel.x)
                            + (svy - tmpFrameVel.y) * (svy - tmpFrameVel.y)
                            + (svz - tmpFrameVel.z) * (svz - tmpFrameVel.z));
            boolean speedKilled = (minKillSpeed > 0.0 && exitSpeed < minKillSpeed)
                    || (maxKillSpeed > 0.0 && Double.isFinite(maxKillSpeed) && exitSpeed > maxKillSpeed);
            boolean lifeKilled = remLifeFrac <= 0.0 && (!holdAtLifetimeEnd || lifeLossPerHit > 0.0);

            if (onImpact != null) {
                emitImpact(onImpact, time + elapsed, curX, curY, curZ, svx, svy, svz,
                        totalLifeLost, bestKind, bestKey, hitPx, hitPy, hitPz,
                        bestNx, bestNy, bestNz, incidentVx, incidentVy, incidentVz, diameter);
            }

            if (speedKilled || lifeKilled) {
                expired = true;
                deathOffset = elapsed;
                break;
            }
        }

        double outDx = curX - tmpPos.x;
        double outDy = curY - tmpPos.y;
        double outDz = curZ - tmpPos.z;
        double outVx = svx, outVy = svy, outVz = svz;

        if (mode2d) {
            switch (freeAxis) {
                case 0 -> { outDx = needsTransform ? savedFreeD : dx; outVx = needsTransform ? savedFreeV : speedX; }
                case 1 -> { outDy = needsTransform ? savedFreeD : dy; outVy = needsTransform ? savedFreeV : speedY; }
                case 2 -> { outDz = needsTransform ? savedFreeD : dz; outVz = needsTransform ? savedFreeV : speedZ; }
            }
        }

        if (needsTransform && (collided || incomplete)) {
            tmpPos.add(outDx, outDy, outDz);
            Pose from = Objects.requireNonNull(previousPose), to = Objects.requireNonNull(currentPose);
            double endT = expired ? time + deathOffset : time + step;
            double frac = frameFraction(endT);
            prepareInverseTransform(from, to, frac);
            tmpPos.sub(lerp(from.position().x, to.position().x, frac),
                    lerp(from.position().y, to.position().y, frac),
                    lerp(from.position().z, to.position().z, frac));
            tmpInvRot.transform(tmpPos).mul(invScaleX, invScaleY, invScaleZ);
            tmpVel.set(outVx, outVy, outVz).sub(tmpFrameVel);
            tmpInvRot.transform(tmpVel).mul(invScaleX, invScaleY, invScaleZ);
            outDx = invScaleX == 0.0 ? dx : tmpPos.x - x;
            outDy = invScaleY == 0.0 ? dy : tmpPos.y - y;
            outDz = invScaleZ == 0.0 ? dz : tmpPos.z - z;
            outVx = invScaleX == 0.0 ? speedX : tmpVel.x;
            outVy = invScaleY == 0.0 ? speedY : tmpVel.y;
            outVz = invScaleZ == 0.0 ? speedZ : tmpVel.z;
        } else if (needsTransform) {
            outDx = dx; outDy = dy; outDz = dz;
            outVx = speedX; outVy = speedY; outVz = speedZ;
        }

        return new StepOutcome(outDx, outDy, outDz, outVx, outVy, outVz,
                collided, expired, deathOffset, totalLifeLost, incomplete);
    }

    private void emitImpact(Consumer<Impact> listener, double hitTime,
                            double px, double py, double pz, double svx, double svy, double svz,
                            double totalLifeLost, Kind kind, long key,
                            double ix, double iy, double iz,
                            double nx, double ny, double nz,
                            double incVx, double incVy, double incVz, double diameter) {
        Vec3 point = new Vec3(px, py, pz);
        Vec3 outVel = new Vec3(svx, svy, svz);
        Pose eventPose = local && !resolveInWorldSpace ? interpolatePose(hitTime) : null;
        if (eventPose != null) {
            point = eventPose.transformPosition(point);
            outVel = eventPose.transformDirection(outVel);
        }
        Collider collider = null;
        Hit hit = null;
        var worldCfg = settings.world();
        boolean computeForce = worldCfg != null && worldCfg.colliderForce() != 0.0 && kind == Kind.ENTITY;
        if (settings.sendCollisionMessages() || computeForce || (collectAllEntityContacts && kind == Kind.ENTITY)) {
            collider = new Collider(kind, key);
            Vec3 intersection = new Vec3(ix, iy, iz);
            Vec3 normal = new Vec3(nx, ny, nz);
            Vec3 incident = new Vec3(incVx, incVy, incVz);
            if (eventPose != null) {
                intersection = eventPose.transformPosition(intersection);
                normal = transformNormal(eventPose, normal);
                incident = eventPose.transformDirection(incident);
            }
            Vec3 appliedForce = Vec3.ZERO;
            if (computeForce) {
                double incLen = incident.length();
                Vec3 dir = incLen > 1e-8 ? incident.scale(1.0 / incLen) : normal.scale(-1.0);
                double mag = worldCfg.colliderForce();
                if (worldCfg.multiplyForceByCollisionAngle()) mag *= Math.abs(dir.dot(normal));
                if (worldCfg.multiplyForceByParticleSpeed()) mag *= incLen;
                if (worldCfg.multiplyForceByParticleSize()) mag *= diameter;
                appliedForce = dir.scale(mag);
            }
            hit = new Hit(hitTime, intersection, normal, incident, appliedForce, diameter);
        }
        listener.accept(new Impact(hitTime, point, outVel, totalLifeLost, collider, hit));
    }

    /** Slab raycast of segment (ox,oy,oz) + t*(dx,dy,dz), t in [0,1], against expanded AABB. */
    private static double @Nullable [] sweepExpandedBox(double ox, double oy, double oz,
                                                        double dx, double dy, double dz,
                                                        double minX, double minY, double minZ,
                                                        double maxX, double maxY, double maxZ) {
        double tEnter = 0.0, tExit = 1.0;
        double nx = 0.0, ny = 0.0, nz = 0.0;

        if (Math.abs(dx) < SWEEP_EPS) {
            if (ox < minX || ox > maxX) return null;
        } else {
            double inv = 1.0 / dx;
            double t0 = (minX - ox) * inv;
            double t1 = (maxX - ox) * inv;
            double sign = -1.0;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; sign = 1.0; }
            if (t0 > tEnter) { tEnter = t0; nx = sign; ny = 0.0; nz = 0.0; }
            tExit = Math.min(tExit, t1);
            if (tEnter > tExit) return null;
        }

        if (Math.abs(dy) < SWEEP_EPS) {
            if (oy < minY || oy > maxY) return null;
        } else {
            double inv = 1.0 / dy;
            double t0 = (minY - oy) * inv;
            double t1 = (maxY - oy) * inv;
            double sign = -1.0;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; sign = 1.0; }
            if (t0 > tEnter) { tEnter = t0; nx = 0.0; ny = sign; nz = 0.0; }
            tExit = Math.min(tExit, t1);
            if (tEnter > tExit) return null;
        }

        if (Math.abs(dz) < SWEEP_EPS) {
            if (oz < minZ || oz > maxZ) return null;
        } else {
            double inv = 1.0 / dz;
            double t0 = (minZ - oz) * inv;
            double t1 = (maxZ - oz) * inv;
            double sign = -1.0;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; sign = 1.0; }
            if (t0 > tEnter) { tEnter = t0; nx = 0.0; ny = 0.0; nz = sign; }
            tExit = Math.min(tExit, t1);
            if (tEnter > tExit) return null;
        }

        if (tEnter < 0.0 || tEnter > 1.0) return null;
        // If already penetrating at t=0, reject if moving away from box center
        if (nx == 0.0 && ny == 0.0 && nz == 0.0) {
            double cx = (minX + maxX) * 0.5, cy = (minY + maxY) * 0.5, cz = (minZ + maxZ) * 0.5;
            double rx = (ox - cx) / Math.max(SWEEP_EPS, (maxX - minX) * 0.5);
            double ry = (oy - cy) / Math.max(SWEEP_EPS, (maxY - minY) * 0.5);
            double rz = (oz - cz) / Math.max(SWEEP_EPS, (maxZ - minZ) * 0.5);
            double ax = Math.abs(rx), ay = Math.abs(ry), az = Math.abs(rz);
            if (ax >= ay && ax >= az) nx = rx >= 0.0 ? 1.0 : -1.0;
            else if (ay >= az) ny = ry >= 0.0 ? 1.0 : -1.0;
            else nz = rz >= 0.0 ? 1.0 : -1.0;
            if (dx * nx + dy * ny + dz * nz >= 0.0) return null;
        }
        return new double[] { tEnter, nx, ny, nz };
    }

    private static Vec3 transformNormal(Pose pose, Vec3 normal) {
        Vector3d axis = new Vector3d(normal.x, normal.y, normal.z);
        if (pose.scaleX() != 0 && pose.scaleY() != 0 && pose.scaleZ() != 0) {
            axis.div(pose.scaleX(), pose.scaleY(), pose.scaleZ());
        }
        new Quaterniond(pose.x(), pose.y(), pose.z(), pose.w()).transform(axis).normalize();
        return new Vec3(axis.x, axis.y, axis.z);
    }

    private Pose interpolatePose(double time) {
        Pose from = Objects.requireNonNull(previousPose), to = Objects.requireNonNull(currentPose);
        double f = frameFraction(time);
        interpolateRotation(from, to, f);
        return new Pose(from.position().lerp(to.position(), f),
                (float) tmpRot.x, (float) tmpRot.y, (float) tmpRot.z, (float) tmpRot.w,
                (float) lerp(from.scaleX(), to.scaleX(), f),
                (float) lerp(from.scaleY(), to.scaleY(), f),
                (float) lerp(from.scaleZ(), to.scaleZ(), f));
    }

    private double toWorldMotion(double time, double step, double radius) {
        Pose from = Objects.requireNonNull(previousPose), to = Objects.requireNonNull(currentPose);
        double f0 = frameFraction(time), f1 = frameFraction(time + step);
        tmpEndPos.set(tmpPos);
        applyPose(tmpPos, from, to, f0);
        applyPose(tmpEndPos, from, to, f1);
        tmpFrameVel.set(tmpEndPos).sub(tmpPos).div(step);
        tmpMove.mul(tmpScale);
        tmpRot.transform(tmpMove).add(tmpEndPos).sub(tmpPos);
        tmpVel.mul(tmpScale);
        tmpRot.transform(tmpVel).add(tmpFrameVel);
        return radius * Math.max(Math.abs(tmpScale.x), Math.max(Math.abs(tmpScale.y), Math.abs(tmpScale.z)));
    }

    private void applyPose(Vector3d p, Pose from, Pose to, double f) {
        interpolateRotation(from, to, f);
        tmpScale.set(lerp(from.scaleX(), to.scaleX(), f),
                lerp(from.scaleY(), to.scaleY(), f),
                lerp(from.scaleZ(), to.scaleZ(), f));
        p.mul(tmpScale);
        tmpRot.transform(p).add(lerp(from.position().x, to.position().x, f),
                lerp(from.position().y, to.position().y, f),
                lerp(from.position().z, to.position().z, f));
    }

    private void prepareInverseTransform(Pose from, Pose to, double f) {
        interpolateRotation(from, to, f);
        tmpInvRot.set(tmpRot).conjugate();
        invScaleX = safeInv(lerp(from.scaleX(), to.scaleX(), f));
        invScaleY = safeInv(lerp(from.scaleY(), to.scaleY(), f));
        invScaleZ = safeInv(lerp(from.scaleZ(), to.scaleZ(), f));
    }

    private void interpolateRotation(Pose from, Pose to, double f) {
        tmpRot.set(from.x(), from.y(), from.z(), from.w())
                .slerp(tmpInvRot.set(to.x(), to.y(), to.z(), to.w()), f).normalize();
    }

    private double frameFraction(double time) {
        return frameEndSec <= frameStartSec ? 1.0 : LumenMath.clamp((time - frameStartSec) / (frameEndSec - frameStartSec), 0.0, 1.0);
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double safeInv(double v) { return v == 0.0 ? 0.0 : 1.0 / v; }
}
