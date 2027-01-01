package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.physics.GpuParticleEvents;
import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.GpuPhysics.Trigger;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.phys.Vec3;

/** One workgroup per observed emitter. Only compact records leave the device, never the simulation arrays. */
final class JsonSignalReadback implements AutoCloseable {
    private static final int ROUTES = 64, LIMIT = 32;
    private static final int HEADER = ROUTES * 16, STRIDE = 16 + LIMIT * 32, SIZE = ROUTES * STRIDE;
    private static final Trigger[] TYPES = Trigger.values();
    private static final String BODY = JsonGpuShaders.COMMON_STRUCTS + """
            layout(local_size_x=64) in;
            layout(LFX_BINDING(0),std430) readonly buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(1),std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(2),std430) readonly buffer WorkBuffer { vec4 work[]; };
            layout(LFX_BINDING(3),std430) buffer Signals { uvec4 routes[64]; uvec4 words[]; };
            shared uint total;
            void appendSignal(uint base,uint slot,uint kind,vec3 pos,vec3 vel,float speed) {
                uint recordId=atomicAdd(total,1u);
                if (recordId>=32u) return;
                uint at=base+1u+2u*recordId;
                words[at]=uvec4(floatBitsToUint(pos),slot|(kind<<30u));
                words[at+1u]=floatBitsToUint(vec4(vel,speed));
            }
            void main() {
                uint r=gl_WorkGroupID.x, lane=gl_LocalInvocationIndex, base=r*65u;
                uvec4 route=routes[r];
                EmitterInstanceGpu em=emitters[route.x];
                if (lane==0u) total=0u;
                barrier();
                for (uint k=lane;k<route.z;k+=64u) {
                    ParticleStateGpu p=particles[em.slotInfo.x+k];
                    uint node=(route.y+k)*6u;
                    bool live=p.posAndAge.w>=0.0;
                    uint n=em.slotInfo.y;
                    bool born=(route.w&16u)!=0u ? p.posAndAge.w==0.0 : (k+n-em.slotInfo.w%n)%n<em.spawnInfo.x;
                    born = born || (work[node].w == -2.0 && p.posAndAge.w == 0.0);
                    float impact=work[node+5u].w;
                    bool start=(route.w&1u)!=0u && born && live;
                    bool death=(route.w&2u)!=0u && !born && !live && work[node].w>=0.0;
                    bool collision=(route.w&4u)!=0u && live && impact>0.0;
                    if (!(start || death || collision)) continue;
                    vec3 pos=p.posAndAge.xyz, vel=p.velAndLife.xyz;
                    if ((route.w&8u)!=0u) {
                        pos=transformLocalToOrigin(em,pos);
                        vel=rotateQuat(em.quat,vel*vec3(em.prevPosAndScaleX.w,em.curPosAndScaleY.w,em.timeAndScaleZ.w));
                    }
                    if (any(isnan(pos)) || any(isinf(pos)) || any(isnan(vel)) || any(isinf(vel))) continue;
                    if (start || death) appendSignal(base,k,death ? 1u : 0u,pos,vel,length(vel));
                    if (collision) appendSignal(base,k,2u,pos,vel,impact);
                }
                barrier();
                if (lane==0u) words[base]=uvec4(total,0u,0u,0u);
            }
            """;

    static ShaderProgram compile() {
        return JsonGpuShaderCompiler.buildProgram("LumenFXJsonSignals", BODY, 64, List.of(
                new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_ONLY, 0, 0, 0),
                new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 1, 1),
                new ShaderBinding.StorageBuffer("WorkBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                new ShaderBinding.StorageBuffer("Signals", ComputeAccess.READ_WRITE, 0, 3, 3)));
    }

    private static final class Page {
        final GpuParticleEvents[] streams = new GpuParticleEvents[ROUTES];
        final String[] names = new String[ROUTES];
        LumenGpuBuffer staging;
        LumenGpuFence fence;
        double x, y, z;
        long frame;
        int count;

        void read() {
            try (var mapped = staging.slice(0, (long) count * STRIDE).map(true, false)) {
                var data = mapped.data().order(ByteOrder.nativeOrder());
                for (int r = 0; r < count; r++) {
                    var stream = streams[r];
                    if (stream.triggerMask() == 0) continue;
                    int base = r * STRIDE;
                    int found = data.getInt(base);
                    if (found > LIMIT) stream.overflow(found - LIMIT);
                    for (int k = 0; k < Math.min(found, LIMIT); k++) {
                        int at = base + 16 + 32 * k;
                        int tag = data.getInt(at + 12);
                        var pos = new Vec3(x + data.getFloat(at), y + data.getFloat(at+4), z + data.getFloat(at+8));
                        var vel = new Vec3(data.getFloat(at+16), data.getFloat(at+20), data.getFloat(at+24));
                        stream.publish(new GpuParticleEvents.Event(frame, names[r], TYPES[tag >>> 30],
                                tag & 0x3fffffff, pos, vel, data.getFloat(at+28)));
                    }
                }
            }
        }

        void clear() {
            if (fence != null) fence.close();
            fence = null;
            Arrays.fill(streams, 0, count, null);
            Arrays.fill(names, 0, count, null);
            count = 0;
        }
    }

    private final ByteBuffer routes = ByteBuffer.allocateDirect(HEADER).order(ByteOrder.nativeOrder());
    // One batch can publish both pre-routing deaths and post-routing births.
    // Permit six outstanding frames. Staging storage is allocated only as needed.
    static final int PAGES = 2 * 6;
    private final Page[] pages = new Page[PAGES];
    private final ComputeKernel kernel;
    private LumenGpuBuffer scratch;
    private int head, pending;

    JsonSignalReadback(ComputeRuntime runtime) {
        Arrays.setAll(pages, ignored -> new Page());
        kernel = runtime.createKernel(compile());
    }

    void begin() {
        if (pending == pages.length) drain();
        routes.clear();
        if (pending < pages.length) pages[(head + pending) % pages.length].clear();
    }

    void add(int index, int base, int count, EmitterDefinition def, GpuParticleEvents stream, int mask) {
        if (count == 0 || (mask & 7) == 0) return;
        if (pending == pages.length || !routes.hasRemaining()) { stream.skipEmitter(); return; }
        Page page = pages[(head + pending) % pages.length];
        page.names[page.count] = def.name();
        page.streams[page.count++] = stream;
        routes.putInt(index).putInt(base).putInt(count).putInt(mask | (def.localSpace() ? 8 : 0));
    }

    int submit(LumenCommandEncoder encoder, LumenGpuBufferSlice particles, LumenGpuBufferSlice emitters,
               LumenGpuBufferSlice work, long frame, double x, double y, double z) {
        if (routes.position() == 0) return 0;
        Page page = pages[(head + pending) % pages.length];
        if (scratch == null) scratch = LumenGpu.getDevice().createBuffer(() -> "LumenFX particle signals",
                ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST), HEADER + SIZE);
        if (page.staging == null) page.staging = LumenGpu.getDevice().createBuffer(() -> "LumenFX signal readback",
                LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_MAP_READ, SIZE);
        encoder.writeToBuffer(scratch.slice(0, routes.position()), routes.flip());
        var bindings = ComputeBindings.builder()
                .storage("ParticlesBuffer", particles, ComputeAccess.READ_ONLY)
                .storage("EmittersBuffer", emitters, ComputeAccess.READ_ONLY)
                .storage("WorkBuffer", work, ComputeAccess.READ_ONLY)
                .storage("Signals", scratch.slice(), ComputeAccess.READ_WRITE).build();
        kernel.dispatch(bindings, page.count * 64, 1, 1);
        long bytes = (long) page.count * STRIDE;
        encoder.copyToBuffer(scratch.slice(HEADER, bytes), page.staging.slice(0, bytes));
        page.fence = encoder.createFence();
        page.frame = frame;
        page.x = x;
        page.y = y;
        page.z = z;
        pending++;
        return page.count;
    }

    void drain() {
        while (pending > 0) {
            Page page = pages[head];
            if (!page.fence.awaitCompletion(0L)) return;
            try {
                page.read();
            } finally {
                page.clear();
                head = (head + 1) % pages.length;
                pending--;
            }
        }
    }

    boolean busy() { return pending != 0; }

    long bytes() {
        long bytes = scratch == null ? 0 : scratch.size();
        for (Page page : pages) if (page.staging != null) bytes += page.staging.size();
        return bytes;
    }

    @Override public void close() {
        for (Page page : pages) {
            for (int i = 0; i < page.count; i++) page.streams[i].skipEmitter();
            page.clear();
            if (page.staging != null) page.staging.close();
        }
        if (scratch != null) scratch.close();
        kernel.close();
    }
}
