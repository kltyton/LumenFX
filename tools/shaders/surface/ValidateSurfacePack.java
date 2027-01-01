package com.kltyton.lumenfx.examples.surface;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceLayer;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileLoader;
import com.kltyton.lumenfx.client.surface.state.WetnessRaindropsLayer;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;

/** Headless 26.2 fixture. Writes the production layer's uniforms for the GL probe. */
public final class ValidateSurfacePack {
    private static final UUID GOLEM = new UUID(0, 1), COW = new UUID(0, 2);
    private static final EntitySurfaceState DRY = EntitySurfaceState.dry(0, 8.39f, 36);
    private final Map<String, Map<String, Object>> frames = new LinkedHashMap<>();

    public static void main(String[] args) throws IOException {
        var pack = new PathPackResources(new PackLocationInfo("surface", Component.literal("surface"),
                PackSource.DEFAULT, Optional.empty()), Path.of(args[0]));
        var test = new ValidateSurfacePack();
        try (var rm = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack));
             var rig = SurfaceRig.attach()) {
            check(EntitySurfaceOverlays.hasStateProviders(), "register");
            var frost = load(rm, "frost", "iron_golem");
            var rain = load(rm, "rain", "cow");
            test.ice(rig, frost);
            test.rain(rig, rain);
        }
        check(!EntitySurfaceOverlays.hasStateProviders(), "unregister");
        Files.writeString(Path.of(args[1]), new Gson().toJson(test.frames));
        System.out.println("Surface provider detached. Frames written: " + test.frames.size());
    }

    private static EntitySurfaceProfile load(ResourceManager rm, String name, String entity) throws IOException {
        var id = Identifier.parse("lfx_surface:" + name);
        var file = Identifier.parse("lfx_surface:" + EntitySurfaceProfileLoader.DIRECTORY + "/" + name + ".json");
        try (var reader = rm.getResourceOrThrow(file).openAsReader()) {
            var json = JsonParser.parseReader(reader).getAsJsonObject();
            var p = parseHeadless(rm, id, json);
            check(p.matches(Identifier.parse("minecraft:" + entity), null, null), "target " + name);
            check(!p.matches(Identifier.parse("minecraft:pig"), null, null), "unintended target " + name);
            check(p.wetnessEnabled() && p.preferNativeLabPbr() && p.crispPixelAlbedo()
                    && p.resolution() == 512 && !p.bodyProjectedWater(), "profile " + name);
            return p;
        }
    }

    // The public reload listener accesses the live Minecraft singleton and writes player config.
    // This standalone test has no loader or AT/AW hooks. Isolate the private pure parser here only.
    private static EntitySurfaceProfile parseHeadless(ResourceManager rm, Identifier id, JsonObject json) {
        try {
            var owner = EntitySurfaceProfileLoader.class;
            var signature = MethodType.methodType(EntitySurfaceProfile.class,
                    ResourceManager.class, Identifier.class, JsonObject.class, Map.class, Map.class);
            var parse = MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findStatic(owner, "parseProfile", signature);
            return (EntitySurfaceProfile) parse.invoke(rm, id, json, new HashMap<>(), Map.of());
        } catch (Throwable error) {
            throw new AssertionError("Cannot parse surface profile " + id, error);
        }
    }

    private void ice(SurfaceRig rig, EntitySurfaceProfile p) {
        frame("iceDry", p, DRY);
        for (int i = 0; i < 100; i++) rig.frostTick(GOLEM, -12);
        var solid = rig.evaluate(GOLEM, 1, DRY);
        check(solid.frostLevel() == 1 && solid.wetness() == 0, "ice growth");
        check(rig.evaluate(COW, 1, DRY) == DRY, "UUID isolation");
        frame("frozen", p, solid);
        for (int i = 0; i < 30; i++) rig.frostTick(GOLEM, 12);
        var thaw = rig.evaluate(GOLEM, 1, DRY);
        check(thaw.frostLevel() < .6f && thaw.wetness() > .3f && thaw.dropletActivity() > 0
                && thaw.rainExposure() == 0, "rain-free melt");
        frame("thaw", p, thaw);
        for (int i = 0; i < 40; i++) rig.frostTick(GOLEM, 12);
        var melt = rig.evaluate(GOLEM, 1, DRY);
        check(melt.frostLevel() == 0 && melt.wetness() > .6f, "residual melt");
        frame("melt", p, melt);
        for (int i = 0; i < 300; i++) rig.frostTick(GOLEM, 12);
        var dry = rig.evaluate(GOLEM, 1, DRY);
        check(dry == DRY, "melt evaporation");
        frame("iceEnd", p, dry);
    }

    private void rain(SurfaceRig rig, EntitySurfaceProfile p) {
        frame("dry", p, DRY);
        for (int i = 0; i < 20; i++) rig.rainTick(COW, .3f);
        var light = rig.evaluate(COW, 1, DRY);
        check(light.wetness() > 0 && light.wetness() < .2f, "light exposure");
        frame("light", p, light);
        for (int i = 0; i < 80; i++) rig.rainTick(COW, .91f);
        var wet = rig.evaluate(COW, 1, DRY);
        check(wet.wetness() == 1 && wet.requiresContinuousAnimation(), "saturation");
        frame("wet", p, wet);
        for (int i = 0; i < 12; i++) rig.rainTick(COW, .91f);
        var moving = rig.evaluate(COW, 1, DRY);
        check(moving.timeSeconds() > wet.timeSeconds(), "runoff clock");
        frame("moving", p, moving);
        rig.rainTick(COW, 0);
        var between = rig.evaluate(COW, .5f, DRY);
        check(between.rainExposure() > .45f && between.rainExposure() < .46f, "tick interpolation");
        for (int i = 0; i < 19; i++) rig.rainTick(COW, 0);
        var after = rig.evaluate(COW, 1, DRY);
        check(after.rainExposure() == 0 && after.timeSeconds() == moving.timeSeconds()
                && after.wetness() < moving.wetness() && after.dropletActivity() > 0, "sheltered");
        frame("sheltered", p, after);
        var base = new EntitySurfaceState(1, .5f, .3f, .95f, .1f, .2f, 40, 42, 16, .33f, 1);
        check(rig.evaluate(COW, 1, base).equals(base), "prior provider data");
        for (int i = 0; i < 300; i++) rig.rainTick(COW, 0);
        var end = rig.evaluate(COW, 1, DRY);
        check(end == DRY, "drying");
        frame("end", p, end);
        rig.rainTick(COW, 1);
        rig.remove(COW);
        check(rig.evaluate(COW, 1, DRY) == DRY, "unload");
    }

    private void frame(String name, EntitySurfaceProfile p, EntitySurfaceState s) {
        var sink = new EntitySurfaceLayer.UniformSink();
        var layer = WetnessRaindropsLayer.INSTANCE;
        check(layer.isActive(p, s) == s.isDynamicActive(), "activation " + name);
        if (layer.isActive(p, s)) layer.populateUniforms(p, s, sink);
        var ue = p.ue5Material();
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("uState0", new float[]{sink.wetness, sink.rainExposure, sink.submersion, sink.dropletActivity});
        u.put("uState1", new float[]{sink.sheenBoost, sink.frostLevel, s.timeSeconds(), s.entitySeed()});
        u.put("uWetParams", new float[]{p.maxDarkening(), p.saturationBoost(), p.wetSmoothnessTarget(), p.wetF0()});
        u.put("uDropParams0", new float[]{p.dropletScale(), p.dropletStrength(), p.dropletSpeed(), p.microDropletScale()});
        u.put("uDropParams1", new float[]{p.streakStrength(), p.dropletRefractionDarken(), p.stainContrast(), p.normalCompensation()});
        u.put("uModeParams", new float[]{p.staticSheenScale(), 0, p.pixelGridSize(), 0});
        u.put("uSamplingParams", new float[]{1, 32, 32, p.resolution()});
        u.put("uMaterialPreset", p.materialPreset().shaderId());
        u.put("uUe5Surface", new float[]{ue.baseRoughness(), ue.clearCoat(), ue.anisotropy(), ue.specular()});
        u.put("uUe5Coat", new float[]{ue.clearCoatRoughness(), 0, 0, 0});
        frames.put(name, u);
        System.out.printf("%s frost=%.3f wet=%.3f rain=%.3f beads=%.3f t=%.3f%n", name, sink.frostLevel,
                sink.wetness, sink.rainExposure, sink.dropletActivity, s.timeSeconds());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
