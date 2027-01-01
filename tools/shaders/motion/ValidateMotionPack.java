package com.kltyton.lumenfx.client.simulation;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.attachment.MovingReferenceFrame;
import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.SocketTransform;
import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.EffectMeshBuilder;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuEligibility;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.examples.motion.MotionRig;
import com.kltyton.lumenfx.examples.motion.MotionRig.Contact;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.Quaternionf;

/** Runs the real resource loader and CPU packing path without starting the game. */
public final class ValidateMotionPack implements MotionRig.Spawn, AutoCloseable {
    private static final Vec3 CAMERA = new Vec3(0, 1, 7);
    private static final float DT = 1 / 60f;
    private final Map<String, EffectDefinition> definitions = new HashMap<>();
    private final List<Live> live = new ArrayList<>();
    private final EffectMeshBuilder builder = new EffectMeshBuilder(0);
    private record Live(String name, EffectHandle handle, EffectInstance instance) {}

    public static void main(String[] args) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Expected pack and common resource roots");
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES,
                List.of(pack("runtime", args[1]), pack("motion-test", args[0])));
             var test = new ValidateMotionPack()) {
            test.load(resources);
            var checks = args.length == 2 ? List.of("blade-arc", "contact", "wheel", "jet")
                    : List.of(args).subList(2, args.length);
            for (String check : checks) switch (check) {
                // Reusing the same builder is intentional. Stale blade endpoints must not affect beams.
                case "blade-arc" -> { test.blade(); test.arc(); }
                case "contact" -> contact();
                case "wheel" -> test.wheel();
                case "jet" -> test.jet();
                default -> throw new IllegalArgumentException("Unknown check " + check);
            }
        }
    }

    private static PathPackResources pack(String name, String path) {
        return new PathPackResources(new PackLocationInfo(name, Component.literal(name),
                PackSource.DEFAULT, Optional.empty()), Path.of(path));
    }

    private void load(ResourceManager resources) throws IOException {
        for (var name : List.of("blade", "arc", "dust", "splash", "jet", "heat")) {
            var id = Identifier.parse("lfx_motion:lumenfx/effects/" + name + ".json");
            try (var reader = resources.getResourceOrThrow(id).openAsReader()) {
                var def = EffectJson.read(JsonParser.parseReader(reader).getAsJsonObject(),
                        field -> { throw new AssertionError(field); }, mesh -> { throw new AssertionError(mesh); });
                var shader = def.materials().values().iterator().next().fragmentShader();
                resources.getResourceOrThrow(Identifier.fromNamespaceAndPath(shader.getNamespace(),
                        "shaders/" + shader.getPath() + ".fsh"));
                boolean eligible = JsonGpuEligibility.supportsAnyEmitter(def);
                require(eligible == !List.of("heat", "arc").contains(name), "Static routing for " + name);
                definitions.put(name, def);
            }
        }
        System.out.println("PASS six effect resources, fragment paths and static GPU eligibility");
    }

    @Override public EffectHandle create(String name, Vec3 position, long seed) {
        var handle = new EffectHandle(position);
        var sim = new EffectInstance(definitions.get(name), handle, seed, null);
        live.add(new Live(name, handle, sim));
        return handle;
    }

    private EffectFrame frame(int step) {
        builder.begin(CAMERA, new Quaternionf());
        double t = step * (double)DT;
        for (var item : live)
            for (var job : item.instance.prepareFrame(t, DT, CAMERA)) job.updateAndPack(builder);
        return new EffectFrame(step, t, builder.finish());
    }

    private void blade() {
        try (var blade = new MotionRig.Blade(this, 43, new Vec3(0, .25, 0), new Vec3(0, 1.25, 0), -.25f)) {
            for (int step = 0; step <= 20; step++) {
                float angle = step * .071f;
                var pivot = new Vec3(step * .018, .3, 0);
                blade.sample(new SocketTransform(pivot, new Quaternionf().rotationZ(angle), 1, 1.2f, 1, null));
                var frame = frame(step);
                if (step < 3) continue;
                var draw = frame.meshes().getFirst();
                require(draw.kind() == EffectMesh.Kind.RIBBON && draw.instanceCount() >= 3, "Blade sweep");
                var data = draw.readOnlyValues();
                int i = data.limit() - draw.kind().floatsPerInstance();
                var center = xyz(data, i + 3).add(CAMERA);
                var half = xyz(data, i + 9);
                var dir = new Vec3(-Math.sin(angle), Math.cos(angle), 0);
                near(center.subtract(half), pivot.add(dir.scale(.3)));
                near(center.add(half), pivot.add(dir.scale(1.5)));
            }
            require(live.size() == 1 && live.getFirst().handle.input().rigidBladePivot() == -.25,
                    "The blade did not retain its handle or pivot");
            require(!blade.sample(null) && live.getFirst().handle.stopping(), "Missing bone");
        }
        retire();
        System.out.println("PASS animated socket, non-uniform scale, pivot, exact base and tip in 18 packed frames");
    }

    private void arc() {
        var start = new Vec3(-1, .2, 0);
        Vec3 previous = null;
        try (var arc = new MotionRig.Arc(this, 23, 9)) {
            for (int step = 0; step < 15; step++) {
                var end = new Vec3(2, step * .031, -.2);
                arc.update(start, end, step * DT, .28);
                var frame = frame(step);
                require(live.size() == 9 && !frame.needsSceneColor(), "Beam handle reuse");
                Vec3 cursor = start;
                int count = 0;
                for (var mesh : frame.meshes()) {
                    var data = mesh.readOnlyValues();
                    for (int i = 0; i < data.limit(); i += mesh.kind().floatsPerInstance()) {
                        near(xyz(data, i).add(CAMERA), cursor);
                        cursor = xyz(data, i + 3).add(CAMERA);
                        if (++count == 4) {
                            if (previous != null) require(cursor.distanceTo(previous) > .001, "Frozen arc");
                            previous = cursor;
                        }
                    }
                }
                require(count == 9, "Expected 9 beam submissions, got " + count);
                near(cursor, end);
            }
        }
        retire();
        System.out.println("PASS 9 connected beams, moving target, 15 frames, 9 retained handles");
    }

    private static void contact() {
        var low = new Vec3(.25, .5, .25);
        var full = new Vec3(.25, 1, .25);
        var step = Shapes.or(Shapes.box(0, 0, 0, 1, .5, 1), Shapes.box(.5, .5, 0, 1, 1, 1));
        require(MotionRig.contact(low, BlockPos.ZERO, step, 0) == Contact.GROUND, "Lower stair");
        require(MotionRig.contact(full, BlockPos.ZERO, step, 0) == Contact.AIR, "Empty stair corner");
        require(MotionRig.contact(full.add(.5, 0, 0), BlockPos.ZERO, step, 0) == Contact.GROUND, "Upper stair");
        require(MotionRig.contact(low, BlockPos.ZERO, step, .8) == Contact.WATER, "Waterlogged tread");
        require(MotionRig.contact(full, BlockPos.ZERO, Shapes.block(), .8) == Contact.GROUND, "Covered water");
        require(MotionRig.contact(full, BlockPos.ZERO, Shapes.empty(), .8) == Contact.AIR, "Above water");
        System.out.println("PASS 6 shape probes including stair corners and waterlogged treads");
    }

    private void wheel() {
        try (var wheel = new MotionRig.Wheel(this, 71)) {
            var velocity = new Vec3(6, 0, 0);
            wheel.update(Vec3.ZERO, Vec3.ZERO, Contact.GROUND);
            wheel.update(Vec3.ZERO, velocity, Contact.AIR);
            require(live.isEmpty(), "Stationary or lifted tyre is emitting");
            for (int step = 0; step <= 40; step++) {
                wheel.update(velocity.scale(step * DT), velocity, step < 20 ? Contact.GROUND : Contact.WATER);
                var f = frame(step);
                if (step == 18 || step == 40) {
                    var current = live.getLast();
                    require(current.name.equals(step == 18 ? "dust" : "splash"), "Surface switch");
                    var m = definitions.get(current.name).materials().values().iterator().next();
                    var draw = f.meshes().stream().filter(d -> d.material().equals(m)).findFirst().orElseThrow();
                    require(draw.instanceCount() > 5, "No travel emission");
                    var data = draw.readOnlyValues();
                    boolean rose = false;
                    for (int i = 0; i < data.limit(); i += draw.kind().floatsPerInstance()) {
                        var point = xyz(data, i).add(CAMERA);
                        require(point.x <= step * .1 + .001, "Particle fired forward");
                        rose |= point.y > .08;
                    }
                    require(rose, "No vertical spray");
                }
            }
            require(live.size() == 2 && live.getFirst().handle.stopping(), "Old surface still emitting");
            wheel.update(Vec3.ZERO, velocity, Contact.AIR);
            require(live.getLast().handle.stopping(), "Airborne tyre");
        }
        retire();
        System.out.println("PASS stationary, airborne, dry, wet, release and real world-space travel emission");
    }

    private void jet() {
        try (var jet = new MotionRig.Jet(this, 94)) {
            for (int step = 0; step <= 25; step++) {
                var frame = MovingReferenceFrame.stationary(new Vec3(0, 0, step * .03),
                        new Quaternionf().rotationY((float)(Math.PI * .5)));
                jet.update(frame, new Vec3(0, 0, .6), new Quaternionf(), .75f, step < 10 ? 0 : 6);
                var f = frame(step);
                if (step == 9) require(!f.needsSceneColor() && live.size() == 1, "Unnecessary scene copy");
                if (step == 25) {
                    require(f.needsSceneColor() && live.size() == 2, "Missing real scene copy request");
                    var lens = f.meshes().stream().filter(d -> d.material().sceneColor()).findFirst().orElseThrow();
                    require(lens.instanceCount() > 1 && lens.materialParameters().x() == 4.5f,
                            "Refraction strength override");
                    var flame = f.meshes().stream().filter(d -> !d.material().sceneColor()).findFirst().orElseThrow();
                    var data = flame.readOnlyValues();
                    double max = 0;
                    for (int i = 0; i < data.limit(); i += flame.kind().floatsPerInstance()) {
                        var point = xyz(data, i).add(CAMERA);
                        require(Math.abs(point.z - .75) < .14, "Detached core");
                        max = Math.max(max, point.x);
                    }
                    require(max > 1.1, "Rotated nozzle direction");
                }
            }
        }
        retire();
        System.out.println("PASS rotated moving nozzle, lit core, opt-in scene read, throttle override 4.5 px");
    }

    private void retire() {
        require(live.stream().allMatch(item -> item.handle.stopping()), "Unreleased handle");
        close();
    }

    @Override public void close() {
        live.forEach(item -> item.instance.close());
        live.clear();
        builder.clear();
    }

    private static Vec3 xyz(FloatBuffer data, int offset) {
        return new Vec3(data.get(offset), data.get(offset + 1), data.get(offset + 2));
    }

    private static void near(Vec3 actual, Vec3 expected) {
        require(actual.distanceTo(expected) < .0005, actual + " != " + expected);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
