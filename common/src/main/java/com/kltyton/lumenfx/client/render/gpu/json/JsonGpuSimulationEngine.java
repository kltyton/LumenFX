package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import com.kltyton.lumenfx.effect.render.material.MaterialParametersOverride;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker.Category;
import com.kltyton.lumenfx.gpu.memory.LumenGpuResourcePool;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.util.Objects;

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

    /** Reusable flat submission list — zero Java object allocations per emitter per frame. */
    public static final class SubmissionList {
        JsonGpuEmitterState[] states = new JsonGpuEmitterState[64];
        MaterialDefinition[] materials = new MaterialDefinition[64];
        @Nullable MaterialParametersOverride[] materialParameters = new MaterialParametersOverride[64];
        EffectHandle.Input[] inputs = new EffectHandle.Input[64];
        boolean[] emittings = new boolean[64];
        int size;

        public void clear() {
            Arrays.fill(states, 0, size, null);
            Arrays.fill(materials, 0, size, null);
            Arrays.fill(materialParameters, 0, size, null);
            Arrays.fill(inputs, 0, size, null);
            size = 0;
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
            if (size == states.length) {
                int next = states.length * 2;
                states = Arrays.copyOf(states, next);
                materials = Arrays.copyOf(materials, next);
                materialParameters = Arrays.copyOf(materialParameters, next);
                inputs = Arrays.copyOf(inputs, next);
                emittings = Arrays.copyOf(emittings, next);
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
    private boolean initAttempted;
    private boolean initFailed;

    private final JsonGpuEffectCatalog catalog = new JsonGpuEffectCatalog();
    private long catalogGeneration = 1L;
    private long poolGeneration = 1L;

    // Persistent GPU particle pool & O(1) bucketed slot allocator + dense live list
    private final ArrayList<JsonGpuEmitterState> liveStates = new ArrayList<>(256);
    private final Int2ObjectOpenHashMap<IntArrayList> freeSlotsBySize = new Int2ObjectOpenHashMap<>();
    private int highWaterSlots;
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
                catalog.register(emitter);
                EffectMesh.Kind kind = emitter.renderer() == EmitterDefinition.Renderer.RIBBON
                        ? EffectMesh.Kind.RIBBON : EffectMesh.Kind.SPRITE;
                if (kind == EffectMesh.Kind.RIBBON) hasRibbon = true;
                else hasSprite = true;
                int widthSegs = kind == EffectMesh.Kind.RIBBON ? emitter.widthSegments() : 1;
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
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(current, Category.COMPUTE_SCRATCH, usage, frameIndex);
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
        if (submissions.isEmpty() || !ensureInitialized()) {
            reclaimStaleStates(++frameIndex, 0);
            return List.of();
        }
        long currentFrame = ++frameIndex;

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
        ensureEmittersCpuCapacity(activeCount * EMITTER_INSTANCE_FLOATS);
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
                int base = allocateSlots(maxP);
                state.assignSlot(base, defIdx, catalogGeneration);
                liveStates.add(state);
            }
            int slotBase = state.slotBase();

            Pose pose = input.pose();
            state.stepEmissionInPlace(now, pose, emitting, paused, currentFrame);
            boolean resetGpu = state.consumeGpuReset();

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
                EffectMesh.Kind kind = def.renderer() == EmitterDefinition.Renderer.RIBBON
                        ? EffectMesh.Kind.RIBBON : EffectMesh.Kind.SPRITE;
                int widthSegs = kind == EffectMesh.Kind.RIBBON ? def.widthSegments() : 1;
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
                int packedPool = poolIdx << 16;
                for (int t = 0; t < liveCand; t += JsonGpuShaders.SPRITE_WORKGROUP) {
                    spriteTilesCpu.add(emIdx);
                    spriteTilesCpu.add(packedPool | t);
                }
                pool.maxOutputInstances += liveCand;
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
        ensureParticlesBuffer(encoder, highWaterSlots);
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
        var particlesSlice = particlesBuffer.slice(0, (long) highWaterSlots * PARTICLE_STATE_BYTES);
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
        simKernel.dispatch(simBindings, simTileCount * JsonGpuShaders.SIM_WORKGROUP, 1, 1);

        // Dispatch 2/3: Unified sprite emission across ALL sprite material pools
        int spriteTileInts = spriteTilesCpu.size();
        if (spriteTileInts > 0 && totalSpriteInstances > 0) {
            long totalSpriteBytes = (long) totalSpriteInstances * EffectMesh.Kind.SPRITE.floatsPerInstance() * Float.BYTES;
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
            spriteKernel.dispatch(spriteBindings, spriteTileCount * JsonGpuShaders.SPRITE_WORKGROUP, 1, 1);
        }

        // Dispatch 3/3: Unified Catmull-Rom ribbon emission across ALL ribbon material pools
        int ribbonWorkInts = ribbonWorkCpu.size();
        if (ribbonWorkInts > 0 && totalRibbonInstances > 0) {
            long totalRibbonBytes = (long) totalRibbonInstances * EffectMesh.Kind.RIBBON.floatsPerInstance() * Float.BYTES;
            ribbonVerticesBuffer = ensureVertexMegaBuffer(ribbonVerticesBuffer, "LumenFX JSON GPU RibbonVerts", totalRibbonBytes);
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
            ribbonKernel.dispatch(ribbonBindings, ribbonEmitterCount * JsonGpuShaders.RIBBON_WORKGROUP, 1, 1);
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

    private LumenGpuBuffer ensureVertexMegaBuffer(@Nullable LumenGpuBuffer current, String label, long neededBytes) {
        long minBytes = Math.max(65536L, neededBytes);
        if (current != null && current.size() >= minBytes) return current;
        int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_VERTEX);
        long alloc = current == null ? minBytes : Math.max(minBytes, current.size() * 2L);
        if (current != null) {
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(current, Category.PARTICLE_BUFFER, usage, frameIndex);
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

    private int allocateSlots(int count) {
        IntArrayList bucket = freeSlotsBySize.get(count);
        if (bucket != null && !bucket.isEmpty()) {
            return bucket.removeInt(bucket.size() - 1);
        }
        int base = highWaterSlots;
        highWaterSlots += count;
        return base;
    }

    private void freeSlots(int base, int count) {
        IntArrayList bucket = freeSlotsBySize.get(count);
        if (bucket == null) {
            bucket = new IntArrayList(16);
            freeSlotsBySize.put(count, bucket);
        }
        bucket.add(base);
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
                    freeSlots(state.slotBase(), state.definition().maximumParticles());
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
        if (liveStates.isEmpty() && highWaterSlots > 0) {
            freeSlotsBySize.clear();
            highWaterSlots = 0;
        }
    }

    private void ensureParticlesBuffer(LumenCommandEncoder encoder, int neededSlots) {
        if (particlesBuffer != null && allocatedParticleCapacity >= neededSlots) return;
        int nextCap = Math.max(4096, Math.max(neededSlots, allocatedParticleCapacity * 2));
        long bytes = (long) nextCap * PARTICLE_STATE_BYTES;
        int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST);
        LumenGpuBuffer replacement = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                Category.PARTICLE_BUFFER, usage, bytes,
                allocBytes -> LumenGpu.getDevice().createBuffer(() -> "LumenFX JSON GPU ParticleState", usage, allocBytes));
        if (particlesBuffer != null && allocatedParticleCapacity > 0) {
            long copyBytes = (long) allocatedParticleCapacity * PARTICLE_STATE_BYTES;
            encoder.copyToBuffer(particlesBuffer.slice(0, copyBytes), replacement.slice(0, copyBytes));
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(particlesBuffer, Category.PARTICLE_BUFFER, usage, frameIndex);
        } else if (particlesBuffer != null) {
            LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(particlesBuffer, Category.PARTICLE_BUFFER, usage, frameIndex);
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
                LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(buf, Category.COMPUTE_SCRATCH, usage, frameIndex);
            }
            buf = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                    Category.COMPUTE_SCRATCH, usage, alloc,
                    allocBytes -> LumenGpu.getDevice().createBuffer(() -> label, usage, allocBytes));
        }
        ByteBuffer tmp = scratch((int) bytes);
        tmp.asFloatBuffer().put(data, 0, count);
        tmp.position(0).limit((int) bytes);
        encoder.writeToBuffer(buf.slice(0, bytes), tmp);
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
                LumenGpuResourcePool.INSTANCE.releaseTrackedExternally(buf, Category.COMPUTE_SCRATCH, usage, frameIndex);
            }
            buf = LumenGpuResourcePool.INSTANCE.acquireTrackedExternally(
                    Category.COMPUTE_SCRATCH, usage, alloc,
                    allocBytes -> LumenGpu.getDevice().createBuffer(() -> label, usage, allocBytes));
        }
        ByteBuffer tmp = scratch((int) bytes);
        tmp.asIntBuffer().put(data, 0, count);
        tmp.position(0).limit((int) bytes);
        encoder.writeToBuffer(buf.slice(0, bytes), tmp);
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
        if (simKernel != null) { simKernel.close(); simKernel = null; }
        if (spriteKernel != null) { spriteKernel.close(); spriteKernel = null; }
        if (ribbonKernel != null) { ribbonKernel.close(); ribbonKernel = null; }
        if (runtime != null) { runtime.close(); runtime = null; }
    }

    @Override
    public void close() {
        for (int i = 0, n = liveStates.size(); i < n; i++) liveStates.get(i).detachSlot();
        liveStates.clear();
        freeSlotsBySize.clear();
        highWaterSlots = 0;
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
