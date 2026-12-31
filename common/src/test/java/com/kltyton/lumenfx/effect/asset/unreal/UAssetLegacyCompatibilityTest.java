package com.kltyton.lumenfx.effect.asset.unreal;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetNiagaraMapper.DecodedExport;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UAssetLegacyCompatibilityTest {
    @Test
    void legacyEditorAndCookedTablesKeepTheSecondObjectAndNestedTagsAligned() {
        for (int version = 214; version <= 522; version++) {
            for (boolean cooked : List.of(false, true)) {
                int legacy = -1 - version % 7;
                var pkg = UAssetPackage.parse(new Fixture(version, legacy, cooked).bytes());
                String label = version + " cooked=" + cooked;
                assertEquals(version, pkg.summary().fileVersionUE4(), label);
                assertEquals(legacy, pkg.summary().legacyFileVersion(), label);
                assertEquals(legacy == -1 ? -1 : 8, pkg.customVersion(new UUID(0, 19)), label);
                assertEquals("Material", pkg.resolveClassName(pkg.exports().get(1)), label);
                assertEquals("Fixture.Second", pkg.resolveObjectPath(2), label);
                JsonObject props = UAssetPropertyReader.readExportProperties(pkg, pkg.exports().get(1));
                assertEquals(42, props.getAsJsonObject("Position").get("Z").getAsDouble(), label);
                assertEquals(0.75, props.getAsJsonArray("ScalarParameterValues").get(0)
                        .getAsJsonObject().get("ParameterValue").getAsDouble(), label);
            }
        }
    }

    @Test
    void ue5ImportAndExportLayoutsAcrossTheSupportedObjectVersions() {
        for (int ue5 = 1000; ue5 <= 1018; ue5++) {
            for (boolean cooked : List.of(false, true)) {
                var pkg = UAssetPackage.parse(new Fixture(522, ue5 >= 1018 ? -9 : -8, cooked, ue5).bytes());
                assertEquals(ue5, pkg.summary().fileVersionUE5());
                assertEquals("Material", pkg.resolveClassName(pkg.exports().get(1)));
                assertEquals("Fixture.Second", pkg.resolveObjectPath(2));
                assertEquals(pkg.summary().totalHeaderSize(), pkg.exports().get(1).serialOffset());
            }
        }
    }

    @Test
    void rejectsUnsupportedAndMissingVersionsInsteadOfGuessingALayout() {
        byte[] bytes = new Fixture(522, -7, false).bytes();
        for (int version : List.of(0, 213, 523)) {
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(12, version);
            assertThrows(IllegalArgumentException.class, () -> UAssetPackage.parse(bytes));
        }
    }

    @Test
    void legacyMeshSlotUsesTheSameResourceContractAsMeshArrays() {
        var renderer = JsonParser.parseString("""
                {"Mesh":{"index":-3,"path":"/Game/FX/SM_Leaf.SM_Leaf"}}
                """).getAsJsonObject();
        var warnings = new ArrayList<String>();
        assertNull(UAssetNiagaraMapper.meshBindings(renderer, "leaves", Map.of(), warnings));
        assertTrue(warnings.get(0).contains("/Game/FX/SM_Leaf.SM_Leaf"));
        var mesh = UAssetNiagaraMapper.meshBindings(renderer, "leaves",
                Map.of("/Game/FX/SM_Leaf.SM_Leaf", "demo:leaf"), warnings);
        assertNotNull(mesh);
        assertEquals("demo:leaf", mesh.getAsJsonArray("entries").get(0).getAsJsonObject().get("asset").getAsString());
    }

    @Test
    void cascadeFollowsLodReferencesAndMapsDistributionsInAuthoredOrder() {
        Map<Integer, DecodedExport> exports = new LinkedHashMap<>();
        put(exports, 1, "ParticleSystem", """
                {"Emitters":[{"index":2},{"index":9}]}
                """);
        put(exports, 2, "ParticleSpriteEmitter", """
                {"EmitterName":"Sparks","LODLevels":[{"index":3},{"index":10}]}
                """);
        put(exports, 3, "ParticleLODLevel", """
                {"RequiredModule":{"index":4},"SpawnModule":{"index":5},"Modules":[{"index":6},{"index":7}]}
                """);
        put(exports, 4, "ParticleModuleRequired", """
                {"Material":{"index":-1,"path":"/Game/FX/M_Fire.M_Fire"},"EmitterDuration":2.0,"EmitterLoops":2}
                """);
        put(exports, 5, "ParticleModuleSpawn", """
                {"Rate":{"Distribution":{"index":8}},"BurstList":[{"Time":0.25,"Count":5}]}
                """);
        put(exports, 6, "ParticleModuleAccelerationConstant", """
                {"Acceleration":{"X":5,"Y":80,"Z":-980}}
                """);
        put(exports, 7, "ParticleModuleLifetime", """
                {"Lifetime":{"Table":{"Values":[1.5,2.5],"EntryStride":2,"SubEntryStride":1}}}
                """);
        put(exports, 8, "DistributionFloatConstant", """
                {"Constant":45.0}
                """);
        put(exports, 9, "ParticleSpriteEmitter", """
                {"LODLevels":[{"index":10}]}
                """);
        put(exports, 10, "ParticleLODLevel", """
                {"bEnabled":false}
                """);
        JsonObject baked = JsonParser.parseString("""
                {"fragment_shader":"lumenfx:core/effect","blend":"additive","textures":{"Sampler0":"fx:textures/fire.png"}}
                """).getAsJsonObject();
        var warnings = new ArrayList<String>();
        var mapper = new UAssetCascadeMapper(exports, Map.of(), Map.of("/Game/FX/M_Fire.M_Fire", baked), warnings);
        JsonObject materials = new JsonObject();
        JsonArray emitters = new JsonArray();
        mapper.append(materials, emitters, new JsonObject(), new HashSet<>(), Map.of());
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertEquals(1, emitters.size());
        JsonObject emitter = emitters.get(0).getAsJsonObject();
        assertEquals(45, emitter.get("rate").getAsDouble());
        assertEquals(4, emitter.get("duration").getAsDouble());
        assertEquals(1.5, emitter.getAsJsonObject("lifetime").get("min").getAsDouble());
        assertEquals(2.5, emitter.getAsJsonObject("lifetime").get("max").getAsDouble());
        var burst = emitter.getAsJsonArray("bursts").get(0).getAsJsonObject();
        assertEquals(0.5, burst.get("time").getAsDouble());
        assertEquals(2, burst.get("cycles").getAsInt());
        assertEquals(baked, materials.get("cascade_mat_0"));
        assertNotSame(baked, materials.get("cascade_mat_0"));
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 1);
        root.addProperty("name", "fixture");
        root.add("materials", materials);
        root.add("emitters", emitters);
        var def = EffectJson.read(root).emitters().get(0);
        assertEquals("Sparks", def.name());
        assertEquals(-9.8, def.acceleration().y, 1e-5);
        assertEquals(0.8, def.acceleration().z, 1e-5);
    }

    private static void put(Map<Integer, DecodedExport> exports, int index, String cls, String json) {
        var entry = new UAssetPackage.ExportEntry(index - 1, 0, 0, 0, 0, cls, 0, 0, 0);
        exports.put(index, new DecodedExport(entry, cls, JsonParser.parseString(json).getAsJsonObject()));
    }

    /** Two rows per object table expose stride errors even when the first row still resolves. */
    private static final class Fixture {
        private static final List<String> NAMES = List.of("None", "Class", "Material", "Fixture", "Second",
                "Position", "Vector", "StructProperty", "ArrayProperty", "ScalarParameterValues",
                "ScalarParameterValue", "ParameterValue", "FloatProperty");
        private final ByteBuffer out = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        private final int version;
        private final int legacy;
        private final int ue5;
        private final boolean cooked;

        Fixture(int version, int legacy, boolean cooked) {
            this(version, legacy, cooked, 0);
        }

        Fixture(int version, int legacy, boolean cooked, int ue5) {
            this.ue5 = ue5;
            this.version = version;
            this.legacy = legacy;
            this.cooked = cooked;
        }

        byte[] bytes() {
            out.putInt(UAssetPackage.PACKAGE_FILE_TAG).putInt(legacy);
            if (legacy != -4) out.putInt(864);
            out.putInt(version);
            if (legacy <= -8) out.putInt(ue5);
            out.putInt(0);
            int header = -1;
            if (ue5 >= 1016) {
                out.put(new byte[20]);
                header = reserve();
            }
            if (legacy <= -2) {
                out.putInt(1);
                if (legacy != -2) out.put(new byte[12]);
                out.putInt(19).putInt(8);
                if (legacy <= -3 && legacy >= -5) string("Widget");
            }
            if (ue5 < 1016) header = reserve();
            string("None");
            out.putInt(cooked ? UAssetPackage.PKG_FILTER_EDITOR_ONLY : 0).putInt(NAMES.size());
            int names = reserve();
            if (ue5 >= 1008) out.putLong(0);
            if (!cooked && version >= 516) string("Locale");
            if (version >= 459) out.putLong(0);
            out.putInt(2);
            int exports = reserve();
            out.putInt(2);
            int imports = reserve();
            out.putInt(names, out.position());
            for (String name : NAMES) {
                string(name);
                if (version >= 504) out.putInt(37);
            }
            out.putInt(imports, out.position());
            for (String name : List.of("Class", "Material")) {
                name("None");
                name("Class");
                out.putInt(0);
                name(name);
                if (version >= 520 && !cooked) name("None");
                if (ue5 >= 1003) out.putInt(0);
            }
            out.putInt(exports, out.position());
            export("Fixture", 0);
            int serial = export("Second", 1);
            int start = out.position();
            out.putInt(header, start);
            tag("Position", "StructProperty", 12);
            name("Vector");
            if (version >= 441) out.put(new byte[16]);
            guid();
            out.putFloat(3).putFloat(8).putFloat(42);
            int arraySize = tag("ScalarParameterValues", "ArrayProperty", 0);
            if (version >= 282) name("StructProperty");
            guid();
            int arrayStart = out.position();
            out.putInt(1);
            if (version >= 500) {
                tag("ScalarParameterValues", "StructProperty", version >= 503 ? 37 : 36);
                name("ScalarParameterValue");
                out.put(new byte[16]);
                guid();
            }
            tag("ParameterValue", "FloatProperty", 4);
            guid();
            out.putFloat(.75f);
            name("None");
            out.putInt(arraySize, out.position() - arrayStart);
            name("None");
            if (version >= 511) {
                out.putLong(serial, out.position() - start).putLong(serial + 8, start);
            } else {
                out.putInt(serial, out.position() - start).putInt(serial + 4, start);
            }
            return Arrays.copyOf(out.array(), out.position());
        }

        private int export(String object, int outer) {
            out.putInt(-2).putInt(0);
            if (version >= 508) out.putInt(0);
            out.putInt(outer);
            name(object);
            out.putInt(0);
            int serial = out.position();
            out.put(new byte[version >= 511 ? 16 : 8]);
            out.put(new byte[12]);
            if (ue5 < 1005) out.put(new byte[16]);
            if (ue5 >= 1006) out.putInt(0);
            out.putInt(0);
            if (version >= 365) out.putInt(1);
            if (version >= 485) out.putInt(1);
            if (ue5 >= 1003) out.putInt(0);
            if (version >= 507) out.put(new byte[20]);
            if (ue5 >= 1010) out.put(new byte[16]);
            return serial;
        }

        private int tag(String property, String type, int size) {
            name(property);
            name(type);
            int offset = out.position();
            out.putInt(size).putInt(0);
            return offset;
        }

        private void guid() {
            if (version >= 503) out.put((byte) 0);
        }

        private int reserve() {
            out.putInt(0);
            return out.position() - 4;
        }

        private void string(String value) {
            out.putInt(value.length() + 1).put(value.getBytes(StandardCharsets.US_ASCII)).put((byte) 0);
        }

        private void name(String value) {
            out.putInt(NAMES.indexOf(value)).putInt(0);
        }
    }
}
