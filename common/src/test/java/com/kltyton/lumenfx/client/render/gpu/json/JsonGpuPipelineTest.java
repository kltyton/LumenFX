package com.kltyton.lumenfx.client.render.gpu.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.render.gpu.fragment.FragmentKernels;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface.Vertex;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.physics.GpuPhysicsBudget;
import com.kltyton.lumenfx.api.client.physics.GpuPhysicsTrace;
import com.kltyton.lumenfx.api.client.physics.SweptMesh;
import com.kltyton.lumenfx.api.client.physics.ParticleDomain;
import com.kltyton.lumenfx.api.client.physics.ParticleEventPorts;
import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Field;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Kind;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge.TransientImpulse;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ExternalForceSample;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.GpuDynamics;
import com.kltyton.lumenfx.effect.GpuPhysics;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.noise.VectorFieldVolume;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

final class JsonGpuPipelineTest {
    private static final int SPIRV_MAGIC = 0x07230203;

    private static EffectDefinition parseEffect(String json) {
        return EffectJson.read(
                JsonParser.parseString(json).getAsJsonObject(),
                id -> {
                    float[] data = new float[2 * 2 * 2 * 3];
                    for (int i = 0; i < data.length; i += 3) {
                        data[i] = 1.0f;
                        data[i + 1] = -0.5f;
                        data[i + 2] = 0.25f;
                    }
                    return new VectorFieldVolume(2, 2, 2, -1, -1, -1, 1, 1, 1, data);
                }
        );
    }

    private static void assertValidDualSpirv(ShaderProgram program, String expectedName) {
        assertNotNull(program);
        assertEquals(expectedName, program.name());
        assertTrue(program.capabilities().storageBuffers(), expectedName + " must declare storageBuffers capability");
        ByteBuffer vk = program.vulkanSpirv().order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer gl = program.openglSpirv().order(ByteOrder.LITTLE_ENDIAN);
        assertTrue(vk.remaining() >= 20, expectedName + " Vulkan SPIR-V must be non-empty");
        assertTrue(gl.remaining() >= 20, expectedName + " OpenGL SPIR-V must be non-empty");
        assertEquals(SPIRV_MAGIC, vk.getInt(0), expectedName + " Vulkan binary must have SPIR-V magic");
        assertEquals(SPIRV_MAGIC, gl.getInt(0), expectedName + " OpenGL binary must have SPIR-V magic");
    }

    @Test
    void surfaceStreamSharesGeometryAndReleasesOnInvalidation() throws IOException {
        Vertex a = new Vertex(0,0,0,0,0,1,1,1,1), b = new Vertex(1,0,0,1,0,1,1,1,1);
        Vertex u = new Vertex(0,1,0,0,1,1,1,1,1), v = new Vertex(0,3,0,0,1,1,1,1,1);
        int[] argb = {0xffff8040};
        var builder = ParticleSurface.builder().texture(1, 1, argb);
        argb[0] = 0;
        assertThrows(IllegalStateException.class, () -> builder.triangle(a, a, a).build());
        var source = builder.triangle(a, b, u).triangle(a, b, v).build();
        assertEquals(2, source.triangleCount());
        var stretched = ParticleSurface.builder().triangle(a, b, v).triangle(a, b, u).buildLike(source);
        float[] packed = new float[stretched.storageFloats()];
        stretched.copyTo(packed, 0);
        assertEquals(.25f, packed[4]);
        assertThrows(IllegalArgumentException.class, () -> ParticleSurface.builder().triangle(a, b, v).buildLike(source));
        var binding = new ParticleSurface.Binding(source, ParticleSurface.Motion.DISSOLVE, 1.25f);
        var handle = new EffectHandle(Vec3.ZERO).particleSurfaces(Map.of("test", binding));
        assertEquals(binding, handle.particleSurface("test"));
        var effect = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json")));
        var em = effect.emitters().get(0);
        assertFalse(new JsonGpuSimulationEngine.SubmissionList().fits(em, binding));
        var def = em.withSimulation(EmitterDefinition.SimulationPolicy.GPU_REQUIRED, GpuPhysics.defaults(GpuPhysics.Solver.BALLISTIC));
        assertTrue(new JsonGpuSimulationEngine.SubmissionList().fits(def, binding));
        var batch = new JsonPhysicsBatch();
        batch.add(def, 0, 8, Vec3.ZERO, 0, 0, 0, binding);
        assertEquals(.25f, batch.params.getFloat(28 + 4));
        assertEquals(1f, batch.params.getFloat(28 + 32));
        assertEquals(32832f, batch.params.getFloat(28 + 60));
        assertEquals(65535f, batch.params.getFloat(28 + 61));
        int first = batch.params.size();
        batch.add(def, 1, 8, Vec3.ZERO, 0, 0, 0, binding);
        assertEquals(first + 28 + 8, batch.params.size());
        batch.clear();
        batch.bindOnly(7, 0, false, binding);
        assertTrue(batch.tiles.isEmpty());
        batch.bindOnly(7, 65, false, binding);
        assertEquals(first, batch.params.size());
        assertEquals(0, batch.iterations);
        assertEquals(0, batch.pressurePairs);
        assertFalse(batch.hashes || batch.prepare);
        assertEquals(65, batch.nodes);
        assertEquals(8, batch.tiles.size());
        assertEquals(7, batch.tiles.getInt(6));
        assertEquals(64, batch.tiles.getInt(5));
        assertEquals(1f, batch.params.getFloat(2));
        assertEquals(7f, batch.params.getFloat((int) batch.params.getFloat(7) * 4));
        batch.clear();
        handle.invalidate();
        assertTrue(handle.particleSurface("test") == null);
    }

    @Test
    void sharedFieldsRespectOriginsAndDecay() throws IOException {
        var env = MinecraftPhysicsFieldBridge.buildEnvironment(10, 1, 1,
                List.of(new TransientImpulse(Vec3.ZERO, 1, 2, 9.75f, .5f),
                        new TransientImpulse(Vec3.ZERO, 1, 2, 8, .5f)),
                List.of(new ExternalForceSample(Vec3.ZERO, 1, new Vec3(0, 0, 3), false)));
        assertEquals(2, env.forces().fields().size());
        assertEquals(4f, env.forces().fields().get(0).strength());
        assertEquals(Kind.DIRECTIONAL, env.forces().fields().get(1).kind());
        var ue = MinecraftPhysicsFieldBridge.computeWindVectorUe(10, 1, 1);
        assertEquals(ue.y * .01, env.wind().z);
        var field = Field.sphere(Kind.VORTEX, new Vec3(30000000.125,10,5), new Vec3(0,3,0), 2, 9);
        var shared = new ParticleFields(List.of(field));
        assertThrows(IllegalArgumentException.class, () -> Field.sphere(Kind.DRAG, Vec3.ZERO, Vec3.ZERO, 1, 1));
        var handle = new EffectHandle(Vec3.ZERO).particleFields(shared);
        var def = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json"))).emitters().get(0);
        var batch = new JsonPhysicsBatch();
        batch.add(def, 0, 8, Vec3.ZERO, 30000000, 0, 0, null, handle.particleFields());
        int off = 4 * (int) batch.params.getFloat(23);
        int first = 4 * (int) batch.params.getFloat(off);
        assertEquals(.125f, batch.params.getFloat(first + 4));
        assertEquals(1f, batch.params.getFloat(first + 9));
        int prior = batch.params.size();
        batch.add(def, 1, 8, Vec3.ZERO, 30000000, 0, 0, null, shared);
        assertEquals(prior + 32, batch.params.size());
        handle.invalidate();
        assertEquals(ParticleFields.EMPTY, handle.particleFields());
    }

    @Test
    void freeRangesDoNotOverlapLiveSlots() {
        var arena = new JsonParticleArena();
        var rng = new SplittableRandom(711);
        var bits = new BitSet();
        var leases = new ArrayList<int[]>();
        for (int i = 0; i < 10000; i++) {
            if (leases.isEmpty() || rng.nextBoolean()) {
                int length = rng.nextInt(1, 500);
                int start = arena.allocate(length);
                assertTrue(bits.get(start, start + length).isEmpty());
                bits.set(start, start + length);
                leases.add(new int[]{start, length});
            } else {
                int[] lease = leases.remove(rng.nextInt(leases.size()));
                arena.release(lease[0], lease[1]);
                bits.clear(lease[0], lease[0] + lease[1]);
            }
            assertEquals(bits.length(), arena.size());
        }
        for (int[] lease : leases) arena.release(lease[0], lease[1]);
        assertEquals(0, arena.size());
        assertThrows(IllegalArgumentException.class, () -> arena.release(0, 1));
    }

    private static Path root() {
        Path base = Path.of("").toAbsolutePath();
        while (base != null && !Files.isDirectory(base.resolve("tools/graph/examples"))) base = base.getParent();
        assertNotNull(base);
        return base;
    }

    @Test
    void physicsExamplePackLoadsAndEmits() throws IOException {
        var seen = EnumSet.noneOf(GpuPhysics.Solver.class);
        try (var paths = Files.list(root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects"))) {
            for (var file : paths.filter(p -> p.toString().endsWith(".json")).toList()) {
                var effect = parseEffect(Files.readString(file));
                var submissions = new JsonGpuSimulationEngine.SubmissionList();
                for (var def : effect.emitters()) {
                    var material = effect.materials().get(def.material());
                    assertTrue(JsonGpuEligibility.supportsEmitter(effect, def, material), file.toString());
                    seen.add(def.gpuPhysics().solver());
                    var state = new JsonGpuEmitterState(def, 40);
                    var input = new EffectHandle(Vec3.ZERO).input();
                    state.stepEmissionInPlace(0, input.pose(), true, false, 1);
                    state.stepEmissionInPlace(0.2, input.pose(), true, false, 2);
                    assertTrue(state.spawnCursor() > 0, file.toString());
                    if (def.gpuPhysics().solver().code >= 5) assertEquals(def.maximumParticles(), state.spawnCursor());
                    assertTrue(submissions.fits(def));
                    submissions.add(state, material, input, true);
                }
            }
        }
        assertEquals(EnumSet.allOf(GpuPhysics.Solver.class), seen);
    }

    @Test
    void latticeControlsShareTheHeaderButNotTheSurfaceBinding() throws IOException {
        var doc = JsonParser.parseString(Files.readString(root().resolve(
                "examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/rope.json"))).getAsJsonObject();
        var def = parseEffect(doc.toString()).emitters().get(0);
        var params = def.gpuPhysics().lattice();
        assertTrue(params.pinEnd());
        assertTrue(params.selfCollision());
        var batch = new JsonPhysicsBatch();
        batch.add(def, 0, def.maximumParticles(), Vec3.ZERO, 0, 0, 0);
        assertTrue(batch.hashes && batch.prepare);
        int offset = 4 * (int) batch.params.getFloat(7);
        assertEquals(28, offset);
        assertEquals(params.bend(), batch.params.getFloat(offset));
        assertEquals(1f, batch.params.getFloat(offset + 2));
        assertEquals(1f, batch.params.getFloat(offset + 3));
        batch.clear();
        var plain = def.withSimulation(def.simulationPolicy(), def.gpuPhysics().withLattice(GpuPhysics.Lattice.FREE));
        batch.add(plain, 0, def.maximumParticles(), Vec3.ZERO, 0, 0, 0);
        assertFalse(batch.hashes);
        assertEquals(28, batch.params.size());
        var config = doc.getAsJsonArray("emitters").get(0).getAsJsonObject().getAsJsonObject("gpu_physics");
        config.addProperty("volume", 0.5);
        assertThrows(JsonParseException.class, () -> parseEffect(doc.toString()));
        config.remove("volume");
        config.addProperty("pin_end", 1);
        assertThrows(JsonParseException.class, () -> parseEffect(doc.toString()));
        assertThrows(IllegalArgumentException.class, () -> new GpuPhysics.Lattice(Float.NaN, 0, false, false));
        assertThrows(IllegalArgumentException.class, () -> GpuPhysics.defaults(GpuPhysics.Solver.CONTACT).withLattice(params));
    }

    @Test
    void eventQueuesAreBoundedAndInstanceLocal() throws IOException {
        var json = Files.readString(root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/impact_spray.json"));
        var effect = parseEffect(json);
        assertEquals(List.of("cascade", "impact"), effect.emitters().stream().map(EmitterDefinition::name).toList());
        var list = new JsonGpuSimulationEngine.SubmissionList();
        var routes = new IntArrayList();
        for (int instance = 0; instance < 3; instance++) {
            int first = list.size();
            var input = new EffectHandle(Vec3.ZERO).input();
            for (int i = 1; i >= 0; i--) {
                if (i == 0 && instance == 1) continue; // source culled
                var def = effect.emitters().get(i);
                var state = new JsonGpuEmitterState(def, 33 + i);
                state.stepEmissionInPlace(0, input.pose(), true, false, 1);
                state.stepEmissionInPlace(.2, input.pose(), true, false, 2);
                list.add(state, effect.materials().get(def.material()), input, true);
                if (i == 1) {
                    assertEquals(0, state.stepSpawnCount);
                    assertEquals(512, state.spawnCursor());
                    assertFalse(state.isFinished(.3, false));
                    assertTrue(state.isFinished(1, false));
                }
            }
            list.finishEffect(first);
        }
        list.eventRoutes(routes);
        assertEquals(16, routes.size());
        assertEquals(1, routes.getInt(0));
        assertEquals(0, routes.getInt(1));
        assertEquals(2, routes.getInt(4));
        assertEquals(48, routes.getInt(5));
        assertEquals(4, routes.getInt(8));
        assertEquals(3, routes.getInt(9));
        list.clear();
        list.eventRoutes(routes);
        assertTrue(routes.isEmpty());
        var data = JsonParser.parseString(json).getAsJsonObject();
        var child = data.getAsJsonArray("emitters").get(1).getAsJsonObject();
        var link = child.getAsJsonObject("gpu_physics").getAsJsonObject("on_event");
        link.addProperty("limit", 257);
        assertThrows(JsonParseException.class, () -> parseEffect(data.toString()));
        link.addProperty("limit", 24);
        for (String source : List.of("missing", "impact")) {
            link.addProperty("source", source);
            assertThrows(RuntimeException.class, () -> parseEffect(data.toString()));
        }
        link.addProperty("source", "cascade");
        child.addProperty("rate", 1);
        assertThrows(RuntimeException.class, () -> parseEffect(data.toString()));
    }

    @Test
    void chainedGpuEventsRespectDependenciesAndOffsets() throws IOException {
        var doc = JsonParser.parseString(Files.readString(root().resolve(
                "examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/impact_spray.json"))).getAsJsonObject();
        var emitters = doc.getAsJsonArray("emitters");
        var previous = "impact";
        for (int depth = 2; depth <= 8; depth++) {
            var copy = emitters.get(1).getAsJsonObject().deepCopy();
            var link = copy.getAsJsonObject("gpu_physics").getAsJsonObject("on_event");
            link.addProperty("source", previous);
            link.addProperty("type", depth % 2 == 0 ? "spawn" : "death");
            previous = "pool_" + depth;
            copy.addProperty("name", previous);
            emitters.add(copy);
        }
        var effect = parseEffect(doc.toString());
        var list = new JsonGpuSimulationEngine.SubmissionList();
        var input = new EffectHandle(Vec3.ZERO).input();
        for (int i = 8; i >= 0; i--) {
            var def = effect.emitters().get(i);
            var state = new JsonGpuEmitterState(def, 33 + i);
            state.stepEmissionInPlace(0, input.pose(), true, false, 1);
            state.stepEmissionInPlace(.2, input.pose(), true, false, 2);
            list.add(state, effect.materials().get(def.material()), input, true);
        }
        list.finishEffect(0);
        var routes = new IntArrayList();
        list.eventRoutes(routes, 256);
        assertEquals(8, list.eventPasses);
        int pass = 0;
        for (int depth : new int[]{7, 5, 3, 1, 2, 4, 6, 8}) {
            int base = list.eventOffset(pass);
            assertEquals(pass * 64, base);
            assertEquals(8, list.eventLength(pass++));
            assertEquals(9 - depth, routes.getInt(base));
            assertEquals(8 - depth, routes.getInt(base + 1));
            assertEquals(depth == 1 ? 2 : 4 + depth % 2, routes.getInt(base + 4));
        }
        var extra = emitters.get(1).getAsJsonObject().deepCopy();
        extra.addProperty("name", "pool_9");
        extra.getAsJsonObject("gpu_physics").getAsJsonObject("on_event").addProperty("source", previous);
        emitters.add(extra);
        assertThrows(RuntimeException.class, () -> parseEffect(doc.toString()));
        emitters.remove(9);
        emitters.get(1).getAsJsonObject().getAsJsonObject("gpu_physics").getAsJsonObject("on_event")
                .addProperty("source", "pool_3");
        assertThrows(RuntimeException.class, () -> parseEffect(doc.toString()));
    }

    @Test
    void fastVolumeGridRequiresOneUnscaledAlignedField() {
        var base = Pose.at(new Vec3(30000000, 8, -1300000));
        var rotated = new Pose(base.position(), 0, 1, 0, 0, 1);
        var reflected = new Pose(base.position(), 0, 0, 0, 1, 1, -1, 1);
        assertFalse(JsonVolumeBounds.needsTransform(false, true, base));
        assertFalse(JsonVolumeBounds.needsTransform(false, false, rotated));
        assertTrue(JsonVolumeBounds.needsTransform(true, false, base));
        assertTrue(JsonVolumeBounds.needsTransform(false, true, rotated));
        assertTrue(JsonVolumeBounds.needsTransform(false, true, reflected));
    }

    @Test
    void transportAndEventsCompileForBothBackends() {
        assertValidDualSpirv(JsonPhysicsShader.compile(), "LumenFXJsonPhysics");
        assertValidDualSpirv(JsonMediumShader.compile(), "LumenFXJsonMedium");
        assertValidDualSpirv(JsonMediumShader.compile(true), "LumenFXJsonVolume");
        assertValidDualSpirv(JsonEventShader.compile(), "LumenFXJsonEvents");
        assertValidDualSpirv(JsonSignalReadback.compile(), "LumenFXJsonSignals");
    }

    @Test
    void reversibleTransportAndEventsCompile() {
        assertValidDualSpirv(JsonPhysicsShader.compile(), "LumenFXJsonPhysics");
        assertValidDualSpirv(JsonEventShader.compile(), "LumenFXJsonEvents");
        assertValidDualSpirv(JsonSignalReadback.compile(), "LumenFXJsonSignals");
    }

    @Test
    void explicitGpuSceneColorKeepsLegacyAutoRouting() {
        for (String policy : new String[] { "gpu_preferred", "gpu_required", "auto", "cpu_compatible" }) {
            for (String renderer : new String[] { "sprite", "ribbon" }) {
                var effect = parseEffect("""
                        {"format_version":2,
                         "materials":{"lens":{"fragment_shader":"lumenfx:core/color","scene_color":true,"blend":"alpha"}},
                         "emitters":[{"name":"refraction","renderer":"%s","material":"lens","max_particles":32,
                                      "lifetime":1,"rate":3,"simulation_policy":"%s"}]}
                        """.formatted(renderer, policy));
                assertEquals(policy.startsWith("gpu_"), JsonGpuEligibility.supportsAnyEmitter(effect), renderer + policy);
            }
        }
    }

    @Test
    void surfaceContactsRequireBothClothFlags() throws IOException {
        var file = root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/tearable.json");
        var doc = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var physics = doc.getAsJsonArray("emitters").get(0).getAsJsonObject().getAsJsonObject("gpu_physics");
        var batch = new JsonPhysicsBatch();
        for (int flags = 0; flags < 4; flags++) {
            boolean collision = (flags & 1) != 0;
            boolean surface = (flags & 2) != 0;
            physics.addProperty("self_collision", collision);
            physics.addProperty("cloth_surface", surface);
            var def = parseEffect(doc.toString()).emitters().get(0);
            batch.clear();
            batch.add(def, 0, 192, Vec3.ZERO, 0, 0, 0);
            int offset = (int) batch.params.getFloat(7) * 4;
            assertEquals(!collision ? 0 : surface ? 2 : 1, batch.params.getFloat(offset + 3));
            assertEquals(1.5f, batch.params.getFloat(offset + 4));
            assertEquals(collision, batch.hashes);
            assertEquals(192, batch.nodes);
        }
        assertValidDualSpirv(JsonPhysicsShader.compile(), "LumenFXJsonPhysics");
    }

    @Test
    void changedKernelsCompileForBothDevices() {
        assertValidDualSpirv(JsonPhysicsShader.compile(), "LumenFXJsonPhysics");
        assertValidDualSpirv(JsonMediumShader.compile(true), "LumenFXJsonVolume");
        assertValidDualSpirv(FragmentKernels.compileTriangles(), "lfx_fragment_v4_mesh_step");
        assertValidDualSpirv(FragmentKernels.compile().step(), "lfx_fragment_v4_step");
    }

    @Test
    void sharedCondensationUsesDisjointCountersDuringGridStartup() throws IOException {
        var path = root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/condensation.json");
        var doc = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        var emitters = doc.getAsJsonArray("emitters");
        for (int index = 1; index <= 4; index++) {
            var duplicate = emitters.get(0).getAsJsonObject().deepCopy();
            duplicate.addProperty("name", "pool" + index);
            emitters.add(duplicate);
            if (index == 4) {
                assertThrows(RuntimeException.class, () -> parseEffect(doc.toString()));
                break;
            }
            var effect = parseEffect(doc.toString());
            var batch = new JsonPhysicsBatch();
            batch.add(effect.emitters().get(1), 0, 1, Vec3.ZERO, 0, 0, 0);
            assertEquals(4, batch.nodes);
            int[] routes = new int[index + 1];
            for (int k = 0; k <= index; ++k) {
                var pool = effect.emitters().get(k == 0 ? 0 : k + 1);
                int header = batch.params.size() / 4;
                int base = batch.nodes;
                batch.add(pool, k + 1, 65, Vec3.ZERO, 0, 0, 0);
                routes[k] = batch.params.size() / 4;
                batch.connectVapor(header, base, k + 1, 0, 0, 0, pool.gpuPhysics().dynamics().vapor());
                int offset = routes[k] * 4;
                assertEquals(k * 16 + 1, batch.params.getFloat(offset + 3));
                assertEquals(4 + 65 * k, batch.params.getFloat(offset + 9));
                for (int older = 0; older < k; ++older)
                    assertEquals(routes[k - older - 1], batch.params.getFloat(offset + 12 + older));
                if (k > 0) assertEquals(.012f, batch.params.getFloat(offset + 15));
            }
            assertEquals(routes[index], batch.params.getFloat(7));
        }
    }

    @Test
    void condensingRouteUsesOriginalPoolAndCurrentShadowGeometry() throws IOException {
        var path = root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/condensation.json");
        String raw = Files.readString(path);
        var effect = parseEffect(raw);
        var water = effect.emitters().get(0);
        var steam = effect.emitters().get(1);
        var transfer = water.gpuPhysics().dynamics().vapor();
        assertEquals(new GpuDynamics.Condensation(0, 82f, .012f), transfer.condense());
        assertNull(new GpuDynamics.Vapor("steam", 1, .2f).condense());
        for (String invalid : List.of("\"below\": 100", "\"below\": true", "\"other\": 2",
                "\"below\": 30, \"bad\": 1", "\"below\": -1"))
            assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"below\": 82", invalid)));
        assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"reserve\": 0.012", "\"reserve\": 3.99")));
        assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"phase\": 0,", "\"phase\": 1,")));
        assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"phase\": 0,", "\"phase\": 0.5,")));
        var batch = new JsonPhysicsBatch();
        float[] tri = {-1,1,-1, 1,1,-1, 0,1,1};
        var mesh = SweptMesh.of(Vec3.ZERO, tri, tri, new int[]{0, 1, 2});
        batch.add(water, 3, 65, Vec3.ZERO, 0, 0, 0);
        int grid = batch.params.size() / 4;
        batch.add(steam, 4, steam.maximumParticles(), Vec3.ZERO, 0, 0, 0, null, ParticleFields.EMPTY.withCollider(mesh));
        var sun = new GpuDynamics.Light(new Vec3(0,1,0), 0, new Vec3(1,1,1), 1);
        batch.volumeLights(grid, List.of(), sun, Vec3.ZERO, 0, 0, 0);
        assertEquals(1, batch.params.getFloat(grid * 4 + 26));
        assertTrue(batch.params.getFloat(grid * 4 + 27) > grid);
        batch.connectVapor(0, 0, 3, grid, 65, 4, transfer);
        assertTrue(batch.condense);
        int route = (int) batch.params.getFloat(grid * 4 + 7);
        assertEquals(82, batch.params.getFloat(route * 4 + 5));
        assertEquals(.012f, batch.params.getFloat(route * 4 + 6));
        assertEquals(1, batch.params.getFloat(route * 4 + 7));
        assertEquals(3, batch.params.getFloat(route * 4 + 10));
        assertEquals(65 + steam.maximumParticles(), batch.nodes);
        batch.clear();
        assertFalse(batch.condense);
        var pose = new EffectHandle(Vec3.ZERO).input().pose();
        var burst = parseEffect(raw.replace("\"rate\": 44", "\"bursts\": [{\"time\":0,\"count\":5}]")).emitters().get(0);
        var state = new JsonGpuEmitterState(burst, 23);
        state.stepEmissionInPlace(0, pose, true, false, 1);
        state.stepEmissionInPlace(.1, pose, true, false, 2);
        state.stepEmissionInPlace(3, pose, true, false, 3);
        assertEquals(5, state.spawnCursor());
        assertFalse(state.isFinished(3.1, false));
        assertTrue(state.isFinished(6, false));
    }

    @Test
    void explicitEventPortsResolveAfterAllInstancesAndNeverCrossByName() throws IOException {
        String raw = Files.readString(root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/impact_spray.json"));
        raw = raw.replace("\"source\": \"cascade\"", "\"source\": \"source\", \"external\": true")
                .replace("\"type\": \"collision\"", "\"type\": \"spawn\"");
        var effect = parseEffect(raw);
        var list = new JsonGpuSimulationEngine.SubmissionList();
        var input = new EffectHandle(Vec3.ZERO).input();
        var a = new ParticleEventPorts.Port();
        var b = new ParticleEventPorts.Port();
        var publish = ParticleEventPorts.publish("cascade", a);
        var accept = ParticleEventPorts.subscribe("source", a);
        class Submit {
            void put(int index, ParticleEventPorts ports) {
                var def = effect.emitters().get(index);
                var state = new JsonGpuEmitterState(def, 73);
                state.stepEmissionInPlace(0, input.pose(), true, false, 1);
                state.stepEmissionInPlace(.2, input.pose(), true, false, 2);
                int start = list.size();
                list.add(state, effect.materials().get(def.material()), null, input, true, null,
                        ParticleFields.EMPTY.withEventPorts(ports).withWindowCenter(Vec3.ZERO).withLights(List.of()));
                list.finishEffect(start);
            }
        }
        var submit = new Submit();
        var routes = new IntArrayList();
        submit.put(1, accept);
        submit.put(0, ParticleEventPorts.publish("cascade", b));
        submit.put(0, publish);
        submit.put(1, accept);
        list.eventRoutes(routes);
        assertEquals(16, routes.size());
        assertEquals(2, routes.getInt(0));
        assertEquals(2, routes.getInt(8));
        assertEquals(3, routes.getInt(9));
        assertEquals(0, list.rejectedEventRoutes());
        submit.put(0, publish);
        list.eventRoutes(routes);
        assertTrue(routes.isEmpty());
        assertEquals(2, list.rejectedEventRoutes());
        list.clear();
        submit.put(1, accept);
        list.eventRoutes(routes);
        assertTrue(routes.isEmpty());
        assertEquals(1, list.rejectedEventRoutes());
        list.clear();
        submit.put(1, new ParticleEventPorts(Map.of("impact", a), Map.of("source", b)));
        submit.put(1, new ParticleEventPorts(Map.of("impact", b), Map.of("source", a)));
        list.eventRoutes(routes);
        assertTrue(routes.isEmpty());
        assertEquals(2, list.rejectedEventRoutes());
        list.clear();
        submit.put(0, publish);
        submit.put(1, new ParticleEventPorts(Map.of("impact", b), Map.of("source", a)));
        submit.put(1, ParticleEventPorts.subscribe("source", b));
        list.eventRoutes(routes, 256);
        assertEquals(2, list.eventPasses);
        assertEquals(1, routes.getInt(64));
        assertEquals(4, routes.getInt(68));
    }

    @Test
    void reconstructsClothAndRoutesVaporToSibling() throws IOException {
        var dir = root().resolve("examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects");
        var cloth = parseEffect(Files.readString(dir.resolve("tearable.json")));
        var sheet = cloth.emitters().get(0);
        assertTrue(JsonGpuEligibility.supportsEmitter(cloth, sheet, cloth.materials().get(sheet.material())));
        assertEquals(330, sheet.gpuPhysics().maxOutputQuads(sheet.maximumParticles()));
        var raw = Files.readString(dir.resolve("vapor.json"));
        var asset = parseEffect(raw);
        var source = asset.emitters().get(0);
        var gas = asset.emitters().get(1);
        assertTrue(gas.gpuPhysics().dynamics().externalFeed());
        assertEquals(8, gas.gpuPhysics().dynamics().openFaces());
        assertEquals(2, gas.gpuPhysics().dynamics().scatterOrders());
        var batch = new JsonPhysicsBatch();
        batch.add(source, 0, 65, Vec3.ZERO, 0, 0, 0);
        int grid = batch.params.size() / 4;
        batch.add(gas, 1, gas.maximumParticles(), Vec3.ZERO, 0, 0, 0);
        batch.connectVapor(0, 0, 0, grid, 65, 1, source.gpuPhysics().dynamics().vapor());
        int table = -(int)batch.params.getFloat(7);
        int route = (int)batch.params.getFloat(table * 4 + 11);
        assertEquals(grid, batch.params.getFloat(route * 4));
        assertEquals(65, batch.params.getFloat(route * 4 + 1));
        assertEquals(1, batch.params.getFloat(route * 4 + 3));
        assertEquals(.2f, batch.params.getFloat(route * 4 + 4));
        assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"target\": \"steam\"", "\"target\": \"missing\"")));
        assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"open_faces\": 8", "\"open_faces\": 64")));
        batch.clear();
        assertFalse(batch.vapor);
    }

    @Test
    void combinedPlumeUsesOneContactGroupAndLocalLightPositions() throws IOException {
        String raw = Files.readString(root().resolve(
                "examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/shared_plume.json"));
        var asset = parseEffect(raw);
        var list = new JsonGpuSimulationEngine.SubmissionList();
        for (var def : asset.emitters()) {
            assertTrue(JsonGpuEligibility.supportsEmitter(asset, def, asset.materials().get(def.material())));
            list.add(new JsonGpuEmitterState(def, 4), asset.materials().get(def.material()),
                    new EffectHandle(Vec3.ZERO).input(), true);
        }
        list.finishEffect(0);
        assertEquals(0, list.simulationLeader(1));
        assertEquals(2, list.simulationLeader(2));
        assertThrows(RuntimeException.class, () -> parseEffect(raw.replace("\"iterations\": 1", "\"iterations\": 2")));
        var batch = new JsonPhysicsBatch();
        batch.params.size(36);
        batch.params.set(24, 1);
        var white = new Vec3(1,1,1);
        var sun = new GpuDynamics.Light(new Vec3(0,1,0), 0, white, 1);
        var point = new GpuDynamics.Light(new Vec3(0,-1,2), 6, white, 1);
        batch.volumeLights(0, List.of(sun,point), sun, new Vec3(30000000, 8, 4), 29999999, 1, 2);
        assertEquals(9, batch.params.getFloat(25));
        assertEquals(2, batch.params.getFloat(26));
        assertEquals(1, batch.params.getFloat(37));
        assertEquals(1, batch.params.getFloat(40));
        assertEquals(6, batch.params.getFloat(41));
        assertEquals(4, batch.params.getFloat(42));
    }

    @Test
    void domainsUseIdentityAndTransformedBounds() throws IOException {
        var fields = ParticleFields.EMPTY.withDomain(new ParticleDomain(7)).withWindowCenter(new Vec3(5,6,7));
        assertEquals(new Vec3(5,6,7), fields.windowAt(Vec3.ZERO));
        var asset = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json"))
                .replace("\"solver\": \"boids\"", "\"solver\": \"boids\", \"interaction_group\": 7"));
        var def = asset.emitters().get(0);
        assertEquals(7, def.gpuPhysics().dynamics().interactionGroup());
        var list = new JsonGpuSimulationEngine.SubmissionList();
        for (int i = 0; i < 4; i++) {
            var snapshot = i == 1 ? fields.withDomain(new ParticleDomain(7)) : i == 2 ? ParticleFields.EMPTY : fields;
            list.add(new JsonGpuEmitterState(def, i), asset.materials().get(def.material()), null,
                    new EffectHandle(Vec3.ZERO).input(), true, null, snapshot);
            list.finishEffect(i);
            assertEquals(i == 3 ? 0 : i, list.simulationLeader(i));
        }
        var box = new JsonVolumeBounds();
        box.reset();
        box.include(0, new Pose(new Vec3(10,0,0), 0,0,1,0,2,1,1), 4,8,.25f,true);
        box.include(1, Pose.at(new Vec3(14,0,0)), 4,8,.25f,false);
        box.finish(new Vec3(10,0,0));
        assertEquals(1.75, box.x, 1e-5);
        assertEquals(22, box.width);
        assertEquals(15, box.height);
        assertEquals(4, box.depth);
        var out = ByteBuffer.allocate(JsonVolumeBounds.BYTES);
        box.write(out, 2);
        assertEquals(out.capacity(), out.position());
        assertEquals(1f, out.getFloat(268));
        assertEquals(0f, out.getFloat(284));
    }

    @Test
    void rejectsInvalidPhysicsAndLimitsFrameStorage() throws IOException {
        var data = JsonParser.parseString(Files.readString(root().resolve("tools/graph/examples/boids.json"))).getAsJsonObject();
        var source = data.getAsJsonArray("emitters").get(0).getAsJsonObject();
        var config = source.getAsJsonObject("gpu_physics");
        config.addProperty("neighbors", 1.5);
        assertThrows(JsonParseException.class, () -> parseEffect(data.toString()));
        config.addProperty("neighbors", 12);
        config.addProperty("unknown", true);
        assertThrows(JsonParseException.class, () -> parseEffect(data.toString()));
        config.remove("unknown");
        source.addProperty("max_particles", 40000);
        var effect = parseEffect(data.toString());
        var em = effect.emitters().get(0);
        var list = new JsonGpuSimulationEngine.SubmissionList();
        assertTrue(list.fits(em));
        list.add(new JsonGpuEmitterState(em, 1), effect.materials().get(em.material()), new EffectHandle(Vec3.ZERO).input(), true);
        assertFalse(list.fits(em));
        list.clear();
        assertTrue(list.fits(em));
    }

    @Test
    void compiledGraphUsesRealJsonPipeline() throws IOException {
        String json = Files.readString(root().resolve("tools/graph/examples/boids.json"));
        var asset = parseEffect(json);
        var emitter = asset.emitters().get(0);
        assertTrue(JsonGpuEligibility.supportsEmitter(asset, emitter, asset.materials().get(emitter.material())));
        assertEquals("BOIDS", emitter.gpuPhysics().solver().name());
        assertEquals(EmitterDefinition.SimulationPolicy.GPU_REQUIRED, emitter.simulationPolicy());
        var plan = new JsonPhysicsBatch();
        plan.add(emitter, 3, 65, Vec3.ZERO, 0, 0, 0);
        assertEquals(65, plan.nodes);
        assertEquals(8, plan.tiles.size());
        assertEquals(64, plan.tiles.getInt(5));
        assertTrue(plan.hashes);
        assertFalse(plan.prepare);
        assertEquals(1, plan.iterations);
        plan.clear();
        assertTrue(plan.tiles.isEmpty());
        assertEquals(0, plan.nodes);
        assertValidDualSpirv(JsonPhysicsShader.compile(), "LumenFXJsonPhysics");
        assertValidDualSpirv(JsonMediumShader.compile(), "LumenFXJsonMedium");
    }

    @Test
    void allThreeComputeShadersCompileToValidVulkanAndOpenGlSpirv() {
        JsonGpuShaders bundle = JsonGpuShaders.compileAll();
        assertValidDualSpirv(bundle.simStep(), "LumenFXJsonSimStep");
        assertValidDualSpirv(bundle.emitSprites(), "LumenFXJsonEmitSprites");
        assertValidDualSpirv(bundle.emitRibbons(), "LumenFXJsonEmitRibbons");
        assertEquals(7, bundle.simStep().bindings().size());
        assertEquals(9, bundle.emitSprites().bindings().size());
        assertEquals(9, bundle.emitRibbons().bindings().size());
    }

    @Test
    void eligibilityAcceptsStandardSpritesAndRibbonsAndRejectsUnsupportedFeatures() {
        EffectDefinition supported = parseEffect("""
                {
                  "format_version": 1,
                  "render": { "hdr": true },
                  "materials": {
                    "cloud": { "fragment_shader": "lumenfx:core/color", "blend": "alpha" },
                    "glow_ribbon": { "fragment_shader": "lumenfx:core/color", "blend": "additive" },
                    "opaque_mat": { "fragment_shader": "lumenfx:core/color", "blend": "opaque", "depth": { "write": true } },
                    "scene_color_mat": { "fragment_shader": "lumenfx:core/color", "blend": "alpha", "scene_color": true },
                    "scene_depth_mat": { "fragment_shader": "lumenfx:core/color", "blend": "alpha", "scene_depth": true, "depth_projection": true }
                  },
                  "emitters": [
                    {
                      "name": "sprite_ok",
                      "renderer": "sprite",
                      "material": "cloud",
                      "rate": 24,
                      "lifetime": { "min": 0.4, "max": 0.8 },
                      "max_particles": 512,
                      "noise": {
                        "mode": "vector_field",
                        "field": "test:vf",
                        "strength": [0.5, 0.5, 0.5],
                        "frequency": 1.0
                      }
                    },
                    {
                      "name": "ribbon_ok",
                      "renderer": "ribbon",
                      "material": "glow_ribbon",
                      "distance_spacing": 0.1,
                      "lifetime": 0.45,
                      "max_particles": 128,
                      "subdivisions": 4,
                      "width_segments": 2
                    },
                    {
                      "name": "ribbon_too_many",
                      "renderer": "ribbon",
                      "material": "glow_ribbon",
                      "rate": 10,
                      "lifetime": 1.0,
                      "max_particles": 512
                    },
                    {
                      "name": "opaque_rejected",
                      "renderer": "sprite",
                      "material": "opaque_mat",
                      "rate": 10,
                      "lifetime": 1.0
                    },
                    {
                      "name": "scene_color_rejected",
                      "renderer": "sprite",
                      "material": "scene_color_mat",
                      "rate": 10,
                      "lifetime": 1.0
                    },
                    {
                      "name": "scene_depth_rejected",
                      "renderer": "sprite",
                      "material": "scene_depth_mat",
                      "rate": 10,
                      "lifetime": 1.0
                    },
                    {
                      "name": "rate_over_distance_rejected",
                      "renderer": "sprite",
                      "material": "cloud",
                      "rate": 10,
                      "rate_over_distance": 2.0,
                      "lifetime": 1.0
                    }
                  ]
                }
                """);

        assertTrue(JsonGpuEligibility.supportsAnyEmitter(supported));
        for (EmitterDefinition em : supported.emitters()) {
            MaterialDefinition mat = supported.materials().get(em.material());
            boolean expected = em.name().endsWith("_ok");
            assertEquals(expected, JsonGpuEligibility.supportsEmitter(supported, em, mat),
                    "Unexpected eligibility for emitter " + em.name());
        }
    }

    @Test
    void catalogBakesCurvesVectorFieldsAndDeduplicatesDefinitions() {
        EffectDefinition effect = parseEffect("""
                {
                  "format_version": 1,
                  "materials": {
                    "spark": { "fragment_shader": "lumenfx:core/color", "blend": "additive" }
                  },
                  "emitters": [
                    {
                      "name": "vf_emitter",
                      "renderer": "sprite",
                      "material": "spark",
                      "rate": 20,
                      "lifetime": { "min": 0.5, "max": 1.5 },
                      "width": 0.4,
                      "noise": {
                        "mode": "vector_field",
                        "field": "test:vf",
                        "strength": [1.0, 2.0, 3.0],
                        "frequency": 0.5
                      }
                    }
                  ]
                }
                """);

        try (JsonGpuEffectCatalog catalog = new JsonGpuEffectCatalog()) {
            EmitterDefinition em = effect.emitters().getFirst();
            int idx0 = catalog.register(em);
            int idx1 = catalog.register(em);
            assertEquals(0, idx0);
            assertEquals(0, idx1, "Re-registering the same EmitterDefinition must deduplicate");
            assertEquals(1, catalog.defCount());
            assertTrue(catalog.lutVec2Count() >= 27 * JsonGpuEffectCatalog.LUT_SAMPLES);
            // 1 reserved zero entry + 2*2*2 = 9 vec4s
            assertEquals(9, catalog.vfVec4Count());
            // First baked LUT is lifetime [0.5, 1.5]
            float[] lut = catalog.rawLutForTest();
            assertEquals(0.5f, lut[0], 1e-4f);
            assertEquals(1.5f, lut[1], 1e-4f);
        }
    }

    @Test
    void radiusAndLoopTailAreNotLostOnLongFrames() {
        var effect = parseEffect("""
                {"materials":{"m":{"blend":"alpha"}},"emitters":[
                 {"name":"test","renderer":"sprite","material":"m","shape":{"type":"sphere","radius":0.25},
                  "max_particles":20000,"duration":1,"loop":true,"bursts":[
                  {"time":0.875,"count":7},{"time":0.25,"min":1,"max":1,"cycles":5000,"interval":0.00001}]}]}
                """);
        var em = effect.emitters().get(0);
        assertEquals(new Vec3(.25,.25,.25), em.shape().size());
        var state = new JsonGpuEmitterState(em, 712);
        var pose = new EffectHandle(Vec3.ZERO).input().pose();
        state.stepEmission(0, pose, true, false, 1);
        assertEquals(5000, state.stepEmission(.75, pose, true, false, 2).spawnCount());
        assertEquals(7, state.stepEmission(1.125, pose, true, false, 3).spawnCount());
        assertEquals(10014, state.stepEmission(3.125, pose, true, false, 4).spawnCount());
    }

    @Test
    void trackedEmitterWaitsForFreshPoseWithoutReplayingMissedBirths() {
        var em = parseEffect("""
                {"format_version":1,"materials":{"m":{"fragment_shader":"lumenfx:core/color","blend":"additive"}},
                 "emitters":[{"name":"tracked","renderer":"sprite","material":"m","max_particles":64,
                 "duration":1,"loop":false,"lifetime":0.1,"rate":8,"distance_spacing":0.1,
                 "bursts":[{"time":0,"count":3},{"time":0.03125,"count":13}]}]}
                """).emitters().getFirst();
        var first = new EffectHandle(Vec3.ZERO).input().pose();
        var moved = new EffectHandle(new Vec3(1, 0, 0)).input().pose();
        var state = new JsonGpuEmitterState(em, 1);
        state.stepEmission(0, first, true, false, 1);
        assertEquals(0, state.stepEmission(.0625, first, false, false, 2).spawnCount());
        assertFalse(state.isFinished(.0625, true));
        assertTrue(state.isFinished(.0625, false));
        assertEquals(3, state.stepEmission(.125, moved, true, false, 3).spawnCount());
        assertEquals(0, state.stepEmission(.1875, moved, false, false, 4).spawnCount());
        assertEquals(1, state.stepEmission(.25, first, true, false, 5).spawnCount());
        assertFalse(state.isFinished(.25, false));
        assertTrue(state.isFinished(.5, false));
        assertFalse(state.isFinished(.5, true));
        assertTrue(state.isFinished(1.01, true));
    }

    @Test
    void emitterStateSchedulesRateDistanceBurstsTeleportBreakAndCompletion() {
        EffectDefinition effect = parseEffect("""
                {
                  "format_version": 1,
                  "materials": {
                    "trail": { "fragment_shader": "lumenfx:core/color", "blend": "additive" }
                  },
                  "emitters": [
                    {
                      "name": "ribbon_clock",
                      "renderer": "ribbon",
                      "material": "trail",
                      "rate": 8,
                      "distance_spacing": 0.5,
                      "movement_threshold": 5.0,
                      "duration": 1.0,
                      "loop": false,
                      "lifetime": 0.5,
                      "max_particles": 64,
                      "bursts": [
                        { "time": 0.0, "count": 4 }
                      ]
                    }
                  ]
                }
                """);

        EmitterDefinition em = effect.emitters().getFirst();
        JsonGpuEmitterState state = new JsonGpuEmitterState(em, 42L);
        Pose p0 = new EffectHandle(new Vec3(0, 0, 0)).input().pose();
        Pose p1 = new EffectHandle(new Vec3(1.5, 0, 0)).input().pose(); // dist 1.5 -> 3 distance spawns
        Pose pTeleport = new EffectHandle(new Vec3(20.0, 0, 0)).input().pose(); // dist > 5.0 -> breaks ribbonGen

        // Frame 1 (t=10.0 -> initializes start time)
        var s0 = state.stepEmission(10.0, p0, true, false, 1L);
        assertEquals(0, s0.spawnCount());
        assertFalse(state.isFinished(10.0, true));

        // Frame 2 (t=10.25 -> dt=0.25 exact: rate=2 + distance=3 + burst=4 = 9 spawns)
        var s1 = state.stepEmission(10.25, p1, true, false, 2L);
        assertEquals(9, s1.spawnCount());
        assertEquals(0, s1.spawnStartCursor());
        int genBeforeTeleport = s1.ribbonGen();

        // Frame 3 (t=10.5 -> teleport breaks ribbonGen cleanly)
        var s2 = state.stepEmission(10.5, pTeleport, true, false, 3L);
        assertTrue(s2.ribbonGen() > genBeforeTeleport, "Movement exceeding threshold must advance ribbonGen");

        // After duration (1.0s) + lifetime (0.5s) + margin, emitter finishes without GPU readback
        state.stepEmission(11.1, pTeleport, true, false, 4L);
        assertFalse(state.isFinished(11.1, true));
        assertTrue(state.isFinished(12.0, true));
    }

    @Test
    void collisionWindowReuseIsFrameScopedAndIncludesEmptyWindows() {
        var batch = new JsonPhysicsBatch();
        batch.params.size(4);
        batch.rememberWindow(-1, 7, 0, 4, 4);
        batch.params.size(8);
        assertTrue(batch.reuseWindow(-1, 7, 0, 4));
        assertEquals(0f, batch.params.getFloat(4));
        for (int i = 0; i < 512; i++) batch.params.add(i);
        batch.rememberWindow(-1, 7, 0, -4, 8);
        assertEquals(64f, batch.params.getFloat(4));
        batch.params.size(524);
        batch.params.set(521, 1.25f);
        assertFalse(batch.reuseWindow(-1, 7, 1, -4));
        assertFalse(batch.reuseWindow(-1, 7, 0, 3));
        assertTrue(batch.reuseWindow(-1, 7, 0, -4));
        assertEquals(524, batch.params.size());
        assertEquals(-2f, batch.params.getFloat(520));
        assertEquals(1.25f, batch.params.getFloat(521));
        batch.clear();
        assertFalse(batch.reuseWindow(-1, 7, 0, -4));
    }

    @Test
    void submissionBudgetChargesDistinctWorldWindowsAcrossInstances() throws IOException {
        var data = JsonParser.parseString(Files.readString(root().resolve("tools/graph/examples/boids.json"))).getAsJsonObject();
        var settings = data.getAsJsonArray("emitters").get(0).getAsJsonObject().getAsJsonObject("gpu_physics");
        settings.addProperty("world_radius", 2);
        var effect = parseEffect(data.toString());
        var def = effect.emitters().get(0);
        var material = effect.materials().get(def.material());
        var list = new JsonGpuSimulationEngine.SubmissionList();
        for (int i = 0; i < 32; i++) {
            var pos = new Vec3(-0.1 - i % 16, 3, 2);
            list.add(new JsonGpuEmitterState(def, i), material, new EffectHandle(pos).input(), true);
        }
        assertEquals(32, list.size());
        assertNotNull(list.rejection(def, null, new Vec3(0, 3, 2)));
        assertTrue(list.rejection(def, null, new Vec3(-1, 3.9, 2)) == null);
        settings.addProperty("entity_collisions", !def.gpuPhysics().entityCollisions());
        var entities = parseEffect(data.toString()).emitters().get(0);
        assertNotNull(list.rejection(entities, null, new Vec3(-1, 3, 2)));
        list.clear();
        assertTrue(list.fits(entities));
    }

    @Test
    void smoothLiquidUsesGroupWideThicknessAndSceneSnapshot() throws IOException {
        Path samples = root().resolve("examples/gpu-medium-pack/assets/lfx_lab/lumenfx/effects");
        String json = Files.readString(samples.resolve("thermal_exchange.json"));
        var effect = parseEffect(json);
        assertEquals(2, effect.emitters().size());
        for (var emitter : effect.emitters()) {
            var material = effect.materials().get(emitter.material());
            assertTrue(material.sceneColor());
            assertEquals(16, emitter.gpuPhysics().dynamics().surfaceSteps());
            assertTrue(JsonGpuEligibility.supportsEmitter(effect, emitter, material));
        }
        var data = JsonParser.parseString(json).getAsJsonObject();
        var p = data.getAsJsonArray("emitters").get(0).getAsJsonObject().getAsJsonObject("gpu_physics");
        p.addProperty("surface_steps", 33);
        assertThrows(JsonParseException.class, () -> parseEffect(data.toString()));
        p.addProperty("surface_steps", 7);
        assertThrows(RuntimeException.class, () -> parseEffect(data.toString()));
        var gas = JsonParser.parseString(Files.readString(samples.resolve("lit_plume.json"))).getAsJsonObject();
        gas.getAsJsonArray("emitters").get(0).getAsJsonObject().getAsJsonObject("gpu_physics")
                .addProperty("surface_steps", 1);
        assertThrows(JsonParseException.class, () -> parseEffect(gas.toString()));
    }

    @Test
    void reconstructionSettingsSurviveParsingAndRespectGeometryBudget() throws IOException {
        Path samples = root().resolve("examples/gpu-medium-pack/assets/lfx_lab/lumenfx/effects");
        for (String name : List.of("liquid_shell", "two_phase", "mist_volume", "ember_volume")) {
            var effect = parseEffect(Files.readString(samples.resolve(name + ".json")));
            var def = effect.emitters().get(0);
            assertTrue(def.gpuPhysics().medium().resolution() > 0);
            assertTrue(JsonGpuEligibility.supportsEmitter(effect, def, effect.materials().get(def.material())), name);
            assertTrue(new JsonGpuSimulationEngine.SubmissionList().fits(def));
        }
        var json = JsonParser.parseString(Files.readString(samples.resolve("two_phase.json"))).getAsJsonObject();
        var em = json.getAsJsonArray("emitters").get(0).getAsJsonObject();
        var physics = em.getAsJsonObject("gpu_physics");
        physics.addProperty("resolution", 49);
        assertThrows(JsonParseException.class, () -> parseEffect(json.toString()));
        physics.addProperty("resolution", 48);
        physics.addProperty("iso", .001); // Dense worst case still hits the shared 128 MiB guard.
        var effect = parseEffect(json.toString());
        var def = effect.emitters().get(0);
        assertEquals(.4f, def.gpuPhysics().medium().fraction());
        var list = new JsonGpuSimulationEngine.SubmissionList();
        list.add(new JsonGpuEmitterState(def, 0), effect.materials().get(def.material()),
                new EffectHandle(Vec3.ZERO).input(), true);
        assertEquals("geometry storage", list.rejection(def, null, Vec3.ZERO));
    }

    @Test
    void splatMassBoundsCrossingsWithoutShrinkingTheTraversalGrid() throws IOException {
        // (1 - x²/4 - y²/4 - z²/4)_+³ <= K(x) K(y) K(z), K(t) = (1 - t²/4)_+³.
        // On each interval take the closest endpoint for all four distances.
        // Reserve one Q12 count per tap for floating-point error and rounding.
        for (int i = 0; i < 16; i++) {
            double sum = 0;
            for (int distance : new int[]{16 + i, i, 15 - i, 31 - i}) {
                sum += Math.pow(1 - distance * distance / 1024.0, 3);
            }
            assertTrue(sum * sum * sum * 4096 + 64 < 8 * 4096);
        }
        var list = new JsonGpuSimulationEngine.SubmissionList();
        Path samples = root().resolve("examples/gpu-medium-pack/assets/lfx_lab/lumenfx/effects");
        for (String name : List.of("liquid_shell", "two_phase")) {
            var effect = parseEffect(Files.readString(samples.resolve(name + ".json")));
            var def = effect.emitters().get(0);
            var medium = def.gpuPhysics().medium();
            assertEquals(3 * 32 * 32 * 32, medium.quads(GpuPhysics.Solver.LIQUID));
            assertEquals(name.equals("liquid_shell") ? 39012 : 34614,
                    medium.maxOutputQuads(GpuPhysics.Solver.LIQUID, def.maximumParticles()));
            for (int index = 0; index < 4; index++) {
                assertTrue(list.fits(def));
                list.add(new JsonGpuEmitterState(def, index), effect.materials().get(def.material()),
                        new EffectHandle(Vec3.ZERO).input(), true);
            }
        }
    }

    @Test
    void tailsKeepStorageButDoNotChargeNeverBornSolverNodes() throws IOException {
        var effect = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json")));
        var def = effect.emitters().get(0);
        var state = new JsonGpuEmitterState(def, 7);
        var input = new EffectHandle(Vec3.ZERO).input();
        state.stepEmission(0, input.pose(), true, false, 0);
        assertEquals(0, JsonGpuSimulationEngine.SubmissionList.solverCost(state, false));
        assertEquals(def.maximumParticles(), JsonGpuSimulationEngine.SubmissionList.solverCost(state, true));
        var saved = GpuPhysicsBudget.current();
        try (var trace = GpuPhysicsTrace.start(4)) {
            assertTrue(trace.read(0) == null);
            assertThrows(IllegalArgumentException.class, () -> GpuPhysicsTrace.start(1));
            GpuPhysicsBudget.configure(GpuPhysicsBudget.custom(def.maximumParticles(), 16, 2, Map.of()));
            var list = new JsonGpuSimulationEngine.SubmissionList();
            list.add(state, effect.materials().get(def.material()), input, false);
            assertTrue(list.fits(def));
            list.add(new JsonGpuEmitterState(def, 8), effect.materials().get(def.material()), input, true);
            assertNotNull(list.checkSubmission(state, true, null, Vec3.ZERO, ParticleFields.EMPTY));
            assertEquals(1, list.rejected());
            assertFalse(list.fits(def));
            assertEquals(1, list.rejected());
            list.clear();
            assertEquals(0, list.rejected());
        } finally {
            GpuPhysicsBudget.configure(saved);
        }
    }

    @Test
    void sweptMeshHasSkipLinksPoseDeltasAndSharedWorldOrigin() throws IOException {
        float[] a = {0,0,0, 1,0,0, 0,0,1, 1,0,1};
        float[] b = {0,1,0, 1,1,0, 0,2,1, 1,2,1};
        var origin = new Vec3(10000000.125, 80, 30);
        var mesh = SweptMesh.prepare(origin, a, b, new int[]{0,1,2, 1,2,3}, Runnable::run).join();
        b[1] = -400;
        float[] nodes = new float[mesh.storageFloats()];
        mesh.copyTo(nodes, 0);
        assertEquals(72, nodes.length);
        assertEquals(18f, nodes[3]);
        assertEquals(2f, nodes[5]);
        assertEquals(8f, nodes[11]);
        assertEquals(1f, nodes[29]);
        assertThrows(IllegalArgumentException.class, () -> SweptMesh.of(origin, a, b, new int[]{3,4,5}));
        var def = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json"))).emitters()
                .get(0).withSimulation(EmitterDefinition.SimulationPolicy.GPU_REQUIRED, GpuPhysics.defaults(GpuPhysics.Solver.BALLISTIC));
        var batch = new JsonPhysicsBatch();
        for (int i = 0; i < 2; i++)
            batch.add(def, i, 1, origin, 10000000, 80, 20, null, ParticleFields.EMPTY.withCollider(mesh));
        assertEquals(2 * 36 + 4 + nodes.length, batch.params.size());
        assertEquals(0.125f, batch.params.getFloat(32));
        assertEquals(10f, batch.params.getFloat(34));
        assertEquals(batch.params.getFloat(29), batch.params.getFloat(29+36+4+nodes.length));
    }

    @Test
    void qualityIsFrameScopedAndCustomSolverLimitsAreAggregate() throws IOException {
        var effect = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json")));
        var def = effect.emitters().get(0);
        var saved = GpuPhysicsBudget.current();
        try {
            var options = GpuPhysicsBudget.custom(65536, 16, 2, Map.of(GpuPhysics.Solver.BOIDS, def.maximumParticles()));
            GpuPhysicsBudget.configure(options);
            var list = new JsonGpuSimulationEngine.SubmissionList();
            assertTrue(list.fits(def));
            list.add(new JsonGpuEmitterState(def, 1), effect.materials().get(def.material()),
                    new EffectHandle(Vec3.ZERO).input(), true);
            assertEquals("solver slot limit", list.rejection(def, null, Vec3.ZERO));
            GpuPhysicsBudget.configure(GpuPhysicsBudget.OFF);
            assertFalse(list.disabled(def));
            list.clear();
            assertTrue(list.disabled(def));
            assertFalse(list.fits(def));
            GpuPhysicsBudget.configure(GpuPhysicsBudget.ULTRA.adaptive(true));
            list.clear();
            assertFalse(list.disabled(def));
            assertTrue(list.fits(def));
            assertTrue(GpuPhysicsBudget.current().adaptive());
            assertThrows(IllegalArgumentException.class, () -> GpuPhysicsBudget.custom(8192, 65, 1, Map.of()));
            assertThrows(IllegalArgumentException.class, () -> GpuPhysicsBudget.custom(128, 1, 1,
                    Map.of(GpuPhysics.Solver.FIRE, 129)));
        } finally {
            GpuPhysicsBudget.configure(saved);
        }
    }

    @Test
    void repeatedSurfaceOnlyReservesOneGeometryPayload() throws IOException {
        var effect = parseEffect(Files.readString(root().resolve("tools/graph/examples/boids.json")));
        var def = effect.emitters().get(0).withSimulation(EmitterDefinition.SimulationPolicy.GPU_REQUIRED,
                GpuPhysics.defaults(GpuPhysics.Solver.BALLISTIC));
        var list = new JsonGpuSimulationEngine.SubmissionList();
        var input = new EffectHandle(Vec3.ZERO).input();
        var builder = ParticleSurface.builder().texture(512, 512, new int[512 * 512]);
        var surface = builder.triangle(new Vertex(0,0,0,0,0,1,1,1,1), new Vertex(1,0,0,1,0,1,1,1,1),
                new Vertex(0,1,0,0,1,1,1,1,1)).build();
        var binding = new ParticleSurface.Binding(surface, ParticleSurface.Motion.FOLLOW, 0);
        for (int i = 0; i < 32; i++)
            list.add(new JsonGpuEmitterState(def, i), effect.materials().get(def.material()), null, input, true, binding);
        assertEquals(32, list.size());
    }
}
