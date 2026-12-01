package com.kltyton.lumenfx.client.render.frame;

import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import java.util.List;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Immutable per-frame render snapshot produced by {@link VfxFrameExtractor} during the extraction
 * phase and consumed read-only by GPU render passes (both MC 26.3 native Wavelet OIT, Blaze3D, and
 * DirectGL backends), strictly decoupling scene extraction/culling/LOD from GPU command recording.
 */
public final class VfxExtractedFrame {
    public record Stats(
            int totalInputMeshes,
            int opaqueMeshCount,
            int oitEligibleMeshCount,
            int postOitMeshCount,
            int culledMeshCount,
            int totalInstances,
            LumenDynamicLodPolicy.Tier worstActiveTier
    ) { }

    private final long frameSequence;
    private final long resourceGeneration;
    private final double time;
    private final double engineTime;
    private final double realTime;
    private final float deltaTime;
    private final Vec3 cameraPosition;
    private final Matrix4f modelView;
    private final Matrix4f projection;
    private final boolean nativeOitActive;
    private final boolean shaderpackActive;
    private final List<EffectMesh> opaqueMeshes;
    private final List<EffectMesh> oitEligibleMeshes;
    private final List<EffectMesh> postOitMeshes;
    private final EffectFrame sourceFrame;
    private final Stats stats;
    private final EffectMesh.FreezeToken freezeToken = EffectMesh.newFreezeToken();
    private volatile boolean released;

    VfxExtractedFrame(
            long frameSequence,
            long resourceGeneration,
            double time,
            double engineTime,
            double realTime,
            float deltaTime,
            Vec3 cameraPosition,
            Matrix4fc modelView,
            Matrix4fc projection,
            boolean nativeOitActive,
            boolean shaderpackActive,
            List<EffectMesh> opaqueMeshes,
            List<EffectMesh> oitEligibleMeshes,
            List<EffectMesh> postOitMeshes,
            EffectFrame sourceFrame,
            Stats stats
    ) {
        this.frameSequence = frameSequence;
        this.resourceGeneration = resourceGeneration;
        this.time = time;
        this.engineTime = engineTime;
        this.realTime = realTime;
        this.deltaTime = deltaTime;
        this.cameraPosition = Objects.requireNonNull(cameraPosition, "cameraPosition");
        this.modelView = new Matrix4f(Objects.requireNonNull(modelView, "modelView"));
        this.projection = new Matrix4f(Objects.requireNonNull(projection, "projection"));
        this.nativeOitActive = nativeOitActive;
        this.shaderpackActive = shaderpackActive;
        this.opaqueMeshes = List.copyOf(opaqueMeshes);
        this.oitEligibleMeshes = List.copyOf(oitEligibleMeshes);
        this.postOitMeshes = List.copyOf(postOitMeshes);
        this.sourceFrame = Objects.requireNonNull(sourceFrame, "sourceFrame");
        this.stats = Objects.requireNonNull(stats, "stats");
        freezeAll(this.opaqueMeshes, this.freezeToken);
        freezeAll(this.oitEligibleMeshes, this.freezeToken);
        freezeAll(this.postOitMeshes, this.freezeToken);
    }

    private static void freezeAll(List<EffectMesh> meshes, EffectMesh.FreezeToken token) {
        for (EffectMesh mesh : meshes) {
            mesh.freeze(token);
        }
    }

    /**
     * Releases snapshot ownership after all render consumers have finished drawing this frame,
     * allowing pooled {@link EffectMesh} instances to be safely reclaimed on the next frame (C03).
     */
    public void release() {
        if (released) return;
        released = true;
        for (EffectMesh mesh : opaqueMeshes) mesh.unfreeze(freezeToken);
        for (EffectMesh mesh : oitEligibleMeshes) mesh.unfreeze(freezeToken);
        for (EffectMesh mesh : postOitMeshes) mesh.unfreeze(freezeToken);
    }

    public boolean isReleased() { return released; }

    public long frameSequence() { return frameSequence; }
    public long resourceGeneration() { return resourceGeneration; }
    public double time() { return time; }
    public double engineTime() { return engineTime; }
    public double realTime() { return realTime; }
    public float deltaTime() { return deltaTime; }
    public Vec3 cameraPosition() { return cameraPosition; }
    /** Returns a defensive copy of the extracted camera model-view matrix. */
    public Matrix4f modelView() { return new Matrix4f(modelView); }
    /** Returns a defensive copy of the extracted camera projection matrix. */
    public Matrix4f projection() { return new Matrix4f(projection); }
    public boolean nativeOitActive() { return nativeOitActive; }
    public boolean shaderpackActive() { return shaderpackActive; }
    public List<EffectMesh> opaqueMeshes() { return opaqueMeshes; }
    public List<EffectMesh> oitEligibleMeshes() { return oitEligibleMeshes; }
    public List<EffectMesh> postOitMeshes() { return postOitMeshes; }
    public EffectFrame sourceFrame() { return sourceFrame; }
    public Stats stats() { return stats; }

    public boolean hasOpaqueWork() { return !opaqueMeshes.isEmpty(); }
    public boolean hasOitWork() { return nativeOitActive && !shaderpackActive && !oitEligibleMeshes.isEmpty(); }
    public boolean hasPostOitWork() {
        return !postOitMeshes.isEmpty()
                || !sourceFrame.gpuSprites().isEmpty()
                || !sourceFrame.gpuRibbons().isEmpty()
                || !sourceFrame.gpuMeshes().isEmpty()
                || !sourceFrame.jsonGpuBatches().isEmpty()
                || !sourceFrame.volumes().isEmpty()
                || !sourceFrame.decals().isEmpty();
    }

    /**
     * Determines whether a translucent material can participate natively in MC 26.3 Wavelet OIT
     * without requiring LumenFX's linear HDR / distortion / custom-depth composition pass.
     */
    public static boolean isNativeOitEligible(MaterialDefinition material, boolean shaderpackActive) {
        if (material == null || shaderpackActive) return false;
        if (EffectFrame.writesOpaqueDepth(material)) return false;
        if (material.renderSettings().hdr()) return false;
        if (material.sceneColor() || material.sceneDepth() || material.decalSettings() != null) return false;
        if (material.translucentCustomDepth() || material.lightFunction()) return false;
        MaterialDefinition.Blend blend = material.blend();
        return blend == MaterialDefinition.Blend.ALPHA
                || blend == MaterialDefinition.Blend.PREMULTIPLIED
                || blend == MaterialDefinition.Blend.ADD
                || blend == MaterialDefinition.Blend.ADDITIVE;
    }
}
