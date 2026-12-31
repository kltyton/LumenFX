package com.kltyton.lumenfx.client.render.light;

import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.effect.render.light.ParticleLight;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** GPU uploads shared by surface and volume lighting, with explicit coordinate bases. */
public final class ParticleLightBuffers implements AutoCloseable {
    public record Batch(LumenGpuBuffer buffer, int lights) { }
    private static final int STRIDE = 48;
    private static final class Slot { LumenGpuBuffer buffer; long capacity; }
    private final List<List<Slot>> rings = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    private long maximumBytes;
    private int ring;

    public List<Batch> uploadView(LumenCommandEncoder encoder, List<ParticleLight> lights, Vec3 camera, Matrix4fc worldToView) {
        return upload(encoder, lights, camera, worldToView, Integer.MAX_VALUE);
    }

    public List<Batch> uploadWorld(LumenCommandEncoder encoder, List<ParticleLight> lights, Vec3 camera) {
        return uploadWorld(encoder, lights, camera, Integer.MAX_VALUE);
    }

    public List<Batch> uploadWorld(LumenCommandEncoder encoder, List<ParticleLight> lights, Vec3 camera, int maximumBatchLights) {
        if (maximumBatchLights < 1) throw new IllegalArgumentException("Particle light batch must contain at least one record");
        return upload(encoder, lights, camera, null, maximumBatchLights);
    }

    /** Initialise the same three upload slots used by the first lit frames. No light is submitted. */
    void prewarm() {
        LumenGpu.assertOnRenderThread();
        maximumLights(1);
        for (var slots : rings) reserve(slots, 0, STRIDE);
    }

    private int maximumLights(int maximumBatchLights) {
        var device = LumenGpu.getDevice();
        if (maximumBytes == 0) try (var runtime = ComputeRuntime.create(device)) {
            maximumBytes = Math.min(runtime.maxTexelBufferElements() * 16L,
                    device.getDeviceInfo().limits().maxMemoryAllocationSize());
        }
        int maximumLights = (int)Math.min(maximumBatchLights, maximumBytes / STRIDE);
        if (maximumLights == 0) throw new IllegalStateException("Device cannot hold a particle light record");
        return maximumLights;
    }

    private static Slot reserve(List<Slot> slots, int batch, long bytes) {
        if (batch == slots.size()) slots.add(new Slot());
        var slot = slots.get(batch);
        if (slot.buffer == null || slot.capacity < bytes) {
            var next = LumenGpu.getDevice().createBuffer(() -> "LumenFX particle lights",
                    LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | LumenGpuBuffer.USAGE_COPY_DST, bytes);
            if (slot.buffer != null) slot.buffer.close();
            slot.buffer = next; slot.capacity = bytes;
        }
        return slot;
    }

    private List<Batch> upload(LumenCommandEncoder encoder, List<ParticleLight> lights, Vec3 camera, @Nullable Matrix4fc worldToView,
                               int maximumBatchLights) {
        LumenGpu.assertOnRenderThread();
        if (lights.isEmpty()) return List.of();
        int maximumLights = maximumLights(maximumBatchLights);
        ring = (ring + 1) % rings.size();
        var slots = rings.get(ring);
        var output = new ArrayList<Batch>();
        var position = new Vector3f();
        for (int first = 0, batch = 0; first < lights.size(); batch++) {
            int count = Math.min(maximumLights, lights.size() - first);
            long bytes = count * (long)STRIDE;
            var slot = reserve(slots, batch, bytes);
            LumenGpuBufferSlice uploadSlice;
            try (var upload = encoder.transientMemory().allocateGpuMapped(bytes, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                var data = upload.data().order(ByteOrder.nativeOrder());
                for (int index = first; index < first + count; index++) {
                    var light = lights.get(index); var world = light.position();
                    position.set((float)(world.x - camera.x), (float)(world.y - camera.y), (float)(world.z - camera.z));
                    if (worldToView != null) worldToView.transformPosition(position);
                    data.putFloat(position.x).putFloat(position.y).putFloat(position.z).putFloat(light.radius());
                    data.putFloat((float)light.color().x).putFloat((float)light.color().y).putFloat((float)light.color().z).putFloat(light.exponent());
                    data.putFloat(light.diffuseScale()).putFloat(light.specularScale()).putFloat(light.volumetricScattering()).putFloat(light.inverseExposureBlend());
                }
                uploadSlice = upload.slice();
            }
            encoder.copyToBuffer(uploadSlice, slot.buffer.slice(0, bytes));
            output.add(new Batch(slot.buffer, count)); first += count;
        }
        return List.copyOf(output);
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        for (var slots : rings) {
            for (var slot : slots) if (slot.buffer != null) slot.buffer.close();
            slots.clear();
        }
        maximumBytes = 0;
    }
}
