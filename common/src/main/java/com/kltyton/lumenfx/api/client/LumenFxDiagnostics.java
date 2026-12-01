package com.kltyton.lumenfx.api.client;

import com.kltyton.lumenfx.client.compat.vibrant.VibrantVisualsCompat;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuEligibility;
import com.kltyton.lumenfx.client.render.hdr.HdrPostProcessCoordinator;
import com.kltyton.lumenfx.client.scene.world.MinecraftWorldGeometryCache;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import com.kltyton.lumenfx.gpu.memory.LumenGpuResourcePool;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderPipelineCache;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Public read-only diagnostics, performance telemetry, and cross-version capability discovery
 * surface for LumenFX (C15/C16). Safe to query from debug overlays, profilers, and sibling mods
 * with zero hard dependencies.
 */
public final class LumenFxDiagnostics {
    public static final String CAP_GPU_JSON_COMPUTE = "lumenfx:gpu_json_compute";
    public static final String CAP_BLADE_SEGMENT_SWEEP = "lumenfx:blade_segment_sweep";
    public static final String CAP_MATERIAL_PARAMETERS_OVERRIDE = "lumenfx:material_parameters_override";
    public static final String CAP_MOVING_REFERENCE_FRAME = "lumenfx:moving_reference_frame";
    public static final String CAP_WORLD_ENVIRONMENT_SAMPLER = "lumenfx:world_environment_sampler";
    public static final String CAP_SHADER_PIPELINE_CACHE = "lumenfx:shader_pipeline_cache";
    public static final String CAP_OIT_COORDINATION = "lumenfx:oit_coordination";
    public static final String CAP_VIBRANT_TEXTURE_SET = "lumenfx:vibrant_texture_set";
    public static final String CAP_BONE_SOCKET_SPI = "lumenfx:bone_socket_spi";
    public static final String CAP_VIEWPORT_RENDERER = "lumenfx:viewport_renderer";

    public record TelemetrySnapshot(
            LumenGlobalFxBudget.Snapshot fxBudget,
            LumenGpuMemoryTracker.Snapshot vram,
            long pooledBuffers,
            long pooledBytes,
            LumenShaderPipelineCache.Stats shaderCache,
            MinecraftWorldGeometryCache.Stats worldGeometryCache,
            HdrPostProcessCoordinator.State hdrPostState,
            VibrantVisualsCompat.LightingEnvironment lightingEnvironment,
            Set<String> capabilities
    ) { }

    private LumenFxDiagnostics() { }

    /** Returns the set of active LumenFX runtime capability identifiers (C16). */
    public static Set<String> capabilities() {
        Set<String> caps = new LinkedHashSet<>();
        if (JsonGpuEligibility.isEnabled()) caps.add(CAP_GPU_JSON_COMPUTE);
        caps.add(CAP_BLADE_SEGMENT_SWEEP);
        caps.add(CAP_MATERIAL_PARAMETERS_OVERRIDE);
        caps.add(CAP_MOVING_REFERENCE_FRAME);
        caps.add(CAP_WORLD_ENVIRONMENT_SAMPLER);
        caps.add(CAP_SHADER_PIPELINE_CACHE);
        caps.add(CAP_OIT_COORDINATION);
        caps.add(CAP_VIBRANT_TEXTURE_SET);
        caps.add(CAP_BONE_SOCKET_SPI);
        caps.add(CAP_VIEWPORT_RENDERER);
        return Collections.unmodifiableSet(caps);
    }

    public static boolean hasCapability(String capabilityId) {
        return capabilityId != null && capabilities().contains(capabilityId);
    }

    /** Captures a consistent read-only diagnostic snapshot across budget, VRAM, caches, and HDR state (C15). */
    public static TelemetrySnapshot snapshot() {
        var pool = LumenGpuResourcePool.INSTANCE;
        return new TelemetrySnapshot(
                LumenGlobalFxBudget.INSTANCE.snapshot(),
                LumenGpuMemoryTracker.INSTANCE.snapshot(),
                pool.pooledCount(),
                pool.pooledBytes(),
                LumenShaderPipelineCache.INSTANCE.stats(),
                MinecraftWorldGeometryCache.INSTANCE.stats(),
                HdrPostProcessCoordinator.current(),
                VibrantVisualsCompat.queryEnvironment(),
                capabilities()
        );
    }
}
