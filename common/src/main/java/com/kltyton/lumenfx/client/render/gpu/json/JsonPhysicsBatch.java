package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import com.kltyton.lumenfx.api.client.physics.SweptMesh;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge.Environment;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterBody;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterSceneBridge;
import com.kltyton.lumenfx.client.scene.water.NiagaraWaterWorlds;
import com.kltyton.lumenfx.client.scene.world.MinecraftWorldGeometryCache;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.GpuPhysics;
import com.kltyton.lumenfx.effect.GpuDynamics;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.host.LumenMcCompat;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Frame-local metadata only. Particle data never crosses the host boundary. */
final class JsonPhysicsBatch {
    final FloatArrayList params = new FloatArrayList(256);
    final IntArrayList tiles = new IntArrayList(128);
    // Forward links keep submission order without a quadratic scan across effect instances.
    // Each member stores its successor, parameter header, first node and node count.
    private final Int2IntOpenHashMap domainTails = new Int2IntOpenHashMap();
    private final IntArrayList domainHeads = new IntArrayList();
    private final IntArrayList domains = new IntArrayList();
    private final IdentityHashMap<ParticleSurface, Integer> surfaces = new IdentityHashMap<>();
    private final IdentityHashMap<SweptMesh, Integer> colliders = new IdentityHashMap<>();
    private final IdentityHashMap<ParticleFields, Integer> fieldOffsets = new IdentityHashMap<>();
    private @Nullable Environment environment;
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    // Identical windows within this frame share one world traversal. Cache only
    // indices in the current parameter buffer, never a world, chunk, or entity.
    private final JsonWorldWindows windows = new JsonWorldWindows();
    int nodes, iterations, pressurePairs;
    boolean hashes, prepare, truncated, measure, vapor, condense;
    long scanNanos;
    int scans, reuses, boxes;

    void clear() {
        params.clear();
        scanNanos = scans = reuses = boxes = 0;
        windows.clear();
        releaseSnapshots();
        tiles.clear();
        clearDomains();
        nodes = iterations = pressurePairs = 0;
        condense = vapor = hashes = prepare = truncated = false;
    }

    void releaseSnapshots() {
        surfaces.clear();
        fieldOffsets.clear();
        colliders.clear();
        environment = null;
    }

    private void push(float x, float y, float z, float w) {
        params.add(x); params.add(y); params.add(z); params.add(w);
    }

    void add(EmitterDefinition def, int emitter, int count, Vec3 center, double ox, double oy, double oz) {
        add(def, emitter, count, center, ox, oy, oz, null);
    }

    void add(EmitterDefinition def, int emitter, int count, Vec3 center, double ox, double oy, double oz,
             ParticleSurface.@Nullable Binding surface) {
        add(def, emitter, count, center, ox, oy, oz, surface, ParticleFields.EMPTY);
    }

    void add(EmitterDefinition def, int emitter, int count, Vec3 center, double ox, double oy, double oz,
             ParticleSurface.@Nullable Binding surface, ParticleFields fields) {
        add(def, emitter, count, center, ox, oy, oz, surface, fields, emitter);
    }

    void add(EmitterDefinition def, int emitter, int count, Vec3 center, double ox, double oy, double oz,
             ParticleSurface.@Nullable Binding surface, ParticleFields fields, int group) {
        var p = def.gpuPhysics();
        if (p == null || count == 0) return;
        int header = params.size() / 4;
        var solver = p.solver();
        var options = p.dynamics();
        if (options.interactionGroup() > 0 && solver.code <= 4) {
            int member = domains.size();
            int prior = domainTails.put(group, member + 1);
            if (prior == 0) domainHeads.add(member);
            else domains.set(prior - 1, member);
            domains.add(-1);
            domains.add(header);
            domains.add(nodes);
            domains.add(count);
        }
        int steps = p.solverSteps();
        iterations = Math.max(iterations, steps);
        if (solver == GpuPhysics.Solver.SMOKE || solver == GpuPhysics.Solver.FIRE)
            pressurePairs = Math.max(pressurePairs, steps);
        hashes |= solver.code >= 1 && solver.code <= 4 || p.lattice().selfCollision();
        prepare |= solver == GpuPhysics.Solver.LIQUID || solver.code >= 5;
        push(count, solver.code, steps, def.localSpace() ? 1 : 0);
        push(p.radius(), p.range(), solver == GpuPhysics.Solver.ROPE ? 1 : p.columns(), 0);
        push(p.strength(), p.cohesion(), p.alignment(), p.damping());
        push(p.restitution(), p.friction(), p.maxSpeed(), p.neighbors());
        push(p.attraction(), p.vortex(), p.restDensity(), p.compliance());
        Environment world = Environment.EMPTY;
        if (p.environment() > 0) {
            if (environment == null) {
                var level = Minecraft.getInstance().level;
                environment = level == null ? Environment.EMPTY : MinecraftPhysicsFieldBridge.particles(level);
            }
            world = environment;
        }
        push((float) (p.wind().x + world.wind().x * p.environment()),
                (float) (p.wind().y + world.wind().y * p.environment()),
                (float) (p.wind().z + world.wind().z * p.environment()), 0);
        int marker = params.size();
        push(0, 0, 0, 0);
        if (p.worldRadius() > 0) {
            appendWorld(fields.windowAt(center), p, ox, oy, oz);
            if (solver == GpuPhysics.Solver.SHALLOW_WATER) waterFlow(center, marker);
        }
        int custom = def.localSpace() ? 0 : appendFields(fields, ox, oy, oz);
        // The water offset lane is otherwise idle on smoke and fire. Point at the
        // same immutable, frame-relative BVH as particle contacts.
        if (solver.code >= 9 && custom != 0) params.set(marker + 3, params.getFloat(custom * 4 + 1));
        int shared = appendFields(world.forces(), ox, oy, oz);
        if (custom != 0 || shared != 0 || p.waveDrive() != 0) {
            params.set(header * 4 + 23, params.size() / 4);
            push(custom, shared, p.environment(), p.waveDrive());
        }
        // sizes.w is a tagged offset. Only ballistic consumes a surface binding.
        var lattice = p.lattice();
        if (solver == GpuPhysics.Solver.LIQUID && (!options.phases().isEmpty() || options.vorticity() > 0)) {
            var m = p.medium();
            params.set(header * 4 + 7, -params.size() / 4);
            push(m.fraction(), m.densityRatio(), m.tension(), m.buoyancy());
            push(options.phases().size(), options.ambientTemperature(), options.heatExchange(), options.vorticity());
            float averageDensity = 0, maxMass = .1f, maxCapacity = .1f;
            for (var phase : options.phases()) {
                averageDensity += phase.fraction() * phase.density();
                maxMass = Math.max(maxMass, phase.density());
                maxCapacity = Math.max(maxCapacity, phase.heatCapacity());
            }
            // All members of a domain share this table. One step transfers at most
            // 90% of the full temperature span, including after a change of phase.
            float energyScale = (float) Math.floor(1.8e9 / (10273.0 * maxMass * maxCapacity));
            push(options.inletPhase(), averageDensity, energyScale, 0);
            float cumulative = 0;
            for (var phase : options.phases()) {
                cumulative += phase.fraction();
                push(cumulative, phase.density(), phase.viscosity(), phase.tension());
                push(phase.temperature(), phase.conductivity(), phase.heatCapacity(), phase.latentHeat());
                push(phase.heatAbove(), phase.heatTo(), phase.coolBelow(), phase.coolTo());
                push((float) phase.tint().x, (float) phase.tint().y, (float) phase.tint().z, 0);
            }
        } else if (solver == GpuPhysics.Solver.LIQUID && p.medium().fraction() > 0) {
            var m = p.medium();
            params.set(header * 4 + 7, params.size() / 4);
            push(m.fraction(), m.densityRatio(), m.tension(), m.buoyancy());
        } else if (!lattice.equals(GpuPhysics.Lattice.FREE) || options.tearRatio() > 0) {
            params.set(header * 4 + 7, params.size() / 4);
            int contacts = !lattice.selfCollision() ? 0 : options.clothSurface() ? 2 : 1;
            push(lattice.bend(), lattice.volume(), lattice.pinEnd() ? 1 : 0, contacts);
            if (options.tearRatio() > 0) params.set(header * 4 + 3, (def.localSpace() ? 1 : 0) + 2);
            if (options.tearRatio() > 0) push(options.tearRatio(), 0, 0, 0);
        } else if (solver == GpuPhysics.Solver.BALLISTIC && surface != null) {
            appendBinding(surface, header);
        }
        addTiles(header, emitter, count);
        // A rate-fed grid may have only one live cell at start. Reserve counter
        // lanes without adding tiles or touching any not-yet-born particles.
        if (solver.code >= 9 && count < GpuDynamics.Vapor.MAX_RETURNS)
            nodes += GpuDynamics.Vapor.MAX_RETURNS - count;
    }

    // Relative box coordinates already use the simulation origin. All grids in a
    // composite use the first active source as the point light anchor.
    void volumeLights(int header, List<GpuDynamics.Light> lamps, GpuDynamics.Light fallback,
                      Vec3 anchor, double ox, double oy, double oz) {
        int at = header * 4 + 24;
        if (params.getFloat(at) == 0 && params.getFloat(at + 3) == 0) return;
        params.set(at + 1, params.size() / 4);
        int count = Math.max(1, lamps.size());
        params.set(at + 2, count);
        for (int i = 0; i < count; ++i) {
            var lamp = lamps.isEmpty() ? fallback : lamps.get(i);
            Vec3 v = lamp.position();
            boolean point = lamp.radius() > 0;
            push((float) (v.x + (point ? anchor.x - ox : 0)),
                    (float) (v.y + (point ? anchor.y - oy : 0)),
                    (float) (v.z + (point ? anchor.z - oz : 0)), lamp.radius());
        }
    }

    void connectVapor(int source, int liquidBase, int liquidEmitter, int grid, int nodeBase, int emitter,
                      GpuDynamics.Vapor transfer) {
        int table = -(int) params.getFloat(source * 4 + 7);
        if (table <= 0) throw new IllegalStateException("Missing vapor source table");
        params.set(table * 4 + 11, params.size() / 4);
        int tag = grid * 4 + 7;
        int route = params.size() / 4;
        push(grid, nodeBase, emitter, transfer.phase());
        var cooling = transfer.condense();
        if (cooling == null) {
            if (params.getFloat(tag) == 0) params.set(tag, 1);
            push(transfer.density(), 0, 0, 0);
        } else {
            int previous = (int) params.getFloat(tag);
            int lane = previous > 1 ? 1 + ((int) params.getFloat(previous * 4 + 3) >>> 4) : 0;
            if (lane >= GpuDynamics.Vapor.MAX_RETURNS)
                throw new IllegalStateException("Missing gas counter for condensation route");
            // Low four bits remain the phase. The single-route layout is unchanged.
            params.set(route * 4 + 3, (lane << 4) | transfer.phase());
            params.set(tag, route);
            int inlet = (int) params.getFloat(table * 4 + 8);
            int count = (int) params.getFloat(table * 4 + 4);
            float minMass = Float.POSITIVE_INFINITY;
            for (int k = 0; k < count; k++) {
                int offset = (table + 3 + 4 * k) * 4;
                if (inlet == k || (inlet < 0 && params.getFloat(offset) > (k == 0 ? 0 : params.getFloat(offset - 16))))
                    minMass = Math.min(minMass, params.getFloat(offset + 1));
            }
            push(transfer.density(), cooling.below(), cooling.reserve(), minMass);
            push(source, liquidBase, liquidEmitter, cooling.phase());
            if (lane > 0) {
                // Direct indices, newest first. Keep the largest reserve across all sources.
                int older = (previous + 3) * 4;
                float reserve = params.getFloat(lane == 1 ? previous * 4 + 6 : older + 3);
                push(previous, lane >= 2 ? params.getFloat(older) : 0, lane >= 3 ? params.getFloat(older + 1) : 0,
                        Math.max(reserve, cooling.reserve()));
            }
            condense = true;
        }
        vapor = true;
    }

    // Prefix ranges map a shared hash onto disjoint emitter node segments. No extra
    // node allocation or GPU clear pass. Each group has at most 256 emitters.
    void finishDomains() {
        for (int k = 0; k < domainHeads.size(); k++) {
            int start = domainHeads.getInt(k);
            if (domains.getInt(start) < 0) continue; // Unshared solver uses its local hash.
            int offset = params.size() / 4;
            push(0, 0, 0, 0);
            int total = 0, members = 0;
            for (int i = start; i >= 0; i = domains.getInt(i)) {
                int count = domains.getInt(i + 3);
                params.set(domains.getInt(i + 1) * 4 + 3, -offset);
                push(total, total + count, domains.getInt(i + 2), 0);
                total += count;
                members++;
            }
            params.set(4 * offset, total);
            params.set(4 * offset + 1, members);
        }
        clearDomains();
    }

    private void clearDomains() {
        domainTails.clear();
        domainHeads.clear();
        domains.clear();
    }

    // A pose can change even if the game clock repeats. No field, collision or
    // neighbour data is read in the ballistic surface branch of pass 4.
    void bindOnly(int emitter, int count, boolean local, ParticleSurface.Binding surface) {
        if (count == 0) return;
        int header = params.size() / 4;
        push(count, GpuPhysics.Solver.BALLISTIC.code, 1, local ? 1 : 0);
        for (int v = 1; v < 7; v++) push(0, 0, 0, 0);
        appendBinding(surface, header);
        addTiles(header, emitter, count);
    }

    private void appendBinding(ParticleSurface.Binding surface, int header) {
        int source = appendSurface(surface.source());
        int target = surface.target() == null ? 0 : appendSurface(surface.target());
        params.set(header * 4 + 7, params.size() / 4);
        push(source, target, surface.motion().ordinal(), surface.sampling().ordinal());
        push(surface.progress(), surface.scatter(), surface.alphaCutoff(), surface.minLuminance());
    }

    private void addTiles(int header, int emitter, int count) {
        for (int first = 0; first < count; first += 64) {
            tiles.add(header); tiles.add(first); tiles.add(emitter); tiles.add(nodes);
        }
        nodes += count;
    }

    private int appendFields(ParticleFields snapshot, double ox, double oy, double oz) {
        if (snapshot.fields().isEmpty() && snapshot.collider() == null) return 0;
        var cached = fieldOffsets.get(snapshot);
        if (cached != null) return cached;
        int offset = params.size() / 4;
        push(snapshot.fields().size(), 0, 0, 0);
        for (var f : snapshot.fields()) {
            var a = f.axis();
            var p = f.center();
            push((float) (p.x - ox), (float) (p.y - oy), (float) (p.z - oz), f.radius());
            push((float) a.x, (float) a.y, (float) a.z, f.halfLength());
            push(f.kind().ordinal(), f.shape().ordinal(), f.strength(), f.falloff());
        }
        var mesh = snapshot.collider();
        if (mesh != null) {
            Integer index = colliders.get(mesh);
            if (index == null) {
                index = params.size() / 4;
                Vec3 origin = mesh.origin();
                push((float) (origin.x - ox), (float) (origin.y - oy), (float) (origin.z - oz), mesh.storageFloats() / 4);
                int start = params.size();
                params.size(start + mesh.storageFloats());
                mesh.copyTo(params.elements(), start);
                colliders.put(mesh, index);
            }
            params.set(offset * 4 + 1, index.floatValue());
        }
        fieldOffsets.put(snapshot, offset);
        return offset;
    }

    private int appendSurface(ParticleSurface surface) {
        Integer cached = surfaces.get(surface);
        if (cached != null) return cached;
        int index = params.size();
        params.size(index + surface.storageFloats());
        surface.copyTo(params.elements(), index);
        surfaces.put(surface, index / 4);
        return index / 4;
    }

    int colliderDispatches;
    int colliderWorkgroups;

    void applyPoses(LumenGpuBuffer parameters) {
        if (!surfaces.isEmpty()) surfaces.forEach((surface, offset) -> surface.applyPose(parameters, offset));
        colliderDispatches = colliderWorkgroups = 0;
        if (!colliders.isEmpty()) {
            for (var pair : colliders.entrySet()) {
                int groups = pair.getKey().applyPose(parameters, pair.getValue() + 1);
                if (groups > 0) {
                    colliderDispatches++;
                    colliderWorkgroups += groups;
                }
            }
        }
    }

    private void waterFlow(Vec3 center, int marker) {
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        MinecraftWaterSceneBridge.markDemand(level);
        var body = NiagaraWaterWorlds.snapshot(level).component(MinecraftWaterSceneBridge.COMPONENT_PATH);
        if (body == null || !(body.data() instanceof MinecraftWaterBody water)) return;
        var sample = water.snapshot().sampleMc(center.x, center.z);
        if (sample.valid() && Math.abs(center.y - sample.surfaceY()) < 1.0) {
            params.set(marker + 1, (float) sample.flowX());
            params.set(marker + 2, (float) sample.flowZ());
            params.set(marker + 3, (float) (sample.surfaceY() - center.y));
        }
    }

    /** Copy only loaded collision shapes, merging contiguous box runs on X. No chunk requests. */
    private void appendWorld(Vec3 center, GpuPhysics physics, double ox, double oy, double oz) {
        int r = physics.worldRadius();
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        int cx = (int) Math.floor(center.x), cy = (int) Math.floor(center.y), cz = (int) Math.floor(center.z);
        int kind = JsonWorldWindows.kind(physics);
        if (reuseWindow(cx, cy, cz, kind)) return;
        int start = params.size();
        long before = measure ? System.nanoTime() : 0;
        scanWindow(cx, cy, cz, r, physics.entityCollisions(), level, ox, oy, oz);
        if (measure) scanNanos += System.nanoTime() - before;
        scans++;
        boxes += (params.size() - start) / 8;
        rememberWindow(cx, cy, cz, kind, start);
    }

    boolean reuseWindow(int x, int y, int z, int kind) {
        int marker = windows.find(x, y, z, kind);
        if (marker < 0) return false;
        reuses++;
        // Reference the original box list in vec4 units. Keep the other three
        // lanes private: each shallow-water emitter samples its own water flow.
        params.set(params.size() - 4, params.getFloat(marker * 4) == 0 ? 0 : -(marker + 1));
        return true;
    }

    void rememberWindow(int x, int y, int z, int kind, int start) {
        params.set(start - 4, (params.size() - start) / 8);
        windows.add(x, y, z, kind, start / 4 - 1);
    }

    private void scanWindow(int cx, int cy, int cz, int r, boolean entities, ClientLevel level,
                            double ox, double oy, double oz) {
        if (entities) {
            var region = new AABB(cx - r, cy - r, cz - r, cx + r + 1, cy + r + 1, cz + r + 1);
            int emitted = 0;
            for (var entity : level.getEntities((Entity) null, region, e -> e.isAlive() && !e.isSpectator() && e.isPickable())) {
                if (emitted++ >= 32) {
                    truncated = true;
                    break;
                }
                var b = entity.getBoundingBox();
                push((float) (b.minX - ox), (float) (b.minY - oy), (float) (b.minZ - oz), 1);
                push((float) (b.maxX - ox), (float) (b.maxY - oy), (float) (b.maxZ - oz), 1);
            }
        }
        // A window is at most nine blocks wide. Resolve at most four loaded chunks per window.
        int minChunkX = (cx - r) >> 4, minChunkZ = (cz - r) >> 4;
        int loaded = 0;
        for (int z = minChunkZ; z <= (cz + r) >> 4; z++)
            for (int x = minChunkX; x <= (cx + r) >> 4; x++)
                if (LumenMcCompat.getFullChunk(level, x, z) != null)
                    loaded |= 1 << ((x - minChunkX) + 2 * (z - minChunkZ));
        if (loaded == 0) return;
        int first = params.size();
        for (int y = cy - r; y <= cy + r; ++y) {
            for (int z = cz - r; z <= cz + r; ++z) {
                for (int x = cx - r; x <= cx + r; ++x) {
                    int bit = ((x >> 4) - minChunkX) + 2 * ((z >> 4) - minChunkZ);
                    if ((loaded & (1 << bit)) == 0) continue;
                    cursor.set(x, y, z);
                    var cell = MinecraftWorldGeometryCache.INSTANCE.queryBlock(level, cursor);
                    for (var box : cell.collisionBoxes()) {
                        float x0 = (float) (x - ox + box.minX), x1 = (float) (x - ox + box.maxX);
                        float y0 = (float) (y - oy + box.minY), y1 = (float) (y - oy + box.maxY);
                        float z0 = (float) (z - oz + box.minZ), z1 = (float) (z - oz + box.maxZ);
                        int last = params.size() - 8;
                        float[] a = params.elements();
                        if (last >= first && a[last + 4] == x0 && a[last + 1] == y0 && a[last + 5] == y1
                                && a[last + 2] == z0 && a[last + 6] == z1) {
                            a[last + 4] = x1;
                            continue;
                        }
                        if (params.size() - first >= 8 * 512) {
                            truncated = true;
                            return;
                        }
                        push(x0, y0, z0, 0);
                        push(x1, y1, z1, 0);
                    }
                }
            }
        }
    }
}
