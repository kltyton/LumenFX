package com.kltyton.lumenfx.client.simulation;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectMeshBuilder;
import com.kltyton.lumenfx.client.render.fog.FroxelGrid;
import com.kltyton.lumenfx.client.render.light.scene.PointLightProjection;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowResolution;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowGeometry;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.client.resource.shader.PreparedFogIntegration;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.render.fog.VolumetricFog;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/** Standalone resource and submission test. No client, GPU or level is created. */
public final class ValidateLightingPack {
    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Expected example and runtime resource roots");
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES,
                List.of(pack("runtime", args[1]), pack("light-test", args[0])))) {
            check(resources, "rgb_room", 3, 0, 0);
            check(resources, "studio", 0, 0, 0);
            check(resources, "flashlight", 1, 1, 1);
            check(resources, "shaft", 2, 1, 1);
            check(resources, "vehicle", 4, 2, 0);
            PreparedFogIntegration.prepare(resources);
            System.out.println("PASS volumetric integration descriptor and both SPIR-V artifacts");
        }
    }

    private static PathPackResources pack(String name, String path) {
        return new PathPackResources(new PackLocationInfo(name, Component.literal(name),
                PackSource.DEFAULT, Optional.empty()), Path.of(path));
    }

    private static void check(ResourceManager resources, String name, int lights, int spots, int shadows)
            throws IOException {
        EffectDefinition effect;
        var path = Identifier.parse("lfx_lighting:lumenfx/effects/" + name + ".json");
        try (var reader = resources.getResourceOrThrow(path).openAsReader()) {
            effect = EffectJson.read(JsonParser.parseReader(reader).getAsJsonObject(),
                    id -> { throw new AssertionError("Unexpected field " + id); }, id -> {
                        var stage = StaticMeshAssetLoader.load(resources, id,
                                file -> StaticMeshGeometryLoader.load(resources, file));
                        require(stage.lods().getFirst().vertexCount() > 300, "Missing stage geometry");
                        // The loader converts Y-up blocks to XZY centimetres before vertex upload.
                        near(stage.renderBounds().extent(), new Vec3(416, 316, 208));
                        return stage;
                    });
        }
        for (var material : effect.materials().values()) {
            var shader = material.fragmentShader();
            resources.getResourceOrThrow(Identifier.fromNamespaceAndPath(shader.getNamespace(),
                    "shaders/" + shader.getPath() + ".fsh"));
        }
        if (List.of("rgb_room", "studio", "shaft").contains(name)) {
            var surface = effect.materials().get("plaster");
            require(surface.defaultLitSurface() && surface.vertexMaterial().vertexBasis()
                    && surface.vertexMaterial().shader().toString().equals("lumenfx:core/unity_particle_lit")
                    && surface.fragmentShader().toString().equals("lumenfx:core/unity_particle")
                    && effect.primitiveLighting().castsDynamicShadow(), "Unlit stage or disabled shadows");
            resources.getResourceOrThrow(Identifier.parse("lumenfx:shaders/core/unity_particle_lit.vsh"));
            require(EffectFrame.usesLitVolumeFog(surface) == name.equals("shaft"), "Unexpected fog path");
            if (surface.renderSettings().fog() instanceof VolumetricFog fog) {
                var grid = FroxelGrid.forView(1920, 1080, fog.pixelSize(), fog.slices(),
                        fog.maximumVolumeDimension(), 4096, 5, fog.startCm(), fog.endCm(), fog.depthDistribution());
                require(grid.x() == 120 && grid.y() == 68 && grid.z() == 48
                        && Float.isFinite(grid.depthScale()), "Unexpected volumetric grid");
            }
        }
        checkFrame(effect, name, lights);
        int emitted = 0, cones = 0, soft = 0;
        for (var emitter : effect.emitters()) {
            var binding = effect.unityRenderers().get(emitter.name());
            var sim = new EmitterInstance(emitter, 123L + emitted, null, binding);
            try (var handle = new EffectHandle(Vec3.ZERO)) {
                sim.update(0, handle.input(), true);
                if (emitter.renderer() == EmitterDefinition.Renderer.SPRITE) {
                    checkExhaust(sim, handle);
                    continue;
                }
                boolean mesh = emitter.renderer() == EmitterDefinition.Renderer.MESH;
                var output = new ArrayList<ScenePointLight>();
                double low = Double.POSITIVE_INFINITY, high = 0;
                for (int step = 1; step <= 261; step++) {
                    if (step == 121) {
                        var q = new Quaternionf().rotationY((float)(-Math.PI / 2));
                        handle.setPose(new EffectHandle.Pose(new Vec3(1, 2, 3), q.x, q.y, q.z, q.w, 1));
                    }
                    var snapshot = sim.update(step / 20.0, handle.input(), true);
                    require(snapshot.particles().size() == 1, emitter.name() + " discontinuity at step " + step);
                    if (mesh) continue;
                    output.clear();
                    sim.appendLights(effect, snapshot, new ArrayList<>(), 0, output);
                    require(output.size() == 1, emitter.name() + " missing light at step " + step);
                    var light = output.getFirst().data();
                    var shader = light.shader();
                    var tint = shader.color();
                    double power = tint.length();
                    low = Math.min(low, power);
                    high = Math.max(high, power);
                    require(light.radius() > 0 && Double.isFinite(power) && power > 0, "Invalid light");
                    if (step == 1) {
                        emitted++;
                        if (shader.cone() != null) cones++;
                        if (light.castDynamicShadow()) {
                            require(light.castVolumetricShadow() && !light.shadowSettings().hardShadow()
                                    && light.shadowSettings().customResolution() == 512, "Soft shadow settings");
                            soft++;
                        }
                        if (name.equals("rgb_room")) {
                            double peak = Math.max(tint.x, Math.max(tint.y, tint.z));
                            require(switch (emitter.name()) {
                                case "scarlet" -> tint.x == peak;
                                case "jade" -> tint.y == peak;
                                case "blue" -> tint.z == peak;
                                default -> false;
                            }, "Incorrect RGB channel");
                        }
                        if (emitter.name().equals("head_left"))
                            near(shader.worldPosition(), new Vec3(-72, -177, 69));
                    }
                    if (name.equals("flashlight")) {
                        near(shader.direction(), step <= 120 ? new Vec3(0, 1, 0) : new Vec3(-1, 0, 0));
                        near(shader.worldPosition(), step <= 120 ? Vec3.ZERO : new Vec3(100, 300, 200));
                        require(Math.abs(shader.cone().cosineOuter() - Math.cos(Math.toRadians(21))) < 1e-5,
                                "Cone width");
                    }
                }
                if (name.equals("rgb_room") && !mesh) require(high / low > 5, "Missing pulse");
            }
        }
        require(emitted == lights && cones == spots && soft == shadows, "Wrong light submissions for " + name);
        System.out.printf("PASS %s lights=%d spots=%d soft=%d steps=261%n", name, emitted, cones, soft);
    }

    private static void checkFrame(EffectDefinition effect, String name, int expected) {
        var camera = new Vec3(0, 1.6, 7);
        var view = new PointLightProjection(new Matrix4f().perspective(1.2f, 16f / 9, .05f, 160),
                new Matrix4f(), camera, 1920, 1080, false);
        var builder = new EffectMeshBuilder(0);
        try (var handle = new EffectHandle(Vec3.ZERO)) {
            var instance = new EffectInstance(effect, handle, 31049L, null);
            for (int i = 0; i <= 5; i++) {
                builder.begin(camera, new Quaternionf());
                for (var frame : instance.prepareFrame(i * .05, .05f, camera)) frame.updateAndPack(builder);
                var draws = builder.finish();
                if (i == 0) continue;
                var lights = new ArrayList<ScenePointLight>();
                instance.collectPointLights(lights);
                require(lights.size() == expected, "Wrong scene count in " + name);
                for (var light : lights) {
                    require(view.visible(light, 1) && !view.visible(light, 2), "Channel or frustum mismatch");
                    require(view.shadowScreenRadius(light) > 0, "Light cannot project");
                    var shadow = PointShadowResolution.prepare(light, view, PointShadowResolution.Settings.DEFAULT, 4096);
                    require(shadow.required() == light.data().castDynamicShadow(), "Shadow request mismatch");
                    if (shadow.required()) require(shadow.resolution() >= 512 && shadow.quality() > 1,
                            "Soft shadow cannot allocate under the default budget");
                }
                if (effect.materials().containsKey("plaster")) {
                    require(draws.size() == 1 && draws.getFirst().instanceCount() == 1, "Missing stage draw");
                    require(builder.shadowSources().size() == 1
                            && ParticleShadowGeometry.casts(draws.getFirst().material()), "No shadow caster");
                } else if (name.equals("flashlight")) {
                    require(draws.isEmpty(), "A flashlight should submit light without geometry");
                } else require(!draws.isEmpty(), "Missing exhaust draw");
            }
        } finally {
            builder.clear();
        }
    }

    private static void checkExhaust(EmitterInstance sim, EffectHandle handle) {
        var output = new double[3];
        for (int i = 1; i <= 30; i++) {
            if (i == 21) handle.setPose(EffectHandle.Pose.at(new Vec3(8, 0, 0)));
            var snap = sim.update(i / 20.0, handle.input(), true);
            if (i != 30) continue;
            boolean old = false, recent = false;
            for (var p : snap.particles()) {
                p.samplePosition(snap.time(), snap.definition(), snap.noise(), output, 0);
                old |= output[0] < 1;
                recent |= output[0] > 8;
                require(output[2] > 1.9, "Exhaust emitted on the wrong side");
            }
            require(old && recent && snap.particles().size() <= 48, "World-space exhaust trail");
        }
    }

    private static void near(Vec3 actual, Vec3 expected) {
        require(actual.distanceTo(expected) < .001, actual + " != " + expected);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
