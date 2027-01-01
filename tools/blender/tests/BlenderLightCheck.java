// SPDX-License-Identifier: GPL-3.0-or-later
package com.kltyton.lumenfx.client.simulation;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.zip.ZipFile;
import net.minecraft.world.phys.Vec3;

/** Exercise the real light proxy and particle lifetimes from lights.py. No game or GL device needed. */
public final class BlenderLightCheck {
    public static void main(String[] args) throws Exception {
        try (var zip = new ZipFile(Path.of(args[0]).resolve("lights.zip").toFile());
             var json = new InputStreamReader(zip.getInputStream(zip.getEntry("assets/qa/lumenfx/effects/lights.json")),
                     StandardCharsets.UTF_8);
             var handle = new EffectHandle(Vec3.ZERO)) {
            var effect = EffectJson.read(JsonParser.parseReader(json).getAsJsonObject(),
                    id -> { throw new AssertionError(id); }, id -> { throw new AssertionError(id); });
            var simulations = new ArrayList<EmitterInstance>();
            for (var emitter : effect.emitters()) {
                var sim = new EmitterInstance(emitter, 1L, null, effect.unityRenderers().get(emitter.name()));
                sim.update(0, handle.input(), true);
                simulations.add(sim);
            }
            if (simulations.size() != 3) throw new AssertionError("Lamp run compression");
            for (int tick = 1; tick <= 24; tick++) {
                var lights = new ArrayList<ScenePointLight>();
                for (var sim : simulations) {
                    var step = sim.update(.05 * tick, handle.input(), true);
                    var active = new ArrayList<ScenePointLight>();
                    sim.appendLights(effect, step, new ArrayList<>(), 0, active);
                    lights.addAll(active);
                }
                boolean spotOn = tick >= 5 && tick < 10 || tick >= 15 && tick < 20;
                if (lights.size() != (tick >= 20 ? 0 : spotOn ? 2 : 1)) {
                    throw new AssertionError("Tick " + tick + ", lights " + lights.size());
                }
                if (tick >= 20) continue;
                var point = lights.getFirst().data();
                if (point.castDynamicShadow() || point.shader().cone() != null) throw new AssertionError("Point");
                near(point.radius(), 500);
                near(point.shader().worldPosition().distanceTo(new Vec3(100, -200, 300)), 0);
                near(point.shader().color().distanceTo(new Vec3(20000, 10000, 5000)), 0);
                if (spotOn) {
                    var spot = lights.get(1).data();
                    var shader = spot.shader();
                    boolean turned = tick >= 15;
                    if (!spot.castDynamicShadow() || shader.cone() == null) throw new AssertionError("Spot");
                    near(spot.radius(), 700);
                    near(shader.worldPosition().x, turned ? 400 : 200);
                    near(shader.direction().distanceTo(turned ? new Vec3(0, 1, 0) : new Vec3(0, 0, 1)), 0);
                    near(shader.color().distanceTo(new Vec3(0, .5, 1).scale(turned ? 10000 : 5000)), 0);
                    near(shader.cone().cosineOuter(), Math.cos(Math.toRadians(30)));
                    if (tick % 5 == 0) System.out.printf("tick=%d position=%s direction=%s RGB=%s%n",
                            tick, shader.worldPosition(), shader.direction(), shader.color());
                }
            }
            System.out.println("PASS Blender point and spot positions, exposure, cone, shadow request, gaps and end");
        }
    }

    private static void near(double value, double expected) {
        if (!(Math.abs(value - expected) < .0001)) throw new AssertionError(value + " != " + expected);
    }
}
