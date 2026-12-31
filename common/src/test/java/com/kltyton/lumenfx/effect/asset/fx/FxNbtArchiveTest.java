package com.kltyton.lumenfx.effect.asset.fx;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.client.simulation.EmitterInstance;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class FxNbtArchiveTest {
    @Test
    void sphereAndHemisphereKeepRadiusAndSampleDifferentDomains() throws IOException {
        for (boolean compressed : List.of(false, true)) {
            for (boolean hemisphere : List.of(false, true)) {
                for (boolean surface : List.of(false, true)) {
                    CompoundTag particle = node("source", "particle", 0, 0);
                    CompoundTag shape = new CompoundTag();
                    shape.putString("_type", hemisphere ? "fx:Hemisphere" : "sphere");
                    shape.putFloat("radius", 2.5f);
                    shape.putBoolean("surface", surface);
                    if (compressed) {
                        CompoundTag module = new CompoundTag();
                        module.put("shape", shape);
                        particle.put("shape", module);
                    } else {
                        particle.put("shape", shape);
                    }
                    var def = compile(particle, compressed).getFirst();
                    var kind = hemisphere ? EmitterDefinition.ShapeType.HEMISPHERE : EmitterDefinition.ShapeType.SPHERE;
                    assertEquals(kind, def.shape().type());
                    assertEquals(new Vec3(2.5, 2.5, 2.5), def.shape().size());
                    assertEquals(surface, def.shape().surface());
                    var sim = new EmitterInstance(def, 2003);
                    var input = new EffectHandle(Vec3.ZERO).input();
                    sim.update(0, input, true);
                    var spawned = sim.update(0.17, input, true).particles();
                    assertTrue(spawned.size() > 32);
                    assertEquals(!hemisphere, spawned.stream().anyMatch(p -> p.position().y < 0));
                    assertTrue(spawned.stream().allMatch(p -> p.position().length() <= 2.500001));
                    assertEquals(surface, spawned.stream().allMatch(p -> p.position().length() > 2.499999));
                }
            }
        }
    }

    @Test
    void typedRootsAndNestedNodesUseTheSameTransformDelayAndEnablement() throws IOException {
        for (String key : List.of("children", "fxObjects", "objects", "emitters")) {
            var parent = node("parent", "group", 3, 5);
            var branch = node("branch", "group", 2, 2);
            var tip = node("tip", "particle", 1, -1);
            var off = node("disabled", "group", 1, 0);
            off.putBoolean("enabled", false);
            off.put("children", children(node("hidden", "particle", 0, 0)));
            branch.put("children", children(tip));
            parent.put(key, children(branch, off));
            var archive = new CompoundTag();
            archive.put("fxObjects", children(parent));
            var data = new CompoundTag();
            data.put("data", parent);
            for (var root : List.of(parent, archive, data)) {
                List<EmitterDefinition> defs = compile(root, root == data);
                assertEquals(1, defs.size(), key);
                var tipDef = defs.getFirst();
                assertEquals("tip", tipDef.name());
                assertEquals(0.3, tipDef.delay(), 1.0e-8);
                var sim = new EmitterInstance(tipDef, 1009);
                var input = new EffectHandle(Vec3.ZERO).input();
                sim.update(0, input, true);
                assertTrue(sim.update(0.29, input, true).particles().isEmpty());
                var spawned = sim.update(0.35, input, true).particles();
                assertFalse(spawned.isEmpty());
                assertEquals(new Vec3(6, 0, 0), spawned.getFirst().position());
            }
        }
    }

    @Test
    void typedWrapperWithSeparateDataKeepsItsOwnChildren() throws IOException {
        var root = new CompoundTag();
        root.putString("_type", "fx:group");
        var settings = node("root", "group", 3, 5);
        settings.remove("type");
        root.put("data", settings);
        root.put("children", children(node("child", "particle", 2, 2)));
        var defs = compile(root, true);
        assertEquals(1, defs.size());
        var child = defs.getFirst();
        assertEquals("child", child.name());
        assertEquals(0.25, child.delay(), 1.0e-8);
        assertEquals(new Vec3(7, 0, 0), child.shape().unity().offset());
    }

    @Test
    void activeParentIsPreservedAndDisabledParentPrunesItsDescendants() throws IOException {
        var root = node("parent", "particle", 3, 5);
        root.put("children", children(node("child", "particle", 2, 2)));
        var defs = compile(root, false);
        assertEquals(List.of("parent", "child"), defs.stream().map(EmitterDefinition::name).toList());
        assertEquals(0.25, defs.getLast().delay(), 1.0e-8);

        root.putBoolean("enabled", false);
        var mapper = FxEffectMapper.mapCompound(root, "disabled");
        assertFalse(mapper.warnings().isEmpty());
        for (var emitter : mapper.effectJson().getAsJsonArray("emitters")) {
            assertEquals(0.0, emitter.getAsJsonObject().get("rate").getAsDouble());
        }
    }

    @Test
    void archiveMetadataDoesNotCreateAnEmitterOrHideSiblings() throws IOException {
        for (String key : List.of("children", "fxObjects", "objects", "emitters")) {
            for (String type : List.of("", "fx_archive")) {
                var archive = new CompoundTag();
                if (!type.isEmpty()) archive.putString("type", type);
                archive.putString("name", "scene");
                archive.putInt("duration", 50);
                archive.put(key, children(node("a", "particle", 0, 1), node("b", "particle", 0, 2)));
                var data = new CompoundTag();
                data.put("data", archive);
                var tagged = new CompoundTag();
                tagged.putString("type", "fx_archive");
                tagged.put("data", archive);
                for (var root : List.of(archive, data, tagged)) {
                    var defs = compile(root, root == data);
                    assertEquals(List.of("a", "b"), defs.stream().map(EmitterDefinition::name).toList());
                }
            }
        }
    }

    private static List<EmitterDefinition> compile(CompoundTag root, boolean compressed) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (compressed) NbtIo.writeCompressed(root, bytes);
        else try (var out = new DataOutputStream(bytes)) {
            NbtIo.write(root, out);
        }
        var mapped = FxEffectMapper.mapStream(new ByteArrayInputStream(bytes.toByteArray()), "test/archive");
        assertTrue(mapped.warnings().isEmpty(), mapped.warnings()::toString);
        return EffectJson.read(mapped.effectJson()).emitters();
    }

    private static ListTag children(CompoundTag... nodes) {
        ListTag result = new ListTag();
        for (CompoundTag node : nodes) result.add(node);
        return result;
    }

    private static CompoundTag node(String name, String type, int delay, int x) {
        var node = new CompoundTag();
        node.putString("name", name);
        node.putString("type", type);
        node.putInt("startDelay", delay);
        node.putFloat("startSpeed", 0);
        node.putFloat("emissionRate", 20);
        var transform = new CompoundTag();
        var position = new CompoundTag();
        position.putInt("x", x);
        transform.put("position", position);
        node.put("transform", transform);
        return node;
    }
}
