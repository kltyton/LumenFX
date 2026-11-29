package com.kltyton.lumenfx.runtime.gl.json;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.runtime.model.ColorCurve;
import com.kltyton.lumenfx.runtime.model.MaterialModel;
import com.kltyton.lumenfx.runtime.model.ScalarCurve;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.RendererKind;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.ShapeSpec;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.ShapeType;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.UnityShapeSpec;
import com.kltyton.lumenfx.runtime.simulation.EffectRuntimeInstance;
import com.kltyton.lumenfx.runtime.simulation.UnityEmitterRuntime;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Direct OpenGL 4.3+ GPU-driven JSON particle simulation &amp; indirect rendering engine for
 * Minecraft 1.20.1, 1.21.1, and 26.1.2.
 *
 * <p>Collapses all eligible JSON/Unity sprite and ribbon emitters into at most 3 unified
 * {@code glDispatchCompute} calls ({@code sim}, {@code emitSprites}, {@code emitRibbons}),
 * 2 vertex mega-SSBOs ({@code stride = 22 floats = 88 bytes}, directly compatible with both
 * built-in and custom GLSL material shaders), and 1 unified {@code GL_DRAW_INDIRECT_BUFFER}.</p>
 */
public final class DirectGlJsonGpuEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX");
    private static final int LUT_SCALAR_FLOATS = DirectGlJsonGpuShaders.LUT_SAMPLES * 2;
    private static final int LUT_COLOR_FLOATS = DirectGlJsonGpuShaders.LUT_SAMPLES * 8;
    private static final double ORIGIN_SHIFT_THRESHOLD = 2048.0;

    public record GpuDrawBatch(MaterialModel material, boolean hdr, boolean isRibbon,
                               int vao, long indirectByteOffset, int sortOrder) { }

    private static final class EmitterSlot {
        final UnityEmitterRuntime runtime;
        final int defIdx;
        final int slotBase;
        final int capacity;
        int spawnCursor;
        boolean needsReset = true;
        long lastSeenFrame;

        EmitterSlot(UnityEmitterRuntime runtime, int defIdx, int slotBase, int capacity) {
            this.runtime = runtime;
            this.defIdx = defIdx;
            this.slotBase = slotBase;
            this.capacity = capacity;
        }
    }

    private record PoolKey(MaterialModel material, boolean isRibbon, int atlasCols, int atlasRows, int sortOrder) { }

    private static final class MaterialPool {
        final PoolKey key;
        int maxVerts;
        int vertexBaseVerts;
        int activeIndex = -1;
        long activeFrame = -1L;

        MaterialPool(PoolKey key) {
            this.key = key;
        }
    }

    private boolean initialized;
    private boolean available;

    private int simProg;
    private int emitSpritesProg;
    private int emitRibbonsProg;

    private int frameUbo;
    private int defsSsbo;
    private long defsCapBytes;
    private int lutSsbo;
    private long lutCapBytes;
    private int particlesSsbo;
    private int particleSlotCap;
    private int emittersSsbo;
    private long emittersCapBytes;
    private int simTilesSsbo;
    private long simTilesCapBytes;
    private int spriteTilesSsbo;
    private long spriteTilesCapBytes;
    private int ribbonWorkSsbo;
    private long ribbonWorkCapBytes;
    private int poolMetaSsbo;
    private long poolMetaCapBytes;
    private int drawCmdsSsbo;
    private long drawCmdsCapBytes;
    private int spriteVertsSsbo;
    private long spriteVertsCapBytes;
    private int ribbonVertsSsbo;
    private long ribbonVertsCapBytes;
    private int spriteVao;
    private int ribbonVao;

    // Baked catalog (cached per UnityEmitterModel identity until resource reload)
    private final Map<UnityEmitterModel, Integer> defIndexByModel = new IdentityHashMap<>();
    private float[] defsCpu = new float[DirectGlJsonGpuShaders.DEF_FLOATS * 32];
    private int defCount;
    private float[] lutCpu = new float[8192];
    private int lutFloatCount;
    private boolean catalogDirty;

    // Persistent particle slot allocator
    private final Map<UnityEmitterRuntime, EmitterSlot> slotByRuntime = new IdentityHashMap<>();
    private final List<EmitterSlot> liveSlots = new ArrayList<>();
    private final List<int[]> freeRanges = new ArrayList<>(); // [base, cap]
    private int highWaterSlots;

    // Per-frame reusable scratch arrays (zero per-frame allocations in steady state)
    private float[] emittersCpu = new float[DirectGlJsonGpuShaders.EMITTER_FLOATS * 64];
    private int[] simTilesCpu = new int[512];
    private int[] spriteTilesCpu = new int[512];
    private int[] ribbonWorkCpu = new int[256];
    private int[] poolMetaCpu = new int[256];
    private int[] drawCmdsCpu = new int[256];
    private final Map<PoolKey, MaterialPool> poolMap = new LinkedHashMap<>();
    private final List<MaterialPool> activePools = new ArrayList<>();
    private final List<GpuDrawBatch> frameBatches = new ArrayList<>();

    private ByteBuffer scratchUpload;
    private final FloatBuffer frameUboBuf = MemoryUtil.memAllocFloat(20);

    private double originX, originY, originZ;
    private boolean originInitialized;
    private long frameCounter;
    private long lastFrameNanos;

    public boolean isAvailable() {
        if (!initialized) init();
        return available;
    }

    public int drawIndirectBuffer() {
        return drawCmdsSsbo;
    }

    private void init() {
        initialized = true;
        if (!DirectGlJsonGpuEligibility.isGlComputeSupported()) {
            available = false;
            return;
        }
        try {
            simProg = DirectGlJsonGpuShaders.compileComputeProgram(
                    DirectGlJsonGpuShaders.SIM_SOURCE, "LumenFXDirectJsonSim");
            emitSpritesProg = DirectGlJsonGpuShaders.compileComputeProgram(
                    DirectGlJsonGpuShaders.EMIT_SPRITES_SOURCE, "LumenFXDirectJsonEmitSprites");
            emitRibbonsProg = DirectGlJsonGpuShaders.compileComputeProgram(
                    DirectGlJsonGpuShaders.EMIT_RIBBONS_SOURCE, "LumenFXDirectJsonEmitRibbons");
            if (simProg == 0 || emitSpritesProg == 0 || emitRibbonsProg == 0) {
                disposePrograms();
                available = false;
                return;
            }
            frameUbo = GL15C.glGenBuffers();
            GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, frameUbo);
            GL15C.glBufferData(GL31C.GL_UNIFORM_BUFFER, 20L * Float.BYTES, GL15C.GL_DYNAMIC_DRAW);
            GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, 0);

            defsSsbo = GL15C.glGenBuffers();
            lutSsbo = GL15C.glGenBuffers();
            particlesSsbo = GL15C.glGenBuffers();
            emittersSsbo = GL15C.glGenBuffers();
            simTilesSsbo = GL15C.glGenBuffers();
            spriteTilesSsbo = GL15C.glGenBuffers();
            ribbonWorkSsbo = GL15C.glGenBuffers();
            poolMetaSsbo = GL15C.glGenBuffers();
            drawCmdsSsbo = GL15C.glGenBuffers();
            spriteVertsSsbo = GL15C.glGenBuffers();
            ribbonVertsSsbo = GL15C.glGenBuffers();

            spriteVao = createMegaVao(spriteVertsSsbo);
            ribbonVao = createMegaVao(ribbonVertsSsbo);
            available = true;
        } catch (RuntimeException ex) {
            LOGGER.warn("LumenFX direct OpenGL 4.3 GPU JSON particle engine unavailable, using CPU fallback: {}", ex.getMessage());
            dispose();
            initialized = true;
            available = false;
        }
    }

    private static int createMegaVao(int vbo) {
        int vao = GL30C.glGenVertexArrays();
        GL30C.glBindVertexArray(vao);
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, vbo);
        int stride = DirectGlJsonGpuShaders.VERTEX_FLOATS * Float.BYTES;
        GL20C.glEnableVertexAttribArray(0);
        GL20C.glVertexAttribPointer(0, 3, GL11C.GL_FLOAT, false, stride, 0L);
        GL20C.glEnableVertexAttribArray(1);
        GL20C.glVertexAttribPointer(1, 2, GL11C.GL_FLOAT, false, stride, 3L * Float.BYTES);
        GL20C.glEnableVertexAttribArray(2);
        GL20C.glVertexAttribPointer(2, 4, GL11C.GL_FLOAT, false, stride, 5L * Float.BYTES);
        GL20C.glEnableVertexAttribArray(3);
        GL20C.glVertexAttribPointer(3, 4, GL11C.GL_FLOAT, false, stride, 9L * Float.BYTES);
        GL20C.glEnableVertexAttribArray(4);
        GL20C.glVertexAttribPointer(4, 4, GL11C.GL_FLOAT, false, stride, 13L * Float.BYTES);
        GL20C.glEnableVertexAttribArray(5);
        GL20C.glVertexAttribPointer(5, 3, GL11C.GL_FLOAT, false, stride, 17L * Float.BYTES);
        GL20C.glEnableVertexAttribArray(6);
        GL20C.glVertexAttribPointer(6, 2, GL11C.GL_FLOAT, false, stride, 20L * Float.BYTES);
        GL30C.glBindVertexArray(0);
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, 0);
        return vao;
    }

    /**
     * Adopts eligible JSON/Unity emitters onto the GPU, executes at most 3 unified compute dispatches,
     * and returns one indirect draw descriptor per active material pool.
     */
    public List<GpuDrawBatch> stepAndEmit(List<EffectRuntimeInstance> instances,
                                          double camX, double camY, double camZ,
                                          Vector3f camRight, Vector3f camUp, Vector3f camForward,
                                          float frameTimeSeconds) {
        frameBatches.clear();
        if (!isAvailable() || instances.isEmpty()) return frameBatches;

        long nowNanos = System.nanoTime();
        float dtSeconds = lastFrameNanos == 0L ? (1.0f / 60.0f)
                : (float) Math.max(0.0, Math.min(0.1, (nowNanos - lastFrameNanos) * 1e-9));
        lastFrameNanos = nowNanos;

        long currentFrame = ++frameCounter;
        double originShiftX = 0.0, originShiftY = 0.0, originShiftZ = 0.0;
        if (!originInitialized) {
            originX = camX; originY = camY; originZ = camZ;
            originInitialized = true;
        } else if (Math.abs(camX - originX) > ORIGIN_SHIFT_THRESHOLD
                || Math.abs(camY - originY) > ORIGIN_SHIFT_THRESHOLD
                || Math.abs(camZ - originZ) > ORIGIN_SHIFT_THRESHOLD) {
            originShiftX = camX - originX;
            originShiftY = camY - originY;
            originShiftZ = camZ - originZ;
            originX = camX; originY = camY; originZ = camZ;
        }

        int activeEmitters = 0;
        int simTileInts = 0;
        int spriteTileInts = 0;
        int ribbonWorkInts = 0;
        activePools.clear();

        for (int i = 0, n = instances.size(); i < n; i++) {
            EffectRuntimeInstance inst = instances.get(i);
            List<UnityEmitterRuntime> emitters = inst.unityEmitters();
            if (emitters.isEmpty()) continue;
            EffectHandle handle = inst.handle();
            EffectHandle.Snapshot snap = handle.snapshot();
            boolean stopping = handle.isStopping();
            EffectHandle.Pose pose = snap.pose();
            Vec3 pos = pose.position();
            float relX = (float) (pos.x - originX);
            float relY = (float) (pos.y - originY);
            float relZ = (float) (pos.z - originZ);

            for (int e = 0, en = emitters.size(); e < en; e++) {
                UnityEmitterRuntime u = emitters.get(e);
                UnityEmitterModel spec = u.spec;
                if (!DirectGlJsonGpuEligibility.isEligible(spec)) continue;

                EmitterSlot slot = slotByRuntime.get(u);
                if (slot == null) {
                    int defIdx = registerDefinition(spec);
                    int cap = spec.maxParticles();
                    int base = allocateSlots(cap);
                    slot = new EmitterSlot(u, defIdx, base, cap);
                    slotByRuntime.put(u, slot);
                    liveSlots.add(slot);
                    u.markGpuManaged(true);
                }
                slot.lastSeenFrame = currentFrame;

                float simDt = (float) (dtSeconds * spec.simulationSpeed());
                int spawnCount = u.stepGpuEmission(snap, dtSeconds, stopping);
                int spawnStart = slot.spawnCursor;
                if (spawnCount > 0) {
                    slot.spawnCursor = (slot.spawnCursor + spawnCount) % slot.capacity;
                }

                int emIdx = activeEmitters++;
                int eBase = emIdx * DirectGlJsonGpuShaders.EMITTER_FLOATS;
                if (eBase + DirectGlJsonGpuShaders.EMITTER_FLOATS > emittersCpu.length) {
                    emittersCpu = Arrays.copyOf(emittersCpu, Math.max(emittersCpu.length * 2, eBase + DirectGlJsonGpuShaders.EMITTER_FLOATS));
                }
                emittersCpu[eBase + 0] = Float.intBitsToFloat(slot.defIdx);
                emittersCpu[eBase + 1] = Float.intBitsToFloat(slot.capacity);
                emittersCpu[eBase + 2] = Float.intBitsToFloat(slot.slotBase);
                emittersCpu[eBase + 3] = Float.intBitsToFloat(spawnStart);
                emittersCpu[eBase + 4] = Float.intBitsToFloat(spawnCount);
                int frameSeed = (int) (currentFrame * 0x9E3779B9L) ^ System.identityHashCode(u);
                emittersCpu[eBase + 5] = Float.intBitsToFloat(frameSeed);
                emittersCpu[eBase + 6] = (float) u.gpuElapsed();
                emittersCpu[eBase + 7] = u.gpuNormalizedCycle();
                emittersCpu[eBase + 8] = relX;
                emittersCpu[eBase + 9] = relY;
                emittersCpu[eBase + 10] = relZ;
                emittersCpu[eBase + 11] = pose.x();
                emittersCpu[eBase + 12] = pose.y();
                emittersCpu[eBase + 13] = pose.z();
                emittersCpu[eBase + 14] = pose.w();
                emittersCpu[eBase + 15] = pose.scaleX();
                emittersCpu[eBase + 16] = pose.scaleY();
                emittersCpu[eBase + 17] = pose.scaleZ();
                emittersCpu[eBase + 18] = snap.red();
                emittersCpu[eBase + 19] = snap.green();
                emittersCpu[eBase + 20] = snap.blue();
                emittersCpu[eBase + 21] = snap.alpha();
                emittersCpu[eBase + 22] = simDt;
                emittersCpu[eBase + 23] = slot.needsReset ? 1f : 0f;
                slot.needsReset = false;

                var md = spec.materialData();
                emittersCpu[eBase + 24] = md != null ? md.x().evaluate(0f, 0f) : 0f;
                emittersCpu[eBase + 25] = md != null ? md.y().evaluate(0f, 0f) : 0f;
                emittersCpu[eBase + 26] = md != null ? md.z().evaluate(0f, 0f) : 0f;
                emittersCpu[eBase + 27] = md != null ? md.w().evaluate(0f, 0f) : 0f;

                var uv0 = spec.ribbonConfig().uv0();
                emittersCpu[eBase + 28] = uv0.scaleU();
                emittersCpu[eBase + 29] = uv0.scaleV();
                emittersCpu[eBase + 30] = uv0.offsetU();
                emittersCpu[eBase + 31] = uv0.offsetV();

                // Register simulation tiles (64 slots per tile)
                for (int off = 0; off < slot.capacity; off += DirectGlJsonGpuShaders.SIM_WORKGROUP) {
                    if (simTileInts + 2 > simTilesCpu.length) {
                        simTilesCpu = Arrays.copyOf(simTilesCpu, simTilesCpu.length * 2);
                    }
                    simTilesCpu[simTileInts++] = emIdx;
                    simTilesCpu[simTileInts++] = off;
                }

                // Assign material pool
                boolean isRibbon = spec.renderer() == RendererKind.RIBBON;
                PoolKey pKey = new PoolKey(spec.material(), isRibbon,
                        Math.max(1, spec.atlasColumns()), Math.max(1, spec.atlasRows()), spec.sortOrder());
                MaterialPool pool = poolMap.get(pKey);
                if (pool == null) {
                    pool = new MaterialPool(pKey);
                    poolMap.put(pKey, pool);
                }
                if (pool.activeFrame != currentFrame) {
                    pool.activeFrame = currentFrame;
                    pool.activeIndex = activePools.size();
                    pool.maxVerts = 0;
                    activePools.add(pool);
                }
                int poolIdx = pool.activeIndex;
                if (isRibbon) {
                    int maxSegs = Math.min(255, Math.max(0, slot.capacity - 1));
                    pool.maxVerts += maxSegs * 6;
                    if (ribbonWorkInts + 2 > ribbonWorkCpu.length) {
                        ribbonWorkCpu = Arrays.copyOf(ribbonWorkCpu, ribbonWorkCpu.length * 2);
                    }
                    ribbonWorkCpu[ribbonWorkInts++] = emIdx;
                    ribbonWorkCpu[ribbonWorkInts++] = poolIdx;
                } else {
                    pool.maxVerts += slot.capacity * 6;
                    for (int off = 0; off < slot.capacity; off += DirectGlJsonGpuShaders.SPRITE_WORKGROUP) {
                        if (spriteTileInts + 2 > spriteTilesCpu.length) {
                            spriteTilesCpu = Arrays.copyOf(spriteTilesCpu, spriteTilesCpu.length * 2);
                        }
                        spriteTilesCpu[spriteTileInts++] = emIdx;
                        spriteTilesCpu[spriteTileInts++] = (poolIdx << 16) | (off & 0xffff);
                    }
                }
            }
        }

        reclaimStaleSlots(currentFrame, activeEmitters);
        int poolCount = activePools.size();
        if (activeEmitters == 0 || simTileInts == 0 || poolCount == 0) {
            return frameBatches;
        }

        // Lay out unified sprite & ribbon mega-buffers and DrawArraysIndirectCommand buffer
        if (poolCount * 4 > poolMetaCpu.length) {
            int newLen = Math.max(poolMetaCpu.length * 2, poolCount * 4);
            poolMetaCpu = new int[newLen];
            drawCmdsCpu = new int[newLen];
        }
        int totalSpriteVerts = 0;
        int totalRibbonVerts = 0;
        for (int p = 0; p < poolCount; p++) {
            MaterialPool pool = activePools.get(p);
            if (pool.key.isRibbon()) {
                pool.vertexBaseVerts = totalRibbonVerts;
                totalRibbonVerts += pool.maxVerts;
            } else {
                pool.vertexBaseVerts = totalSpriteVerts;
                totalSpriteVerts += pool.maxVerts;
            }
            int mo = p * 4;
            poolMetaCpu[mo + 0] = pool.vertexBaseVerts;
            poolMetaCpu[mo + 1] = pool.maxVerts;
            poolMetaCpu[mo + 2] = mo; // drawCmd base uint index
            poolMetaCpu[mo + 3] = (pool.key.atlasCols() & 0xffff) | ((pool.key.atlasRows() & 0xffff) << 16);

            // DrawArraysIndirectCommand: { count=0, instanceCount=1, first=vertexBaseVerts, baseInstance=0 }
            drawCmdsCpu[mo + 0] = 0;
            drawCmdsCpu[mo + 1] = 1;
            drawCmdsCpu[mo + 2] = pool.vertexBaseVerts;
            drawCmdsCpu[mo + 3] = 0;
        }

        // Upload dirty catalog & per-frame compact buffers
        if (catalogDirty) {
            defsCapBytes = uploadFloats(defsSsbo, defsCapBytes, defsCpu, defCount * DirectGlJsonGpuShaders.DEF_FLOATS);
            lutCapBytes = uploadFloats(lutSsbo, lutCapBytes, lutCpu, lutFloatCount);
            catalogDirty = false;
        }
        ensureParticlesCapacity(highWaterSlots);
        emittersCapBytes = uploadFloats(emittersSsbo, emittersCapBytes, emittersCpu, activeEmitters * DirectGlJsonGpuShaders.EMITTER_FLOATS);
        simTilesCapBytes = uploadInts(simTilesSsbo, simTilesCapBytes, simTilesCpu, simTileInts);
        poolMetaCapBytes = uploadInts(poolMetaSsbo, poolMetaCapBytes, poolMetaCpu, poolCount * 4);
        drawCmdsCapBytes = uploadInts(drawCmdsSsbo, drawCmdsCapBytes, drawCmdsCpu, poolCount * 4);

        int simTileCount = simTileInts / 2;
        int spriteTileCount = spriteTileInts / 2;
        int ribbonEmitterCount = ribbonWorkInts / 2;

        // Upload FrameUniforms UBO (binding 0)
        frameUboBuf.clear();
        frameUboBuf.put((float) (camX - originX)).put((float) (camY - originY)).put((float) (camZ - originZ)).put(frameTimeSeconds);
        frameUboBuf.put(camRight.x).put(camRight.y).put(camRight.z).put(dtSeconds);
        frameUboBuf.put(camUp.x).put(camUp.y).put(camUp.z).put((float) originShiftX);
        frameUboBuf.put(camForward.x).put(camForward.y).put(camForward.z).put((float) originShiftY);
        frameUboBuf.put((float) originShiftZ).put((float) simTileCount).put((float) spriteTileCount).put((float) ribbonEmitterCount);
        frameUboBuf.flip();
        GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, frameUbo);
        GL15C.glBufferSubData(GL31C.GL_UNIFORM_BUFFER, 0L, frameUboBuf);

        // Bind shared bindings 0..4 ONCE for all 3 dispatches!
        GL30C.glBindBufferBase(GL31C.GL_UNIFORM_BUFFER, 0, frameUbo);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, defsSsbo);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, emittersSsbo);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, particlesSsbo);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 4, lutSsbo);

        // Dispatch 1/3: Unified simulation across all active emitter tiles
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, simTilesSsbo);
        GL20C.glUseProgram(simProg);
        GL43C.glDispatchCompute(simTileCount, 1, 1);
        GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

        // Bind shared output bindings 7..8 for emission dispatches
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 7, drawCmdsSsbo);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 8, poolMetaSsbo);

        // Dispatch 2/3: Unified sprite emission across ALL sprite pools
        if (spriteTileCount > 0 && totalSpriteVerts > 0) {
            long neededBytes = (long) totalSpriteVerts * DirectGlJsonGpuShaders.VERTEX_FLOATS * Float.BYTES;
            spriteVertsCapBytes = ensureBufferBytes(spriteVertsSsbo, spriteVertsCapBytes, neededBytes);
            spriteTilesCapBytes = uploadInts(spriteTilesSsbo, spriteTilesCapBytes, spriteTilesCpu, spriteTileInts);
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, spriteTilesSsbo);
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, spriteVertsSsbo);
            GL20C.glUseProgram(emitSpritesProg);
            GL43C.glDispatchCompute(spriteTileCount, 1, 1);
        }

        // Dispatch 3/3: Unified ribbon emission across ALL ribbon pools
        if (ribbonEmitterCount > 0 && totalRibbonVerts > 0) {
            long neededBytes = (long) totalRibbonVerts * DirectGlJsonGpuShaders.VERTEX_FLOATS * Float.BYTES;
            ribbonVertsCapBytes = ensureBufferBytes(ribbonVertsSsbo, ribbonVertsCapBytes, neededBytes);
            ribbonWorkCapBytes = uploadInts(ribbonWorkSsbo, ribbonWorkCapBytes, ribbonWorkCpu, ribbonWorkInts);
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, ribbonWorkSsbo);
            GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, ribbonVertsSsbo);
            GL20C.glUseProgram(emitRibbonsProg);
            GL43C.glDispatchCompute(ribbonEmitterCount, 1, 1);
        }

        // Single barrier making emitted vertices & indirect draw commands visible to vertex fetch + draw indirect
        GL42C.glMemoryBarrier(GL42C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL42C.GL_COMMAND_BARRIER_BIT);

        for (int p = 0; p < poolCount; p++) {
            MaterialPool pool = activePools.get(p);
            if (pool.maxVerts <= 0) continue;
            frameBatches.add(new GpuDrawBatch(
                    pool.key.material(),
                    pool.key.material().hdr(),
                    pool.key.isRibbon(),
                    pool.key.isRibbon() ? ribbonVao : spriteVao,
                    (long) p * 16L,
                    pool.key.sortOrder()
            ));
        }

        return frameBatches;
    }

    private int registerDefinition(UnityEmitterModel spec) {
        Integer existing = defIndexByModel.get(spec);
        if (existing != null) return existing;

        int idx = defCount++;
        int dBase = idx * DirectGlJsonGpuShaders.DEF_FLOATS;
        if (dBase + DirectGlJsonGpuShaders.DEF_FLOATS > defsCpu.length) {
            defsCpu = Arrays.copyOf(defsCpu, Math.max(defsCpu.length * 2, dBase + DirectGlJsonGpuShaders.DEF_FLOATS));
        }

        double[] vMin = spec.velocityMin();
        double[] vMax = spec.velocityMax();
        double[] sDir = spec.startDirection();
        double[] acc = spec.acceleration();
        double[] nStr = spec.noiseStrength();
        float[] tint = spec.tint();
        ShapeSpec sh = spec.shape();
        UnityShapeSpec us = sh.unity();

        defsCpu[dBase + 0] = (float) vMin[0];
        defsCpu[dBase + 1] = (float) vMin[1];
        defsCpu[dBase + 2] = (float) vMin[2];
        defsCpu[dBase + 3] = (float) vMax[0];
        defsCpu[dBase + 4] = (float) vMax[1];
        defsCpu[dBase + 5] = (float) vMax[2];
        defsCpu[dBase + 6] = (float) sDir[0];
        defsCpu[dBase + 7] = (float) sDir[1];
        defsCpu[dBase + 8] = (float) sDir[2];
        defsCpu[dBase + 9] = (float) acc[0];
        defsCpu[dBase + 10] = (float) acc[1];
        defsCpu[dBase + 11] = (float) acc[2];
        defsCpu[dBase + 12] = (float) nStr[0];
        defsCpu[dBase + 13] = (float) nStr[1];
        defsCpu[dBase + 14] = (float) nStr[2];
        defsCpu[dBase + 15] = (float) spec.noiseFrequency();
        defsCpu[dBase + 16] = tint[0];
        defsCpu[dBase + 17] = tint[1];
        defsCpu[dBase + 18] = tint[2];
        defsCpu[dBase + 19] = tint[3];
        defsCpu[dBase + 20] = Float.intBitsToFloat(shapeTypeCode(sh.type()));
        defsCpu[dBase + 21] = sh.surface() ? 1f : 0f;
        defsCpu[dBase + 22] = (float) sh.sizeX();
        defsCpu[dBase + 23] = (float) sh.sizeY();
        defsCpu[dBase + 24] = (float) sh.sizeZ();
        defsCpu[dBase + 25] = (float) sh.angle();
        defsCpu[dBase + 26] = us != null ? 1f : 0f;
        defsCpu[dBase + 27] = us != null ? (float) us.posX() : 0f;
        defsCpu[dBase + 28] = us != null ? (float) us.posY() : 0f;
        defsCpu[dBase + 29] = us != null ? (float) us.posZ() : 0f;
        if (us != null) {
            float qLen = (float) Math.sqrt(us.rotX() * us.rotX() + us.rotY() * us.rotY() + us.rotZ() * us.rotZ() + us.rotW() * us.rotW());
            float qInv = qLen > 1e-6f ? (1f / qLen) : 1f;
            defsCpu[dBase + 30] = us.rotX() * qInv;
            defsCpu[dBase + 31] = us.rotY() * qInv;
            defsCpu[dBase + 32] = us.rotZ() * qInv;
            defsCpu[dBase + 33] = qLen > 1e-6f ? (us.rotW() * qInv) : 1f;
            defsCpu[dBase + 34] = (float) us.radiusThickness();
            defsCpu[dBase + 35] = (float) us.randomDirection();
            defsCpu[dBase + 36] = (float) us.sphericalDirection();
            defsCpu[dBase + 37] = (float) us.arcRadians();
            defsCpu[dBase + 38] = (float) us.donutRing();
            defsCpu[dBase + 39] = (float) us.donutTube();
            defsCpu[dBase + 40] = (float) us.boxThickX();
            defsCpu[dBase + 41] = (float) us.boxThickY();
            defsCpu[dBase + 42] = (float) us.boxThickZ();
        } else {
            defsCpu[dBase + 33] = 1f;
        }

        defsCpu[dBase + 43] = Float.intBitsToFloat(bakeScalarCurve(spec.lifetime()));
        defsCpu[dBase + 44] = Float.intBitsToFloat(bakeScalarCurve(spec.startSpeed()));
        defsCpu[dBase + 45] = Float.intBitsToFloat(bakeScalarCurve(spec.width()));
        defsCpu[dBase + 46] = Float.intBitsToFloat(bakeScalarCurve(spec.height()));
        defsCpu[dBase + 47] = Float.intBitsToFloat(bakeScalarCurve(spec.rotation()));
        defsCpu[dBase + 48] = Float.intBitsToFloat(bakeScalarCurve(spec.angularVelocity()));
        defsCpu[dBase + 49] = Float.intBitsToFloat(bakeColorCurve(spec.startColor()));
        defsCpu[dBase + 50] = Float.intBitsToFloat(bakeScalarCurve(spec.sizeOverLife()));
        defsCpu[dBase + 51] = Float.intBitsToFloat(bakeColorCurve(spec.colorOverLife()));
        defsCpu[dBase + 52] = Float.intBitsToFloat(bakeScalarCurve(spec.drag()));
        int forceBase = bakeScalarCurve(spec.forceOverLife()[0]);
        bakeScalarCurve(spec.forceOverLife()[1]);
        bakeScalarCurve(spec.forceOverLife()[2]);
        defsCpu[dBase + 53] = Float.intBitsToFloat(forceBase);
        int velBase = bakeScalarCurve(spec.velocityOverLife()[0]);
        bakeScalarCurve(spec.velocityOverLife()[1]);
        bakeScalarCurve(spec.velocityOverLife()[2]);
        defsCpu[dBase + 54] = Float.intBitsToFloat(velBase);
        defsCpu[dBase + 55] = Float.intBitsToFloat(bakeScalarCurve(spec.atlasFrame()));

        defIndexByModel.put(spec, idx);
        catalogDirty = true;
        return idx;
    }

    private int bakeScalarCurve(ScalarCurve curve) {
        int base = lutFloatCount;
        ensureLutCapacity(base + LUT_SCALAR_FLOATS);
        for (int i = 0; i < DirectGlJsonGpuShaders.LUT_SAMPLES; i++) {
            float t = (float) i / (DirectGlJsonGpuShaders.LUT_SAMPLES - 1);
            lutCpu[base + i * 2] = curve.evaluate(t, 0f);
            lutCpu[base + i * 2 + 1] = curve.evaluate(t, 1f);
        }
        lutFloatCount = base + LUT_SCALAR_FLOATS;
        return base;
    }

    private int bakeColorCurve(ColorCurve curve) {
        int base = lutFloatCount;
        ensureLutCapacity(base + LUT_COLOR_FLOATS);
        float[] lo = new float[4];
        float[] hi = new float[4];
        for (int i = 0; i < DirectGlJsonGpuShaders.LUT_SAMPLES; i++) {
            float t = (float) i / (DirectGlJsonGpuShaders.LUT_SAMPLES - 1);
            curve.evaluate(t, 0f, lo);
            curve.evaluate(t, 1f, hi);
            int o = base + i * 8;
            lutCpu[o + 0] = lo[0]; lutCpu[o + 1] = lo[1]; lutCpu[o + 2] = lo[2]; lutCpu[o + 3] = lo[3];
            lutCpu[o + 4] = hi[0]; lutCpu[o + 5] = hi[1]; lutCpu[o + 6] = hi[2]; lutCpu[o + 7] = hi[3];
        }
        lutFloatCount = base + LUT_COLOR_FLOATS;
        return base;
    }

    private void ensureLutCapacity(int needed) {
        if (needed > lutCpu.length) {
            lutCpu = Arrays.copyOf(lutCpu, Math.max(lutCpu.length * 2, needed));
        }
    }

    private static int shapeTypeCode(ShapeType type) {
        return switch (type) {
            case POINT -> 0;
            case BOX -> 1;
            case BOX_EDGE -> 2;
            case SPHERE -> 3;
            case HEMISPHERE -> 4;
            case CONE -> 5;
            case CYLINDER -> 6;
            case CIRCLE -> 7;
            case EDGE -> 8;
            case DONUT -> 9;
            default -> 0;
        };
    }

    private int allocateSlots(int capacity) {
        for (int i = 0; i < freeRanges.size(); i++) {
            int[] range = freeRanges.get(i);
            if (range[1] >= capacity) {
                int base = range[0];
                if (range[1] == capacity) {
                    freeRanges.remove(i);
                } else {
                    range[0] += capacity;
                    range[1] -= capacity;
                }
                return base;
            }
        }
        int base = highWaterSlots;
        highWaterSlots += capacity;
        return base;
    }

    private void reclaimStaleSlots(long currentFrame, int activeCount) {
        int n = liveSlots.size();
        if (n == 0 || n <= activeCount) return;
        for (int i = n - 1; i >= 0; i--) {
            EmitterSlot slot = liveSlots.get(i);
            if (slot.lastSeenFrame != currentFrame) {
                slotByRuntime.remove(slot.runtime);
                freeRanges.add(new int[]{slot.slotBase, slot.capacity});
                int last = liveSlots.size() - 1;
                if (i != last) liveSlots.set(i, liveSlots.get(last));
                liveSlots.remove(last);
            }
        }
        if (liveSlots.isEmpty()) {
            freeRanges.clear();
            highWaterSlots = 0;
        }
    }

    private void ensureParticlesCapacity(int neededSlots) {
        if (neededSlots <= particleSlotCap) return;
        int nextCap = Math.max(Math.max(4096, neededSlots), particleSlotCap * 2);
        long oldBytes = (long) particleSlotCap * DirectGlJsonGpuShaders.PARTICLE_FLOATS * Float.BYTES;
        long newBytes = (long) nextCap * DirectGlJsonGpuShaders.PARTICLE_FLOATS * Float.BYTES;
        int newBuf = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, newBuf);
        GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, newBytes, GL15C.GL_DYNAMIC_DRAW);
        if (oldBytes > 0 && particlesSsbo != 0) {
            GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, particlesSsbo);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, newBuf);
            GL31C.glCopyBufferSubData(GL31C.GL_COPY_READ_BUFFER, GL31C.GL_COPY_WRITE_BUFFER, 0L, 0L, oldBytes);
            GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, 0);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, 0);
        }
        if (particlesSsbo != 0) GL15C.glDeleteBuffers(particlesSsbo);
        particlesSsbo = newBuf;
        particleSlotCap = nextCap;
    }

    private long ensureBufferBytes(int bufferId, long currentCap, long neededBytes) {
        long minBytes = Math.max(4096L, neededBytes);
        if (currentCap >= minBytes) return currentCap;
        long nextCap = Math.max(minBytes, currentCap * 2L);
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, bufferId);
        GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, nextCap, GL15C.GL_DYNAMIC_DRAW);
        return nextCap;
    }

    private long uploadFloats(int bufferId, long currentCap, float[] data, int count) {
        if (count <= 0) return currentCap;
        long bytes = (long) count * Float.BYTES;
        long cap = ensureBufferBytes(bufferId, currentCap, bytes);
        ByteBuffer buf = scratchBuffer((int) bytes);
        FloatBuffer fb = buf.asFloatBuffer();
        fb.put(data, 0, count);
        buf.limit((int) bytes).position(0);
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, bufferId);
        GL15C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, buf);
        return cap;
    }

    private long uploadInts(int bufferId, long currentCap, int[] data, int count) {
        if (count <= 0) return currentCap;
        long bytes = (long) count * Integer.BYTES;
        long cap = ensureBufferBytes(bufferId, currentCap, bytes);
        ByteBuffer buf = scratchBuffer((int) bytes);
        IntBuffer ib = buf.asIntBuffer();
        ib.put(data, 0, count);
        buf.limit((int) bytes).position(0);
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, bufferId);
        GL15C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0L, buf);
        return cap;
    }

    private ByteBuffer scratchBuffer(int bytes) {
        if (scratchUpload == null || scratchUpload.capacity() < bytes) {
            if (scratchUpload != null) MemoryUtil.memFree(scratchUpload);
            scratchUpload = MemoryUtil.memAlloc(Math.max(65536, bytes * 2)).order(ByteOrder.nativeOrder());
        }
        scratchUpload.clear();
        return scratchUpload;
    }

    public void clear() {
        defIndexByModel.clear();
        defCount = 0;
        lutFloatCount = 0;
        catalogDirty = false;
        slotByRuntime.clear();
        liveSlots.clear();
        freeRanges.clear();
        highWaterSlots = 0;
        poolMap.clear();
        activePools.clear();
        frameBatches.clear();
        originInitialized = false;
        lastFrameNanos = 0L;
    }

    private void disposePrograms() {
        if (simProg != 0) { GL20C.glDeleteProgram(simProg); simProg = 0; }
        if (emitSpritesProg != 0) { GL20C.glDeleteProgram(emitSpritesProg); emitSpritesProg = 0; }
        if (emitRibbonsProg != 0) { GL20C.glDeleteProgram(emitRibbonsProg); emitRibbonsProg = 0; }
    }

    public void dispose() {
        clear();
        disposePrograms();
        int[] bufs = { frameUbo, defsSsbo, lutSsbo, particlesSsbo, emittersSsbo, simTilesSsbo,
                spriteTilesSsbo, ribbonWorkSsbo, poolMetaSsbo, drawCmdsSsbo, spriteVertsSsbo, ribbonVertsSsbo };
        for (int b : bufs) {
            if (b != 0) GL15C.glDeleteBuffers(b);
        }
        frameUbo = defsSsbo = lutSsbo = particlesSsbo = emittersSsbo = simTilesSsbo = 0;
        spriteTilesSsbo = ribbonWorkSsbo = poolMetaSsbo = drawCmdsSsbo = spriteVertsSsbo = ribbonVertsSsbo = 0;
        defsCapBytes = lutCapBytes = emittersCapBytes = simTilesCapBytes = spriteTilesCapBytes = 0;
        ribbonWorkCapBytes = poolMetaCapBytes = drawCmdsCapBytes = spriteVertsCapBytes = ribbonVertsCapBytes = 0;
        particleSlotCap = 0;
        if (spriteVao != 0) { GL30C.glDeleteVertexArrays(spriteVao); spriteVao = 0; }
        if (ribbonVao != 0) { GL30C.glDeleteVertexArrays(ribbonVao); ribbonVao = 0; }
        if (scratchUpload != null) { MemoryUtil.memFree(scratchUpload); scratchUpload = null; }
        initialized = false;
        available = false;
    }
}
