package com.kltyton.lumenfx.client.simulation;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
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
import net.minecraft.world.phys.Vec3;

/** Headless check of scene-light submissions from test_spots.moving() baked at two frames per second. */
public final class SpotProbe {
    public static void main(String[] args) throws Exception {
        var pack = new PathPackResources(new PackLocationInfo("spot", Component.literal("spot"),
                PackSource.DEFAULT, Optional.empty()), Path.of(args[0]));
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack));
             var reader = resources.getResourceOrThrow(Identifier.parse("qa:lumenfx/effects/spot.json")).openAsReader();
             var handle = new EffectHandle(Vec3.ZERO)) {
            var effect = EffectJson.read(JsonParser.parseReader(reader).getAsJsonObject(),
                    id -> { throw new AssertionError(id); },
                    id -> StaticMeshAssetLoader.load(resources, id, file -> StaticMeshGeometryLoader.load(resources, file)));
            var sims = new ArrayList<EmitterInstance>();
            for (var emitter : effect.emitters()) {
                if (!emitter.name().startsWith("spot_")) continue;
                var sim = new EmitterInstance(emitter, 123L, null, effect.unityRenderers().get(emitter.name()));
                sim.update(0, handle.input(), true);
                sims.add(sim);
            }
            if (sims.size() != 2) throw new AssertionError("Expected two spot emitters");
            for (int tick = 1; tick < 40; tick++) {
                var lights = new ArrayList<ScenePointLight>();
                for (var sim : sims) {
                    var step = sim.update(tick * .05, handle.input(), true);
                    var emitted = new ArrayList<ScenePointLight>();
                    sim.appendLights(effect, step, new ArrayList<>(), 0, emitted);
                    lights.addAll(emitted);
                }
                if (lights.size() != 1) throw new AssertionError("Tick " + tick + ", lights " + lights.size());
                var light = lights.getFirst().data();
                var shader = light.shader();
                boolean first = tick % 20 < 10;
                if (light.castDynamicShadow() || shader.cone() == null) throw new AssertionError("Invalid profile");
                if (tick % 10 == 4) System.out.printf("tick=%d position=%s radius=%f cone=%s color=%s%n",
                        tick, shader.worldPosition(), light.radius(), shader.cone(), shader.color());
                near(shader.worldPosition().distanceTo(new Vec3(first ? 0 : 100, 300, 100)), 0);
                near(shader.direction().distanceTo(new Vec3(0, 1, 0)), 0);
                near(shader.color().distanceTo(first ? new Vec3(20000, 10000, 0) : new Vec3(30000, 7500, 15000)), 0);
                near(light.radius(), first ? 500 : 600);
                near(shader.cone().cosineOuter(), Math.cos(first ? .5 : .75));
                near(shader.cone().inverseCosineDifference(),
                        1 / (Math.cos(first ? 0 : .125) - Math.cos(first ? .5 : .75)));
            }
            System.out.println("PASS two sampled spot lights, direction, range, RGB, cones and loop boundary");
        }
    }

    private static void near(double actual, double expected) {
        if (!(Math.abs(actual - expected) < .0001)) throw new AssertionError(actual + " != " + expected);
    }
}
