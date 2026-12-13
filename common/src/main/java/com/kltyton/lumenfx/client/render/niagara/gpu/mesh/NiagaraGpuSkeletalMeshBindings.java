package com.kltyton.lumenfx.client.render.niagara.gpu.mesh;

import com.google.gson.JsonObject;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuPrograms;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraShaders;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.NiagaraSkeletalGpuSnapshot;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.NiagaraSkeletalGpuSnapshot.Buffer;
import com.kltyton.lumenfx.effect.niagara.mesh.NiagaraSkeletalGpuLayout;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import com.kltyton.lumenfx.effect.render.mesh.SkeletalMeshAsset;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** Owns the skeletal shader buffers on the render thread and binds the queued step's pose. */
public final class NiagaraGpuSkeletalMeshBindings implements AutoCloseable {
    private static final int STORAGE_USAGE = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST);
    private static final int MAX_POOLED_BUFFERS = 96;
    private static final long MAX_POOLED_BYTES = 16L * 1024L * 1024L;
    private static final int MAX_SCRATCH_BYTES = 2 * 1024 * 1024;
    private static final Map<Long, ArrayDeque<LumenGpuBuffer>> BUFFER_POOL = new HashMap<>();
    private static @Nullable Object poolDeviceHandle;
    private static int pooledBufferCount;
    private static long pooledBufferBytes;
    private static @Nullable ByteBuffer renderScratch;

    private record Uploaded(LumenGpuBuffer buffer, @Nullable Object identity) { }

    private static final class Binding {
        final String key, original;
        final Map<String, Buffer> declared = new LinkedHashMap<>();
        final Map<String, Uploaded> buffers = new HashMap<>();
        @Nullable NiagaraSkeletalGpuSnapshot snapshot;

        Binding(String key, String original) {
            this.key = key;
            this.original = original;
        }
    }

    private final NiagaraGpuPrograms programs;
    private final NiagaraSkeletalGpuLayout layout;
    private final Map<String, Binding> bindings;
    private final Map<String, Binding> storageOwners;

    public NiagaraGpuSkeletalMeshBindings(NiagaraGpuPrograms programs, PreparedNiagaraShaders shaders, JsonObject program) {
        this.programs = programs;
        layout = NiagaraSkeletalGpuLayout.read(program);
        var reflected = new HashSet<String>();
        for (var stage : shaders.stages().values()) for (var variant : stage.values())
            for (var descriptor : variant.shader().bindings())
                if (descriptor instanceof ShaderBinding.StorageBuffer storage) reflected.add(storage.name());
        var symbols = new LinkedHashMap<String, Binding>();
        var owners = new LinkedHashMap<String, Binding>();
        for (var entry : program.getAsJsonArray("interfaces")) {
            var source = entry.getAsJsonObject();
            if (!source.get("class").getAsString().equals("NiagaraDataInterfaceSkeletalMesh") || !source.has("shader_symbol")) continue;
            String symbol = source.get("shader_symbol").getAsString();
            var binding = new Binding(SourceNames.canonical(source.get("compile_name").getAsString()), source.get("interface_id").getAsString());
            if (symbols.putIfAbsent(symbol, binding) != null)
                throw new IllegalArgumentException("Duplicate Niagara skeletal mesh shader symbol: " + symbol);
            for (Buffer field : Buffer.values()) {
                String name = symbol + "_" + field.member();
                if (!reflected.contains(name)) continue;
                binding.declared.put(name, field);
                owners.put(name, binding);
            }
        }
        bindings = Map.copyOf(symbols);
        storageOwners = Map.copyOf(owners);
    }

    public void beginTick(LumenCommandEncoder encoder, Map<String, String> selections, Map<String, NiagaraSkeletalGpuSnapshot> snapshots) {
        for (var binding : bindings.values()) {
            String id = selections.getOrDefault(binding.key, binding.original);
            var snapshot = Objects.requireNonNull(snapshots.get(id), "Skeletal Mesh Reader was not published for the GPU step: " + id);
            for (var field : binding.declared.entrySet()) upload(encoder, binding, snapshot, field.getKey(), field.getValue());
            binding.snapshot = snapshot;
        }
    }

    private void upload(LumenCommandEncoder encoder, Binding binding, NiagaraSkeletalGpuSnapshot snapshot, String name, Buffer field) {
        var identity = snapshot.bufferIdentity(field);
        var existing = binding.buffers.get(name);
        if (existing != null && existing.identity() == identity) return;
        long size = snapshot.size(field, layout);
        if (size > programs.runtime().maxStorageBufferBytes())
            throw new IllegalArgumentException("Niagara skeletal mesh buffer exceeds device capacity: " + name);
        int byteCount = Math.toIntExact(size);
        boolean useScratch = byteCount <= MAX_SCRATCH_BYTES;
        ByteBuffer bytes = useScratch ? acquireScratch(byteCount)
                : MemoryUtil.memAlloc(byteCount).order(ByteOrder.LITTLE_ENDIAN);
        try {
            snapshot.write(field, bytes, layout);
            bytes.flip();
            if (field.dynamic() && existing != null && existing.buffer().size() == size) {
                encoder.writeToBuffer(existing.buffer().slice(), bytes);
                binding.buffers.put(name, new Uploaded(existing.buffer(), identity));
            } else {
                var pooled = pollPooledBuffer(size);
                LumenGpuBuffer replacement;
                if (pooled != null) {
                    encoder.writeToBuffer(pooled.slice(), bytes);
                    replacement = pooled;
                } else {
                    replacement = LumenGpu.getDevice().createBuffer(() -> name, STORAGE_USAGE, bytes);
                }
                binding.buffers.put(name, new Uploaded(replacement, identity));
                if (existing != null) recycleBuffer(existing.buffer());
            }
        } finally {
            if (!useScratch) MemoryUtil.memFree(bytes);
        }
    }

    /**
     * Pre-allocates skeletal storage GPU buffers and staging scratch on the render thread for all resident
     * LODs of the given meshes so the first gameplay tick avoids synchronous {@code createBuffer} / native
     * memory allocation stalls.
     */
    public static int prewarm(Collection<SkeletalMeshAsset> meshes) {
        if (meshes == null || meshes.isEmpty() || !LumenGpu.isOnRenderThread()) return 0;
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        ensurePoolDevice(device.nativeHandle());
        long maxStorage = device.getDeviceInfo().limits().maxMemoryAllocationSize();
        if (maxStorage <= 0L) maxStorage = MAX_POOLED_BYTES;
        var targets = new LinkedHashMap<Long, Integer>();
        int maxScratchNeeded = 0;
        for (var mesh : meshes) {
            if (mesh == null) continue;
            var resident = mesh.resident();
            int boneCount = mesh.bones().size();
            int socketCount = mesh.sockets().size();
            for (int lodIndex = 0; lodIndex < mesh.lods().size(); lodIndex++) {
                var lod = resident.get(mesh, lodIndex);
                if (lod == null || !lod.resident() || lod.geometry() == null) continue;
                var geometry = lod.geometry();
                int vertices = geometry.vertexCount();
                int indices = geometry.indexCount();
                int uvCount = geometry.textureCoordinateCount();
                int sectionBones = 0;
                for (var section : lod.sections()) sectionBones += section.boneMap().size();
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, indices) * 4L, 1, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, vertices * 3L) * 4L, 1, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, vertices * 2L) * 16L, 1, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, (long) vertices * uvCount) * 8L, 1, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, vertices) * 16L, 1, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, vertices) * 4L, 1, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, (sectionBones + 1L) * 3L) * 16L, 2, maxStorage));
                maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, ((long) boneCount + socketCount) * 3L) * 16L, 2, maxStorage));
                var skin = lod.skinWeightBuffer();
                if (skin != null) {
                    long weightElements = (long) skin.weights().influenceCount() * (skin.indexBytes() + skin.weightBytes())
                            / (skin.unlimited() ? 1 : Integer.BYTES);
                    maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, weightElements) * 4L, 1, maxStorage));
                    if (skin.unlimited()) {
                        maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, vertices) * 4L, 1, maxStorage));
                    }
                }
                if (lod.supportsUniformlyDistributedSampling() && indices != 0 && lod.areaSampler().size() == indices / 3) {
                    long triangles = indices / 3L;
                    maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, triangles) * 4L, 1, maxStorage));
                    maxScratchNeeded = Math.max(maxScratchNeeded, recordPrewarmSize(targets, Math.max(1L, triangles * 2L) * 4L, 1, maxStorage));
                }
            }
        }
        if (maxScratchNeeded > 0) {
            acquireScratch(Math.min(maxScratchNeeded, MAX_SCRATCH_BYTES));
        }
        int allocated = 0;
        for (var entry : targets.entrySet()) {
            long bytes = entry.getKey();
            int desired = entry.getValue();
            var queue = BUFFER_POOL.computeIfAbsent(bytes, ignored -> new ArrayDeque<>());
            while (queue.size() < desired && pooledBufferCount < MAX_POOLED_BUFFERS
                    && pooledBufferBytes + bytes <= MAX_POOLED_BYTES) {
                int slot = pooledBufferCount;
                queue.addLast(device.createBuffer(() -> "Niagara.Skeletal.Pool." + bytes + "." + slot, STORAGE_USAGE, bytes));
                pooledBufferCount++;
                pooledBufferBytes += bytes;
                allocated++;
            }
        }
        return allocated;
    }

    /** Releases all prewarmed/pooled skeletal GPU storage buffers and staging scratch on reload or teardown. */
    public static void clearPrewarmedPool() {
        for (var queue : BUFFER_POOL.values()) {
            for (var buffer : queue) closeQuietly(buffer);
            queue.clear();
        }
        BUFFER_POOL.clear();
        pooledBufferCount = 0;
        pooledBufferBytes = 0L;
        poolDeviceHandle = null;
        if (renderScratch != null) {
            MemoryUtil.memFree(renderScratch);
            renderScratch = null;
        }
    }

    private static int recordPrewarmSize(Map<Long, Integer> targets, long bytes, int count, long maxStorage) {
        if (bytes <= 0L || bytes > maxStorage || bytes > MAX_POOLED_BYTES / 2L) return 0;
        targets.merge(bytes, count, (existing, added) -> Math.min(6, existing + added));
        return (int) Math.min(Integer.MAX_VALUE, bytes);
    }

    private static void ensurePoolDevice(Object deviceHandle) {
        if (poolDeviceHandle != null && poolDeviceHandle != deviceHandle) {
            clearPrewarmedPool();
        }
        poolDeviceHandle = deviceHandle;
    }

    private static @Nullable LumenGpuBuffer pollPooledBuffer(long size) {
        var device = LumenGpu.tryGetDevice();
        if (device == null || poolDeviceHandle != device.nativeHandle()) return null;
        var queue = BUFFER_POOL.get(size);
        if (queue == null) return null;
        while (!queue.isEmpty()) {
            var candidate = queue.pollFirst();
            pooledBufferCount--;
            pooledBufferBytes -= size;
            if (candidate != null && !candidate.isClosed()) {
                if (queue.isEmpty()) BUFFER_POOL.remove(size);
                return candidate;
            }
        }
        BUFFER_POOL.remove(size);
        return null;
    }

    private static void recycleBuffer(LumenGpuBuffer buffer) {
        if (buffer.isClosed()) return;
        var device = LumenGpu.tryGetDevice();
        if (device == null) {
            closeQuietly(buffer);
            return;
        }
        Object ownerDevice = device.nativeHandle();
        long size = buffer.size();
        LumenGpu.queueFencedTask(() -> {
            if (buffer.isClosed()) return;
            var current = LumenGpu.tryGetDevice();
            if (current == null || current.nativeHandle() != ownerDevice
                    || (poolDeviceHandle != null && poolDeviceHandle != ownerDevice)
                    || pooledBufferCount >= MAX_POOLED_BUFFERS
                    || pooledBufferBytes + size > MAX_POOLED_BYTES) {
                closeQuietly(buffer);
                return;
            }
            poolDeviceHandle = ownerDevice;
            BUFFER_POOL.computeIfAbsent(size, ignored -> new ArrayDeque<>()).addLast(buffer);
            pooledBufferCount++;
            pooledBufferBytes += size;
        });
    }

    private static ByteBuffer acquireScratch(int requiredBytes) {
        ByteBuffer scratch = renderScratch;
        if (scratch == null || scratch.capacity() < requiredBytes) {
            int nextCapacity = Math.min(MAX_SCRATCH_BYTES, Math.max(requiredBytes, 64 * 1024));
            if (scratch != null) MemoryUtil.memFree(scratch);
            scratch = MemoryUtil.memAlloc(nextCapacity).order(ByteOrder.LITTLE_ENDIAN);
            renderScratch = scratch;
        }
        scratch.clear();
        scratch.limit(requiredBytes);
        return scratch;
    }

    private static void closeQuietly(LumenGpuBuffer buffer) {
        if (!buffer.isClosed()) buffer.close();
    }

    public @Nullable byte[] value(String name) {
        int member = name.lastIndexOf('.') + 1;
        int separator = name.lastIndexOf('_');
        if (separator <= member || bindings.isEmpty()) return null;
        var binding = bindings.get(name.substring(member, separator));
        if (binding == null || binding.snapshot == null) return null;
        return binding.snapshot.value(name.substring(separator + 1), layout);
    }

    public void bind(ShaderProgram shader, ComputeBindings.Builder resources) {
        if (storageOwners.isEmpty()) return;
        for (var descriptor : shader.bindings()) if (descriptor instanceof ShaderBinding.StorageBuffer storage) {
            var owner = storageOwners.get(storage.name());
            if (owner == null) continue;
            var buffer = Objects.requireNonNull(owner.buffers.get(storage.name()), "Unbound Niagara skeletal mesh buffer: " + storage.name());
            resources.storage(storage.name(), buffer.buffer().slice(), storage.access());
        }
    }

    public void clearSnapshots() { for (var binding : bindings.values()) binding.snapshot = null; }

    @Override public void close() {
        for (var binding : bindings.values()) {
            binding.snapshot = null;
            for (var uploaded : binding.buffers.values()) recycleBuffer(uploaded.buffer());
            binding.buffers.clear();
        }
    }
}
