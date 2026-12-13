package com.kltyton.lumenfx.client.render.pass;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import org.jspecify.annotations.Nullable;

/**
 * Opens graphics raster passes while applying active clamped scissor state consistently.
 */
public final class RasterPassOpener {
    private RasterPassOpener() { }

    public static LumenRenderPass open(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor,
                                       @Nullable LumenScissorState scissor) {
        LumenRenderPass pass = encoder.createRenderPass(descriptor);
        applyScissor(pass, scissor);
        return pass;
    }

    public static LumenRenderPass open(LumenCommandEncoder encoder, String label,
                                       LumenGpuTextureView color, @Nullable LumenGpuTextureView depth,
                                       @Nullable LumenScissorState scissor) {
        LumenRenderPass pass = depth != null
                ? encoder.createRenderPass(() -> label, color, Optional.empty(), depth, OptionalDouble.empty())
                : encoder.createRenderPass(() -> label, color, Optional.empty());
        applyScissor(pass, scissor);
        return pass;
    }

    private static void applyScissor(LumenRenderPass pass, @Nullable LumenScissorState scissor) {
        if (scissor != null && scissor.enabled()) {
            pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
        }
    }
}
