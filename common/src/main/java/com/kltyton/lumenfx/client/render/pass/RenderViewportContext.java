package com.kltyton.lumenfx.client.render.pass;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Thread-scoped active render target, view matrix, and clamped scissor state helper.
 */
public final class RenderViewportContext {
    public record Scope(@Nullable LumenGpuTextureView color, @Nullable LumenGpuTextureView depth,
                        @Nullable LumenGpuTextureView opaqueDepth, @Nullable Matrix4fc modelView) { }

    private static final ThreadLocal<@Nullable Scope> ACTIVE = new ThreadLocal<>();

    private RenderViewportContext() { }

    public static @Nullable Scope current() {
        return ACTIVE.get();
    }

    public static void withModelView(Matrix4fc modelView, Runnable action) {
        Scope prev = ACTIVE.get();
        ACTIVE.set(new Scope(
                prev != null ? prev.color() : null,
                prev != null ? prev.depth() : null,
                prev != null ? prev.opaqueDepth() : null,
                modelView));
        try {
            action.run();
        } finally {
            if (prev == null) ACTIVE.remove();
            else ACTIVE.set(prev);
        }
    }

    public static void withExternalOutput(LumenGpuTextureView color, @Nullable LumenGpuTextureView depth,
                                          @Nullable LumenGpuTextureView opaqueDepth, Matrix4fc modelView,
                                          Runnable action) {
        Scope prev = ACTIVE.get();
        ACTIVE.set(new Scope(color, depth, opaqueDepth, modelView));
        try {
            action.run();
        } finally {
            if (prev == null) ACTIVE.remove();
            else ACTIVE.set(prev);
        }
    }

    public static @Nullable LumenScissorState scissor(int targetWidth, int targetHeight) {
        LumenScissorState host = LumenGpu.getScissorStateForRenderTypeDraws();
        if (host == null || !host.enabled()) return null;
        int x0 = Math.max(0, host.x());
        int y0 = Math.max(0, host.y());
        int x1 = Math.min(targetWidth, host.x() + host.width());
        int y1 = Math.min(targetHeight, host.y() + host.height());
        LumenScissorState clamped = new LumenScissorState();
        clamped.enable(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0));
        return clamped;
    }

    public static boolean isEmpty(@Nullable LumenScissorState scissor) {
        return scissor != null && scissor.enabled() && (scissor.width() <= 0 || scissor.height() <= 0);
    }
}
