package com.kltyton.lumenfx.api.client.groom;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import net.minecraft.world.phys.Vec3;

@FunctionalInterface
public interface NiagaraGroomOutput {
    /** Consumes borrowed guide buffers on the render thread in the supplied encoder's command order. */
    void publish(LumenCommandEncoder encoder, String group, int points, LumenGpuBufferSlice current, LumenGpuBufferSlice previous,
                 Vec3 currentOffset, Vec3 previousOffset);
}
