package com.kltyton.lumenfx.client.render.frame;

import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy.LodDistances;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy.Tier;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget.EngineKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Pure, side-effect-free frame extractor transforming a simulated {@link EffectFrame} into a
 * strictly immutable {@link VfxExtractedFrame}. Performs distance LOD culling via
 * {@link LumenGlobalFxBudget} and partitions geometry into mutually exclusive Opaque, MC 26.3
 * Wavelet-OIT, and Post-OIT/HDR buckets so no batch is ever rendered twice.
 */
public final class VfxFrameExtractor {
    private VfxFrameExtractor() { }

    public static VfxExtractedFrame extract(
            long frameSequence,
            EffectFrame frame,
            Vec3 cameraPosition,
            Matrix4fc modelView,
            Matrix4fc projection,
            boolean nativeOitActive,
            boolean shaderpackActive,
            @Nullable LumenGlobalFxBudget budget,
            @Nullable LodDistances defaultLodDistances
    ) {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(cameraPosition, "cameraPosition");
        LumenGlobalFxBudget activeBudget = budget != null ? budget : LumenGlobalFxBudget.INSTANCE;
        LodDistances distances = defaultLodDistances != null ? defaultLodDistances : LodDistances.DEFAULT;

        List<EffectMesh> opaque = new ArrayList<>();
        List<EffectMesh> oitEligible = new ArrayList<>();
        List<EffectMesh> postOit = new ArrayList<>();

        int culled = 0;
        int totalInstances = 0;
        Tier worstTier = Tier.FULL;
        float pressure = activeBudget.combinedPressure();
        var overdraw = new LumenDynamicLodPolicy.OverdrawGuard(LumenDynamicLodPolicy.OverdrawGuard.DEFAULT_MAX_OVERDRAW_UNITS);

        for (EffectMesh mesh : frame.meshes()) {
            int instances = mesh.instanceCount();
            if (instances <= 0) continue;

            // Distance-based dynamic LOD culling (skip for first-person or unbounded global meshes)
            float estCoverage = 0.05f;
            if (!mesh.firstPerson() && mesh.hasBounds()) {
                Vec3 center = mesh.boundsCenter();
                double dx = center.x - cameraPosition.x;
                double dy = center.y - cameraPosition.y;
                double dz = center.z - cameraPosition.z;
                double distSq = dx * dx + dy * dy + dz * dz;
                Tier tier = activeBudget.evaluateLod(distSq, distances);
                if (tier.ordinal() > worstTier.ordinal()) worstTier = tier;
                if (!tier.isVisible()) {
                    culled++;
                    activeBudget.recordCulledEffect();
                    continue;
                }
                estCoverage = (float) Math.min(1.0, Math.max(0.01, instances * 0.02 / Math.max(1.0, distSq)));
            }

            if (EffectFrame.writesOpaqueDepth(mesh.material())) {
                totalInstances += instances;
                opaque.add(mesh);
            } else {
                if (!overdraw.accept(estCoverage, mesh.firstPerson(), pressure)) {
                    culled++;
                    activeBudget.recordCulledEffect();
                    continue;
                }
                totalInstances += instances;
                if (nativeOitActive && VfxExtractedFrame.isNativeOitEligible(mesh.material(), shaderpackActive)) {
                    oitEligible.add(mesh);
                } else {
                    postOit.add(mesh);
                }
            }
        }

        if (totalInstances > 0) {
            activeBudget.recordActiveParticles(EngineKind.STANDARD_VFX, totalInstances);
        }

        VfxExtractedFrame.Stats stats = new VfxExtractedFrame.Stats(
                frame.meshes().size(),
                opaque.size(),
                oitEligible.size(),
                postOit.size(),
                culled,
                totalInstances,
                worstTier);

        return new VfxExtractedFrame(
                frameSequence,
                frame.generation(),
                frame.time(),
                frame.engineTime(),
                frame.realTime(),
                frame.deltaTime(),
                cameraPosition,
                modelView,
                projection,
                nativeOitActive,
                shaderpackActive,
                opaque,
                oitEligible,
                postOit,
                frame,
                stats);
    }
}
