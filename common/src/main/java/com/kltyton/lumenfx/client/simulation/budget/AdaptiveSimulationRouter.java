package com.kltyton.lumenfx.client.simulation.budget;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import org.jspecify.annotations.Nullable;

/**
 * Adaptive CPU/GPU simulation strategy selector (L32).
 *
 * <p>Deterministically chooses whether an eligible standard JSON emitter should simulate on the
 * GPU-driven compute pipeline or fall back to CPU simulation based on per-instance dynamic
 * requirements (such as dual-endpoint blade sweeps), VRAM pressure, and device availability.</p>
 */
public final class AdaptiveSimulationRouter {
    public enum Backend {
        GPU_COMPUTE,
        CPU_FALLBACK
    }

    public record Decision(Backend backend, String reason) {
        public boolean useGpu() { return backend == Backend.GPU_COMPUTE; }
    }

    public static Decision routeJsonEmitter(
            boolean gpuEngineAvailable,
            boolean emitterEligible,
            EffectHandle.@Nullable Input input,
            @Nullable EmitterDefinition definition,
            LumenGpuMemoryTracker.Pressure vramPressure
    ) {
        if (!gpuEngineAvailable) {
            return new Decision(Backend.CPU_FALLBACK, "gpu_unavailable");
        }
        if (!emitterEligible || definition == null) {
            return new Decision(Backend.CPU_FALLBACK, "emitter_ineligible");
        }
        if (input != null && input.hasBladeSegment()) {
            return new Decision(Backend.CPU_FALLBACK, "blade_segment_sweep");
        }
        if (definition.simulationPolicy() == EmitterDefinition.SimulationPolicy.CPU_COMPATIBLE) {
            return new Decision(Backend.CPU_FALLBACK, "cpu_compatible");
        }
        if (definition.simulationPolicy() == EmitterDefinition.SimulationPolicy.AUTO && definition.gpuPhysics() == null
                && vramPressure == LumenGpuMemoryTracker.Pressure.CRITICAL && definition.maximumParticles() <= 64) {
            return new Decision(Backend.CPU_FALLBACK, "vram_critical_small_emitter");
        }
        return new Decision(Backend.GPU_COMPUTE, "gpu_eligible");
    }
}
