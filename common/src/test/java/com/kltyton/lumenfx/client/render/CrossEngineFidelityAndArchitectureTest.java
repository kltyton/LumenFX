package com.kltyton.lumenfx.client.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.LumenFxDiagnostics;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.api.client.attachment.MovingReferenceFrame;
import com.kltyton.lumenfx.api.client.attachment.MovingStructureAttachment;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantVisualsCompat;
import com.kltyton.lumenfx.client.render.hdr.HdrPostProcessCoordinator;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.client.simulation.EmitterInstance;
import com.kltyton.lumenfx.client.simulation.budget.AdaptiveSimulationRouter;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.kltyton.lumenfx.effect.asset.VfxSchemaVersion;
import com.kltyton.lumenfx.effect.render.material.MaterialParametersOverride;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderPipelineCache;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry;
import com.kltyton.lumenfx.api.client.keyframe.KeyframeEffectParams;
import com.kltyton.lumenfx.api.client.viewport.VfxViewportRenderer;
import com.kltyton.lumenfx.client.keyframe.AnimCueKeyframeBridge;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectPlaybackAdapter;
import com.kltyton.lumenfx.client.render.frame.VfxFrameExtractor;
import com.kltyton.lumenfx.client.simulation.clock.VfxGameClock;
import com.kltyton.lumenfx.host.LumenServerCompat;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ReadOnlyBufferException;
import java.nio.file.Files;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowPipelines;
import com.kltyton.lumenfx.client.render.material.vertex.MaterialVertexShaders;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuView;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraCameraFrame;
import com.kltyton.lumenfx.gpu.buffer.LumenAutoIndexBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Assertions;
final class CrossEngineFidelityAndArchitectureTest {

    @Test
    void jsonRibbonCustomSideVectorRespectsPoseFacingAxisIndependentOfCamera() {
        var effect = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": {
                    "blade": { "blend": "additive" }
                  },
                  "emitters": [
                    {
                      "name": "slash",
                      "renderer": "ribbon",
                      "material": "blade",
                      "rate": 60,
                      "lifetime": 1.0,
                      "width": 2.0,
                      "attach_head": false,
                      "ribbon": {
                        "shape": "Plane",
                        "facing": "CustomSideVector",
                        "facing_axis": [0, 1, 0],
                        "maximum_tessellation": 1,
                        "minimum_segment_length": 0.001
                      }
                    }
                  ]
                }
                """).getAsJsonObject());
        var def = effect.emitters().get(0);
        var emitter = new EmitterInstance(def, 42L);
        var handle = new EffectHandle(Vec3.ZERO);
        // Rotate local +Y by 90 deg around Z -> world (-1, 0, 0)
        Quaternionf rotZ90 = new Quaternionf().rotateZ((float) (Math.PI * 0.5));
        handle.setPose(new EffectHandle.Pose(new Vec3(0, 0, 0), rotZ90.x, rotZ90.y, rotZ90.z, rotZ90.w, 1f));
        emitter.update(0.0, handle.input(), true);
        handle.setPose(new EffectHandle.Pose(new Vec3(0, 0, 4), rotZ90.x, rotZ90.y, rotZ90.z, rotZ90.w, 1f));
        var snap = emitter.update(0.1, handle.input(), true);

        // Build with two drastically different camera positions; CustomSideVector offset MUST remain along X!
        var builderA = new EffectMeshBuilder(0);
        builderA.begin(new Vec3(0, 20, 2), new Quaternionf());
        builderA.add(effect, snap);
        var meshesA = builderA.finish();
        assertEquals(1, meshesA.size());
        assertTrue(meshesA.get(0).instanceCount() > 0);
        float[] valsA = meshesA.get(0).values();

        var builderB = new EffectMeshBuilder(1);
        builderB.begin(new Vec3(25, -5, 2), new Quaternionf().rotateY(1.2f));
        builderB.add(effect, snap);
        var meshesB = builderB.finish();
        float[] valsB = meshesB.get(0).values();

        // OffsetA (indices 6,7,8) must point along +/-X with magnitude 1.0 (width 2.0 / 2) regardless of camera!
        assertEquals(1.0f, Math.abs(valsA[6]), 1e-3f);
        assertEquals(0.0f, Math.abs(valsA[7]), 1e-3f);
        assertEquals(0.0f, Math.abs(valsA[8]), 1e-3f);
        assertEquals(valsA[6], valsB[6], 1e-4f);
        assertEquals(valsA[7], valsB[7], 1e-4f);
        assertEquals(valsA[8], valsB[8], 1e-4f);
    }

    @Test
    void setBladeSegmentSweepsExactBaseAndTipEndpointsAcrossCatmullRomAndAttachHead() {
        var effect = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": {
                    "trail": { "blend": "additive" }
                  },
                  "emitters": [
                    {
                      "name": "blade_trail",
                      "renderer": "ribbon",
                      "material": "trail",
                      "rate": 40,
                      "lifetime": 1.0,
                      "width": 0.2,
                      "subdivisions": 2,
                      "attach_head": true
                    }
                  ]
                }
                """).getAsJsonObject());
        var def = effect.emitters().get(0);
        var emitter = new EmitterInstance(def, 7L);
        var handle = new EffectHandle(Vec3.ZERO);

        Vec3 base0 = new Vec3(0, 1, 0), tip0 = new Vec3(0, 3, 0);
        Vec3 base1 = new Vec3(2, 1, 0), tip1 = new Vec3(2, 4, 0);
        Vec3 base2 = new Vec3(4, 1, 0), tip2 = new Vec3(4, 5, 0);

        handle.setBladeSegment(base0, tip0);
        assertTrue(handle.input().hasBladeSegment());
        emitter.update(0.0, handle.input(), true);
        handle.setBladeSegment(base1, tip1);
        emitter.update(0.05, handle.input(), true);
        handle.setBladeSegment(base2, tip2);
        var snap = emitter.update(0.10, handle.input(), true);

        var builder = new EffectMeshBuilder(0);
        Vec3 cam = new Vec3(0, 0, 10);
        builder.begin(cam, new Quaternionf());
        builder.add(effect, snap);
        var meshes = builder.finish();
        assertEquals(1, meshes.size());
        var mesh = meshes.get(0);
        assertTrue(mesh.instanceCount() >= 2);
        float[] v = mesh.values();
        int stride = EffectMesh.Kind.RIBBON.floatsPerInstance();
        int lastOff = (mesh.instanceCount() - 1) * stride;

        // End of final segment (CenterB +/- OffsetB) must hit live head bladeBase2 (v=0) and bladeTip2 (v=1)
        Vec3 centerB = new Vec3(v[lastOff + 3] + cam.x, v[lastOff + 4] + cam.y, v[lastOff + 5] + cam.z);
        Vec3 offsetB = new Vec3(v[lastOff + 9], v[lastOff + 10], v[lastOff + 11]);
        Vec3 actualBase = centerB.subtract(offsetB);
        Vec3 actualTip = centerB.add(offsetB);
        assertEquals(base2.x, actualBase.x, 1e-3);
        assertEquals(base2.y, actualBase.y, 1e-3);
        assertEquals(base2.z, actualBase.z, 1e-3);
        assertEquals(tip2.x, actualTip.x, 1e-3);
        assertEquals(tip2.y, actualTip.y, 1e-3);
        assertEquals(tip2.z, actualTip.z, 1e-3);

        // The same builder can be reused for ordinary beams after a dual-edge sweep.
        var beam = EffectJson.read(JsonParser.parseString("""
                {"format_version":1, "materials":{"line":{"blend":"additive"}},
                 "emitters":[{"name":"beam","renderer":"beam","material":"line","width":0.1}]}
                """).getAsJsonObject());
        Vec3 start = new Vec3(-1, 0.2, 0);
        Vec3 end = new Vec3(-3, 0.4, 1);
        var endpoints = new EffectHandle(start);
        endpoints.setBeamEnd(end);
        var ray = new EmitterInstance(beam.emitters().get(0), 7L);
        builder.begin(cam, new Quaternionf());
        builder.add(beam, ray.update(0, endpoints.input(), true));
        var line = builder.finish().get(0);
        float[] positions = line.values();
        int tail = (line.instanceCount() - 1) * stride + 3;
        assertEquals(start.x, positions[0] + cam.x, 1e-5);
        assertEquals(start.y, positions[1] + cam.y, 1e-5);
        assertEquals(start.z, positions[2] + cam.z, 1e-5);
        assertEquals(end.x, positions[tail] + cam.x, 1e-5);
        assertEquals(end.y, positions[tail + 1] + cam.y, 1e-5);
        assertEquals(end.z, positions[tail + 2] + cam.z, 1e-5);

        // Exiting blade mode via setPose clears bladeSegment cleanly
        handle.setPose(EffectHandle.Pose.at(new Vec3(1, 2, 3)));
        assertFalse(handle.input().hasBladeSegment());
    }

    @Test
    void perInstanceMaterialParametersIsolateConcurrentHandlesSharingSameMaterial() {
        var effect = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": {
                    "shared": { "blend": "additive", "parameters": [1.0, 2.0, 3.0, 4.0] }
                  },
                  "emitters": [
                    { "name": "sparks", "renderer": "sprite", "material": "shared", "rate": 20, "lifetime": 1.0 }
                  ]
                }
                """).getAsJsonObject());
        var def = effect.emitters().get(0);

        var handleA = new EffectHandle(new Vec3(-5, 0, -10));
        handleA.setMaterialParameters(0.1f, 0.2f, 0.3f, 0.4f);
        var handleB = new EffectHandle(new Vec3(5, 0, -10));
        handleB.setMaterialParameters("shared", 0.9f, 0.8f, 0.7f, 0.6f);
        var handleParam = new EffectHandle(Vec3.ZERO);
        handleParam.setParameter("MaterialParameters", EffectHandle.ParameterValue.ofFloats(5f, 6f, 7f, 8f));
        assertEquals(new MaterialParametersOverride(5f, 6f, 7f, 8f),
                handleParam.input().resolveMaterialParameters("shared"));

        var emA = new EmitterInstance(def, 1L);
        var emB = new EmitterInstance(def, 2L);
        emA.update(0.0, handleA.input(), true);
        var snapA = emA.update(0.1, handleA.input(), true);
        emB.update(0.0, handleB.input(), true);
        var snapB = emB.update(0.1, handleB.input(), true);

        var builder = new EffectMeshBuilder(0);
        builder.begin(Vec3.ZERO, new Quaternionf());
        builder.add(effect, snapA);
        builder.add(effect, snapB);
        var meshes = builder.finish();
        assertEquals(2, meshes.size());
        assertEquals(new MaterialParametersOverride(0.1f, 0.2f, 0.3f, 0.4f), meshes.get(0).materialParameters());
        assertEquals(new MaterialParametersOverride(0.9f, 0.8f, 0.7f, 0.6f), meshes.get(1).materialParameters());

        // Different MaterialParameters overrides MUST NOT coalesce into the same draw batch!
        Matrix4f vp = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.1f, 200.0f);
        var coalesced = EffectGpuRenderer.coalesceForTest(meshes, vp);
        assertEquals(2, coalesced.size(), "Handles with distinct MaterialParameters overrides must keep separate uniform slots");

        handleA.clearMaterialParameters();
        assertNull(handleA.input().resolveMaterialParameters("shared"));
    }

    @Test
    void shaderPipelineCachePersistsAcrossInstancesAndPrewarmIsHeadlessSafe(@TempDir Path tempDir) {
        var cache1 = new LumenShaderPipelineCache(tempDir, 32);
        AtomicInteger compiles = new AtomicInteger();
        byte[] expected = "SPIRV_FAKE_BYTES_01".getBytes(StandardCharsets.UTF_8);

        byte[] first = cache1.getOrCompileBytes("test_ns", "sim.comp", "void main() {}", () -> {
            compiles.incrementAndGet();
            return expected;
        });
        assertArrayEquals(expected, first);
        assertEquals(1, compiles.get());

        // Memory hit
        byte[] second = cache1.getOrCompileBytes("test_ns", "sim.comp", "void main() {}", () -> {
            compiles.incrementAndGet();
            return expected;
        });
        assertArrayEquals(expected, second);
        assertEquals(1, compiles.get());
        assertEquals(1, cache1.stats().memoryHits());

        // Fresh instance hits disk cache
        var cache2 = new LumenShaderPipelineCache(tempDir, 32);
        byte[] fromDisk = cache2.getOrCompileBytes("test_ns", "sim.comp", "void main() {}", () -> {
            compiles.incrementAndGet();
            return "DIFFERENT".getBytes(StandardCharsets.UTF_8);
        });
        assertArrayEquals(expected, fromDisk);
        assertEquals(1, compiles.get());
        assertEquals(1, cache2.stats().diskHits());

        // Headless prewarm must safely return false without throwing
        assertFalse(VfxEffects.prewarmGpuEngine());
    }

    @Test
    void schemaMigrationAdaptiveRouterLodOverdrawMovingFrameHdrAndDiagnostics() {
        // L22: VfxSchemaVersion migration (v1/v2 + legacy aliases + invalid rejection)
        var v2 = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 2,
                  "materials": {
                    "m": { "blend_mode": "additive", "shader": "lumenfx:core/color" }
                  },
                  "emitters": [
                    { "name": "e", "renderer": "sprite", "material": "m", "rate": 5, "lifetime": 1 }
                  ]
                }
                """).getAsJsonObject());
        assertEquals(1, v2.emitters().size());
        assertThrows(JsonParseException.class, () -> VfxSchemaVersion.migrateToCurrent(
                JsonParser.parseString("{\"format_version\": 99}").getAsJsonObject()));

        // L32: AdaptiveSimulationRouter routes blade sweeps & critical VRAM small emitters to CPU
        var handle = new EffectHandle(Vec3.ZERO);
        handle.setBladeSegment(Vec3.ZERO, new Vec3(0, 2, 0));
        var bladeRoute = AdaptiveSimulationRouter.routeJsonEmitter(
                true, true, handle.input(), v2.emitters().get(0), LumenGpuMemoryTracker.Pressure.NORMAL);
        assertFalse(bladeRoute.useGpu());
        assertEquals("blade_segment_sweep", bladeRoute.reason());

        handle.clearBladeSegment();
        var gpuRoute = AdaptiveSimulationRouter.routeJsonEmitter(
                true, true, handle.input(), v2.emitters().get(0), LumenGpuMemoryTracker.Pressure.NORMAL);
        assertTrue(gpuRoute.useGpu());

        // L34/L35: Importance/screen-coverage LOD & OverdrawGuard
        assertEquals(LumenDynamicLodPolicy.Tier.FULL, LumenDynamicLodPolicy.evaluate(
                10000.0, 0.00001f, LumenDynamicLodPolicy.Importance.CRITICAL,
                LumenDynamicLodPolicy.LodDistances.DEFAULT, 1.8f, LumenGpuMemoryTracker.Pressure.CRITICAL));
        var overdraw = new LumenDynamicLodPolicy.OverdrawGuard(2.0f);
        assertTrue(overdraw.accept(1.5f, false, 1.2f));
        assertFalse(overdraw.accept(1.5f, false, 1.2f));
        assertTrue(overdraw.accept(1.5f, true, 1.2f), "First-person effects must never be shed by overdraw guard");

        // L44: MovingReferenceFrame linear + angular velocity (90 deg/s yaw around Y at offset (2,0,0) -> (0,0,-pi))
        var q0 = new Quaternionf();
        var q1 = new Quaternionf().rotateY((float) (Math.PI * 0.5));
        var frame = MovingReferenceFrame.fromStep(Vec3.ZERO, q0, new Vec3(1, 0, 0), q1, 1f, 1f, 1f, 1.0);
        // At t=1, offset (2,0,0) rotated by +90 deg Y points to (0,0,-2); omega=(0, +pi/2, 0); omega x r = (-pi, 0, 0) + linear(1,0,0)
        Vec3 vel = frame.pointVelocityMetersPerSecond(new Vec3(2, 0, 0));
        assertEquals(1.0 - Math.PI, vel.x, 1e-3);
        assertEquals(0.0, vel.y, 1e-3);
        assertEquals(0.0, vel.z, 1e-3);

        var attachHandle = new EffectHandle(Vec3.ZERO);
        try (var attachment = new MovingStructureAttachment(attachHandle, new Vec3(0, 1, 0))) {
            attachment.updateTransform(new Vec3(0, 0, 0), q0, 1f, 1f, 1f, 0.0);
            attachment.updateTransform(new Vec3(5, 0, 0), q0, 1f, 1f, 1f, 1.0);
            assertEquals(5.0, attachHandle.input().pose().position().x, 1e-4);
            assertEquals(1.0, attachHandle.input().pose().position().y, 1e-4);
            assertNotNull(attachHandle.input().ownerVelocity());
            assertEquals(500.0, attachHandle.input().ownerVelocity().x(), 1e-3); // 5 m/s -> 500 cm/s
        }

        // L45/L46: Vibrant abstract Probe SPI & HDR/Bloom double-post prevention
        try {
            VibrantVisualsCompat.registerProbe(() -> VibrantVisualsCompat.LightingEnvironment.LINEAR_DEFERRED);
            assertTrue(VibrantVisualsCompat.isHostVibrantModeDetected());
            assertEquals(ColourEncoding.LINEAR, VibrantVisualsCompat.effectiveColourEncoding());
            var hdrState = HdrPostProcessCoordinator.resolve(true, false);
            assertTrue(hdrState.externalPostOwner());
            assertFalse(hdrState.shouldRunLumenBloom(), "Must not double-bloom when Vibrant deferred lighting owns post");
            assertFalse(hdrState.shouldRunLumenTonemap(), "Must not double-tonemap when Vibrant deferred lighting owns post");
        } finally {
            VibrantVisualsCompat.clearProbes();
            VibrantVisualsCompat.setHostVibrantModeDetected(false);
        }
        var vanillaHdr = HdrPostProcessCoordinator.resolve(true, false);
        assertTrue(vanillaHdr.shouldRunLumenBloom());
        assertTrue(vanillaHdr.shouldRunLumenTonemap());

        // C15/C16: Public diagnostics & capabilities
        assertTrue(LumenFxDiagnostics.hasCapability(LumenFxDiagnostics.CAP_BLADE_SEGMENT_SWEEP));
        assertTrue(LumenFxDiagnostics.hasCapability(LumenFxDiagnostics.CAP_MATERIAL_PARAMETERS_OVERRIDE));
        assertTrue(LumenFxDiagnostics.hasCapability(LumenFxDiagnostics.CAP_MOVING_REFERENCE_FRAME));
        assertTrue(LumenFxDiagnostics.hasCapability(LumenFxDiagnostics.CAP_BONE_SOCKET_SPI));
        assertTrue(LumenFxDiagnostics.hasCapability(LumenFxDiagnostics.CAP_VIEWPORT_RENDERER));
        var telemetry = LumenFxDiagnostics.snapshot();
        assertNotNull(telemetry.fxBudget());
        assertNotNull(telemetry.vram());
        assertNotNull(telemetry.shaderCache());
        assertNotNull(telemetry.worldGeometryCache());

        // C11/C12/L48: BoneSocket SPI priority & fault isolation + U34 Viewport capabilities
        try {
            VfxBoneSocketRegistry.registerProvider("low", 10,
                    (entity, socket, pt) -> new VfxBoneSocketRegistry.SocketTransform(
                            new Vec3(1, 2, 3), new Quaternionf()));
            VfxBoneSocketRegistry.registerProvider("faulty", 500,
                    (entity, socket, pt) -> { throw new RuntimeException("simulated optional mod failure"); });
            VfxBoneSocketRegistry.registerProvider("high", 100,
                    (entity, socket, pt) -> new VfxBoneSocketRegistry.SocketTransform(
                            new Vec3(9, 8, 7), new Quaternionf()));
            assertEquals(3, VfxBoneSocketRegistry.providerCount());
            assertEquals(List.of("faulty", "high", "low"),
                    VfxBoneSocketRegistry.registeredProviderIds());
            VfxBoneSocketRegistry.unregisterProvider("faulty");
            assertEquals(List.of("high", "low"),
                    VfxBoneSocketRegistry.registeredProviderIds());
            assertNull(VfxBoneSocketRegistry.sample(null, "right_hand", 0.5f));
            var normTransform = new VfxBoneSocketRegistry.SocketTransform(
                    new Vec3(1, 2, 3), new Quaternionf(0, 0, 0, 2), 2.0f, 2.0f, 2.0f, null);
            assertEquals(1.0f, normTransform.rotationCopy().lengthSquared(), 1e-4f);
            assertEquals(2.0f, normTransform.uniformScale(), 1e-4f);
            // C03: mutating returned worldRotation must NEVER corrupt cached transform
            Quaternionf mutated = normTransform.worldRotation();
            mutated.set(2.0f, 0.0f, 0.0f, 0.0f);
            assertEquals(1.0f, normTransform.worldRotation().lengthSquared(), 1e-4f,
                    "SocketTransform.worldRotation() must return a defensive copy");
            // C04: zero and non-finite quaternions must be rejected
            assertThrows(IllegalArgumentException.class,
                    () -> new VfxBoneSocketRegistry.SocketTransform(
                            new Vec3(0, 0, 0), new Quaternionf(0, 0, 0, 0)));
            assertThrows(IllegalArgumentException.class,
                    () -> new VfxBoneSocketRegistry.SocketTransform(
                            new Vec3(0, 0, 0), new Quaternionf(Float.NaN, 0, 0, 1)));
            assertThrows(IllegalArgumentException.class,
                    () -> new VfxBoneSocketRegistry.SocketTransform(
                            new Vec3(Double.NaN, 0, 0), new Quaternionf()));
        } finally {
            VfxBoneSocketRegistry.clearProviders();
        }

        // C03: VfxExtractedFrame freezes EffectMesh elements until release()
        var spriteDef = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": { "m": { "blend": "alpha", "fragment_shader": "lumenfx:core/color" } },
                  "emitters": [
                    { "name": "s", "renderer": "sprite", "material": "m", "rate": 60, "lifetime": 1, "width": 0.5, "height": 0.5 }
                  ]
                }
                """).getAsJsonObject());
        var hFreeze = new EffectHandle(Vec3.ZERO);
        var eFreeze = new EmitterInstance(spriteDef.emitters().get(0), 7L);
        eFreeze.update(0.0, hFreeze.input(), true);
        var bFreeze = new EffectMeshBuilder(0);
        bFreeze.begin(new Vec3(0, 0, 5), new Quaternionf());
        bFreeze.add(spriteDef, eFreeze.update(0.2, hFreeze.input(), true));
        var builtMeshes = bFreeze.finish();
        assertFalse(builtMeshes.isEmpty());
        var rawFrame = new EffectFrame(1L, 0.2, builtMeshes);
        var extracted = VfxFrameExtractor.extract(
                1L, rawFrame, new Vec3(0, 0, 5), new Matrix4f(), new Matrix4f(),
                false, false, null, null);
        EffectMesh frozenMesh = extracted.postOitMeshes().get(0);
        assertTrue(frozenMesh.isFrozen(), "Extracted EffectMesh must be frozen against mutation");
        assertThrows(IllegalStateException.class, () -> frozenMesh.firstPerson(true));
        assertThrows(IllegalStateException.class, frozenMesh::values,
                "Frozen EffectMesh must deny direct mutable backing-array access");
        assertThrows(IllegalStateException.class, () -> frozenMesh.unfreeze(EffectMesh.newFreezeToken()),
                "External caller with wrong FreezeToken must not unfreeze snapshot mesh");
        var roBuf = frozenMesh.readOnlyValues();
        assertTrue(roBuf.remaining() > 0);
        assertThrows(ReadOnlyBufferException.class, () -> roBuf.put(0, 0.0f),
                "Read-only view of frozen EffectMesh must reject writes");
        extracted.release();
        assertFalse(frozenMesh.isFrozen(), "Releasing extracted frame must unfreeze pooled meshes");
        assertNotNull(frozenMesh.values(), "Unfrozen mesh becomes writable for pool reuse");

        // Regression test (Root Cause A): Camera far from world origin (250, 64, -300) must NOT double-subtract
        // cameraPosition from camera-relative EffectMesh bounds for CPU Sprite or CPU Ribbon meshes, even under
        // high budget pressure that shrinks farDistance below |cameraPosition|.
        var farCam = new Vec3(250.0, 64.0, -300.0);
        var nearEffectPos = new Vec3(250.0, 64.0, -303.5);
        var distantEffectPos = new Vec3(450.0, 64.0, -300.0);
        var ribbonDef = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": { "r": { "blend": "alpha", "fragment_shader": "lumenfx:core/color" } },
                  "emitters": [
                    { "name": "rib", "renderer": "ribbon", "material": "r", "rate": 60, "lifetime": 1, "width": 0.4, "height": 0.4 }
                  ]
                }
                """).getAsJsonObject());
        var ribbonHandle = new EffectHandle(nearEffectPos);
        var ribbonEmitter = new EmitterInstance(ribbonDef.emitters().get(0), 11L);
        ribbonEmitter.update(0.0, ribbonHandle.input(), true);
        ribbonHandle.moveTo(nearEffectPos.add(0.4, 0.0, 0.0));
        ribbonEmitter.update(0.05, ribbonHandle.input(), true);
        ribbonHandle.moveTo(nearEffectPos.add(0.8, 0.1, 0.0));
        var ribbonSnap = ribbonEmitter.update(0.10, ribbonHandle.input(), true);

        var nearSpriteHandle = new EffectHandle(nearEffectPos);
        var nearSpriteEmitter = new EmitterInstance(spriteDef.emitters().get(0), 13L);
        nearSpriteEmitter.update(0.0, nearSpriteHandle.input(), true);
        var nearSpriteSnap = nearSpriteEmitter.update(0.2, nearSpriteHandle.input(), true);

        var farSpriteHandle = new EffectHandle(distantEffectPos);
        var farSpriteEmitter = new EmitterInstance(spriteDef.emitters().get(0), 17L);
        farSpriteEmitter.update(0.0, farSpriteHandle.input(), true);
        var farSpriteSnap = farSpriteEmitter.update(0.2, farSpriteHandle.input(), true);

        var farBuilder = new EffectMeshBuilder(0);
        farBuilder.begin(farCam, new Quaternionf());
        farBuilder.add(spriteDef, nearSpriteSnap);
        farBuilder.add(ribbonDef, ribbonSnap);
        var nearFarOriginMeshes = farBuilder.finish();
        assertEquals(2, nearFarOriginMeshes.size(), "Expected both CPU Sprite and CPU Ribbon meshes near far-origin camera");

        // Simulate elevated render pressure so farDistance shrinks to ~44.8m (well below |farCam| ~= 395.7m)
        var pressuredBudget = new LumenGlobalFxBudget(
                new LumenGpuMemoryTracker(64L * 1024L * 1024L), 4096, 2.0f, 2.0f);
        for (int f = 0; f < 10; f++) {
            pressuredBudget.recordRenderNanos(8_000_000L);
            pressuredBudget.beginFrame();
        }
        var extractedNear = VfxFrameExtractor.extract(
                2L, new EffectFrame(1L, 0.2, nearFarOriginMeshes), farCam,
                new Matrix4f(), new Matrix4f(), false, false, pressuredBudget, null);
        assertEquals(0, extractedNear.stats().culledMeshCount(),
                "CPU Sprite and Ribbon near camera at (250, 64, -300) must never be culled under distance LOD");
        assertEquals(2, extractedNear.postOitMeshes().size(),
                "Both near-camera meshes at (250, 64, -300) must survive extraction");
        EffectMesh firstPooledSprite = extractedNear.postOitMeshes().get(0);
        EffectMesh firstPooledRibbon = extractedNear.postOitMeshes().get(1);
        assertTrue(firstPooledSprite.isFrozen() && firstPooledRibbon.isFrozen());

        // Regression test (Root Cause B — pool reuse): releasing extracted frame allows EffectMeshBuilder.begin()
        // to reuse the exact pooled EffectMesh instances on the next frame instead of evicting them.
        extractedNear.release();
        assertFalse(firstPooledSprite.isFrozen() || firstPooledRibbon.isFrozen());
        farBuilder.begin(farCam, new Quaternionf());
        farBuilder.add(spriteDef, nearSpriteSnap);
        farBuilder.add(ribbonDef, ribbonSnap);
        var reusedMeshes = farBuilder.finish();
        assertEquals(2, reusedMeshes.size());
        assertSame(firstPooledSprite, reusedMeshes.get(0), "Released CPU Sprite EffectMesh must be reused from pool");
        assertSame(firstPooledRibbon, reusedMeshes.get(1), "Released CPU Ribbon EffectMesh must be reused from pool");

        // Verify genuinely distant camera-relative mesh (200m from camera) IS culled by LOD policy
        var distantBuilder = new EffectMeshBuilder(0);
        distantBuilder.begin(farCam, new Quaternionf());
        distantBuilder.add(spriteDef, farSpriteSnap);
        var distantMeshes = distantBuilder.finish();
        assertFalse(distantMeshes.isEmpty());
        var extractedFar = VfxFrameExtractor.extract(
                3L, new EffectFrame(1L, 0.2, distantMeshes), farCam,
                new Matrix4f(), new Matrix4f(), false, false, pressuredBudget, null);
        assertEquals(1, extractedFar.stats().culledMeshCount(),
                "Mesh genuinely 200m away from camera at (250, 64, -300) must be culled");
        assertTrue(extractedFar.postOitMeshes().isEmpty());
        extractedFar.release();

        // Regression test (Root Cause B — single-frame budget accounting & release contract in VfxEngine.draw):
        var singleFrameBudget = new LumenGlobalFxBudget(
                new LumenGpuMemoryTracker(64L * 1024L * 1024L), 4096, 4.0f, 4.0f);
        singleFrameBudget.beginFrame();
        assertEquals(1L, singleFrameBudget.frameIndex());
        singleFrameBudget.recordRenderNanos(2_000_000L);
        singleFrameBudget.beginFrame();
        assertEquals(2L, singleFrameBudget.frameIndex());
        assertEquals(2.0f * 0.2f, singleFrameBudget.snapshot().smoothedRenderMs(), 1e-4f,
                "Single-recorded 2ms render frame after initial 0ms frame must smooth to exactly 0.4ms, not double-counted 0.8ms");
        var vfxEnginePath = Path.of("src/main/java/com/kltyton/lumenfx/client/VfxEngine.java");
        if (!Files.exists(vfxEnginePath)) {
            vfxEnginePath = Path.of("common/src/main/java/com/kltyton/lumenfx/client/VfxEngine.java");
        }
        String vfxEngineSource;
        try {
            vfxEngineSource = Files.readString(vfxEnginePath);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        int drawStart = vfxEngineSource.indexOf("public void draw(FrameInput view, Matrix4fc modelView, LumenRenderTarget target)");
        int drawEnd = vfxEngineSource.indexOf("public VfxExtractedFrame extractFrame(", drawStart);
        assertTrue(drawStart > 0 && drawEnd > drawStart, "Expected VfxEngine.draw method");
        String drawBody = vfxEngineSource.substring(drawStart, drawEnd);
        assertFalse(drawBody.contains("beginFrame("), "VfxEngine.draw must not double-call LumenGlobalFxBudget.beginFrame()");
        assertFalse(drawBody.contains("recordRenderNanos("), "VfxEngine.draw must not double-call recordRenderNanos()");
        assertTrue(drawBody.contains("finally") && drawBody.contains("extracted.release()"),
                "VfxEngine.draw must always release VfxExtractedFrame in a finally block");

        // C05: VfxGameClock honors /tick rate, /tick freeze, and /tick step (incl. client overshoot/rollback -> exact 3/40 s)
        var clk = VfxGameClock.ClockState.INITIAL;
        clk = VfxGameClock.stepClock(clk, 293L, 0.0f, 40.0f, true);
        double frozenBeforeStep = clk.sampledSeconds();
        // Simulate client transient prediction overshoot to tick 297 + partial 0.6 during /tick step 3, then settle at 296 frozen
        clk = VfxGameClock.stepClock(clk, 294L, 0.5f, 40.0f, false);
        clk = VfxGameClock.stepClock(clk, 297L, 0.6f, 40.0f, false);
        clk = VfxGameClock.stepClock(clk, 296L, 0.0f, 40.0f, true);
        assertEquals(3.0 / 40.0, clk.sampledSeconds() - frozenBeforeStep, 1e-9,
                "/tick step 3 at 40 TPS must advance frozen endpoints by exactly 3/40 s (75 ms) even after client overshoot/rollback");
        // Additional frozen frames at tick 296 must remain stationary
        var clkStillFrozen = VfxGameClock.stepClock(clk, 296L, 0.9f, 40.0f, true);
        assertEquals(clk.sampledSeconds(), clkStillFrozen.sampledSeconds(), 1e-9);

        // C11/C12: 3-axis non-uniform & negative signed scale preservation through Blaze3dKeyframeAdapter
        var signedHandle = new EffectHandle(Vec3.ZERO);
        var boundSigned = new KeyframeEffectPlaybackAdapter.BoundHandle() {
            @Override public Object rawHandle() { return signedHandle; }
            @Override public boolean isAlive() { return signedHandle.isAlive(); }
            @Override public void updatePose(double x, double y, double z, float qx, float qy, float qz, float qw,
                                             float scale, double[] actorPosition, double[] actorVelocityCmPerSec) {
                signedHandle.setPose(new EffectHandle.Pose(new Vec3(x, y, z), qx, qy, qz, qw, scale));
            }
            @Override public void updatePose(double x, double y, double z, float qx, float qy, float qz, float qw,
                                             float sx, float sy, float sz, double[] actorPosition, double[] actorVelocityCmPerSec) {
                signedHandle.setPose(new EffectHandle.Pose(new Vec3(x, y, z), qx, qy, qz, qw, sx, sy, sz));
            }
            @Override public void setBeamEnd(double x, double y, double z) { }
            @Override public void close() { signedHandle.close(); }
        };
        boundSigned.updatePose(1, 2, 3, 0, 0, 0, 1, -1.0f, 2.0f, 3.0f, null, null);
        assertEquals(-1.0f, signedHandle.input().pose().scaleX(), 1e-5f);
        assertEquals(2.0f, signedHandle.input().pose().scaleY(), 1e-5f);
        assertEquals(3.0f, signedHandle.input().pose().scaleZ(), 1e-5f);

        // C13/C14: Typed MoLang parameters + long-scene (>600 cues) authoritative event ID idempotency
        var typedParams = KeyframeEffectParams.fromTypedParameters(
                Map.of("variable.scale", 2.5f, "v.follow", 0, "variable.custom_power", 42),
                true, true, null);
        assertEquals(2.5f, typedParams.scale(), 1e-4f);
        assertFalse(typedParams.follow(), "Numeric 0 must evaluate to false per MoLang boolean rules");
        assertEquals(42, typedParams.extraParameters().get("custom_power"));

        var prevAdapter = KeyframeEffectManager.adapter();
        try {
            int[] spawnCount = { 0 };
            KeyframeEffectManager.installAdapter(
                    new KeyframeEffectPlaybackAdapter() {
                        @Override public boolean hasEffect(String canonicalId) { return true; }
                        @Override public boolean requiresLevel() { return false; }
                        @Override public BoundHandle spawn(ClientLevel level, String canonicalId,
                                                           double x, double y, double z, long seed,
                                                           KeyframeEffectParams params,
                                                           boolean trackRenderSamples) {
                            spawnCount[0]++;
                            return boundSigned;
                        }
                    });
            Object fakeHost = new Object();
            for (int i = 0; i < 600; i++) {
                KeyframeEffectManager.handleAuthoritativeKeyframe(
                        null, fakeHost, null, null, "animcue", "lumenfx:test/hit", null,
                        "follow=false", false, 0, 0, 0, false, null,
                        "animcue:sess-long:0:PARTICLE:" + i + ":" + (i * 50), null);
            }
            assertEquals(600, spawnCount[0]);
            // Re-sending cue #0 after >512 cues in the same epoch MUST stay deduplicated!
            KeyframeEffectManager.handleAuthoritativeKeyframe(
                    null, fakeHost, null, null, "animcue", "lumenfx:test/hit", null,
                    "follow=false", false, 0, 0, 0, false, null,
                    "animcue:sess-long:0:PARTICLE:0:0", null);
            assertEquals(600, spawnCount[0], "Long-scene cue #0 in same epoch must never re-fire after LRU eviction");
            // Same cue #0 in next epoch (epoch 1) at the EXACT same timestamp MUST fire cleanly
            KeyframeEffectManager.handleAuthoritativeKeyframe(
                    null, fakeHost, null, null, "animcue", "lumenfx:test/hit", null,
                    "follow=false", false, 0, 0, 0, false, null,
                    "animcue:sess-long:1:PARTICLE:0:0", null);
            assertEquals(601, spawnCount[0], "New epoch cue #0 at same timestamp must fire cleanly");
            // Authoritative epoch reader prioritizes Frame.epoch() > ClientScene.epoch() > ledger().epoch() > null
            record FakeFrame(int epoch) {}
            record FakeScene(int epoch) {}
            assertEquals(7, AnimCueKeyframeBridge
                    .resolveAuthoritativeSceneEpoch(new FakeScene(3), new FakeFrame(7), null));
            assertEquals(3, AnimCueKeyframeBridge
                    .resolveAuthoritativeSceneEpoch(new FakeScene(3), new Object(), null));
            assertNull(AnimCueKeyframeBridge
                    .resolveAuthoritativeSceneEpoch(new Object(), new Object(), null));
            KeyframeEffectManager.stopForHost(fakeHost);
        } finally {
            if (prevAdapter != null) {
                KeyframeEffectManager.installAdapter(prevAdapter);
            }
        }

        // L46/L47: HdrPostProcessCoordinator native & external handoff encode modes + GPU pass metrics
        HdrPostProcessCoordinator.resetMetrics();
        var vanillaState = HdrPostProcessCoordinator.resolve(true, false);
        assertEquals(1, HdrPostProcessCoordinator.nativeEncodeShaderCode(vanillaState));
        var externalState = HdrPostProcessCoordinator.resolve(true, true);
        assertEquals(0, HdrPostProcessCoordinator.nativeEncodeShaderCode(externalState));
        assertEquals(0, HdrPostProcessCoordinator.externalTransferEncodeCode(externalState, ColourEncoding.LINEAR, true));
        assertEquals(0, HdrPostProcessCoordinator.externalTransferEncodeCode(externalState, ColourEncoding.UNKNOWN, true));
        assertEquals(1, HdrPostProcessCoordinator.externalTransferEncodeCode(externalState, ColourEncoding.SRGB, false));
        HdrPostProcessCoordinator.recordGpuEncodePass(true, 0);
        assertEquals(0, HdrPostProcessCoordinator.metrics().lastExternalTransferMode());
        assertEquals(1L, HdrPostProcessCoordinator.metrics().gpuEncodePasses());

        // U34: VfxViewportRenderer isolated preview lifecycle, handle invalidation on close, and frozen preview frames
        var viewportCaps = VfxViewportRenderer.queryCapabilities();
        assertFalse(viewportCaps.gpuAvailable(), "Headless test environment has no active GPU device");
        EffectHandle previewHandleRef;
        try (var viewport = new VfxViewportRenderer()) {
            assertNull(viewport.activeHandle());
            previewHandleRef = viewport.spawnIsolatedPreview(spriteDef, Vec3.ZERO, 99L);
            assertNotNull(previewHandleRef);
            assertTrue(previewHandleRef.isAlive());
            var frame1 = viewport.stepPreview(new Vec3(0, 0, 5), new Quaternionf(), 0.1f);
            assertNotNull(frame1);
            assertTrue(frame1.hasGeometry(), "Isolated viewport preview must produce geometry headlessly");
            assertTrue(frame1.meshes().get(0).isFrozen(), "Returned preview frame mesh must be frozen");
            int frame1Instances = frame1.meshes().get(0).instanceCount();
            var frame2 = viewport.stepPreview(new Vec3(0, 0, 5), new Quaternionf(), 0.1f);
            assertNotNull(frame2);
            assertEquals(frame1Instances, frame1.meshes().get(0).instanceCount(),
                    "Subsequent stepPreview must never overwrite previously returned preview frame meshes");
            Assertions.assertNotSame(frame1.meshes().get(0), frame2.meshes().get(0));
            assertEquals(0.2, viewport.previewClockSeconds(), 1e-5);
        }
        assertFalse(previewHandleRef.isAlive(), "Closing VfxViewportRenderer must immediately invalidate its preview handle");
        var closedViewport = new VfxViewportRenderer();
        closedViewport.close();
        assertTrue(closedViewport.isClosed());
        assertThrows(IllegalStateException.class, () -> closedViewport.spawnIsolatedPreview(spriteDef, Vec3.ZERO, 1L));

        // C09: LumenServerCompat must be dedicated-server-safe (zero client imports/references)
        assertEquals(3, LumenServerCompat.chunkX(new ChunkPos(3, -5)));
        assertEquals(-5, LumenServerCompat.chunkZ(new ChunkPos(3, -5)));
        assertNotNull(LumenServerCompat.nearestDirection(new Vec3(0, 1, 0)));
    }

    @Test
    void deformedVertexBasisContractExpandsInOrderBeforeMainAndLeavesLegacySnippetsUntouched() throws IOException {
        Function<String, String> expandGlsl = raw -> {
            var mojExpander = new GlslPreprocessor() {
                @Override
                public String applyImport(boolean isRelative, String path) {
                    int colon = path.indexOf(':');
                    String namespace = colon >= 0 ? path.substring(0, colon) : "minecraft";
                    String rel = colon >= 0 ? path.substring(colon + 1) : path;
                    String resource = "/assets/" + namespace + "/shaders/include/" + rel;
                    try (InputStream stream = CrossEngineFidelityAndArchitectureTest.class.getResourceAsStream(resource)) {
                        assertNotNull(stream, "Missing GLSL include on classpath: " + resource);
                        return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
                    } catch (IOException e) {
                        throw new UncheckedIOException("Failed reading GLSL include: " + resource, e);
                    }
                }
            };
            return String.join("\n", mojExpander.process(raw)).replace("\r\n", "\n");
        };

        String vat3Snippet = """
                #version 330
                #define LFX_VERTEX_OUTPUTS_BASIS 1
                vec3 lfxVertexOutputNormal;
                vec4 lfxVertexOutputTangent;
                #if LFX_MATERIAL_BASIS
                vec3 lfxVertexMaterialNormal;
                vec3 lfxVertexMaterialTangent;
                vec3 lfxVertexMaterialBinormal;
                float lfxVertexMaterialBasisDeterminant;
                #endif
                vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter) {
                    lfxVertexOutputNormal = normalize(vec3(0.0, 0.0, 1.0));
                    lfxVertexOutputTangent = vec4(1.0, 0.0, 0.0, 1.0);
                    return vec3(0.0, 0.25, 0.0);
                }
                #if LFX_PARTICLE_MOTION
                vec3 lfx_material_vertex_previous(vec3 position, vec3 particleCenter) {
                    return vec3(0.0, 0.25, 0.0);
                }
                #endif
                """;
        String legacySnippet = """
                #version 330
                vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter) {
                    return vec3(0.0);
                }
                #if LFX_PARTICLE_MOTION
                vec3 lfx_material_vertex_previous(vec3 position, vec3 particleCenter) {
                    return vec3(0.0);
                }
                #endif
                """;

        Identifier vat3Id = LumenFx.id("test/vat3_deformed_basis");
        Identifier legacyId = LumenFx.id("test/legacy_wpo_only");
        for (String shaderName : List.of("core/instance_mesh", "core/niagara_gpu_mesh")) {
            Identifier rendererId = LumenFx.id(shaderName);
            String resource = "/assets/lumenfx/shaders/" + shaderName + ".vsh";
            String expandedBase;
            try (InputStream stream = CrossEngineFidelityAndArchitectureTest.class.getResourceAsStream(resource)) {
                assertNotNull(stream, "Missing mesh vertex shader resource: " + resource);
                expandedBase = expandGlsl.apply(new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n"));
            }
            LumenShaderSource host = (id, type) -> {
                if (type != LumenShaderType.VERTEX) return null;
                if (id.equals(rendererId)) return expandedBase;
                if (id.equals(vat3Id)) return vat3Snippet;
                if (id.equals(legacyId)) return legacySnippet;
                return null;
            };
            var vertexShaders = new MaterialVertexShaders(host);
            Identifier combinedVat3Id = vertexShaders.create(rendererId, vat3Id);
            assertTrue(combinedVat3Id.getPath().startsWith("vertex_material/"),
                    "Expected vertex_material/* id, got " + combinedVat3Id);
            String combinedVat3 = vertexShaders.get(combinedVat3Id, LumenShaderType.VERTEX);
            assertNotNull(combinedVat3);
            assertFalse(combinedVat3.contains("#moj_import"), "Expanded vertex shader must contain no #moj_import");

            int protoIdx = combinedVat3.indexOf("vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter);");
            int defineIdx = combinedVat3.indexOf("\n#define LFX_VERTEX_OUTPUTS_BASIS 1\n");
            int normalDeclIdx = combinedVat3.indexOf("\nvec3 lfxVertexOutputNormal;\n");
            int tangentDeclIdx = combinedVat3.indexOf("\nvec4 lfxVertexOutputTangent;\n");
            int mainIdx = combinedVat3.indexOf("void main()");
            int preSeedIdx = combinedVat3.indexOf("lfxVertexOutputNormal = effectNormal;", mainIdx);
            int callIdx = combinedVat3.indexOf("position += lfx_material_vertex_current(position, effectParticleCenter);", mainIdx);
            int postWriteIdx = combinedVat3.indexOf("effectNormal = lfxVertexOutputNormal;", mainIdx);
            int unmirroredWriteIdx = combinedVat3.indexOf("effectUnmirrored = lfxVertexOutputTangent.w;", mainIdx);
            int basisSyncIdx = combinedVat3.indexOf("lfxVertexMaterialBinormal = cross(lfxVertexOutputNormal, lfxVertexOutputTangent.xyz) * lfxVertexOutputTangent.w;", mainIdx);

            assertTrue(protoIdx >= 0 && defineIdx > protoIdx && normalDeclIdx > defineIdx
                            && tangentDeclIdx > normalDeclIdx && mainIdx > tangentDeclIdx,
                    shaderName + " must inject #define LFX_VERTEX_OUTPUTS_BASIS 1 and lfxVertexOutput* declarations after material_vertex.glsl and before void main()");
            assertTrue(preSeedIdx > mainIdx && callIdx > preSeedIdx && postWriteIdx > callIdx
                            && unmirroredWriteIdx > postWriteIdx && basisSyncIdx > unmirroredWriteIdx,
                    shaderName + " must seed lfxVertexOutput* before lfx_material_vertex_current() and export deformed basis after");

            for (int materialBasis : new int[] { 0, 1 }) {
                var defines = LumenShaderDefines.builder()
                        .define("LFX_VERTEX_MATERIAL", 1)
                        .define("LFX_KIND_MESH", 1)
                        .define("LFX_MATERIAL_BASIS", materialBasis)
                        .define("LFX_CSM_PARTICLE_MESH")
                        .build();
                var scanned = GlslSourceScanner.scan(combinedVat3, defines);
                assertEquals(1, scanned.mains().size(), shaderName + " must retain single main() with LFX_VERTEX_OUTPUTS_BASIS");
                assertTrue(scanned.identifiers().contains("lfxVertexOutputNormal"));
                assertTrue(scanned.identifiers().contains("lfxVertexOutputTangent"));
                assertTrue(scanned.identifiers().contains("lfx_csm_vertex_clip"),
                        shaderName + " combined vertex_material shader must keep CSM vertex hook intact");
            }

            Identifier combinedLegacyId = vertexShaders.create(rendererId, legacyId);
            String combinedLegacy = vertexShaders.get(combinedLegacyId, LumenShaderType.VERTEX);
            assertNotNull(combinedLegacy);
            var legacyDefines = LumenShaderDefines.builder()
                    .define("LFX_VERTEX_MATERIAL", 1)
                    .define("LFX_KIND_MESH", 1)
                    .define("LFX_MATERIAL_BASIS", 0)
                    .build();
            var scannedLegacy = GlslSourceScanner.scan(combinedLegacy, legacyDefines);
            assertEquals(1, scannedLegacy.mains().size());
            assertFalse(scannedLegacy.identifiers().contains("lfxVertexOutputNormal"),
                    shaderName + " without LFX_VERTEX_OUTPUTS_BASIS must leave deformed-basis branch inactive");
            assertFalse(scannedLegacy.identifiers().contains("lfxVertexOutputTangent"),
                    shaderName + " without LFX_VERTEX_OUTPUTS_BASIS must leave deformed-basis branch inactive");
        }
    }

    @Test
    void particleShadowPipelinesSelectsVertexNormalDefineForVertexMaterialPipelines() {
        Identifier vertexMaterialShader = LumenFx.id("vertex_material/deadbeef01234567");
        Identifier fragmentShader = LumenFx.id("core/effect");

        LumenRenderPipeline meshVertexMat = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_mesh_vmat"))
                .withVertexShader(vertexMaterialShader)
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_MESH", 1)
                .withShaderDefine("LFX_VERTEX_MATERIAL", 1)
                .build();
        assertEquals("LFX_CSM_PARTICLE_MESH", ParticleShadowPipelines.vertexNormalDefine(meshVertexMat, false));

        LumenRenderPipeline spriteVertexMat = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_sprite_vmat"))
                .withVertexShader(vertexMaterialShader)
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_SPRITE", 1)
                .withShaderDefine("LFX_VERTEX_MATERIAL", 1)
                .build();
        assertEquals("LFX_CSM_PARTICLE_SPRITE", ParticleShadowPipelines.vertexNormalDefine(spriteVertexMat, false));

        LumenRenderPipeline gpuRibbonDefine = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_gpu_ribbon_vmat_define"))
                .withVertexShader(vertexMaterialShader)
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_RIBBON", 1)
                .withShaderDefine("LFX_GPU_NIAGARA", 1)
                .build();
        assertEquals("LFX_CSM_PARTICLE_RIBBON", ParticleShadowPipelines.vertexNormalDefine(gpuRibbonDefine, false));

        LumenRenderPipeline gpuRibbonLayout = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_gpu_ribbon_vmat_layout"))
                .withVertexShader(vertexMaterialShader)
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_RIBBON", 1)
                .withBindGroupLayout(LumenBindGroupLayout.builder()
                        .withUniform("NiagaraRibbonData", LumenUniformType.UNIFORM_BUFFER)
                        .build())
                .build();
        assertEquals("LFX_CSM_PARTICLE_RIBBON", ParticleShadowPipelines.vertexNormalDefine(gpuRibbonLayout, false));

        LumenRenderPipeline cpuRibbonNoBasis = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_cpu_ribbon_vmat_no_basis"))
                .withVertexShader(vertexMaterialShader)
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_RIBBON", 1)
                .withShaderDefine("LFX_MATERIAL_BASIS", 0)
                .build();
        assertNull(ParticleShadowPipelines.vertexNormalDefine(cpuRibbonNoBasis, false));
        assertEquals("LFX_CSM_PARTICLE_RIBBON", ParticleShadowPipelines.vertexNormalDefine(cpuRibbonNoBasis, true));

        LumenRenderPipeline cpuRibbonMaterialBasis = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_cpu_ribbon_vmat_basis"))
                .withVertexShader(vertexMaterialShader)
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_RIBBON", 1)
                .withShaderDefine("LFX_MATERIAL_BASIS", 1)
                .build();
        assertEquals("LFX_CSM_PARTICLE_RIBBON", ParticleShadowPipelines.vertexNormalDefine(cpuRibbonMaterialBasis, false));

        LumenRenderPipeline naniteFullscreen = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/test_nanite_mesh"))
                .withVertexShader(LumenFx.id("post/fullscreen"))
                .withFragmentShader(fragmentShader)
                .withShaderDefine("LFX_KIND_MESH", 1)
                .withShaderDefine("LFX_NANITE_MATERIAL", 1)
                .build();
        assertNull(ParticleShadowPipelines.vertexNormalDefine(naniteFullscreen, false));
    }

    @Test
    void autoIndexBufferGeneratesIdentityIndicesForNonQuadTopologiesAndQuadFansForQuads() {
        ByteBuffer triangles = ByteBuffer.allocate(6 * LumenIndexType.SHORT.bytes).order(ByteOrder.LITTLE_ENDIAN);
        LumenAutoIndexBuffer.fillIndices(LumenPrimitiveTopology.TRIANGLES, triangles, 6, LumenIndexType.SHORT);
        triangles.flip();
        short[] triangleIndices = new short[6];
        for (int i = 0; i < 6; i++) triangleIndices[i] = triangles.getShort();
        assertArrayEquals(new short[] {0, 1, 2, 3, 4, 5}, triangleIndices);

        ByteBuffer trianglesInt = ByteBuffer.allocate(6 * LumenIndexType.INT.bytes).order(ByteOrder.LITTLE_ENDIAN);
        LumenAutoIndexBuffer.fillIndices(LumenPrimitiveTopology.TRIANGLES, trianglesInt, 6, LumenIndexType.INT);
        trianglesInt.flip();
        int[] triangleIntIndices = new int[6];
        for (int i = 0; i < 6; i++) triangleIntIndices[i] = trianglesInt.getInt();
        assertArrayEquals(new int[] {0, 1, 2, 3, 4, 5}, triangleIntIndices);

        ByteBuffer debugLines = ByteBuffer.allocate(6 * LumenIndexType.SHORT.bytes).order(ByteOrder.LITTLE_ENDIAN);
        LumenAutoIndexBuffer.fillIndices(LumenPrimitiveTopology.DEBUG_LINES, debugLines, 6, LumenIndexType.SHORT);
        debugLines.flip();
        short[] debugLineIndices = new short[6];
        for (int i = 0; i < 6; i++) debugLineIndices[i] = debugLines.getShort();
        assertArrayEquals(new short[] {0, 1, 2, 3, 4, 5}, debugLineIndices);

        ByteBuffer quads = ByteBuffer.allocate(6 * LumenIndexType.SHORT.bytes).order(ByteOrder.LITTLE_ENDIAN);
        LumenAutoIndexBuffer.fillIndices(LumenPrimitiveTopology.QUADS, quads, 6, LumenIndexType.SHORT);
        quads.flip();
        short[] quadIndices = new short[6];
        for (int i = 0; i < 6; i++) quadIndices[i] = quads.getShort();
        assertArrayEquals(new short[] {0, 1, 2, 2, 3, 0}, quadIndices);

        ByteBuffer quadsInt = ByteBuffer.allocate(12 * LumenIndexType.INT.bytes).order(ByteOrder.LITTLE_ENDIAN);
        LumenAutoIndexBuffer.fillIndices(LumenPrimitiveTopology.QUADS, quadsInt, 12, LumenIndexType.INT);
        quadsInt.flip();
        int[] quadIntIndices = new int[12];
        for (int i = 0; i < 12; i++) quadIntIndices[i] = quadsInt.getInt();
        assertArrayEquals(new int[] {0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4}, quadIntIndices);
    }

    @Test
    void cpuSpriteSubImagePackingWritesCellCoordinatesAndWrapsModuloAtlasSize() {
        float[] packed = new float[8];

        // 1x4 atlas: subImage = 0
        assertEquals(0f, EffectMeshBuilder.packSubImageUvs(0f, 1f, 4f, true, packed, 0, 4), 1e-6f);
        assertArrayEquals(new float[] {0f, 0f, 1f, 0.25f, 0f, 1f, 1f, 0.25f}, packed, 1e-6f);
        assertSubImageCellRange(packed, 0, 0f, 1f, 0f, 0.25f);

        // 1x4 atlas: subImage = 2
        assertEquals(0f, EffectMeshBuilder.packSubImageUvs(2f, 1f, 4f, true, packed, 0, 4), 1e-6f);
        assertArrayEquals(new float[] {0f, 2f, 1f, 0.25f, 0f, 3f, 1f, 0.25f}, packed, 1e-6f);
        assertSubImageCellRange(packed, 0, 0f, 1f, 0.50f, 0.75f);

        // 1x4 atlas: subImage = 3.25 wraps next frame 3 -> 0
        assertEquals(0.25f, EffectMeshBuilder.packSubImageUvs(3.25f, 1f, 4f, true, packed, 0, 4), 1e-6f);
        assertArrayEquals(new float[] {0f, 3f, 1f, 0.25f, 0f, 0f, 1f, 0.25f}, packed, 1e-6f);
        assertSubImageCellRange(packed, 0, 0f, 1f, 0.75f, 1.0f);
        assertSubImageCellRange(packed, 4, 0f, 1f, 0.0f, 0.25f);
        assertEquals(0f, EffectMeshBuilder.packSubImageUvs(3.25f, 1f, 4f, false, packed, 0, 4), 1e-6f);

        // 8x4 atlas: subImage = 9.25 -> frame0=(1,1), frame1=(2,1)
        assertEquals(0.25f, EffectMeshBuilder.packSubImageUvs(9.25f, 8f, 4f, true, packed, 0, 4), 1e-6f);
        assertArrayEquals(new float[] {1f, 1f, 0.125f, 0.25f, 2f, 1f, 0.125f, 0.25f}, packed, 1e-6f);
        assertSubImageCellRange(packed, 0, 0.125f, 0.25f, 0.25f, 0.50f);
        assertSubImageCellRange(packed, 4, 0.25f, 0.375f, 0.25f, 0.50f);

        // 8x4 atlas: subImage = 31.5 -> frame0=(7,3), frame1 wraps modulo 32 to (0,0)
        assertEquals(0.5f, EffectMeshBuilder.packSubImageUvs(31.5f, 8f, 4f, true, packed, 0, 4), 1e-6f);
        assertArrayEquals(new float[] {7f, 3f, 0.125f, 0.25f, 0f, 0f, 0.125f, 0.25f}, packed, 1e-6f);
        assertSubImageCellRange(packed, 0, 0.875f, 1.0f, 0.75f, 1.0f);
        assertSubImageCellRange(packed, 4, 0.0f, 0.125f, 0.0f, 0.25f);
    }

    private static void assertSubImageCellRange(float[] packed, int offset,
                                                float expectedMinU, float expectedMaxU,
                                                float expectedMinV, float expectedMaxV) {
        // Matches niagara_sprite_main.glsl SubUVControl.y > 0.5: (AtlasUV.xy + sampleUV) * AtlasUV.zw
        float minU = (packed[offset] + 0f) * packed[offset + 2];
        float maxU = (packed[offset] + 1f) * packed[offset + 2];
        float minV = (packed[offset + 1] + 0f) * packed[offset + 3];
        float maxV = (packed[offset + 1] + 1f) * packed[offset + 3];
        assertEquals(expectedMinU, minU, 1e-6f);
        assertEquals(expectedMaxU, maxU, 1e-6f);
        assertEquals(expectedMinV, minV, 1e-6f);
        assertEquals(expectedMaxV, maxV, 1e-6f);
    }

    @Test
    void gpuSpriteVertexShaderWrapsSubImageFramesModuloAtlasCount() throws IOException {
        try (InputStream stream = CrossEngineFidelityAndArchitectureTest.class
                .getResourceAsStream("/assets/lumenfx/shaders/core/niagara_gpu_sprite.vsh")) {
            assertNotNull(stream, "Missing niagara_gpu_sprite.vsh resource");
            String source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(source.contains("max(1.0, Atlas.x * Atlas.y)"),
                    "niagara_gpu_sprite.vsh must compute total frame count via max(1.0, Atlas.x * Atlas.y)");
            assertTrue(source.contains("mod(baseFrame, totalFrames)"),
                    "niagara_gpu_sprite.vsh must wrap first frame modulo totalFrames");
            assertTrue(source.contains("mod(baseFrame + 1.0, totalFrames)"),
                    "niagara_gpu_sprite.vsh must wrap next frame modulo totalFrames");
        }
    }

    @Test
    void niagaraGpuViewSuppliesGlobalVirtualTextureAndMaterialMipBias() {
        var camera = NiagaraCameraFrame.capture(Vec3.ZERO, new Quaternionf(), (float) Math.toRadians(70.0), 1920, 1080, 10f);
        var modelView = new Matrix4f().identity();
        var projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.1f, 200f);
        var view = new NiagaraGpuView(new NiagaraGpuView.Frame(camera, modelView, projection, projection, projection, 1920, 1080),
                null, false);

        byte[] vtMipBias = view.value("View_GlobalVirtualTextureMipBias");
        assertNotNull(vtMipBias);
        assertEquals(16, vtMipBias.length);
        ByteBuffer vtBuf = ByteBuffer.wrap(vtMipBias).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0f, vtBuf.getFloat(), 1e-6f);
        assertEquals(0f, vtBuf.getFloat(), 1e-6f);
        assertEquals(0f, vtBuf.getFloat(), 1e-6f);
        assertEquals(0f, vtBuf.getFloat(), 1e-6f);

        byte[] materialMipBias = view.value("View_MaterialTextureMipBias");
        assertNotNull(materialMipBias);
        assertEquals(4, materialMipBias.length);
        assertEquals(0f, ByteBuffer.wrap(materialMipBias).order(ByteOrder.LITTLE_ENDIAN).getFloat(), 1e-6f);
    }
}
