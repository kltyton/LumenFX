/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Photon's RGBA16F scene target (1.21's {@code DRAW_TARGET}): seeded from the output, drawn into against the
 * engine's depth, then composited back. Both copies are format-converting draws clipped to the view's scissor.
 * One instance per output size.
 */
public final class PhotonDrawTarget implements AutoCloseable {

    private static final int USAGE = LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT
            | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST;

    private static final Map<Long, PhotonDrawTarget> INSTANCES = new ConcurrentHashMap<>();
    private static long frameCounter;

    public static PhotonDrawTarget acquire(int width, int height) {
        var key = ((long) width << 32) | (height & 0xFFFFFFFFL);
        var target = INSTANCES.computeIfAbsent(key, k -> new PhotonDrawTarget(Math.max(1, width), Math.max(1, height)));
        target.lastUsedFrame = frameCounter;
        return target;
    }

    /** Retire targets that have been unused since the previous view size. */
    public static void endFrame() {
        frameCounter++;
        INSTANCES.values().removeIf(target -> {
            if (frameCounter - target.lastUsedFrame > 120) {
                PhotonWorldRenderState.closeAtFrameEnd(target);
                return true;
            }
            return false;
        });
    }

    private final LumenGpuTexture texture;
    private final LumenGpuTextureView view;
    private long lastUsedFrame;

    private PhotonDrawTarget(int width, int height) {
        var device = LumenGpu.getDevice();
        this.texture = device.createTexture(() -> "Photon draw target", USAGE, PhotonPipelines.HDR_FORMAT,
                width, height, 1, 1);
        this.view = device.createTextureView(texture);
    }

    public LumenGpuTextureView view() {
        return view;
    }

    /** Seed this target with the scene as it stands, so blended fx composite over the real background. */
    public void copyFrom(LumenGpuTextureView output, @Nullable LumenScissorState scissor) {
        PhotonFullscreenPass.copy("Photon draw target seed", output, view, scissor);
    }

    /** Write the finished HDR content back over the output; the RGBA8 store clamps here, once. */
    public void compositeTo(LumenGpuTextureView output, @Nullable LumenScissorState scissor) {
        PhotonFullscreenPass.copy("Photon draw target composite", view, output, scissor);
    }

    @Override
    public void close() {
        view.close();
        texture.close();
    }
}
