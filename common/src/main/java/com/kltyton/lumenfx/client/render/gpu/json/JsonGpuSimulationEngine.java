package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.physics.GpuPhysicsBudget;
import com.kltyton.lumenfx.api.client.physics.GpuMemoryTimeline;
import com.kltyton.lumenfx.api.client.physics.GpuPhysicsTrace;
import com.kltyton.lumenfx.api.client.physics.ParticleEventPorts;
import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import com.kltyton.lumenfx.api.client.physics.ParticleDomain;
import com.kltyton.lumenfx.api.client.physics.SweptMesh;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.render.compute.GlComputeKernel.BufferSequence;
import com.kltyton.lumenfx.client.render.compute.GlKernelPrewarm;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.GpuPhysics;
import com.kltyton.lumenfx.effect.GpuDynamics;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import com.kltyton.lumenfx.effect.render.material.MaterialParametersOverride;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker.Category;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import com.kltyton.lumenfx.gpu.memory.LumenGpuResourcePool;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cross-backend (OpenGL 4.3+ / Vulkan 1.2) GPU-driven JSON particle simulation and indirect
 * draw-batching engine using a 3-dispatch mega-buffer architecture.
 *
 * <p>All eligible JSON sprite and ribbon emitters simulate persistently in a single GPU SSBO
 * (1 compute dispatch), emit all sprite pools into one shared vertex mega-buffer (1 compute
 * dispatch), and tessellate all Catmull-Rom ribbon pools into one shared vertex mega-buffer
 * (1 compute dispatch), writing per-pool {@code DrawArraysIndirectCommand} structs into a single
 * indirect command buffer drawn with 1 {@code drawIndirect} per unique material.</p>
 */
public final class JsonGpuSimulationEngine implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(JsonGpuSimulationEngine.class);
    private static final int EMITTER_INSTANCE_FLOATS = 32; // 8 vec4 = 128 bytes
    private static final int PARTICLE_STATE_BYTES = 64;    // 4 vec4 = 64 bytes
    private static final int FRAME_UNIFORM_BYTES = 160;    // 10 vec4 = 160 bytes
    private static final double ORIGIN_RECENTER_DISTANCE = 512.0;

    private static boolean reconstruct(EmitterDefinition def) {
        return def.gpuPhysics() != null && (def.gpuPhysics().medium().resolution() != 0
                || def.gpuPhysics().dynamics().clothSurface());
    }

    private static int quads(EmitterDefinition def) {
        var p = def.gpuPhysics();
        return p.maxOutputQuads(def.maximumParticles());
    }

    /** Reusable flat submission list — zero Java object allocations per emitter per frame. */
    public static final class SubmissionList {
        JsonGpuEmitterState[] states = new JsonGpuEmitterState[64];
        MaterialDefinition[] materials = new MaterialDefinition[64];
        @Nullable MaterialParametersOverride[] materialParameters = new MaterialParametersOverride[64];
        EffectHandle.Input[] inputs = new EffectHandle.Input[64];
        boolean[] emittings = new boolean[64];
        ParticleFields[] fields = new ParticleFields[64];
        ParticleSurface.Binding[] surfaces = new ParticleSurface.Binding[64];
        int size;
        private final IdentityHashMap<SweptMesh, Boolean> colliders = new IdentityHashMap<>();
        private int surfaceFloats, colliderFloats;

        private boolean exceedsColliderBudget(EmitterDefinition def, ParticleFields snapshot) {
            var mesh = snapshot.collider();
            return mesh != null && !def.localSpace() && def.gpuPhysics() != null && !colliders.containsKey(mesh)
                    && colliderFloats + mesh.storageFloats() > (1 << 20);
        }
        private final IdentityHashMap<ParticleEventPorts.Port, Integer> publishers = new IdentityHashMap<>();
        private final IntArrayList subscribers = new IntArrayList();
        private int rejectedRoutes;
        public int rejectedEventRoutes() { return rejectedRoutes; }
        private int[] eventSources = new int[64];
        private int[] nodeBases = new int[64], headers = new int[64];
        private final IntArrayList vapors = new IntArrayList();
        private int[] groupLeaders = new int[64], simulationLeaders = new int[64];
        private final IdentityHashMap<ParticleDomain, SharedGroup> sharedGroups = new IdentityHashMap<>();

        private static final class SharedGroup {
            int first, count;
            @Nullable GpuPhysics liquid;
            SharedGroup(int first) { this.first = first; }
        }

        private @Nullable String groupRejection(EmitterDefinition def, ParticleFields snapshot) {
            var token = snapshot.domain();
            var p = def.gpuPhysics();
            if (token == null || p == null || p.dynamics().interactionGroup() != token.group()) return null;
            var group = sharedGroups.get(token);
            if (group == null) return null;
            var prior = states[group.first].definition().gpuPhysics();
            boolean gas = p.solver().code >= 9;
            if (gas != (prior.solver().code >= 9)) return "incompatible volume and particle domain";
            if (group.count >= (gas ? 4 : 256)) return "shared domain member limit";
            if (gas) {
                if (!p.medium().equals(prior.medium()) || !p.dynamics().equals(prior.dynamics())
                        || !snapshot.lights().equals(fields[group.first].lights()))
                    return "incompatible shared volume optics";
                return null;
            }
            if (p.radius() != prior.radius() || p.range() != prior.range()
                    || p.solverSteps() != prior.solverSteps()) return "incompatible contact scale or steps";
            if (p.solver() == GpuPhysics.Solver.LIQUID && group.liquid != null
                    && (!p.dynamics().phases().equals(group.liquid.dynamics().phases())
                    || !p.medium().equals(group.liquid.medium()))) return "incompatible liquid phases";
            return null;
        }

        public @Nullable String volumeConflict(EmitterDefinition def, MaterialDefinition material,
                                               @Nullable MaterialParametersOverride params,
                                               EffectHandle.Input input, ParticleFields snapshot) {
            var p = def.gpuPhysics();
            var domain = snapshot.domain();
            if (domain == null || p == null || p.solver().code < 9
                    || domain.group() != p.dynamics().interactionGroup()) return null;
            var group = sharedGroups.get(domain);
            if (group == null) return null;
            int first = group.first;
            if (!materials[first].equals(material) || !Objects.equals(materialParameters[first], params)
                    || input.receivesDecals() != inputs[first].receivesDecals()
                    || states[first].definition().sortOrder() != def.sortOrder())
                return "shared volumes need matching draw parameters";
            return null;
        }

        int simulationLeader(int index) { return simulationLeaders[index]; }

        private int[] firstMedium = new int[64], lastMedium = new int[64], nextMedium = new int[64];
        private final Int2IntOpenHashMap leaders = new Int2IntOpenHashMap();
        private boolean grouped;
        private final IntArrayList targets = new IntArrayList();
        private final IntArrayList observed = new IntArrayList();

        /** Resolve names strictly within one effect. Never link to a different instance on culling. */
        public void finishEffect(int first) {
            if (grouped) {
                leaders.clear();
                for (int k = first; k < size; k++) {
                    var p = states[k].definition().gpuPhysics();
                    if (p == null || p.dynamics().interactionGroup() == 0) continue;
                    var token = fields[k].domain();
                    if (token != null && token.group() == p.dynamics().interactionGroup()) {
                        int leader = sharedGroups.get(token).first;
                        simulationLeaders[k] = leader;
                        if (p.solver().code >= 9) {
                            groupLeaders[k] = leader;
                            continue;
                        }
                    }
                    int prior = leaders.putIfAbsent(p.dynamics().interactionGroup(), k + 1);
                    if (prior != 0) {
                        groupLeaders[k] = prior - 1;
                        if (token == null || token.group() != p.dynamics().interactionGroup())
                            simulationLeaders[k] = prior - 1;
                    }
                }
                grouped = false;
            }
            for (int i = vapors.size() - 2; i >= 0; i -= 2) {
                int src = vapors.getInt(i);
                if (src < first) break;
                var target = states[src].definition().gpuPhysics().dynamics().vapor().target();
                for (int p = first; p < size; p++) {
                    if (states[p].definition().name().equals(target)) {
                        vapors.set(i + 1, p);
                        break;
                    }
                }
            }
            for (int i = targets.size() - 1; i >= 0; i--) {
                int target = targets.getInt(i);
                if (target < first) break;
                var event = states[target].definition().gpuPhysics().onEvent();
                if (event.external()) continue;
                for (int p = first; p < size; p++) {
                    if (states[p].definition().name().equals(event.source())) {
                        eventSources[target] = p;
                        break;
                    }
                }
            }
        }

        // Resolve after all effects have submitted. Ambiguous tokens fail closed,
        // independently of insertion order. Missing publishers never reuse a stale slot.
        private void resolvePorts() {
            rejectedRoutes = 0;
            for (int i = 0; i < subscribers.size(); i++) {
                int target = subscribers.getInt(i);
                var link = states[target].definition().gpuPhysics().onEvent();
                var port = fields[target].eventPorts().inputs().get(link.source());
                int source = port == null ? -1 : publishers.getOrDefault(port, -1);
                if (source >= 0) {
                    var def = states[source].definition();
                    var p = def.gpuPhysics();
                    if (p == null || def.localSpace() || p.solver().code >= 8
                            || link.type() == GpuPhysics.Trigger.COLLISION && p.worldRadius() == 0
                            && fields[source].collider() == null) source = -1;
                }
                if (source < 0) rejectedRoutes++;
                eventSources[target] = source;
            }
        }

        private final int[] offsets = new int[GpuPhysics.MAX_EVENT_DEPTH * 2];
        private final int[] lengths = new int[offsets.length];
        private final int[] cursors = new int[offsets.length];
        private int[] levels = new int[64];
        int eventPasses;

        void eventRoutes(IntArrayList routes) { eventRoutes(routes, 16); }

        // Read deaths/impacts before a parent can recycle their dead slots. Then propagate
        // new births forwards. In a single layer all routes are independent, as before.
        void eventRoutes(IntArrayList routes, long alignment) {
            routes.clear();
            resolvePorts();
            eventPasses = 0;
            if (levels.length < targets.size()) levels = new int[Integer.highestOneBit(targets.size()) << 1];
            Arrays.fill(lengths, 0);
            boolean chained = false;
            for (int i = 0; i < targets.size(); i++) {
                int target = targets.getInt(i), source = eventSources[target];
                levels[i] = -1;
                if (source < 0 || !states[target].stepEmitting || states[source].spawnCursor() == 0) continue;
                int depth = 1;
                for (int p = source; states[p].definition().gpuPhysics().onEvent() != null;) {
                    p = eventSources[p];
                    if (p < 0) break;
                    if (++depth > GpuPhysics.MAX_EVENT_DEPTH) break;
                }
                // A host can join otherwise valid assets into a cycle or an overlong
                // path. Never dispatch a conflicting read/write or drop unrelated effects.
                if (depth > GpuPhysics.MAX_EVENT_DEPTH) {
                    rejectedRoutes++;
                    continue;
                }
                var event = states[target].definition().gpuPhysics().onEvent();
                int level = GpuPhysics.MAX_EVENT_DEPTH +
                        (event.type() == GpuPhysics.Trigger.SPAWN ? depth - 1 : -depth);
                levels[i] = level;
                lengths[level] += 8;
                chained |= depth > 1;
            }
            int words = 0;
            int align = Math.toIntExact(Math.max(16, alignment) / Integer.BYTES);
            for (int level = 0; level < lengths.length; level++) {
                int length = lengths[level];
                if (length == 0) continue;
                if (chained) words = (words + align - 1) / align * align;
                cursors[level] = words;
                if (chained || eventPasses == 0) {
                    offsets[eventPasses] = words;
                    lengths[eventPasses++] = length;
                } else lengths[0] += length;
                words += length;
            }
            routes.size(words);
            int[] data = routes.elements();
            for (int i = 0; i < targets.size(); i++) {
                int level = levels[i];
                if (level < 0) continue;
                int target = targets.getInt(i), source = eventSources[target], o = cursors[level];
                cursors[level] += 8;
                var parent = states[source];
                var event = states[target].definition().gpuPhysics().onEvent();
                data[o] = source;
                data[o + 1] = target;
                data[o + 2] = nodeBases[source];
                data[o + 3] = Math.min(parent.spawnCursor(), parent.definition().maximumParticles());
                data[o + 4] = event.type().ordinal() | (parent.definition().gpuPhysics().onEvent() != null ? 4 : 0);
                data[o + 5] = event.limit();
                data[o + 6] = Float.floatToRawIntBits(event.inheritVelocity());
                data[o + 7] = Float.floatToRawIntBits(event.minSpeed());
            }
        }

        int eventOffset(int pass) { return offsets[pass]; }
        int eventLength(int pass) { return lengths[pass]; }

        private int solverSlots, groups, slots, rejected;
        private @Nullable String firstRejection;

        public int rejected() { return rejected; }

        // GPU event pools can acquire births without a CPU cursor movement. Preserve
        // their full reservation, and always reserve full persistent particle storage.
        static int solverCost(JsonGpuEmitterState state, boolean emitting) {
            var def = state.definition();
            return emitting || def.gpuPhysics() == null || def.gpuPhysics().onEvent() != null
                    ? def.maximumParticles() : Math.min(state.spawnCursor(), def.maximumParticles());
        }

        public @Nullable String checkSubmission(JsonGpuEmitterState state, boolean emitting,
                                                ParticleSurface.@Nullable Binding surface, Vec3 position, ParticleFields snapshot) {
            String reason = exceedsColliderBudget(state.definition(), snapshot) ? "collider storage"
                    : rejection(state.definition(), surface, snapshot.windowAt(position), solverCost(state, emitting));
            if (reason == null) reason = groupRejection(state.definition(), snapshot);
            if (reason != null) {
                if (rejected++ == 0) firstRejection = reason;
            }
            return reason;
        }
        private final int[] bySolver = new int[GpuPhysics.Solver.values().length];
        private GpuPhysicsBudget budget = GpuPhysicsBudget.current();
        private final JsonWorldWindows windows = new JsonWorldWindows();
        private final IdentityHashMap<ParticleSurface, Boolean> packed = new IdentityHashMap<>();
        private final @Nullable JsonGpuSimulationEngine owner;

        public SubmissionList() { this(null); }
        public SubmissionList(@Nullable JsonGpuSimulationEngine owner) { this.owner = owner; }
        private long spriteBytes, ribbonBytes;

        public boolean fits(EmitterDefinition def) { return fits(def, null); }

        public boolean fits(EmitterDefinition def, ParticleSurface.@Nullable Binding surface) {
            return rejection(def, surface, null) == null;
        }

        public boolean disabled(EmitterDefinition def) {
            return def.gpuPhysics() != null && budget.slots(def.gpuPhysics().solver()) == 0;
        }

        private int surfaceCost(ParticleSurface.Binding binding) {
            int cost = 8;
            if (!packed.containsKey(binding.source())) cost += binding.source().storageFloats();
            if (binding.target() != null && binding.target() != binding.source() && !packed.containsKey(binding.target()))
                cost += binding.target().storageFloats();
            return cost;
        }

        /** Null means accepted. Without a position the old fits overload must assume a new window. */
        public @Nullable String rejection(EmitterDefinition def, ParticleSurface.@Nullable Binding surface,
                                          @Nullable Vec3 position) {
            return rejection(def, surface, position, def.maximumParticles());
        }

        private @Nullable String rejection(EmitterDefinition def, ParticleSurface.@Nullable Binding surface,
                                            @Nullable Vec3 position, int solverCost) {
            var physics = def.gpuPhysics();
            if (surface != null) {
                if (physics == null || physics.solver() != GpuPhysics.Solver.BALLISTIC
                        || def.renderer() != EmitterDefinition.Renderer.SPRITE) return "surface renderer";
                if (surfaceFloats + surfaceCost(surface) > (4 << 20)) return "surface storage";
            }
            int count = def.maximumParticles();
            if (slots + count > (1 << 20)) return "particle storage";
            if (groups + (count + 63) / 64 > 65535) return "dispatch count";
            if (physics != null) {
                if (budget.slots() == 0 || solverCost + solverSlots > budget.slots()) return "physics slot limit";
                if (disabled(def) || solverCost + bySolver[physics.solver().ordinal()] > budget.slots(physics.solver()))
                    return "solver slot limit";
                if (physics.worldRadius() > 0 && windows.size() >= budget.windows()
                        && (position == null || !windows.contains(position, physics))) return "distinct world window limit";
                if (owner != null && !owner.ensurePhysics()) return "physics kernel";
                if (owner != null && reconstruct(def) && !owner.ensureMedium(physics)) return "medium kernel";
                if (physics.onEvent() != null) {
                    if (surface != null || targets.size() >= budget.routes()) return "event route or surface conflict";
                    if (owner != null && !owner.ensureEvents()) return "event kernel";
                }
            }
            long output = !reconstruct(def) && def.renderer() == EmitterDefinition.Renderer.SPRITE
                    ? spriteBytes + spriteSize(count) : ribbonBytes + ribbonSize(def);
            return output > (128L << 20) ? "geometry storage" : null;
        }

        private static long spriteSize(int count) {
            return (long) count * EffectMesh.Kind.SPRITE.floatsPerInstance() * Float.BYTES;
        }

        private static long ribbonSize(EmitterDefinition def) {
            long instances = reconstruct(def) ? quads(def) : def.maximumParticles() * (long) def.subdivisions();
            return ((instances + 3) & ~3L)
                    * EffectMesh.Kind.RIBBON.floatsPerInstance() * Float.BYTES;
        }

        public void clear() {
            Arrays.fill(states, 0, size, null);
            Arrays.fill(materials, 0, size, null);
            Arrays.fill(materialParameters, 0, size, null);
            Arrays.fill(inputs, 0, size, null);
            Arrays.fill(fields, 0, size, null);
            Arrays.fill(surfaces, 0, size, null);
            surfaceFloats = colliderFloats = 0;
            colliders.clear();
            sharedGroups.clear();
            publishers.clear();
            subscribers.clear();
            rejectedRoutes = 0;
            targets.clear();
            vapors.clear();
            observed.clear();
            budget = GpuPhysicsBudget.current();
            if (solverSlots > 0) Arrays.fill(bySolver, 0);
            windows.clear();
            packed.clear();
            size = solverSlots = groups = slots = rejected = 0;
            grouped = false;
            firstRejection = null;
            spriteBytes = ribbonBytes = 0;
        }

        public boolean isEmpty() { return size == 0; }
        public int size() { return size; }

        public void add(JsonGpuEmitterState state, MaterialDefinition material,
                        EffectHandle.Input input, boolean emitting) {
            add(state, material, null, input, emitting);
        }

        public void add(JsonGpuEmitterState state, MaterialDefinition material,
                        @Nullable MaterialParametersOverride paramsOverride,
                        EffectHandle.Input input, boolean emitting) {
            add(state, material, paramsOverride, input, emitting, null);
        }

        public void add(JsonGpuEmitterState state, MaterialDefinition material,
                        @Nullable MaterialParametersOverride paramsOverride,
                        EffectHandle.Input input, boolean emitting, ParticleSurface.@Nullable Binding surface) {
            add(state, material, paramsOverride, input, emitting, surface, ParticleFields.EMPTY);
        }

        public void add(JsonGpuEmitterState state, MaterialDefinition material,
                        @Nullable MaterialParametersOverride paramsOverride, EffectHandle.Input input,
                        boolean emitting, ParticleSurface.@Nullable Binding surface, ParticleFields snapshot) {
            var def = state.definition();
            int charge = solverCost(state, emitting);
            String reason = exceedsColliderBudget(def, snapshot) ? "collider storage"
                    : rejection(def, surface, snapshot.windowAt(input.pose().position()), charge);
            if (reason == null) reason = groupRejection(def, snapshot);
            if (reason == null) reason = volumeConflict(def, material, paramsOverride, input, snapshot);
            if (reason != null) throw new IllegalArgumentException("JSON GPU rejected " + def.name() + ": " + reason);
            int count = def.maximumParticles();
            slots += count;
            groups += (count + 63) / 64;
            if (def.gpuPhysics() != null) {
                var mesh = snapshot.collider();
                if (!def.localSpace() && mesh != null && colliders.put(mesh, Boolean.TRUE) == null)
                    colliderFloats += mesh.storageFloats();
                solverSlots += charge;
                bySolver[def.gpuPhysics().solver().ordinal()] += charge;
                if (def.gpuPhysics().worldRadius() > 0) windows.reserve(snapshot.windowAt(input.pose().position()), def.gpuPhysics());
                var token = snapshot.domain();
                if (token != null && token.group() == def.gpuPhysics().dynamics().interactionGroup()) {
                    var shared = sharedGroups.computeIfAbsent(token, ignored -> new SharedGroup(size));
                    if (def.gpuPhysics().solver() == GpuPhysics.Solver.LIQUID) shared.liquid = def.gpuPhysics();
                    shared.count++;
                }
            }
            if (!reconstruct(def) && def.renderer() == EmitterDefinition.Renderer.SPRITE) spriteBytes += spriteSize(count);
            else ribbonBytes += ribbonSize(def);
            if (size == states.length) {
                int next = states.length * 2;
                states = Arrays.copyOf(states, next);
                materials = Arrays.copyOf(materials, next);
                materialParameters = Arrays.copyOf(materialParameters, next);
                inputs = Arrays.copyOf(inputs, next);
                surfaces = Arrays.copyOf(surfaces, next);
                fields = Arrays.copyOf(fields, next);
                emittings = Arrays.copyOf(emittings, next);
                eventSources = Arrays.copyOf(eventSources, next);
                nodeBases = Arrays.copyOf(nodeBases, next);
                headers = Arrays.copyOf(headers, next);
                groupLeaders = Arrays.copyOf(groupLeaders, next);
                simulationLeaders = Arrays.copyOf(simulationLeaders, next);
                firstMedium = Arrays.copyOf(firstMedium, next);
                lastMedium = Arrays.copyOf(lastMedium, next);
                nextMedium = Arrays.copyOf(nextMedium, next);
            }
            groupLeaders[size] = simulationLeaders[size] = size;
            grouped |= def.gpuPhysics() != null && def.gpuPhysics().dynamics().interactionGroup() != 0;
            if (def.gpuPhysics() != null && def.gpuPhysics().onEvent() != null) {
                targets.add(size);
                if (def.gpuPhysics().onEvent().external()) subscribers.add(size);
                eventSources[size] = -1;
            }
            var physics = def.gpuPhysics();
            if (physics != null && physics.dynamics().vapor() != null) {
                vapors.add(size);
                vapors.add(-1);
            }
            if (snapshot.events() != null && snapshot.events().triggerMask() != 0 && physics != null
                    && physics.solver().code < 8) observed.add(size);
            if (!snapshot.eventPorts().outputs().isEmpty()) {
                var port = snapshot.eventPorts().outputs().get(def.name());
                if (port != null && publishers.put(port, size) != null) publishers.put(port, -1);
            }
            fields[size] = snapshot;
            surfaces[size] = surface;
            if (surface != null) {
                surfaceFloats += surfaceCost(surface);
                packed.put(surface.source(), Boolean.TRUE);
                if (surface.target() != null) packed.put(surface.target(), Boolean.TRUE);
            }
            states[size] = state;
            materials[size] = material;
            materialParameters[size] = paramsOverride;
            inputs[size] = input;
            emittings[size] = emitting;
            size++;
        }
    }

    private record PoolKey(
            MaterialDefinition material,
            @Nullable MaterialParametersOverride materialParameters,
            EffectMesh.Kind kind,
            int widthSegments,
            int sortOrder,
            boolean receivesDecals
    ) { }

    private static final class MaterialPool {
        final PoolKey key;
        final int poolOrder;
        final EffectMesh.Key meshKey;
        boolean prewarmed;
        long activeFrame = -1L;
        int framePoolIndex;
        int maxOutputInstances;
        int vertexBaseInstances;
        int emitterCount;
        double depthSum;

        MaterialPool(PoolKey key, int poolOrder) {
            this.key = key;
            this.poolOrder = poolOrder;
            this.meshKey = new EffectMesh.Key(key.material(), key.kind(), key.widthSegments(), key.sortOrder(), 0,
                    SpriteCoverage.DISABLED, false, null, null, false, false, key.receivesDecals(), poolOrder);
        }
    }

    private @Nullable ComputeRuntime runtime;
    private @Nullable ComputeKernel simKernel;
    private @Nullable ComputeKernel spriteKernel;
    private @Nullable ComputeKernel ribbonKernel;
    private final JsonPhysicsBatch physics = new JsonPhysicsBatch();
    private @Nullable ComputeKernel physicsKernel;
    private @Nullable ComputeKernel mediumKernel;
    private @Nullable LumenGpuBuffer mediumGrid;
    private final IntArrayList mediumWork = new IntArrayList();
    private boolean mediumFailed, volumeFailed;
    private @Nullable ComputeKernel volumeKernel;
    private @Nullable LumenGpuBuffer volumeHistory;
    // The renderer may skip JSON submission entirely on idle frames. Pool ages use
    // the global budget clock, not the local dispatch/temporal history counter.
    private long budgetFrame, volumeLastUsed, physicsLastUsed, mediumLastUsed, lastSubmission;
    private long spriteLastUsed, ribbonLastUsed;
    private int volumeEpoch;
    private final JsonVolumeBounds volumeBounds = new JsonVolumeBounds();
    private final int[] volumeSources = new int[4];
    private @Nullable ComputeKernel eventKernel;
    private @Nullable LumenGpuBuffer eventBuffer;
    private final IntArrayList eventRoutes = new IntArrayList();
    private boolean eventFailed;
    private @Nullable JsonSignalReadback readback;
    private boolean readbackFailed;
    private long readbackLastUsed;
    private @Nullable LumenGpuBuffer physicsParams, physicsTiles, physicsNodes;
    private boolean regionWarning, physicsFailed;
    private boolean initAttempted;
    private boolean initFailed;

    private final JsonGpuEffectCatalog catalog = new JsonGpuEffectCatalog();
    private long catalogGeneration = 1L;
    private long poolGeneration = 1L;

    // Persistent GPU particle pool & best-fit coalescing allocator + dense live list
    private final ArrayList<JsonGpuEmitterState> liveStates = new ArrayList<>(256);
    private final JsonParticleArena arena = new JsonParticleArena();
    private int allocatedParticleCapacity;
    private @Nullable LumenGpuBuffer particlesBuffer;

    // Floating world origin (Large World Coordinates)
    private boolean originInitialized;
    private double originX, originY, originZ;
    private long frameIndex;

    // Unified per-frame reusable CPU staging & GPU mega-buffers (3 dispatches total!)
    private float[] emittersCpu = new float[EMITTER_INSTANCE_FLOATS * 64];
    private final IntArrayList simTilesCpu = new IntArrayList(512);
    private final IntArrayList spriteTilesCpu = new IntArrayList(512);
    private final IntArrayList ribbonWorkCpu = new IntArrayList(512);
    private int[] poolMetaCpu = new int[64 * 4];
    private int[] drawCmdsCpu = new int[64 * 4];

    private @Nullable LumenGpuBuffer emittersBuffer;
    private @Nullable LumenGpuBuffer simTilesBuffer;
    private @Nullable LumenGpuBuffer spriteTilesBuffer;
    private @Nullable LumenGpuBuffer ribbonWorkBuffer;
    private @Nullable LumenGpuBuffer poolMetaBuffer;
    private @Nullable LumenGpuBuffer drawCmdsBuffer;
    private @Nullable LumenGpuBuffer spriteVerticesBuffer;
    private @Nullable LumenGpuBuffer ribbonVerticesBuffer;
    private @Nullable ByteBuffer uploadScratch;
    private final float[] frustumPlanes = new float[24];
    private final Matrix4f scratchViewProj = new Matrix4f();

    private final Map<PoolKey, MaterialPool> pools = new LinkedHashMap<>();
    private final ArrayList<MaterialPool> activePools = new ArrayList<>(64);
    private int nextPoolOrder;
    private final List<JsonGpuDrawBatch> frameBatches = new ArrayList<>(64);

    public boolean isAvailable() {
        if (!JsonGpuEligibility.isEnabled() || initFailed) return false;
        var device = LumenGpu.tryGetDevice();
        return device != null && ComputeRuntime.supportsStorageBufferKernels(device);
    }

    public boolean isInitialized() {
        return runtime != null && simKernel != null && spriteKernel != null && ribbonKernel != null;
    }

    /**
     * Eagerly initializes the GPU compute runtime, compiles/loads cached compute shaders, and allocates
     * the initial persistent particle buffer so the first gameplay effect never freezes on shader compilation.
     * Safe to invoke repeatedly; returns {@code true} if the GPU JSON engine is ready.
     */
    public boolean prewarm() {
        if (!JsonGpuEligibility.isEnabled() || initFailed) return false;
        if (!LumenGpu.isInstalled() || !LumenGpu.isOnRenderThread()) return false;
        var device = LumenGpu.tryGetDevice();
        if (device == null || !ComputeRuntime.supportsStorageBufferKernels(device)) return false;
        if (!ensureInitialized()) return false;
        if (particlesBuffer == null) {
            int initialCap = 4096;
            long bytes = (long) initialCap * PARTICLE_STATE_BYTES;
            particlesBuffer = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                    Category.PARTICLE_BUFFER,
                    ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST),
                    bytes,
                    allocBytes -> device.createBuffer(
                            () -> "LumenFX JSON GPU ParticleState",
                            ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST),
                            allocBytes));
            allocatedParticleCapacity = (int) (particlesBuffer.size() / PARTICLE_STATE_BYTES);
        }
        scratch(65536);
        return true;
    }

    /**
     * Pre-populates {@link MaterialPool} entries, bakes GPU catalog LUTs/definitions, and pre-allocates
     * staging/mega-buffers for eligible non-Niagara JSON effects so first-cast playback avoids lazy
     * pool construction and buffer allocations.
     */
    public int prewarmEffects(Collection<EffectDefinition> definitions) {
        if (definitions == null || definitions.isEmpty()) return 0;
        if (!prewarm()) return 0;
        int warmedEmitters = 0;
        boolean hasSprite = false;
        boolean hasRibbon = false;
        for (EffectDefinition effect : definitions) {
            if (effect == null || effect.niagara() != null) continue;
            for (EmitterDefinition emitter : effect.emitters()) {
                MaterialDefinition material = effect.materials().get(emitter.material());
                if (!JsonGpuEligibility.supportsEmitter(effect, emitter, material)) continue;
                if (emitter.gpuPhysics() != null
                        && (GpuPhysicsBudget.current().slots(emitter.gpuPhysics().solver()) == 0 || !ensurePhysics())) continue;
                if (emitter.gpuPhysics() != null && emitter.gpuPhysics().onEvent() != null && !ensureEvents()) continue;
                if (reconstruct(emitter) && !ensureMedium(emitter.gpuPhysics())) continue;
                catalog.register(emitter);
                EffectMesh.Kind kind = reconstruct(emitter) || emitter.renderer() == EmitterDefinition.Renderer.RIBBON
                        ? EffectMesh.Kind.RIBBON : EffectMesh.Kind.SPRITE;
                if (kind == EffectMesh.Kind.RIBBON) hasRibbon = true;
                else hasSprite = true;
                int widthSegs = emitter.renderer() == EmitterDefinition.Renderer.RIBBON ? emitter.widthSegments() : 1;
                PoolKey poolKey = new PoolKey(material, null, kind, widthSegs, emitter.sortOrder(), false);
                MaterialPool pool = pools.computeIfAbsent(poolKey, k -> new MaterialPool(k, nextPoolOrder++));
                pool.prewarmed = true;
                warmedEmitters++;
            }
        }
        if (warmedEmitters > 0) {
            var encoder = LumenGpu.getDevice().createCommandEncoder();
            catalog.syncGpu(encoder);
            int scratchUsage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST);
            int indirectUsage = ComputeUsage.storageBuffer(
                    LumenGpuBuffer.USAGE_INDIRECT_PARAMETERS | LumenGpuBuffer.USAGE_COPY_DST);
            emittersBuffer = ensureComputeScratchBuffer(emittersBuffer, "LumenFX JSON GPU Emitters", scratchUsage, 65536L);
            simTilesBuffer = ensureComputeScratchBuffer(simTilesBuffer, "LumenFX JSON GPU SimTiles", scratchUsage, 4096L);
            poolMetaBuffer = ensureComputeScratchBuffer(poolMetaBuffer, "LumenFX JSON GPU PoolMeta", scratchUsage, 4096L);
            drawCmdsBuffer = ensureComputeScratchBuffer(drawCmdsBuffer, "LumenFX JSON GPU DrawCmds", indirectUsage, 4096L);
            if (hasSprite) {
                spriteTilesBuffer = ensureComputeScratchBuffer(spriteTilesBuffer, "LumenFX JSON GPU SpriteTiles", scratchUsage, 4096L);
                spriteVerticesBuffer = ensureVertexMegaBuffer(spriteVerticesBuffer, "LumenFX JSON GPU SpriteVerts", 65536L);
            }
            if (hasRibbon) {
                ribbonWorkBuffer = ensureComputeScratchBuffer(ribbonWorkBuffer, "LumenFX JSON GPU RibbonWork", scratchUsage, 4096L);
                ribbonVerticesBuffer = ensureVertexMegaBuffer(ribbonVerticesBuffer, "LumenFX JSON GPU RibbonVerts", 65536L);
            }
        }
        return warmedEmitters;
    }

    private LumenGpuBuffer ensureComputeScratchBuffer(@Nullable LumenGpuBuffer current, String label, int usage, long minBytes) {
        if (current != null && current.size() >= minBytes) return current;
        long alloc = current == null ? minBytes : Math.max(minBytes, current.size() * 2L);
        if (current != null) {
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(current, Category.COMPUTE_SCRATCH, usage, budgetFrame);
        }
        return LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                Category.COMPUTE_SCRATCH, usage, alloc,
                allocBytes -> LumenGpu.getDevice().createBuffer(() -> label, usage, allocBytes));
    }

    public boolean hasLiveEmitters() {
        return !liveStates.isEmpty();
    }

    private boolean ensureInitialized() {
        if (runtime != null) return true;
        if (initAttempted) return false;
        initAttempted = true;
        try {
            if (!ComputeRuntime.supportsStorageBufferKernels(LumenGpu.getDevice())) {
                initFailed = true;
                return false;
            }
            var shaders = JsonGpuShaders.compileAll();
            runtime = ComputeRuntime.create(LumenGpu.getDevice());
            simKernel = runtime.createKernel(shaders.simStep());
            spriteKernel = runtime.createKernel(shaders.emitSprites());
            ribbonKernel = runtime.createKernel(shaders.emitRibbons());
            LOGGER.info("LumenFX GPU-driven JSON particle engine initialized (OpenGL/Vulkan Compute)");
            return true;
        } catch (Throwable error) {
            LOGGER.warn("LumenFX GPU-driven JSON particle engine unavailable; falling back to CPU path", error);
            initFailed = true;
            closeRuntime();
            return false;
        }
    }

    private enum Stage {
        PHYSICS, EVENTS, MEDIUM, VOLUME;

        ShaderProgram compile() {
            return switch (this) {
                case PHYSICS -> JsonPhysicsShader.compile();
                case EVENTS -> JsonEventShader.compile();
                case MEDIUM -> JsonMediumShader.compile();
                case VOLUME -> JsonMediumShader.compile(true);
            };
        }
    }

    private @Nullable ComputeKernel kernel(Stage stage) {
        return switch (stage) {
            case PHYSICS -> physicsKernel;
            case EVENTS -> eventKernel;
            case MEDIUM -> mediumKernel;
            case VOLUME -> volumeKernel;
        };
    }

    /** Compile only requested stages on reload workers. GL handles never leave the render thread. */
    public CompletableFuture<Void> prewarmReloadKernels(Collection<EffectDefinition> definitions,
                                                         Executor render, Executor background) {
        LumenGpu.assertOnRenderThread();
        ComputeRuntime owner = runtime;
        if (owner == null || !LumenGpu.getDevice().isOpenGl()) return CompletableFuture.completedFuture(null);
        var requested = EnumSet.noneOf(Stage.class);
        var budget = GpuPhysicsBudget.current();
        for (var effect : definitions) {
            if (effect.niagara() != null) continue;
            for (var emitter : effect.emitters()) {
                var p = emitter.gpuPhysics();
                if (p == null || budget.slots(p.solver()) == 0
                        || !JsonGpuEligibility.supportsEmitter(effect, emitter, effect.materials().get(emitter.material()))) continue;
                requested.add(Stage.PHYSICS);
                if (p.onEvent() != null) requested.add(Stage.EVENTS);
                if (reconstruct(emitter)) requested.add(integrated(p) ? Stage.VOLUME : Stage.MEDIUM);
            }
        }
        requested.removeIf(stage -> kernel(stage) != null);
        if (requested.isEmpty()) return CompletableFuture.completedFuture(null);
        var stages = List.copyOf(requested);
        var jobs = stages.stream().map(stage -> CompletableFuture.supplyAsync(stage::compile, background)).toList();
        return CompletableFuture.allOf(jobs.toArray(CompletableFuture<?>[]::new)).thenComposeAsync(ignored -> {
            if (runtime != owner) return CompletableFuture.<Void>completedFuture(null);
            var programs = jobs.stream().map(CompletableFuture::join).toList();
            return GlKernelPrewarm.run(programs, render, ready -> {
                // A stale generation or a first use during loading must never replace a live kernel.
                if (runtime != owner) return;
                for (int i = 0; i < stages.size(); i++) {
                    Stage stage = stages.get(i);
                    if (kernel(stage) != null) continue;
                    var compiled = ready.take(programs.get(i));
                    switch (stage) {
                        case PHYSICS -> physicsKernel = compiled;
                        case EVENTS -> eventKernel = compiled;
                        case MEDIUM -> mediumKernel = compiled;
                        case VOLUME -> volumeKernel = compiled;
                    }
                }
            });
        }, render).exceptionally(failure -> {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            if (cause instanceof Error error && !(cause instanceof LinkageError)) throw error;
            // Preserve per-stage diagnostics and the existing fallback policy on unsupported drivers.
            LOGGER.warn("Could not prewarm JSON stages {} during reload, retrying at first use", stages, cause);
            return null;
        });
    }

    private static boolean integrated(GpuPhysics p) {
        return p.solver().code >= 9 && (p.dynamics().advancedVolume() || p.dynamics().interactionGroup() != 0);
    }

    private boolean ensureMedium(GpuPhysics p) {
        if (integrated(p)) {
            if (volumeKernel != null) return true;
            if (volumeFailed || !ensureInitialized()) return false;
            try {
                volumeKernel = runtime.createKernel(JsonMediumShader.compile(true));
                return true;
            } catch (RuntimeException | LinkageError failure) {
                volumeFailed = true;
                LOGGER.error("GPU volume integration kernel unavailable", failure);
                return false;
            }
        }
        if (mediumKernel != null) return true;
        if (mediumFailed || !ensureInitialized()) return false;
        try {
            mediumKernel = runtime.createKernel(JsonMediumShader.compile());
            return true;
        } catch (RuntimeException | LinkageError failure) {
            mediumFailed = true;
            LOGGER.error("GPU medium kernel unavailable. Particle-only emitters remain enabled.", failure);
            return false;
        }
    }

    private boolean ensureEvents() {
        if (eventKernel != null) return true;
        if (eventFailed || !ensureInitialized()) return false;
        try {
            eventKernel = runtime.createKernel(JsonEventShader.compile());
            return true;
        } catch (RuntimeException | LinkageError failure) {
            eventFailed = true;
            LOGGER.error("JSON GPU event kernel unavailable. Unlinked effects remain enabled.", failure);
            return false;
        }
    }

    private boolean ensurePhysics() {
        if (physicsKernel != null) return true;
        if (physicsFailed || !ensureInitialized()) return false;
        try {
            physicsKernel = runtime.createKernel(JsonPhysicsShader.compile());
            return true;
        } catch (RuntimeException | LinkageError failure) {
            physicsFailed = true;
            LOGGER.error("JSON physics kernel unavailable. Other GPU effects remain enabled.", failure);
            return false;
        }
    }

    private record TraceWriter(GpuPhysicsTrace.Capture capture, Consumer<GpuPhysicsTrace.Sample> write) {}
    private static final AtomicReference<TraceWriter> TRACE = new AtomicReference<>();
    private int dispatches;
    private long workgroups, stagingBytes;

    public static void startCapture(GpuPhysicsTrace.Capture capture, Consumer<GpuPhysicsTrace.Sample> write) {
        TRACE.set(new TraceWriter(capture, write));
    }

    public static void stopCapture(GpuPhysicsTrace.Capture capture) {
        TraceWriter current = TRACE.get();
        if (current != null && current.capture == capture) TRACE.compareAndSet(current, null);
    }

    private static long bytes(@Nullable LumenGpuBuffer buffer) {
        return buffer == null ? 0L : buffer.size();
    }

    private long bufferBytes() {
        return bytes(mediumGrid) + bytes(volumeHistory) + bytes(particlesBuffer) + bytes(emittersBuffer) + bytes(simTilesBuffer) + bytes(spriteTilesBuffer)
                + bytes(ribbonWorkBuffer) + bytes(poolMetaBuffer) + bytes(drawCmdsBuffer) + bytes(spriteVerticesBuffer)
                + bytes(ribbonVerticesBuffer) + bytes(eventBuffer) + bytes(physicsParams) + bytes(physicsNodes)
                + bytes(physicsTiles) + (readback == null ? 0 : readback.bytes());
    }

    // Prewarm uses stepAndEmit directly so the trace only contains real submissions.
    public List<JsonGpuDrawBatch> renderFrame(LumenCommandEncoder encoder, SubmissionList list,
                                              double now, float dt, boolean paused, Vec3 camera,
                                              @Nullable Matrix4fc viewProj) {
        TraceWriter writer = TRACE.get();
        if (writer == null) return stepAndEmit(encoder, list, now, dt, paused, camera, viewProj);
        long start = System.nanoTime();
        dispatches = 0;
        stagingBytes = workgroups = 0;
        physics.measure = true;
        try {
            var result = stepAndEmit(encoder, list, now, dt, paused, camera, viewProj);
            var tracker = LumenGpuMemoryTracker.INSTANCE;
            writer.write.accept(new GpuPhysicsTrace.Sample(writer.capture.latest() + 1, start,
                    System.nanoTime() - start, physics.scanNanos, list.size, list.rejected, list.firstRejection,
                    list.slots, list.solverSlots, physics.nodes, dispatches, workgroups, result.size(),
                    physics.scans, physics.reuses, physics.boxes, physics.truncated,
                    stagingBytes, bufferBytes(), tracker.liveBytes(), tracker.peakBytes(),
                    LumenGlobalFxBudget.INSTANCE.physicsBirthScale()));
            return result;
        } finally {
            physics.measure = false;
        }
    }

    public List<JsonGpuDrawBatch> stepAndEmit(
            LumenCommandEncoder encoder,
            SubmissionList submissions,
            double now,
            float delta,
            boolean paused,
            Vec3 camera,
            @Nullable Matrix4fc viewProj
    ) {
        LumenGpu.assertOnRenderThread();
        frameBatches.clear();
        mediumWork.clear();
        eventRoutes.clear();
        physics.clear();
        if (submissions.isEmpty() || !ensureInitialized()) {
            reclaimStaleStates(++frameIndex, 0);
            return List.of();
        }
        try (var commands = new BufferSequence(spriteKernel)) {
            return simulateAndEmit(encoder, submissions, now, delta, paused, camera, viewProj, commands);
        }
    }

    private List<JsonGpuDrawBatch> simulateAndEmit(LumenCommandEncoder encoder, SubmissionList submissions,
                                                   double now, float delta, boolean paused, Vec3 camera,
                                                   @Nullable Matrix4fc viewProj, BufferSequence commands) {
        boolean advance = !paused && delta > 0;
        long currentFrame = ++frameIndex;
        lastSubmission = budgetFrame;

        // Maintain floating world origin for sub-millimeter precision at any Minecraft coordinate
        double originShiftX = 0.0, originShiftY = 0.0, originShiftZ = 0.0;
        if (!originInitialized) {
            originX = Math.floor(camera.x);
            originY = Math.floor(camera.y);
            originZ = Math.floor(camera.z);
            originInitialized = true;
        } else {
            double dx = camera.x - originX, dy = camera.y - originY, dz = camera.z - originZ;
            if (dx * dx + dy * dy + dz * dz > ORIGIN_RECENTER_DISTANCE * ORIGIN_RECENTER_DISTANCE) {
                double nextX = Math.floor(camera.x);
                double nextY = Math.floor(camera.y);
                double nextZ = Math.floor(camera.z);
                originShiftX = nextX - originX;
                originShiftY = nextY - originY;
                originShiftZ = nextZ - originZ;
                originX = nextX;
                originY = nextY;
                originZ = nextZ;
            }
        }

        extractFrustumPlanes(viewProj, frustumPlanes);

        activePools.clear();
        simTilesCpu.clear();
        spriteTilesCpu.clear();
        ribbonWorkCpu.clear();

        int activeCount = submissions.size;
        // Reclaim before allocation under pressure. Relocate GPU-to-GPU only if fragmentation
        // would otherwise push a live set beyond the portable 128 MiB storage binding limit.
        if (arena.size() > (1 << 20)) {
            for (int i = 0; i < activeCount; ++i) submissions.states[i].markSubmitted(currentFrame);
            reclaimStaleStates(currentFrame, 0);
            if (arena.size() > (1 << 20)) compact(encoder, submissions.slots);
        }
        ensureEmittersCpuCapacity(activeCount * EMITTER_INSTANCE_FLOATS);
        Arrays.fill(submissions.firstMedium, 0, activeCount, -1);
        JsonGpuEmitterState[] subStates = submissions.states;
        MaterialDefinition[] subMaterials = submissions.materials;
        MaterialParametersOverride[] subMatParams = submissions.materialParameters;
        EffectHandle.Input[] subInputs = submissions.inputs;
        boolean[] subEmittings = submissions.emittings;
        int totalGpuActiveSlots = 0;

        for (int emIdx = 0; emIdx < activeCount; emIdx++) {
            JsonGpuEmitterState state = subStates[emIdx];
            MaterialDefinition material = subMaterials[emIdx];
            MaterialParametersOverride matParams = subMatParams[emIdx];
            EffectHandle.Input input = subInputs[emIdx];
            boolean emitting = subEmittings[emIdx];
            EmitterDefinition def = state.definition();
            int maxP = def.maximumParticles();

            if (state.slotBase() < 0 || state.catalogGeneration() != catalogGeneration) {
                int defIdx = catalog.register(def);
                int base = arena.allocate(maxP);
                state.assignSlot(base, defIdx, catalogGeneration);
                liveStates.add(state);
            }
            int slotBase = state.slotBase();

            Pose pose = input.pose();
            // A zero step cannot initialize constraints or deliver birth events.
            // Keep pending emissions on the clock until the next advancing step.
            state.stepEmissionInPlace(now, pose, emitting, paused || (!advance && def.gpuPhysics() != null), currentFrame);
            boolean resetGpu = state.consumeGpuReset();
            if (def.gpuPhysics() != null && advance) {
                submissions.nodeBases[emIdx] = physics.nodes;
                submissions.headers[emIdx] = state.spawnCursor() > 0 ? physics.params.size() / 4 : -1;
                physics.add(def, emIdx, Math.min(state.spawnCursor(), maxP), pose.position(),
                        originX, originY, originZ, submissions.surfaces[emIdx], submissions.fields[emIdx], submissions.simulationLeaders[emIdx]);
            } else if (!paused && submissions.surfaces[emIdx] != null) {
                physics.bindOnly(emIdx, Math.min(state.spawnCursor(), maxP), def.localSpace(), submissions.surfaces[emIdx]);
            }

            // Build 64-slot simulation workgroup tiles only for active slots
            int simSlots = resetGpu ? maxP : Math.min(state.spawnCursor(), maxP);
            totalGpuActiveSlots += simSlots;
            for (int t = 0; t < simSlots; t += JsonGpuShaders.SIM_WORKGROUP) {
                simTilesCpu.add(emIdx);
                simTilesCpu.add(t);
            }

            // Write EmitterInstanceGpu (32 floats)
            int o = emIdx * EMITTER_INSTANCE_FLOATS;
            float[] e = emittersCpu;
            Vec3 prevPos = state.stepPrevPose.position();
            Vec3 curPos = pose.position();
            e[o + 0] = (float) (prevPos.x - originX);
            e[o + 1] = (float) (prevPos.y - originY);
            e[o + 2] = (float) (prevPos.z - originZ);
            e[o + 3] = pose.scaleX();
            e[o + 4] = (float) (curPos.x - originX);
            e[o + 5] = (float) (curPos.y - originY);
            e[o + 6] = (float) (curPos.z - originZ);
            e[o + 7] = pose.scaleY();
            e[o + 8] = (float) pose.x();
            e[o + 9] = (float) pose.y();
            e[o + 10] = (float) pose.z();
            e[o + 11] = (float) pose.w();
            e[o + 12] = input.red();
            e[o + 13] = input.green();
            e[o + 14] = input.blue();
            e[o + 15] = input.alpha();
            e[o + 16] = (float) state.stepNormAge;
            e[o + 17] = (float) state.stepPrevTime;
            e[o + 18] = (float) now;
            e[o + 19] = pose.scaleZ();
            e[o + 20] = Float.intBitsToFloat(slotBase);
            e[o + 21] = Float.intBitsToFloat(maxP);
            e[o + 22] = Float.intBitsToFloat(state.defIndex());
            e[o + 23] = Float.intBitsToFloat(state.stepSpawnStartCursor);
            int emFlags = (state.stepEmitting ? 1 : 0) | (resetGpu ? 2 : 0) | (paused ? 4 : 0);
            if (def.gpuPhysics() != null) {
                var options = def.gpuPhysics().dynamics();
                if (options.tearRatio() > 0) emFlags |= 8;
                if (options.orientGrid()) emFlags |= 32;
                if (options.externalFeed()) emFlags |= 64;
                if (options.shadowSteps() > 0 && integrated(def.gpuPhysics())) emFlags |= 128;
                emFlags |= options.openFaces() << 8;
                if (!options.phases().isEmpty()) emFlags |= 16;
            }
            e[o + 24] = Float.intBitsToFloat(state.stepSpawnCount);
            e[o + 25] = Float.intBitsToFloat(state.stepRibbonGen);
            e[o + 26] = Float.intBitsToFloat(state.seedHash());
            e[o + 27] = Float.intBitsToFloat(emFlags);

            computeVectorFieldOriginOffset(def, pose, state.seedHash(), now, originX, originY, originZ, e, o + 28);
            e[o + 31] = (float) state.stepElapsedAge;

            // O(1) cached material pool lookup
            boolean receivesDecals = input.receivesDecals();
            MaterialPool pool;
            if (state.cachedPool != null && state.cachedPoolGeneration == poolGeneration
                    && state.cachedPoolMaterial == material
                    && Objects.equals(state.cachedPoolMaterialParameters, matParams)
                    && state.cachedPoolReceivesDecals == receivesDecals) {
                pool = (MaterialPool) state.cachedPool;
            } else {
                EffectMesh.Kind kind = reconstruct(def) || def.renderer() == EmitterDefinition.Renderer.RIBBON
                        ? EffectMesh.Kind.RIBBON : EffectMesh.Kind.SPRITE;
                int widthSegs = def.renderer() == EmitterDefinition.Renderer.RIBBON ? def.widthSegments() : 1;
                PoolKey poolKey = new PoolKey(material, matParams, kind, widthSegs, def.sortOrder(), receivesDecals);
                pool = pools.computeIfAbsent(poolKey, k -> new MaterialPool(k, nextPoolOrder++));
                state.cachedPool = pool;
                state.cachedPoolGeneration = poolGeneration;
                state.cachedPoolMaterial = material;
                state.cachedPoolMaterialParameters = matParams;
                state.cachedPoolReceivesDecals = receivesDecals;
            }
            if (pool.activeFrame != currentFrame) {
                pool.activeFrame = currentFrame;
                pool.framePoolIndex = activePools.size();
                pool.maxOutputInstances = 0;
                pool.emitterCount = 0;
                pool.depthSum = 0.0;
                activePools.add(pool);
            }
            pool.emitterCount++;
            double dcx = curPos.x - camera.x, dcy = curPos.y - camera.y, dcz = curPos.z - camera.z;
            pool.depthSum += dcx * dcx + dcy * dcy + dcz * dcz;

            int poolIdx = pool.framePoolIndex;
            if (pool.key.kind() == EffectMesh.Kind.SPRITE) {
                int liveCand = Math.min(state.spawnCursor(), maxP);
                int packedPool = poolIdx << 14;
                for (int t = 0; t < liveCand; t += JsonGpuShaders.SPRITE_WORKGROUP) {
                    spriteTilesCpu.add(emIdx);
                    spriteTilesCpu.add(packedPool | (t / JsonGpuShaders.SPRITE_WORKGROUP));
                }
                pool.maxOutputInstances += liveCand;
            } else if (reconstruct(def)) {
                if (state.spawnCursor() != 0) {
                    int group = submissions.groupLeaders[emIdx];
                    if (submissions.firstMedium[group] == -1) {
                        submissions.firstMedium[group] = emIdx;
                        mediumWork.add(emIdx);
                        mediumWork.add(poolIdx);
                    } else {
                        submissions.nextMedium[submissions.lastMedium[group]] = emIdx;
                    }
                    submissions.lastMedium[group] = emIdx;
                    submissions.nextMedium[emIdx] = -1;
                    pool.maxOutputInstances += quads(def);
                }
            } else {
                ribbonWorkCpu.add(emIdx);
                ribbonWorkCpu.add(poolIdx);
                pool.maxOutputInstances += maxP * def.subdivisions();
            }
        }

        if (totalGpuActiveSlots > 0) {
            LumenGlobalFxBudget.INSTANCE.recordActiveParticles(
                    LumenGlobalFxBudget.EngineKind.GPU_JSON,
                    totalGpuActiveSlots);
        }

        // O(1) instant skip on steady-state frames when no emitter retired
        reclaimStaleStates(currentFrame, activeCount);

        // Periodic lazy sweep of idle pool metadata (once every 120 frames, only if idle pools exist)
        if ((currentFrame & 127L) == 0L && pools.size() > activePools.size()) {
            var poolIt = pools.values().iterator();
            boolean removed = false;
            while (poolIt.hasNext()) {
                MaterialPool pool = poolIt.next();
                if (!pool.prewarmed && pool.activeFrame < currentFrame - 120L) {
                    poolIt.remove();
                    removed = true;
                }
            }
            if (removed) poolGeneration++;
        }

        int simTileInts = simTilesCpu.size();
        int poolCount = activePools.size();
        if (simTileInts == 0 || poolCount == 0) return List.of();
        int simTileCount = simTileInts / 2;

        // Lay out all active sprite/ribbon pools into 2 unified mega-buffers + 1 unified DrawCmd buffer
        ensurePoolMetaCapacity(poolCount * 4);
        int totalSpriteInstances = 0;
        int totalRibbonInstances = 0;
        for (int p = 0; p < poolCount; p++) {
            MaterialPool pool = activePools.get(p);
            int maxInst = pool.maxOutputInstances;
            int vertsPerInst;
            if (pool.key.kind() == EffectMesh.Kind.SPRITE) {
                pool.vertexBaseInstances = totalSpriteInstances;
                totalSpriteInstances += maxInst;
                vertsPerInst = 6;
            } else {
                // Round base to multiple of 4 instances (4 * 236 = 944 B, 16-byte aligned)
                pool.vertexBaseInstances = totalRibbonInstances;
                totalRibbonInstances += (maxInst + 3) & ~3;
                vertsPerInst = pool.key.widthSegments() * 6;
            }
            int mo = p * 4;
            poolMetaCpu[mo + 0] = pool.vertexBaseInstances;
            poolMetaCpu[mo + 1] = maxInst;
            poolMetaCpu[mo + 2] = mo; // drawCmdBaseUints
            poolMetaCpu[mo + 3] = 0;

            drawCmdsCpu[mo + 0] = vertsPerInst;
            drawCmdsCpu[mo + 1] = 0;
            drawCmdsCpu[mo + 2] = 0;
            drawCmdsCpu[mo + 3] = 0;
        }

        // Sync GPU buffers (at most 6 writeToBuffer calls total for the ENTIRE frame!)
        catalog.syncGpu(encoder);
        ensureParticlesBuffer(encoder, arena.size());
        emittersBuffer = uploadFloats(encoder, emittersBuffer, "LumenFX JSON GPU Emitters",
                emittersCpu, activeCount * EMITTER_INSTANCE_FLOATS);
        simTilesBuffer = uploadInts(encoder, simTilesBuffer, "LumenFX JSON GPU SimTiles",
                simTilesCpu.elements(), simTileInts);
        poolMetaBuffer = uploadInts(encoder, poolMetaBuffer, "LumenFX JSON GPU PoolMeta",
                poolMetaCpu, poolCount * 4);
        drawCmdsBuffer = uploadIndirectInts(encoder, drawCmdsBuffer, "LumenFX JSON GPU DrawCmds",
                drawCmdsCpu, poolCount * 4);

        int uboAlign = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        float camRelX = (float) (camera.x - originX);
        float camRelY = (float) (camera.y - originY);
        float camRelZ = (float) (camera.z - originZ);

        var defsSlice = catalog.defsBuffer().slice();
        var emittersSlice = emittersBuffer.slice(0, (long) activeCount * EMITTER_INSTANCE_FLOATS * Float.BYTES);
        var particlesSlice = particlesBuffer.slice(0, (long) arena.size() * PARTICLE_STATE_BYTES);
        var lutSlice = catalog.lutBuffer().slice();
        var poolMetaSlice = poolMetaBuffer.slice(0, (long) poolCount * 4L * Integer.BYTES);
        var drawCmdsSlice = drawCmdsBuffer.slice(0, (long) poolCount * 16L);

        // Dispatch 1/3: Unified tile-based simulation step across all active particle slots
        var simUbo = writeFrameUniforms(encoder, uboAlign, camRelX, camRelY, camRelZ, (float) now,
                (float) originShiftX, (float) originShiftY, (float) originShiftZ, Math.max(0f, delta),
                activeCount, simTileCount, 0, 0);
        ComputeBindings simBindings = ComputeBindings.builder()
                .uniform("FrameUniforms", simUbo)
                .storage("DefsBuffer", defsSlice, ComputeAccess.READ_ONLY)
                .storage("EmittersBuffer", emittersSlice, ComputeAccess.READ_ONLY)
                .storage("ParticlesBuffer", particlesSlice, ComputeAccess.READ_WRITE)
                .storage("CurveLutBuffer", lutSlice, ComputeAccess.READ_ONLY)
                .storage("VfBuffer", catalog.vfBuffer().slice(), ComputeAccess.READ_ONLY)
                .storage("SimTilesBuffer", simTilesBuffer.slice(0, (long) simTileInts * Integer.BYTES), ComputeAccess.READ_ONLY)
                .build();
        boolean solve = physics.nodes > 0;
        if (solve) {
            if (physicsKernel == null) physicsKernel = runtime.createKernel(JsonPhysicsShader.compile());
            if (physics.truncated && !regionWarning) {
                regionWarning = true;
                LOGGER.warn("JSON GPU collision snapshot reached its block or entity box limit. Reduce world_radius in dense geometry.");
            }
            physicsLastUsed = budgetFrame;
            if (advance) {
                for (int i = 0; i < mediumWork.size(); i += 2) {
                    int leader = mediumWork.getInt(i);
                    var p = submissions.states[leader].definition().gpuPhysics();
                    if (!integrated(p) || p.dynamics().shadowSteps() == 0) continue;
                    var lamps = submissions.fields[leader].lights();
                    if (lamps.isEmpty()) lamps = p.dynamics().lights();
                    for (int member = leader; member >= 0; member = submissions.nextMedium[member]) {
                        int header = submissions.headers[member];
                        if (header >= 0) physics.volumeLights(header, lamps, DEFAULT_SUN,
                                submissions.inputs[leader].pose().position(), originX, originY, originZ);
                    }
                }
                for (int i = 0; i < submissions.vapors.size(); i += 2) {
                    int src = submissions.vapors.getInt(i), dst = submissions.vapors.getInt(i + 1);
                    if (dst < 0 || submissions.headers[src] < 0 || submissions.headers[dst] < 0) continue;
                    physics.connectVapor(submissions.headers[src], submissions.nodeBases[src], src, submissions.headers[dst],
                            submissions.nodeBases[dst], dst, submissions.states[src].definition().gpuPhysics().dynamics().vapor());
                }
            }
            physics.finishDomains();
            physicsParams = uploadFloats(encoder, physicsParams, "JSON physics parameters",
                    physics.params.elements(), physics.params.size());
            physics.applyPoses(physicsParams);
            dispatches += physics.colliderDispatches;
            workgroups += physics.colliderWorkgroups;
            physicsTiles = uploadInts(encoder, physicsTiles, "JSON physics tiles",
                    physics.tiles.elements(), physics.tiles.size());
            physicsNodes = ensureComputeScratchBuffer(physicsNodes, "JSON physics work",
                    ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), (long) physics.nodes * JsonPhysicsShader.NODE_BYTES);
            if (advance) physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 0, 0,
                    (float) originShiftX, (float) originShiftY, (float) originShiftZ);
        }
        commands.dispatch(simKernel, simBindings, simTileCount * JsonGpuShaders.SIM_WORKGROUP);
        dispatches++;
        workgroups += simTileCount;
        if (solve && !advance) {
            // Rebind only. Replaying contacts, events or a synthetic dt here
            // would add energy and duplicate children on repeated render frames.
            physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, 0, 4, 0, 0, 0, 0);
        } else if (solve) {
            for (int iteration = 0; iteration < physics.iterations; iteration++) {
                for (int pass = 1; pass <= 4; pass++) {
                    if ((pass == 2 && !physics.hashes) || (pass == 3 && !physics.prepare)) continue;
                    physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, pass, iteration, 0, 0, 0);
                }
            }
            if (physics.vapor) {
                physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 9, 0, 0, 0, 0);
                // Read the old gas first. New deposits are never available to the same tick.
                if (physics.condense) physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 11, 0, 0, 0, 0);
                physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 10, 0, 0, 0, 0);
            }
            if (physics.pressurePairs > 0) {
                // Divergence, two out-of-place pressure relaxations per quality step, projection.
                physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 5, 0, 0, 0, 0);
                for (int i = 0; i < physics.pressurePairs; i++) {
                    physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 6, i, 0, 0, 0);
                    physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 7, i, 0, 0, 0);
                }
                physicsPass(commands, encoder, uboAlign, particlesSlice, emittersSlice, delta, 8, 0, 0, 0, 0);
            }
            if (!submissions.observed.isEmpty()) {
                recordEvents(encoder, submissions, particlesSlice, emittersSlice, false);
            }
            if (!submissions.targets.isEmpty() && ensureEvents()) {
                submissions.eventRoutes(eventRoutes, runtime.storageBufferAlignment());
                if (!eventRoutes.isEmpty()) {
                    eventBuffer = uploadInts(encoder, eventBuffer, "JSON event routes", eventRoutes.elements(), eventRoutes.size());
                    for (int pass = 0; pass < submissions.eventPasses; pass++) {
                        long offset = 4L * submissions.eventOffset(pass);
                        int words = submissions.eventLength(pass);
                        var events = ComputeBindings.builder()
                                .storage("Routes", eventBuffer.slice(offset, 4L * words), ComputeAccess.READ_ONLY)
                                .storage("DefsBuffer", defsSlice, ComputeAccess.READ_ONLY)
                                .storage("EmittersBuffer", emittersSlice, ComputeAccess.READ_ONLY)
                                .storage("ParticlesBuffer", particlesSlice, ComputeAccess.READ_WRITE)
                                .storage("CurveLutBuffer", lutSlice, ComputeAccess.READ_ONLY)
                                .storage("WorkBuffer", physicsNodes.slice(0, (long) physics.nodes * JsonPhysicsShader.NODE_BYTES),
                                        ComputeAccess.READ_ONLY).build();
                        commands.dispatch(eventKernel, events, words / 8 * 64);
                        dispatches++;
                        workgroups += words / 8;
                    }
                    if (!submissions.observed.isEmpty())
                        recordEvents(encoder, submissions, particlesSlice, emittersSlice, true);
                }
            }
        }

        physics.releaseSnapshots(); // keep scalar metrics until renderFrame returns

        // Dispatch 2/3: Unified sprite emission across ALL sprite material pools
        int spriteTileInts = spriteTilesCpu.size();
        if (spriteTileInts > 0 && totalSpriteInstances > 0) {
            long totalSpriteBytes = (long) totalSpriteInstances * EffectMesh.Kind.SPRITE.floatsPerInstance() * Float.BYTES;
            spriteLastUsed = budgetFrame;
            spriteVerticesBuffer = ensureVertexMegaBuffer(spriteVerticesBuffer, "LumenFX JSON GPU SpriteVerts", totalSpriteBytes);
            spriteTilesBuffer = uploadInts(encoder, spriteTilesBuffer, "LumenFX JSON GPU SpriteTiles",
                    spriteTilesCpu.elements(), spriteTileInts);
            int spriteTileCount = spriteTileInts / 2;
            var spriteUbo = writeFrameUniforms(encoder, uboAlign, camRelX, camRelY, camRelZ, (float) now,
                    0f, 0f, 0f, delta, activeCount, spriteTileCount, poolCount, 0);
            ComputeBindings spriteBindings = ComputeBindings.builder()
                    .uniform("FrameUniforms", spriteUbo)
                    .storage("DefsBuffer", defsSlice, ComputeAccess.READ_ONLY)
                    .storage("EmittersBuffer", emittersSlice, ComputeAccess.READ_ONLY)
                    .storage("ParticlesBuffer", particlesSlice, ComputeAccess.READ_ONLY)
                    .storage("CurveLutBuffer", lutSlice, ComputeAccess.READ_ONLY)
                    .storage("PoolTilesBuffer", spriteTilesBuffer.slice(0, (long) spriteTileInts * Integer.BYTES), ComputeAccess.READ_ONLY)
                    .storage("OutVerticesBuffer", spriteVerticesBuffer.slice(0, totalSpriteBytes), ComputeAccess.WRITE_ONLY)
                    .storage("DrawCmdBuffer", drawCmdsSlice, ComputeAccess.READ_WRITE)
                    .storage("PoolMetaBuffer", poolMetaSlice, ComputeAccess.READ_ONLY)
                    .build();
            commands.dispatch(spriteKernel, spriteBindings, spriteTileCount * JsonGpuShaders.SPRITE_WORKGROUP);
            dispatches++;
            workgroups += spriteTileCount;
        }

        // Dispatch 3/3: Unified Catmull-Rom ribbon emission across ALL ribbon material pools
        int ribbonWorkInts = ribbonWorkCpu.size();
        long totalRibbonBytes = (long) totalRibbonInstances * EffectMesh.Kind.RIBBON.floatsPerInstance() * Float.BYTES;
        if (totalRibbonBytes > 0) {
            ribbonLastUsed = budgetFrame;
            ribbonVerticesBuffer = ensureVertexMegaBuffer(ribbonVerticesBuffer, "LumenFX JSON GPU RibbonVerts", totalRibbonBytes);
        }
        if (ribbonWorkInts > 0 && totalRibbonInstances > 0) {
            ribbonWorkBuffer = uploadInts(encoder, ribbonWorkBuffer, "LumenFX JSON GPU RibbonWork",
                    ribbonWorkCpu.elements(), ribbonWorkInts);
            int ribbonEmitterCount = ribbonWorkInts / 2;
            var ribbonUbo = writeFrameUniforms(encoder, uboAlign, camRelX, camRelY, camRelZ, (float) now,
                    0f, 0f, 0f, delta, ribbonEmitterCount, 0, poolCount, 0);
            ComputeBindings ribbonBindings = ComputeBindings.builder()
                    .uniform("FrameUniforms", ribbonUbo)
                    .storage("DefsBuffer", defsSlice, ComputeAccess.READ_ONLY)
                    .storage("EmittersBuffer", emittersSlice, ComputeAccess.READ_ONLY)
                    .storage("ParticlesBuffer", particlesSlice, ComputeAccess.READ_ONLY)
                    .storage("CurveLutBuffer", lutSlice, ComputeAccess.READ_ONLY)
                    .storage("PoolEmittersBuffer", ribbonWorkBuffer.slice(0, (long) ribbonWorkInts * Integer.BYTES), ComputeAccess.READ_ONLY)
                    .storage("OutVerticesBuffer", ribbonVerticesBuffer.slice(0, totalRibbonBytes), ComputeAccess.WRITE_ONLY)
                    .storage("DrawCmdBuffer", drawCmdsSlice, ComputeAccess.READ_WRITE)
                    .storage("PoolMetaBuffer", poolMetaSlice, ComputeAccess.READ_ONLY)
                    .build();
            commands.dispatch(ribbonKernel, ribbonBindings, ribbonEmitterCount * JsonGpuShaders.RIBBON_WORKGROUP);
            dispatches++;
            workgroups += ribbonEmitterCount;
        }

        if (!mediumWork.isEmpty()) {
            int maxGrid = 0, historyCells = 0;
            for (int k = 0; k < mediumWork.size(); k += 2) {
                var p = submissions.states[mediumWork.getInt(k)].definition().gpuPhysics();
                if (integrated(p)) {
                    historyCells += p.medium().quads(p.solver());
                } else if (p.solver() == GpuPhysics.Solver.LIQUID) {
                    int layers = !p.dynamics().phases().isEmpty() ? 4 : p.medium().fraction() > 0 ? 2 : 1;
                    maxGrid = Math.max(maxGrid, layers * (p.medium().quads(p.solver()) / 3));
                } else maxGrid = Math.max(maxGrid, 4);
            }
            if (maxGrid > 0) mediumLastUsed = budgetFrame;
            if (maxGrid > 0) mediumGrid = ensureComputeScratchBuffer(mediumGrid, "JSON density grid",
                    ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), 4L * maxGrid);
            if (historyCells > 0) {
                volumeLastUsed = budgetFrame;
                if (volumeHistory == null || volumeHistory.size() < 32L * historyCells) volumeEpoch++;
                volumeHistory = ensureComputeScratchBuffer(volumeHistory, "JSON volume ray history",
                        ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), 32L * historyCells);
            }
            int historyStart = 0;
            for (int k = 0; k < mediumWork.size(); k += 2) {
                int index = mediumWork.getInt(k), pool = mediumWork.getInt(k + 1);
                var def = submissions.states[index].definition();
                var p = def.gpuPhysics();
                var m = p.medium();
                boolean liquid = p.solver() == GpuPhysics.Solver.LIQUID;
                boolean volume = integrated(p);
                int last = p.dynamics().clothSurface() ? 7 : liquid ? 2 : volume ? 6 : (p.solver() == GpuPhysics.Solver.SMOKE ? 3 : 4);
                int source = index;
                int pass = liquid ? 0 : volume ? 5 : last;
                while (pass <= last) {
                    int selected = pass == 1 ? source : index;
                    int count = pass == 1 ? submissions.states[selected].definition().maximumParticles()
                            : pass == 7 ? quads(def) / 2 : m.quads(p.solver()) / (liquid ? 3 : 1);
                    var ubo = volume ? volumeUniforms(encoder, uboAlign, camera, camRelX, camRelY, camRelZ,
                            submissions, index, pool, pass, historyStart, p)
                            : writeFrameUniforms(encoder, uboAlign, camRelX, camRelY, camRelZ,
                            liquid ? m.spacing() : p.radius() * 2, m.iso(),
                            liquid && p.dynamics().surfaceSteps() > 0 ? -p.dynamics().surfaceSteps() : m.extinction(),
                            m.anisotropy(),
                            liquid ? (p.dynamics().phases().isEmpty() ? m.fraction()
                                    : p.dynamics().changesPhase() ? -128f : -4096f) : p.columns(),
                            pass, selected, pool, m.resolution());
                    var bindings = ComputeBindings.builder()
                            .uniform("Medium", ubo)
                            .storage("ParticlesBuffer", particlesSlice, ComputeAccess.READ_ONLY)
                            .storage("EmittersBuffer", emittersSlice, ComputeAccess.READ_ONLY)
                            .storage("DensityBuffer", (volume ? volumeHistory : mediumGrid).slice(), ComputeAccess.READ_WRITE)
                            .storage("OutVerticesBuffer", ribbonVerticesBuffer.slice(0, totalRibbonBytes), ComputeAccess.WRITE_ONLY)
                            .storage("DrawCmdBuffer", drawCmdsSlice, ComputeAccess.READ_WRITE)
                            .storage("PoolMetaBuffer", poolMetaSlice, ComputeAccess.READ_ONLY)
                            .build();
                    commands.dispatch((volume ? volumeKernel : mediumKernel), bindings, count);
                    dispatches++;
                    workgroups += (count + 63) / 64;
                    if (pass == 1 && submissions.nextMedium[source] >= 0) source = submissions.nextMedium[source];
                    else pass++;
                }
                if (volume) historyStart += m.quads(p.solver());
            }
        }

        // Produce 1 indirect draw batch per active material pool referencing slices of the mega-buffers
        for (int p = 0; p < poolCount; p++) {
            MaterialPool pool = activePools.get(p);
            if (pool.maxOutputInstances <= 0) continue;
            EffectMesh.Kind kind = pool.key.kind();
            long strideBytes = (long) kind.floatsPerInstance() * Float.BYTES;
            long byteOffset = (long) pool.vertexBaseInstances * strideBytes;
            long byteLen = (long) pool.maxOutputInstances * strideBytes;
            LumenGpuBuffer megaVerts = kind == EffectMesh.Kind.SPRITE ? spriteVerticesBuffer : ribbonVerticesBuffer;
            double avgDepth = pool.depthSum / Math.max(1, pool.emitterCount);
            frameBatches.add(new JsonGpuDrawBatch(
                    pool.meshKey,
                    pool.key.material(),
                    kind,
                    pool.key.widthSegments(),
                    pool.key.sortOrder(),
                    pool.key.receivesDecals(),
                    megaVerts.slice(byteOffset, byteLen),
                    drawCmdsBuffer.slice((long) p * 16L, 16L),
                    pool.maxOutputInstances,
                    avgDepth,
                    pool.poolOrder,
                    pool.key.materialParameters()
            ));
        }

        return frameBatches;
    }

    private static final GpuDynamics.Light DEFAULT_SUN = new GpuDynamics.Light(
            new Vec3(-.45, 1, .25), 0, new Vec3(.43, .49, .58), .7f);

    private LumenGpuBufferSlice volumeUniforms(LumenCommandEncoder encoder, int align, Vec3 camera,
            float cx, float cy, float cz, SubmissionList list, int index, int pool, int pass, int offset, GpuPhysics p) {
        var state = list.states[index];
        var options = p.dynamics();
        var lights = list.fields[index].lights();
        if (lights.isEmpty()) lights = options.lights();
        int used = 0;
        long signature = 1;
        boolean transformed = JsonVolumeBounds.needsTransform(list.nextMedium[index] >= 0,
                options.orientGrid(), list.inputs[index].pose());
        boolean sceneShadows = false;
        if (transformed) volumeBounds.reset();
        for (int k = index; k >= 0; k = list.nextMedium[k]) {
            var member = list.states[k];
            volumeSources[used++] = member.definition().gpuPhysics().solver() == GpuPhysics.Solver.FIRE ? -k-1 : k+1;
            signature = 31 * signature + System.identityHashCode(member);
            sceneShadows |= options.shadowSteps() > 0 && (member.definition().gpuPhysics().worldRadius() != 0
                    || !member.definition().localSpace() && list.fields[k].collider() != null);
            if (transformed) {
                var mp = member.definition().gpuPhysics();
                var pose = list.inputs[k].pose();
                signature = 31 * signature + pose.hashCode();
                volumeBounds.include(used - 1, pose, mp.columns(),
                        member.definition().maximumParticles() / (mp.columns() * mp.columns()),
                        2 * mp.radius(), mp.dynamics().orientGrid());
            }
        }
        if (transformed) volumeBounds.finish(camera);
        boolean reuse = state.volumeFrame == frameIndex - 1 && state.volumeEpoch == volumeEpoch
                && state.volumeOffset == offset && state.volumeSignature == signature;
        var m = p.medium();
        try (var mapped = encoder.transientMemory().allocateGpuMapped(JsonVolumeBounds.BYTES, align, LumenGpuBuffer.USAGE_UNIFORM)) {
            ByteBuffer out = mapped.data().order(ByteOrder.nativeOrder());
            out.putFloat(cx).putFloat(cy).putFloat(cz).putFloat(transformed ? volumeBounds.spacing : 2 * p.radius());
            out.putFloat(options.edgeSensitivity()).putFloat(m.extinction()).putFloat(m.anisotropy()).putFloat(p.columns());
            out.putFloat(state.volumeX).putFloat(state.volumeY).putFloat(state.volumeZ)
                    .putFloat(reuse ? options.history() : 0);
            for (int k = 0; k < 4; k++) out.putInt(k < used ? volumeSources[k] : 0);
            out.putInt(offset).putInt((int) (frameIndex & 1)).putInt(Math.max(1, lights.size())).putInt(options.shadowSteps()
                    | options.scatterSteps() << 8 | options.scatterOrders() << 16 | (transformed ? 1 << 24 : 0)
                    | (sceneShadows ? 1 << 25 : 0));
            out.putInt(pass).putInt(index).putInt(pool).putInt(m.resolution());
            for (int k = 0; k < Math.max(1, lights.size()); k++) {
                var lamp = lights.isEmpty() ? DEFAULT_SUN : lights.get(k);
                Vec3 v = lamp.position(), rgb = lamp.color();
                out.putFloat((float) v.x).putFloat((float) v.y).putFloat((float) v.z).putFloat(lamp.radius());
                out.putFloat((float) rgb.x).putFloat((float) rgb.y).putFloat((float) rgb.z).putFloat(lamp.intensity());
            }
            while (out.position() < 224) out.putInt(0);
            if (transformed) volumeBounds.write(out, used);
            else while (out.hasRemaining()) out.putInt(0);
            if (pass == 6) {
                Vec3 center = list.inputs[index].pose().position();
                state.volumeX = (float) (center.x - camera.x);
                state.volumeY = (float) (center.y - camera.y) + (state.definition().maximumParticles()
                        / (p.columns() * p.columns()) - 1) * p.radius();
                state.volumeZ = (float) (center.z - camera.z);
                if (transformed) {
                    state.volumeX = volumeBounds.x;
                    state.volumeY = volumeBounds.y;
                    state.volumeZ = volumeBounds.z;
                }
                state.volumeOffset = offset;
                state.volumeFrame = frameIndex;
                state.volumeEpoch = volumeEpoch;
                state.volumeSignature = signature;
            }
            return mapped.slice();
        }
    }

    private void recordEvents(LumenCommandEncoder encoder, SubmissionList submissions,
                              LumenGpuBufferSlice particles, LumenGpuBufferSlice emitters, boolean afterRouting) {
        if (readback == null && !readbackFailed) {
            try {
                readback = new JsonSignalReadback(runtime);
            } catch (RuntimeException | LinkageError failure) {
                readbackFailed = true;
                LOGGER.error("Cannot open particle event stream on this device", failure);
            }
        }
        if (readback != null) readback.begin();
        for (int i = 0; i < submissions.observed.size(); i++) {
            int index = submissions.observed.getInt(i);
            var stream = submissions.fields[index].events();
            if (stream == null) continue;
            var state = submissions.states[index];
            var def = state.definition();
            boolean pool = def.gpuPhysics().onEvent() != null;
            if (afterRouting && !pool) continue;
            int mask = stream.triggerMask() & (afterRouting ? 1 : pool ? 6 : 7);
            if (mask == 0) continue;
            if (readback == null) {
                stream.skipEmitter();
                continue;
            }
            readback.add(index, submissions.nodeBases[index], Math.min(state.spawnCursor(), def.maximumParticles()),
                    def, stream, mask | (pool ? 16 : 0));
        }
        if (readback == null) return;
        readbackLastUsed = budgetFrame;
        int groups = readback.submit(encoder, particles, emitters,
                physicsNodes.slice(0, (long) physics.nodes * JsonPhysicsShader.NODE_BYTES),
                frameIndex, originX, originY, originZ);
        if (groups > 0) {
            dispatches++;
            workgroups += groups;
            stagingBytes += 16L * groups;
        }
    }

    /** Render-thread maintenance also runs when no effect submits a draw. */
    public void maintainBuffers(long frame) {
        if (frame < budgetFrame) {
            readbackLastUsed = lastSubmission = volumeLastUsed = physicsLastUsed = mediumLastUsed = spriteLastUsed = ribbonLastUsed = frame;
        }
        budgetFrame = frame;
        int idle = switch (LumenGpuMemoryTracker.INSTANCE.pressure()) {
            case NORMAL -> 240;
            case ELEVATED -> 120;
            case HIGH -> 60;
            case CRITICAL -> 8;
        };
        if (readback != null) {
            readback.drain();
            if (!readback.busy() && frame - readbackLastUsed > idle) {
                readback.close();
                readback = null;
            }
        }
        if (volumeHistory != null && frame - volumeLastUsed > idle) releaseVolumeHistory();
        if (mediumGrid != null && frame - mediumLastUsed > idle) {
            returnScratch(mediumGrid);
            mediumGrid = null;
        }
        if (physicsNodes != null && frame - physicsLastUsed > idle) {
            returnScratch(physicsNodes);
            returnScratch(physicsParams);
            returnScratch(physicsTiles);
            returnScratch(eventBuffer);
            physicsNodes = physicsParams = physicsTiles = eventBuffer = null;
        }
        if (spriteVerticesBuffer != null && frame - spriteLastUsed > idle && spriteVerticesBuffer.size() > 65536L) {
            returnVertices(spriteVerticesBuffer);
            returnScratch(spriteTilesBuffer);
            spriteVerticesBuffer = spriteTilesBuffer = null;
        }
        if (ribbonVerticesBuffer != null && frame - ribbonLastUsed > idle && ribbonVerticesBuffer.size() > 65536L) {
            returnVertices(ribbonVerticesBuffer);
            returnScratch(ribbonWorkBuffer);
            ribbonVerticesBuffer = ribbonWorkBuffer = null;
        }
        if (frame - lastSubmission > idle && liveStates.isEmpty()) {
            if (particlesBuffer != null && allocatedParticleCapacity > 4096) {
                int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST);
                LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(particlesBuffer, Category.PARTICLE_BUFFER, usage, frame);
                particlesBuffer = null;
                allocatedParticleCapacity = 0;
                arena.clear();
            }
            if (uploadScratch != null && uploadScratch.capacity() > 65536) {
                MemoryUtil.memFree(uploadScratch);
                uploadScratch = null;
            }
        }
        if (GpuMemoryTimeline.recording()) GpuMemoryTimeline.captureFrame(frame, bufferBytes(), bytes(volumeHistory));
    }

    private void returnScratch(@Nullable LumenGpuBuffer buffer) {
        if (buffer != null) LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(buffer, Category.COMPUTE_SCRATCH,
                ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), budgetFrame);
    }

    private void returnVertices(LumenGpuBuffer buffer) {
        LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(buffer, Category.PARTICLE_BUFFER,
                ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_VERTEX), budgetFrame);
    }

    private void releaseVolumeHistory() {
        if (volumeHistory == null) return;
        LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(volumeHistory, Category.COMPUTE_SCRATCH,
                ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), budgetFrame);
        volumeHistory = null;
        volumeEpoch++;
    }

    private void physicsPass(BufferSequence commands, LumenCommandEncoder encoder, int align, LumenGpuBufferSlice particles,
                             LumenGpuBufferSlice emitters, float delta, int pass, int iteration,
                             float sx, float sy, float sz) {
        var ubo = writeFrameUniforms(encoder, align, 0, 0, 0, 0, sx, sy, sz, delta, pass, iteration, 0, 0);
        var bindings = ComputeBindings.builder()
                .uniform("Step", ubo)
                .storage("ParticlesBuffer", particles, ComputeAccess.READ_WRITE)
                .storage("EmittersBuffer", emitters, ComputeAccess.READ_ONLY)
                .storage("ParamsBuffer", physicsParams.slice(0, physics.params.size() * 4L), ComputeAccess.READ_ONLY)
                .storage("TilesBuffer", physicsTiles.slice(0, physics.tiles.size() * 4L), ComputeAccess.READ_ONLY)
                .storage("WorkBuffer", physicsNodes.slice(0, (long) physics.nodes * JsonPhysicsShader.NODE_BYTES),
                        ComputeAccess.READ_WRITE)
                .build();
        commands.dispatch(physicsKernel, bindings, physics.tiles.size() / 4 * 64);
        dispatches++;
        workgroups += physics.tiles.size() / 4;
    }

    private LumenGpuBuffer ensureVertexMegaBuffer(@Nullable LumenGpuBuffer current, String label, long neededBytes) {
        long minBytes = Math.max(65536L, neededBytes);
        if (current != null && current.size() >= minBytes) return current;
        int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_VERTEX);
        long alloc = current == null ? minBytes : Math.max(minBytes, current.size() * 2L);
        if (current != null) {
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(current, Category.PARTICLE_BUFFER, usage, budgetFrame);
        }
        return LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                Category.PARTICLE_BUFFER, usage, alloc,
                size -> LumenGpu.getDevice().createBuffer(() -> label, usage, size));
    }

    private static void computeVectorFieldOriginOffset(EmitterDefinition def, Pose pose, int seedHash, double now,
                                                       double originX, double originY, double originZ,
                                                       float[] out, int offset) {
        var noise = def.noise();
        var field = noise.field();
        if (noise.mode() != EmitterDefinition.NoiseMode.VECTOR_FIELD || field == null) {
            out[offset] = 0f;
            out[offset + 1] = 0f;
            out[offset + 2] = 0f;
            return;
        }
        double scale = field.ownerScale() ? Math.max(1e-4, Math.abs(pose.scaleX())) : 1.0;
        double seedOffX = ((seedHash & 0xff) / 255.0 - 0.5) * field.offsetScale().x + field.seedX() * field.offsetScale().x;
        double seedOffY = (((seedHash >>> 8) & 0xff) / 255.0 - 0.5) * field.offsetScale().y + field.seedY() * field.offsetScale().y;
        double seedOffZ = (((seedHash >>> 16) & 0xff) / 255.0 - 0.5) * field.offsetScale().z + field.seedZ() * field.offsetScale().z;
        double baseX = (def.localSpace() ? 0.0 : originX / scale) + seedOffX + noise.scroll().x * now;
        double baseY = (def.localSpace() ? 0.0 : originY / scale) + seedOffY + noise.scroll().y * now;
        double baseZ = (def.localSpace() ? 0.0 : originZ / scale) + seedOffZ + noise.scroll().z * now;

        var vol = field.volume();
        double freq = Math.max(1e-6, Math.abs(noise.frequency()));
        double spanX = (vol.maxX() - vol.minX()) / (vol.sourceCoordinates() ? 100.0 : 1.0) / freq;
        double spanY = ((vol.sourceCoordinates() ? (vol.maxZ() - vol.minZ()) / 100.0 : (vol.maxY() - vol.minY()))) / freq;
        double spanZ = ((vol.sourceCoordinates() ? (vol.maxY() - vol.minY()) / 100.0 : (vol.maxZ() - vol.minZ()))) / freq;
        if (field.tileX() && spanX > 1e-4) baseX -= Math.floor(baseX / spanX) * spanX;
        if (field.tileY() && spanY > 1e-4) baseY -= Math.floor(baseY / spanY) * spanY;
        if (field.tileZ() && spanZ > 1e-4) baseZ -= Math.floor(baseZ / spanZ) * spanZ;

        out[offset] = (float) baseX;
        out[offset + 1] = (float) baseY;
        out[offset + 2] = (float) baseZ;
    }

    private LumenGpuBufferSlice writeFrameUniforms(
            LumenCommandEncoder encoder, int alignment,
            float camX, float camY, float camZ, float time,
            float shiftX, float shiftY, float shiftZ, float dt,
            int c0, int c1, int c2, int c3) {
        try (var mapped = encoder.transientMemory().allocateGpuMapped(FRAME_UNIFORM_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            ByteBuffer bb = mapped.data().order(ByteOrder.nativeOrder());
            bb.putFloat(camX).putFloat(camY).putFloat(camZ).putFloat(time);
            bb.putFloat(shiftX).putFloat(shiftY).putFloat(shiftZ).putFloat(dt);
            for (int i = 0; i < 24; i++) bb.putFloat(frustumPlanes[i]);
            bb.putInt(c0).putInt(c1).putInt(c2).putInt(c3);
            return mapped.slice();
        }
    }

    private static void extractFrustumPlanes(@Nullable Matrix4fc vp, float[] out) {
        if (vp == null) {
            for (int i = 0; i < 6; i++) {
                out[i * 4] = 0f; out[i * 4 + 1] = 0f; out[i * 4 + 2] = 0f; out[i * 4 + 3] = 1e6f;
            }
            return;
        }
        setNormPlane(out, 0, vp.m03() + vp.m00(), vp.m13() + vp.m10(), vp.m23() + vp.m20(), vp.m33() + vp.m30());
        setNormPlane(out, 4, vp.m03() - vp.m00(), vp.m13() - vp.m10(), vp.m23() - vp.m20(), vp.m33() - vp.m30());
        setNormPlane(out, 8, vp.m03() + vp.m01(), vp.m13() + vp.m11(), vp.m23() + vp.m21(), vp.m33() + vp.m31());
        setNormPlane(out, 12, vp.m03() - vp.m01(), vp.m13() - vp.m11(), vp.m23() - vp.m21(), vp.m33() - vp.m31());
        setNormPlane(out, 16, vp.m03(), vp.m13(), vp.m23(), vp.m33());
        out[20] = 0f; out[21] = 0f; out[22] = 0f; out[23] = 1e6f;
    }

    private static void setNormPlane(float[] out, int idx, float a, float b, float c, float d) {
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        if (len > 1e-6f) {
            float inv = 1.0f / len;
            out[idx] = a * inv; out[idx + 1] = b * inv; out[idx + 2] = c * inv; out[idx + 3] = d * inv;
        } else {
            out[idx] = 0f; out[idx + 1] = 0f; out[idx + 2] = 0f; out[idx + 3] = 1e6f;
        }
    }

    private void reclaimStaleStates(long currentFrame, int activeCount) {
        int n = liveStates.size();
        // O(1) instant skip: every submitted emitter is unique and active on currentFrame
        if (n == 0 || n <= activeCount) return;
        int write = 0;
        for (int i = 0; i < n; i++) {
            JsonGpuEmitterState state = liveStates.get(i);
            if (state.lastActiveFrame() < currentFrame) {
                if (state.slotBase() >= 0) {
                    arena.release(state.slotBase(), state.definition().maximumParticles());
                    state.detachSlot();
                }
            } else {
                if (write != i) liveStates.set(write, state);
                write++;
            }
        }
        if (write < n) {
            liveStates.subList(write, n).clear();
        }

    }

    private void compact(LumenCommandEncoder encoder, int requested) {
        int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST);
        var original = particlesBuffer;
        var next = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(Category.PARTICLE_BUFFER, usage,
                (long) requested * PARTICLE_STATE_BYTES,
                bytes -> LumenGpu.getDevice().createBuffer(() -> "JSON compacted particles", usage, bytes));
        arena.clear();
        for (var state : liveStates) {
            int length = state.definition().maximumParticles();
            int base = arena.allocate(length);
            long bytes = (long) length * PARTICLE_STATE_BYTES;
            encoder.copyToBuffer(original.slice((long) state.slotBase() * PARTICLE_STATE_BYTES, bytes),
                    next.slice((long) base * PARTICLE_STATE_BYTES, bytes));
            state.relocateSlot(base);
        }
        particlesBuffer = next;
        allocatedParticleCapacity = (int) (next.size() / PARTICLE_STATE_BYTES);
        LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(original, Category.PARTICLE_BUFFER, usage, budgetFrame);
    }

    private void ensureParticlesBuffer(LumenCommandEncoder encoder, int neededSlots) {
        if (particlesBuffer != null && allocatedParticleCapacity >= neededSlots) return;
        int nextCap = Math.max(4096, Math.max(neededSlots, Math.min(1 << 21, allocatedParticleCapacity * 2)));
        long bytes = (long) nextCap * PARTICLE_STATE_BYTES;
        int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST);
        LumenGpuBuffer replacement = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                Category.PARTICLE_BUFFER, usage, bytes,
                allocBytes -> LumenGpu.getDevice().createBuffer(() -> "LumenFX JSON GPU ParticleState", usage, allocBytes));
        if (particlesBuffer != null && allocatedParticleCapacity > 0) {
            long copyBytes = (long) allocatedParticleCapacity * PARTICLE_STATE_BYTES;
            encoder.copyToBuffer(particlesBuffer.slice(0, copyBytes), replacement.slice(0, copyBytes));
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(particlesBuffer, Category.PARTICLE_BUFFER, usage, budgetFrame);
        } else if (particlesBuffer != null) {
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(particlesBuffer, Category.PARTICLE_BUFFER, usage, budgetFrame);
        }
        particlesBuffer = replacement;
        allocatedParticleCapacity = (int) (replacement.size() / PARTICLE_STATE_BYTES);
    }

    private LumenGpuBuffer uploadFloats(LumenCommandEncoder encoder, @Nullable LumenGpuBuffer current, String label, float[] data, int count) {
        long bytes = Math.max(16L, (long) count * Float.BYTES);
        LumenGpuBuffer buf = current;
        if (buf == null || buf.size() < bytes) {
            int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST);
            long alloc = Math.max(bytes, current == null ? 65536L : current.size() * 2L);
            if (buf != null) {
                LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(buf, Category.COMPUTE_SCRATCH, usage, budgetFrame);
            }
            buf = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                    Category.COMPUTE_SCRATCH, usage, alloc,
                    allocBytes -> LumenGpu.getDevice().createBuffer(() -> label, usage, allocBytes));
        }
        ByteBuffer tmp = scratch((int) bytes);
        tmp.asFloatBuffer().put(data, 0, count);
        tmp.position(0).limit((int) bytes);
        encoder.writeToBuffer(buf.slice(0, bytes), tmp);
        stagingBytes += bytes;
        return buf;
    }

    private LumenGpuBuffer uploadInts(LumenCommandEncoder encoder, @Nullable LumenGpuBuffer current, String label, int[] data, int count) {
        return uploadIntsWithUsage(encoder, current, label, data, count, LumenGpuBuffer.USAGE_COPY_DST);
    }

    private LumenGpuBuffer uploadIndirectInts(LumenCommandEncoder encoder, @Nullable LumenGpuBuffer current, String label, int[] data, int count) {
        return uploadIntsWithUsage(encoder, current, label, data, count,
                LumenGpuBuffer.USAGE_INDIRECT_PARAMETERS | LumenGpuBuffer.USAGE_COPY_DST);
    }

    private LumenGpuBuffer uploadIntsWithUsage(LumenCommandEncoder encoder, @Nullable LumenGpuBuffer current, String label,
                                          int[] data, int count, int extraUsage) {
        long bytes = Math.max(16L, (long) count * Integer.BYTES);
        LumenGpuBuffer buf = current;
        if (buf == null || buf.size() < bytes) {
            int usage = ComputeUsage.storageBuffer(extraUsage);
            long alloc = Math.max(bytes, current == null ? 4096L : current.size() * 2L);
            if (buf != null) {
                LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(buf, Category.COMPUTE_SCRATCH, usage, budgetFrame);
            }
            buf = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                    Category.COMPUTE_SCRATCH, usage, alloc,
                    allocBytes -> LumenGpu.getDevice().createBuffer(() -> label, usage, allocBytes));
        }
        ByteBuffer tmp = scratch((int) bytes);
        tmp.asIntBuffer().put(data, 0, count);
        tmp.position(0).limit((int) bytes);
        encoder.writeToBuffer(buf.slice(0, bytes), tmp);
        stagingBytes += bytes;
        return buf;
    }

    private ByteBuffer scratch(int bytes) {
        if (uploadScratch == null || uploadScratch.capacity() < bytes) {
            if (uploadScratch != null) MemoryUtil.memFree(uploadScratch);
            int cap = Math.max(bytes, uploadScratch == null ? 65536 : uploadScratch.capacity() * 2);
            uploadScratch = MemoryUtil.memAlloc(cap).order(ByteOrder.nativeOrder());
        }
        uploadScratch.clear();
        return uploadScratch;
    }

    private void ensureEmittersCpuCapacity(int needed) {
        if (needed <= emittersCpu.length) return;
        emittersCpu = Arrays.copyOf(emittersCpu, Math.max(needed, emittersCpu.length * 2));
    }

    private void ensurePoolMetaCapacity(int needed) {
        if (needed <= poolMetaCpu.length) return;
        int next = Math.max(needed, poolMetaCpu.length * 2);
        poolMetaCpu = Arrays.copyOf(poolMetaCpu, next);
        drawCmdsCpu = Arrays.copyOf(drawCmdsCpu, next);
    }

    public Matrix4f scratchViewProj() { return scratchViewProj; }

    private void closeRuntime() {
        if (readback != null) { readback.close(); readback = null; }
        readbackFailed = false;
        if (volumeKernel != null) { volumeKernel.close(); volumeKernel = null; }
        if (volumeHistory != null) { volumeHistory.close(); volumeHistory = null; }
        volumeEpoch++;
        volumeFailed = false;
        if (mediumKernel != null) { mediumKernel.close(); mediumKernel = null; }
        if (mediumGrid != null) { mediumGrid.close(); mediumGrid = null; }
        mediumFailed = false;
        mediumWork.clear();
        if (eventKernel != null) { eventKernel.close(); eventKernel = null; }
        if (eventBuffer != null) { eventBuffer.close(); eventBuffer = null; }
        eventFailed = false;
        if (physicsKernel != null) { physicsKernel.close(); physicsKernel = null; }
        if (physicsParams != null) { physicsParams.close(); physicsParams = null; }
        if (physicsTiles != null) { physicsTiles.close(); physicsTiles = null; }
        if (physicsNodes != null) { physicsNodes.close(); physicsNodes = null; }
        physics.clear();
        regionWarning = physicsFailed = false;
        if (simKernel != null) { simKernel.close(); simKernel = null; }
        if (spriteKernel != null) { spriteKernel.close(); spriteKernel = null; }
        if (ribbonKernel != null) { ribbonKernel.close(); ribbonKernel = null; }
        if (runtime != null) { runtime.close(); runtime = null; }
    }

    @Override
    public void close() {
        for (int i = 0, n = liveStates.size(); i < n; i++) liveStates.get(i).detachSlot();
        liveStates.clear();
        arena.clear();
        allocatedParticleCapacity = 0;
        originInitialized = false;
        pools.clear();
        activePools.clear();
        simTilesCpu.clear();
        spriteTilesCpu.clear();
        ribbonWorkCpu.clear();
        if (particlesBuffer != null) { particlesBuffer.close(); particlesBuffer = null; }
        if (emittersBuffer != null) { emittersBuffer.close(); emittersBuffer = null; }
        if (simTilesBuffer != null) { simTilesBuffer.close(); simTilesBuffer = null; }
        if (spriteTilesBuffer != null) { spriteTilesBuffer.close(); spriteTilesBuffer = null; }
        if (ribbonWorkBuffer != null) { ribbonWorkBuffer.close(); ribbonWorkBuffer = null; }
        if (poolMetaBuffer != null) { poolMetaBuffer.close(); poolMetaBuffer = null; }
        if (drawCmdsBuffer != null) { drawCmdsBuffer.close(); drawCmdsBuffer = null; }
        if (spriteVerticesBuffer != null) { spriteVerticesBuffer.close(); spriteVerticesBuffer = null; }
        if (ribbonVerticesBuffer != null) { ribbonVerticesBuffer.close(); ribbonVerticesBuffer = null; }
        if (uploadScratch != null) { MemoryUtil.memFree(uploadScratch); uploadScratch = null; }
        catalog.close();
        catalogGeneration++;
        poolGeneration++;
        closeRuntime();
        initAttempted = false;
        initFailed = false;
    }
}
