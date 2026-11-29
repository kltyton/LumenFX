package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import javax.annotation.Nullable;

/** Opens particle raster batches against the actual view attachments and clips to the view. */
public final class ParticleRasterPass {
    private ParticleRasterPass() {
    }

    public static LumenRenderPass open(LumenCommandEncoder encoder, String label, LumenGpuTextureView color,
                                  @Nullable LumenGpuTextureView depth, LumenScissorState scissor) {
        return clip(encoder.createRenderPass(() -> label, color, Optional.empty(), depth, OptionalDouble.empty()), scissor);
    }

    public static LumenRenderPass open(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor, LumenScissorState scissor) {
        return clip(encoder.createRenderPass(descriptor), scissor);
    }

    private static LumenRenderPass clip(LumenRenderPass pass, LumenScissorState scissor) {
        try {
            if (scissor.enabled()) {
                pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
            }
            return pass;
        } catch (RuntimeException | Error failure) {
            try {
                pass.close();
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
