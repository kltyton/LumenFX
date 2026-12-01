package com.kltyton.lumenfx.api.client.viewport;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuEligibility;
import com.kltyton.lumenfx.client.render.oit.LumenOitCoordinator;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.util.Objects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Public offscreen 3D VFX viewport facade for UI runtimes (such as KUI 3D viewports, U34) and
 * in-game preview screens without exposing internal {@link VfxEngine} state.
 */
public final class VfxViewportRenderer implements AutoCloseable {
    /** Read-only backend rendering capability snapshot matching C16 / Chapter 9.3. */
    public record RenderCapability(
            boolean gpuAvailable,
            boolean supportsCompute,
            boolean supportsIndirectDraw,
            boolean supportsOit,
            boolean openGlBackend
    ) { }

    private @Nullable EffectHandle activeHandle;
    private boolean closed;

    /** Probes current runtime GPU backend capabilities safely (returns all-false when headless). */
    public static RenderCapability queryCapabilities() {
        var device = LumenGpu.tryGetDevice();
        if (device == null) {
            return new RenderCapability(false, false, false, false, false);
        }
        boolean compute = ComputeRuntime.supportsStorageBufferKernels(device);
        boolean indirect = compute && JsonGpuEligibility.isEnabled();
        boolean oit = LumenOitCoordinator.INSTANCE.oitExecutedThisFrame();
        return new RenderCapability(true, compute, indirect, oit, device.isOpenGl());
    }

    /** Spawns or replaces the preview effect managed by this viewport. */
    public EffectHandle spawnPreview(ClientLevel level, Identifier effectId, Vec3 origin, long seed) {
        if (closed) throw new IllegalStateException("Viewport renderer has been closed");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(effectId, "effectId");
        Objects.requireNonNull(origin, "origin");
        stopPreview();
        EffectHandle handle = VfxEffects.spawn(level, effectId, origin, seed);
        this.activeHandle = handle;
        return handle;
    }

    public @Nullable EffectHandle activeHandle() {
        return activeHandle;
    }

    public void stopPreview() {
        EffectHandle current = activeHandle;
        activeHandle = null;
        if (current != null) {
            current.close();
        }
    }

    /**
     * Renders live effects into an arbitrary offscreen {@link LumenRenderTarget} using explicit
     * viewport camera pose, model-view matrix, and simulation clock.
     */
    public void renderToTarget(
            ClientLevel level,
            LumenRenderTarget target,
            Vec3 cameraPosition,
            Quaternionf cameraOrientation,
            Matrix4fc modelView,
            double timeSeconds,
            float deltaSeconds
    ) {
        if (closed) return;
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(cameraPosition, "cameraPosition");
        Objects.requireNonNull(cameraOrientation, "cameraOrientation");
        Objects.requireNonNull(modelView, "modelView");
        Quaternionf q = new Quaternionf(cameraOrientation).normalize();
        long generation = VfxEngine.INSTANCE.resourceGeneration();
        var frameInput = new VfxEngine.FrameInput(
                generation, level, cameraPosition, q.x, q.y, q.z, q.w, timeSeconds, Math.max(0.0f, deltaSeconds));
        VfxEngine.INSTANCE.draw(frameInput, modelView, target);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        stopPreview();
    }
}
