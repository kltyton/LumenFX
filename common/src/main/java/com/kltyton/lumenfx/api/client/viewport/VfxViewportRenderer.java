package com.kltyton.lumenfx.api.client.viewport;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.EffectMeshBuilder;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuEligibility;
import com.kltyton.lumenfx.client.render.oit.LumenOitCoordinator;
import com.kltyton.lumenfx.client.simulation.EmitterInstance;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Isolated offscreen 3D VFX viewport preview renderer for UI runtimes (such as KUI 3D viewports, U34)
 * and in-game preview screens.
 *
 * <p>Each {@code VfxViewportRenderer} owns its own isolated preview handle, emitters, simulation clock,
 * and {@link EffectMeshBuilder} without mutating or polluting the live {@link ClientLevel} world effect
 * queue. Supports both JOML matrices and KUI's column-major {@code float[16]} matrix ABI.</p>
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

    /** Optional adapter mapping an arbitrary UI host render-target handle to a {@link LumenRenderTarget}. */
    @FunctionalInterface
    public interface TargetAdapter {
        @Nullable LumenRenderTarget adapt(@Nullable Object hostRenderTargetHandle);
    }

    private @Nullable EffectHandle activeHandle;
    private @Nullable EffectDefinition activeDefinition;
    private final List<EmitterInstance> previewEmitters = new ArrayList<>();
    private final EffectMeshBuilder previewBuilder = new EffectMeshBuilder(0);
    private double localClockSeconds;
    private boolean closed;

    /** Probes current runtime GPU backend capabilities safely (reports backend OIT capability, not per-frame execution). */
    public static RenderCapability queryCapabilities() {
        var device = LumenGpu.tryGetDevice();
        if (device == null) {
            return new RenderCapability(false, false, false, false, false);
        }
        boolean compute = ComputeRuntime.supportsStorageBufferKernels(device);
        boolean indirect = compute && JsonGpuEligibility.isEnabled();
        boolean oit = LumenOitCoordinator.INSTANCE.isBackendOitSupported();
        return new RenderCapability(true, compute, indirect, oit, device.isOpenGl());
    }

    /**
     * Spawns or replaces an isolated preview effect owned exclusively by this viewport (never enters
     * the global world effect queue). Works headlessly when given an explicit {@link EffectDefinition}.
     */
    public EffectHandle spawnIsolatedPreview(EffectDefinition definition, Vec3 origin, long seed) {
        if (closed) throw new IllegalStateException("Viewport renderer has been closed");
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(origin, "origin");
        stopPreview();
        EffectHandle handle = new EffectHandle(origin);
        this.activeHandle = handle;
        this.activeDefinition = definition;
        this.localClockSeconds = 0.0;
        long emitterSeed = seed;
        EffectHandle.Input initialInput = handle.input();
        for (EmitterDefinition emitterDef : definition.emitters()) {
            EmitterInstance emitter = new EmitterInstance(emitterDef, emitterSeed);
            emitter.update(0.0, initialInput, true);
            this.previewEmitters.add(emitter);
            emitterSeed = emitterSeed * 6364136223846793005L + 1442695040888963407L;
        }
        return handle;
    }

    /** Spawns or replaces an isolated preview effect loaded by {@code effectId} from LumenFX resources. */
    public @Nullable EffectHandle spawnPreview(@Nullable ClientLevel level, Identifier effectId, Vec3 origin, long seed) {
        if (closed) throw new IllegalStateException("Viewport renderer has been closed");
        Objects.requireNonNull(effectId, "effectId");
        Objects.requireNonNull(origin, "origin");
        EffectDefinition def = VfxEngine.INSTANCE.loadedDefinition(effectId);
        if (def == null) {
            stopPreview();
            return null;
        }
        return spawnIsolatedPreview(def, origin, seed);
    }

    public @Nullable EffectHandle activeHandle() {
        return activeHandle;
    }

    public double previewClockSeconds() {
        return localClockSeconds;
    }

    public boolean isClosed() {
        return closed;
    }

    public void stopPreview() {
        EffectHandle current = activeHandle;
        activeHandle = null;
        activeDefinition = null;
        previewEmitters.clear();
        previewBuilder.clearPool();
        localClockSeconds = 0.0;
        if (current != null) {
            // Immediately terminate isolated preview handle so isAlive() becomes false on stop/close (U34).
            current.invalidate();
        }
    }

    /**
     * Steps the isolated preview simulation and returns a deeply frozen {@link EffectFrame} snapshot
     * that cannot be overwritten by subsequent {@code stepPreview} calls or mutated by callers (C03/U34).
     */
    public @Nullable EffectFrame stepPreview(
            Vec3 cameraPosition,
            Quaternionf cameraOrientation,
            float deltaSeconds
    ) {
        EffectMesh.FreezeToken snapshotToken = EffectMesh.newFreezeToken();
        return stepPreviewInternal(cameraPosition, cameraOrientation, deltaSeconds, snapshotToken);
    }

    private @Nullable EffectFrame stepPreviewInternal(
            Vec3 cameraPosition,
            Quaternionf cameraOrientation,
            float deltaSeconds,
            EffectMesh.FreezeToken freezeToken
    ) {
        if (closed || activeHandle == null || activeDefinition == null) {
            return null;
        }
        Objects.requireNonNull(cameraPosition, "cameraPosition");
        Objects.requireNonNull(cameraOrientation, "cameraOrientation");
        float dt = Float.isFinite(deltaSeconds) ? Math.max(0.0f, Math.min(0.25f, deltaSeconds)) : 0.0f;
        localClockSeconds += dt;
        EffectHandle.Input input = activeHandle.input();
        Quaternionf q = new Quaternionf(cameraOrientation).normalize();
        previewBuilder.begin(cameraPosition, q);
        boolean emitting = activeHandle.isAlive();
        for (EmitterInstance emitter : previewEmitters) {
            previewBuilder.add(activeDefinition, emitter.update(localClockSeconds, input, emitting));
        }
        List<EffectMesh> meshes = previewBuilder.finish();
        for (EffectMesh mesh : meshes) {
            mesh.freeze(freezeToken);
        }
        long generation = VfxEngine.INSTANCE.resourceGeneration();
        return new EffectFrame(generation, localClockSeconds, localClockSeconds, localClockSeconds,
                meshes, List.of(), List.of(), dt);
    }

    /**
     * Renders this viewport's isolated preview into {@code target} with explicit camera pose,
     * model-view matrix, projection matrix, and local delta time.
     */
    public void renderToTarget(
            @Nullable ClientLevel level,
            LumenRenderTarget target,
            Vec3 cameraPosition,
            Quaternionf cameraOrientation,
            Matrix4fc modelView,
            @Nullable Matrix4fc projection,
            float deltaSeconds
    ) {
        if (closed) return;
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(cameraPosition, "cameraPosition");
        Objects.requireNonNull(cameraOrientation, "cameraOrientation");
        Objects.requireNonNull(modelView, "modelView");
        Quaternionf q = new Quaternionf(cameraOrientation).normalize();
        EffectMesh.FreezeToken transientToken = EffectMesh.newFreezeToken();
        EffectFrame frame = stepPreviewInternal(cameraPosition, q, deltaSeconds, transientToken);
        if (frame == null) return;
        try {
            if (!frame.hasGeometry()) return;
            VfxEngine.INSTANCE.renderIsolatedPreviewFrame(frame, modelView, projection, q, cameraPosition, target);
        } finally {
            for (EffectMesh mesh : frame.meshes()) {
                mesh.unfreeze(transientToken);
            }
        }
    }

    /** Backward-compatible overload accepting an explicit external clock and deriving projection from host. */
    public void renderToTarget(
            ClientLevel level,
            LumenRenderTarget target,
            Vec3 cameraPosition,
            Quaternionf cameraOrientation,
            Matrix4fc modelView,
            double timeSeconds,
            float deltaSeconds
    ) {
        renderToTarget(level, target, cameraPosition, cameraOrientation, modelView, null, deltaSeconds);
    }

    /**
     * KUI-compatible U34 overlay bridge helper accepting column-major {@code float[16]} view/projection
     * matrices and an optional {@link TargetAdapter} without introducing any hard dependency on KUI.
     */
    public void renderKuiOverlayFrame(
            float[] viewMatrix16,
            float[] projectionMatrix16,
            @Nullable Object renderTargetHandle,
            @Nullable TargetAdapter targetAdapter,
            float deltaSeconds
    ) {
        if (closed || viewMatrix16 == null || viewMatrix16.length != 16
                || projectionMatrix16 == null || projectionMatrix16.length != 16) {
            return;
        }
        LumenRenderTarget target = targetAdapter != null
                ? targetAdapter.adapt(renderTargetHandle)
                : (renderTargetHandle instanceof LumenRenderTarget rt ? rt : null);
        if (target == null) return;
        Matrix4f view = new Matrix4f().set(viewMatrix16);
        Matrix4f projection = new Matrix4f().set(projectionMatrix16);
        Matrix4f invView = new Matrix4f(view).invert();
        Vec3 camPos = new Vec3(invView.m30(), invView.m31(), invView.m32());
        Quaternionf camOri = invView.getNormalizedRotation(new Quaternionf());
        renderToTarget(null, target, camPos, camOri, view, projection, deltaSeconds);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        stopPreview();
    }
}
