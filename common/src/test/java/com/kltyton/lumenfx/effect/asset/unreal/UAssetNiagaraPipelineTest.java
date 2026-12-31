package com.kltyton.lumenfx.effect.asset.unreal;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end verification of the pure-Java UE4/UE5 {@code .uasset} + {@code .uexp} binary parser,
 * Tagged UProperty decoder, {@link UAssetNiagaraMapper}, {@link EffectJson#read}, and {@link UAssetConverterCli}.
 */
class UAssetNiagaraPipelineTest {

    @Test
    void parsesSplitUassetAndUexpIntoRunnableLumenFxEffectDefinition() {
        SplitPackage split = buildSyntheticNiagaraPackage();

        UAssetPackage pkg = UAssetPackage.parse(split.uasset(), split.uexp());
        assertEquals(-8, pkg.summary().legacyFileVersion());
        assertEquals(522, pkg.summary().fileVersionUE4());
        assertEquals(1009, pkg.summary().fileVersionUE5());
        assertEquals("/Game/FX/NS_Sparks", pkg.summary().folderName());
        assertEquals(4, pkg.exports().size());
        assertEquals("NiagaraEmitter", pkg.resolveClassName(pkg.exports().get(0)));
        assertEquals("NiagaraSpriteRendererProperties", pkg.resolveClassName(pkg.exports().get(1)));

        UAssetNiagaraMapper.MappedEffect mapped = UAssetNiagaraMapper.map(pkg, "ns_sparks");
        assertEquals(1, mapped.mappedEmitterCount());
        assertTrue(mapped.warnings().isEmpty(), "Unexpected warnings: " + mapped.warnings());

        // Feed mapped JSON straight into LumenFX's real EffectJson parser
        EffectDefinition def = EffectJson.read(mapped.effectJson());
        assertEquals(1, def.emitters().size());
        EmitterDefinition em = def.emitters().get(0);
        assertEquals("SparksEmitter", em.name());
        assertEquals(EmitterDefinition.Renderer.SPRITE, em.renderer());
        assertTrue(em.localSpace());
        assertEquals(4, em.atlasColumns());
        assertEquals(2, em.atlasRows());
        assertEquals(-9.8, em.acceleration().y, 1.0e-3);
        assertEquals(3, em.sortOrder());

        MaterialDefinition mat = def.materials().get(em.material());
        assertNotNull(mat);
        assertEquals(MaterialDefinition.Blend.ADDITIVE, mat.blend());
    }

    @Test
    void editorUE4ImportsRetainPackageNamesAndNativeVariableBindings() {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraSpriteRendererProperties", Layout.EDITOR_UE4);
        UAssetPackage pkg = UAssetPackage.parse(buildPayload(w -> {
            w.writeBytes(split.uasset());
            w.writeBytes(split.uexp());
        }));
        assertEquals(-7, pkg.summary().legacyFileVersion());
        assertEquals(0, pkg.summary().fileVersionUE5());
        assertEquals(36 * pkg.imports().size(), pkg.summary().exportOffset() - pkg.summary().importOffset());
        assertEquals("NiagaraSpriteRendererProperties", pkg.resolveClassName(pkg.exports().get(1)));
        var props = UAssetPropertyReader.readExportProperties(pkg, pkg.exports().get(1));
        assertEquals("Particles.LightColor", props.getAsJsonObject("ParamMapVariable").get("Name").getAsString());
        assertEquals(3, props.get("SortOrderHint").getAsInt());
        var mapped = UAssetNiagaraMapper.map(pkg, "sparks");
        var def = EffectJson.read(mapped.effectJson());
        assertEquals(List.of("SparksEmitter", "SparksEmitter_Secondary"),
                def.emitters().stream().map(EmitterDefinition::name).toList());
        assertTrue(mapped.warnings().stream().anyMatch(w -> w.contains("M_External")));
        var sources = mapped.effectJson().getAsJsonObject("unreal_uasset_metadata").getAsJsonObject("renderer_sources");
        assertEquals("M_External", sources.getAsJsonObject("SparksEmitter_Secondary")
                .getAsJsonObject("material").get("path").getAsString());
    }

    @Test
    void cookedUE5ImportsCanOmitEditorPackageNames() {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraSpriteRendererProperties", Layout.COOKED_UE5);
        UAssetPackage pkg = UAssetPackage.parse(split.uasset(), split.uexp());
        assertEquals(32 * pkg.imports().size(), pkg.summary().exportOffset() - pkg.summary().importOffset());
        assertEquals(1, EffectJson.read(UAssetNiagaraMapper.map(pkg, "sparks").effectJson()).emitters().size());
    }

    @Test
    void savedHashPrecedesCustomVersionsAndExternalMeshMustBeResolved() {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraMeshRendererProperties", Layout.SAVED_HASH_UE5);
        UAssetPackage pkg = UAssetPackage.parse(split.uasset(), split.uexp());
        assertEquals(1017, pkg.summary().fileVersionUE5());
        assertEquals(split.uasset().length, pkg.summary().totalHeaderSize());
        assertEquals(4, pkg.exports().size());
        var skipped = UAssetNiagaraMapper.map(pkg, "sparks");
        assertEquals(0, skipped.mappedEmitterCount());
        assertTrue(skipped.warnings().stream().anyMatch(w -> w.contains("SM_Mesh")));
        var resolved = UAssetNiagaraMapper.map(pkg, "sparks", Map.of("SM_Mesh", "test:mesh"));
        assertEquals(1, resolved.mappedEmitterCount());
        assertEquals("test:mesh", resolved.effectJson().getAsJsonArray("emitters").get(0).getAsJsonObject()
                .getAsJsonObject("mesh").getAsJsonArray("entries").get(0).getAsJsonObject().get("asset").getAsString());
    }

    @Test
    void ue59PackedAndZeroOffsetHeadersRespectTheEngineCeiling() {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraMeshRendererProperties", Layout.SAVED_HASH_UE5);
        ByteBuffer header = ByteBuffer.wrap(split.uasset()).order(ByteOrder.LITTLE_ENDIAN);
        for (int legacy : List.of(-9, 0x800012f7, 0xf7)) {
            header.putInt(4, legacy).putInt(16, 1018);
            var pkg = UAssetPackage.parse(split.uasset(), split.uexp());
            assertEquals(-9, pkg.summary().legacyFileVersion());
            assertEquals(1018, pkg.summary().fileVersionUE5());
            assertEquals("NiagaraMeshRendererProperties", pkg.resolveClassName(pkg.exports().get(1)));
        }
        header.putInt(16, 1019);
        assertThrows(IllegalArgumentException.class, () -> UAssetPackage.parse(split.uasset(), split.uexp()));
    }

    @Test
    void cliAcceptsBakedExternalMaterialWithoutAMeshMap(@TempDir Path dir) throws IOException {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraSpriteRendererProperties", Layout.EDITOR_UE4);
        var asset = Files.write(dir.resolve("Sparks.uasset"), split.uasset());
        Files.write(dir.resolve("Sparks.uexp"), split.uexp());
        var materials = Files.writeString(dir.resolve("materials.json"), """
                {"M_External":{"fragment_shader":"lumenfx:core/effect","blend":"alpha",
                  "textures":{"Sampler0":"demo:textures/fire.png"}}}
                """);
        Path output = dir.resolve("sparks.json");
        UAssetConverterCli.main(new String[]{asset.toString(), output.toString(), "-", materials.toString()});
        var json = com.google.gson.JsonParser.parseString(Files.readString(output)).getAsJsonObject();
        assertEquals(2, EffectJson.read(json).emitters().size());
        assertEquals("demo:textures/fire.png", json.getAsJsonObject("materials").getAsJsonObject("ue_mat_1")
                .getAsJsonObject("textures").get("Sampler0").getAsString());
        assertTrue(json.getAsJsonObject("unreal_uasset_metadata").getAsJsonArray("warnings").isEmpty());
    }

    @Test
    void mixedSpriteAndLightRetainsTheLightSourceAndProducesAPlayableDefinition() {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraSpriteRendererProperties", Layout.EDITOR_UE4_WITH_LIGHT);
        var mapped = UAssetNiagaraMapper.map(UAssetPackage.parse(split.uasset(), split.uexp()), "fire");
        var def = EffectJson.read(mapped.effectJson());
        assertEquals(1, def.emitters().size());
        assertEquals(EmitterDefinition.Renderer.SPRITE, def.emitters().get(0).renderer());
        var record = mapped.effectJson().getAsJsonObject("unreal_uasset_metadata")
                .getAsJsonArray("compiler_renderers").get(0).getAsJsonObject();
        assertEquals("SparksEmitter.Secondary", record.get("renderer").getAsString());
        assertEquals("NiagaraLightRendererProperties", record.get("class").getAsString());
        assertTrue(record.getAsJsonObject("properties").has("RadiusScale"));
    }

    @Test
    void vmOnlyRendererKeepsItsBindingsAndCannotOverwriteAnEffect(@TempDir Path dir) throws IOException {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraLightRendererProperties");
        var mapped = UAssetNiagaraMapper.map(UAssetPackage.parse(split.uasset(), split.uexp()), "lights");
        assertEquals(0, mapped.mappedEmitterCount());
        assertTrue(mapped.warnings().stream().anyMatch(w -> w.contains("offline Niagara compiler")));
        var record = mapped.effectJson().getAsJsonObject("unreal_uasset_metadata")
                .getAsJsonArray("compiler_renderers").get(0).getAsJsonObject();
        assertEquals("NiagaraLightRendererProperties", record.get("class").getAsString());
        assertEquals(3, record.getAsJsonObject("properties").get("SortOrderHint").getAsInt());
        var input = Files.write(dir.resolve("Lights.uasset"), split.uasset());
        Files.write(dir.resolve("Lights.uexp"), split.uexp());
        var output = Files.writeString(dir.resolve("lights.json"), "existing");
        assertThrows(IOException.class, () -> UAssetConverterCli.convertFile(input, output));
        assertEquals("existing", Files.readString(output));
    }

    @Test
    void rendererlessAssetDoesNotReplaceAnExistingEffect(@TempDir Path dir) throws IOException {
        SplitPackage split = buildSyntheticNiagaraPackage("NiagaraDataInterfaceVectorCurve");
        Path input = Files.write(dir.resolve("Curve.uasset"), split.uasset());
        Files.write(dir.resolve("Curve.uexp"), split.uexp());
        Path output = Files.writeString(dir.resolve("effect.json"), "existing");
        IOException failure = assertThrows(IOException.class, () -> UAssetConverterCli.convertFile(input, output));
        assertTrue(failure.getMessage().contains("no decoded renderer"));
        assertEquals("existing", Files.readString(output));
    }

    @Test
    void rejectsInvalidMagicAndTruncatedHeader() {
        assertThrows(IllegalArgumentException.class, () -> UAssetPackage.parse(new byte[16]));
        byte[] badMagic = new byte[64];
        assertThrows(IllegalArgumentException.class, () -> UAssetPackage.parse(badMagic));
    }

    @Test
    void cliConverterAutoPairsUexpAndWritesValidLumenFxJson(@TempDir Path tempDir) throws IOException {
        SplitPackage split = buildSyntheticNiagaraPackage();
        Path uasset = tempDir.resolve("NS_Sparks.uasset");
        Path uexp = tempDir.resolve("NS_Sparks.uexp");
        Path outJson = tempDir.resolve("out/ns_sparks.json");
        Files.write(uasset, split.uasset());
        Files.write(uexp, split.uexp());

        UAssetConverterCli.ConversionResult res = UAssetConverterCli.convertFile(uasset, outJson);
        assertEquals(1, res.emitterCount());
        assertTrue(Files.isRegularFile(outJson));
        String content = Files.readString(outJson, StandardCharsets.UTF_8);
        assertTrue(content.contains("\"format_version\": 1"));
        assertTrue(content.contains("\"SparksEmitter\""));
        assertTrue(content.contains("\"additive\""));
    }

    record SplitPackage(byte[] uasset, byte[] uexp) { }

    /**
     * Synthesizes a valid UE5.3 (LegacyFileVersion=-8, UE4=522, UE5=1009) split {@code .uasset} + {@code .uexp}
     * containing:
     * Export 1: NiagaraEmitter ("SparksEmitter": bLocalSpace=true, SpawnRate=48.0, GravityZ=-980.0)
     * Export 2: NiagaraSpriteRendererProperties (outer=1, Material->Export 3, SubImageSize=(4,2), SortOrderHint=3)
     * Export 3: MaterialInstanceConstant (BlendMode="BLEND_Additive")
     * Export 4: NiagaraDataInterfaceCurve (outer=1, Curve.Keys=[t=0->v=0.5, t=1->v=1.5])
     */
    static SplitPackage buildSyntheticNiagaraPackage() {
        return buildSyntheticNiagaraPackage("NiagaraSpriteRendererProperties");
    }

    private static SplitPackage buildSyntheticNiagaraPackage(String rendererClass) {
        return buildSyntheticNiagaraPackage(rendererClass, Layout.FULL_UE5);
    }

    private enum Layout { EDITOR_UE4, EDITOR_UE4_WITH_LIGHT, COOKED_UE5, FULL_UE5, SAVED_HASH_UE5 }

    private static SplitPackage buildSyntheticNiagaraPackage(String rendererClass, Layout layout) {
        boolean light = layout == Layout.EDITOR_UE4_WITH_LIGHT;
        boolean ue4 = layout == Layout.EDITOR_UE4 || light;
        boolean savedHash = layout == Layout.SAVED_HASH_UE5;
        boolean editor = ue4 || savedHash;
        List<String> names = new ArrayList<>();
        // Register all FNames used across imports, exports, and tagged properties
        int nNone = addName(names, "None");
        int nCore = addName(names, "/Script/CoreUObject");
        int nNiagara = addName(names, "/Script/Niagara");
        int nEngine = addName(names, "/Script/Engine");
        int nClass = addName(names, "Class");
        int nNiagaraEmitter = addName(names, "NiagaraEmitter");
        int nSpriteRenderer = addName(names, rendererClass);
        int nMatInst = addName(names, "MaterialInstanceConstant");
        int nCurveDi = addName(names, light ? "NiagaraLightRendererProperties" : "NiagaraDataInterfaceCurve");
        int nSparksEmitter = addName(names, "SparksEmitter");
        int nSparksRenderer = addName(names, "SparksRenderer");
        int nSparksMat = addName(names, "M_Sparks_Additive");
        int nSizeCurve = addName(names, "SizeCurve");
        int nBoolProp = addName(names, "BoolProperty");
        int nFloatProp = addName(names, "FloatProperty");
        int nIntProp = addName(names, "IntProperty");
        int nObjProp = addName(names, "ObjectProperty");
        int nStrProp = addName(names, "StrProperty");
        int nStructProp = addName(names, "StructProperty");
        int nArrayProp = addName(names, "ArrayProperty");
        int nLocalSpace = addName(names, "bLocalSpace");
        int nSpawnRate = addName(names, "SpawnRate");
        int nGravityZ = addName(names, "GravityZ");
        int nMaterial = addName(names, "Material");
        int nSubImageSize = addName(names, "SubImageSize");
        int nVector2D = addName(names, "Vector2D");
        int nSortOrderHint = addName(names, "SortOrderHint");
        int nBlendMode = addName(names, "BlendMode");
        int nCurve = addName(names, "Curve");
        int nRichCurve = addName(names, "RichCurve");
        int nKeys = addName(names, "Keys");
        int nRichCurveKey = addName(names, "RichCurveKey");
        int nExternal = addName(names, savedHash ? "SM_Mesh" : "M_External");
        int nSecondary = addName(names, "Secondary");

        // Build export payloads (placed inside .uexp)
        byte[] emitterPayload = buildPayload(w -> {
            writeBoolProp(w, nLocalSpace, nBoolProp, true);
            writeFloatProp(w, nSpawnRate, nFloatProp, 48.0f);
            writeFloatProp(w, nGravityZ, nFloatProp, -980.0f);
            writeFName(w, nNone);
        });
        byte[] rendererPayload = buildPayload(w -> {
            writeObjProp(w, nMaterial, nObjProp, 3); // Export 3 = M_Sparks_Additive
            if (ue4) {
                writeFName(w, addName(names, "ParamMapVariable"));
                writeFName(w, nStructProp);
                w.writeInt32(16);
                w.writeInt32(0);
                writeFName(w, addName(names, "NiagaraVariableBase"));
                w.writeZeros(17);
                writeFName(w, addName(names, "Particles.LightColor"));
                writeFName(w, nNone);
            }
            writeVec2dStructProp(w, nSubImageSize, nStructProp, nVector2D, 4.0, 2.0);
            writeIntProp(w, nSortOrderHint, nIntProp, 3);
            writeFName(w, nNone);
        });
        byte[] matPayload = buildPayload(w -> {
            writeStrProp(w, nBlendMode, nStrProp, "BLEND_Additive");
            writeFName(w, nNone);
        });
        byte[] curvePayload = buildPayload(w -> {
            byte[] keysInner = buildPayload(kw -> {
                kw.writeInt32(2); // 2 RichCurveKeys
                // Legacy StructProperty inner header
                writeFName(kw, nKeys);
                writeFName(kw, nStructProp);
                kw.writeInt32(2 * 27); // 2 * sizeof(FRichCurveKey) = 54
                kw.writeInt32(0); // arrayIndex
                writeFName(kw, nRichCurveKey);
                kw.writeZeros(16); // StructGuid
                kw.writeByte(0); // hasGuid = false
                writeRichCurveKey(kw, 0, 0.0f, 0.5f);
                writeRichCurveKey(kw, 0, 1.0f, 1.5f);
            });
            byte[] richCurveBody = buildPayload(rw -> {
                writeFName(rw, nKeys);
                writeFName(rw, nArrayProp);
                rw.writeInt32(keysInner.length);
                rw.writeInt32(0);
                writeFName(rw, nStructProp);
                rw.writeByte(0);
                rw.writeBytes(keysInner);
                writeFName(rw, nNone);
            });
            writeFName(w, nCurve);
            writeFName(w, nStructProp);
            w.writeInt32(richCurveBody.length);
            w.writeInt32(0);
            writeFName(w, nRichCurve);
            w.writeZeros(16);
            w.writeByte(0);
            w.writeBytes(richCurveBody);
            writeFName(w, nNone);
        });

        byte[][] payloads = {emitterPayload, rendererPayload, matPayload, curvePayload};
        if (ue4) {
            payloads[3] = buildPayload(w -> {
                if (light) writeFloatProp(w, addName(names, "RadiusScale"), nFloatProp, 1.25f);
                else writeObjProp(w, nMaterial, nObjProp, -5);
                writeFName(w, nNone);
            });
        } else if (savedHash) {
            byte[] empty = buildPayload(w -> { w.writeByte(0); writeFName(w, nNone); });
            payloads[0] = payloads[2] = payloads[3] = empty;
            payloads[1] = buildPayload(w -> {
                w.writeByte(0); // object serialization control
                writeFName(w, addName(names, "Meshes"));
                writeFName(w, nArrayProp); w.writeInt32(1);
                writeFName(w, nStructProp); w.writeInt32(1);
                writeFName(w, addName(names, "NiagaraMeshRendererMeshProperties")); w.writeInt32(0);
                w.writeInt32(4 + 8 + 12 + 5 + 4 + 8); w.writeByte(0);
                w.writeInt32(1);
                writeFName(w, addName(names, "Mesh"));
                writeFName(w, nObjProp); w.writeInt32(0);
                w.writeInt32(4); w.writeByte(0); w.writeInt32(-5);
                writeFName(w, nNone);
                writeFName(w, nNone);
            });
        }

        // Four classes followed by one external resource.
        int[][] importDefs = {
                {nCore, nClass, 0, nNiagaraEmitter},
                {nCore, nClass, 0, nSpriteRenderer},
                {nCore, nClass, 0, nMatInst},
                {nCore, nClass, 0, nCurveDi},
                {nEngine, savedHash ? addName(names, "StaticMesh") : nMatInst, 0, nExternal}
        };

        // Serialize NameMap
        byte[] nameMapBytes = buildPayload(w -> {
            for (String s : names) {
                w.writeFString(s);
                w.writeInt32(0); // hashes
            }
        });
        // PackageName and ImportOptional are independent, versioned fields.
        byte[] importMapBytes = buildPayload(w -> {
            for (int[] imp : importDefs) {
                writeFName(w, imp[0]);
                writeFName(w, imp[1]);
                w.writeInt32(imp[2]);
                writeFName(w, imp[3]);
                if (layout != Layout.COOKED_UE5) writeFName(w, nNone);
                if (!ue4) w.writeInt32(0); // bImportOptional
            }
        });

        // Header size calculation (we patch exact offsets after assembling)
        int headerPrefixSize = computeHeaderSize("/Game/FX/NS_Sparks")
                + (ue4 ? -12 : 0) + (editor ? 4 : 0) + (savedHash ? 20 : 0);
        int nameOffset = headerPrefixSize;
        int importOffset = nameOffset + nameMapBytes.length;
        int exportOffset = importOffset + importMapBytes.length;

        int exportEntrySize = ue4 ? 104 : savedHash ? 112 : 96;
        int totalHeaderSize = exportOffset + payloads.length * exportEntrySize;

        // Build ExportMap with SerialOffsets starting at totalHeaderSize (i.e. inside .uexp!)
        long runningOffset = totalHeaderSize;
        int[] exportClasses = {-1, -2, -3, ue4 && !light ? -2 : -4};
        int[] exportOuters = {0, 1, 0, 1};
        int[] exportNames = {nSparksEmitter, nSparksRenderer, nSparksMat, ue4 ? nSecondary : nSizeCurve};

        ByteWriter exportWriter = new ByteWriter();
        for (int i = 0; i < payloads.length; i++) {
            exportWriter.writeInt32(exportClasses[i]);
            exportWriter.writeInt32(0); // SuperIndex
            exportWriter.writeInt32(0); // TemplateIndex
            exportWriter.writeInt32(exportOuters[i]);
            writeFName(exportWriter, exportNames[i]);
            exportWriter.writeInt32(0); // ObjectFlags
            exportWriter.writeInt64(payloads[i].length);
            exportWriter.writeInt64(runningOffset);
            exportWriter.writeInt32(0); // bForcedExport
            exportWriter.writeInt32(0); // bNotForClient
            exportWriter.writeInt32(0); // bNotForServer
            if (ue4) exportWriter.writeZeros(16); // PackageGuid
            else exportWriter.writeInt32(0); // bIsInheritedInstance
            exportWriter.writeInt32(0); // PackageFlags
            exportWriter.writeInt32(0); // bNotAlwaysLoadedForEditorGame
            exportWriter.writeInt32(1); // bIsAsset
            if (!ue4) exportWriter.writeInt32(0); // bGeneratePublicHash
            exportWriter.writeZeros(20); // Preload dependency indices
            if (savedHash) exportWriter.writeZeros(16); // script serialization offsets
            runningOffset += payloads[i].length;
        }
        byte[] exportMapBytes = exportWriter.toByteArray();
        assertEquals(payloads.length * exportEntrySize, exportMapBytes.length);

        ByteWriter uassetWriter = new ByteWriter();
        uassetWriter.writeInt32(UAssetPackage.PACKAGE_FILE_TAG);
        uassetWriter.writeInt32(ue4 ? -7 : savedHash ? -9 : -8);
        uassetWriter.writeInt32(864); // LegacyUE3Version
        uassetWriter.writeInt32(522); // FileVersionUE4
        if (!ue4) uassetWriter.writeInt32(savedHash ? 1017 : 1009);
        uassetWriter.writeInt32(0); // FileVersionLicenseeUE
        if (savedHash) {
            uassetWriter.writeZeros(20);
            uassetWriter.writeInt32(totalHeaderSize);
        }
        uassetWriter.writeInt32(0); // CustomVersionCount
        if (!savedHash) uassetWriter.writeInt32(totalHeaderSize);
        uassetWriter.writeFString("/Game/FX/NS_Sparks");
        uassetWriter.writeInt32(editor ? 0 : UAssetPackage.PKG_FILTER_EDITOR_ONLY);
        uassetWriter.writeInt32(names.size());
        uassetWriter.writeInt32(nameOffset);
        if (!ue4) uassetWriter.writeZeros(8); // SoftObjectPathsCount + Offset
        if (editor) uassetWriter.writeInt32(0); // empty LocalizationId
        uassetWriter.writeInt32(0); // GatherableTextDataCount
        uassetWriter.writeInt32(0); // GatherableTextDataOffset
        uassetWriter.writeInt32(payloads.length);
        uassetWriter.writeInt32(exportOffset);
        uassetWriter.writeInt32(importDefs.length);
        uassetWriter.writeInt32(importOffset);
        assertEquals(headerPrefixSize, uassetWriter.size());

        uassetWriter.writeBytes(nameMapBytes);
        uassetWriter.writeBytes(importMapBytes);
        uassetWriter.writeBytes(exportMapBytes);

        ByteWriter uexpWriter = new ByteWriter();
        for (byte[] p : payloads) {
            uexpWriter.writeBytes(p);
        }
        uexpWriter.writeInt32(UAssetPackage.PACKAGE_FILE_TAG); // Trailing .uexp footer tag

        return new SplitPackage(uassetWriter.toByteArray(), uexpWriter.toByteArray());
    }

    private static int computeHeaderSize(String folderName) {
        return 4 * 8 + (4 + folderName.getBytes(StandardCharsets.UTF_8).length + 1) + 4 * 11;
    }

    private static int addName(List<String> names, String s) {
        int idx = names.size();
        names.add(s);
        return idx;
    }

    private static void writeFName(ByteWriter w, int idx) {
        w.writeInt32(idx);
        w.writeInt32(0);
    }

    private static void writeBoolProp(ByteWriter w, int nameIdx, int typeIdx, boolean val) {
        writeFName(w, nameIdx);
        writeFName(w, typeIdx);
        w.writeInt32(0); // size
        w.writeInt32(0); // arrayIndex
        w.writeByte(val ? 1 : 0);
        w.writeByte(0); // hasGuid
    }

    private static void writeFloatProp(ByteWriter w, int nameIdx, int typeIdx, float val) {
        writeFName(w, nameIdx);
        writeFName(w, typeIdx);
        w.writeInt32(4);
        w.writeInt32(0);
        w.writeByte(0); // hasGuid
        w.writeFloat(val);
    }

    private static void writeIntProp(ByteWriter w, int nameIdx, int typeIdx, int val) {
        writeFName(w, nameIdx);
        writeFName(w, typeIdx);
        w.writeInt32(4);
        w.writeInt32(0);
        w.writeByte(0);
        w.writeInt32(val);
    }

    private static void writeObjProp(ByteWriter w, int nameIdx, int typeIdx, int pkgIdx) {
        writeFName(w, nameIdx);
        writeFName(w, typeIdx);
        w.writeInt32(4);
        w.writeInt32(0);
        w.writeByte(0);
        w.writeInt32(pkgIdx);
    }

    private static void writeStrProp(ByteWriter w, int nameIdx, int typeIdx, String s) {
        byte[] body = buildPayload(sw -> sw.writeFString(s));
        writeFName(w, nameIdx);
        writeFName(w, typeIdx);
        w.writeInt32(body.length);
        w.writeInt32(0);
        w.writeByte(0);
        w.writeBytes(body);
    }

    private static void writeVec2dStructProp(ByteWriter w, int nameIdx, int typeIdx, int structIdx, double x, double y) {
        writeFName(w, nameIdx);
        writeFName(w, typeIdx);
        w.writeInt32(16);
        w.writeInt32(0);
        writeFName(w, structIdx);
        w.writeZeros(16); // StructGuid
        w.writeByte(0); // hasGuid
        w.writeDouble(x);
        w.writeDouble(y);
    }

    private static void writeRichCurveKey(ByteWriter w, int interp, float time, float value) {
        w.writeByte(interp);
        w.writeByte(0); // tangentMode
        w.writeByte(0); // tangentWeightMode
        w.writeFloat(time);
        w.writeFloat(value);
        w.writeFloat(0.0f);
        w.writeFloat(0.0f);
        w.writeFloat(0.0f);
        w.writeFloat(0.0f);
    }

    @FunctionalInterface
    private interface WriterBlock { void accept(ByteWriter w); }

    private static byte[] buildPayload(WriterBlock block) {
        ByteWriter w = new ByteWriter();
        block.accept(w);
        return w.toByteArray();
    }

    private static final class ByteWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        int size() { return out.size(); }
        byte[] toByteArray() { return out.toByteArray(); }
        void writeByte(int b) { out.write(b & 0xFF); }
        void writeBytes(byte[] bytes) { out.writeBytes(bytes); }
        void writeZeros(int count) { for (int i = 0; i < count; i++) out.write(0); }

        void writeInt32(int v) {
            ByteBuffer b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v);
            out.writeBytes(b.array());
        }

        void writeInt64(long v) {
            ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v);
            out.writeBytes(b.array());
        }

        void writeFloat(float v) {
            ByteBuffer b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v);
            out.writeBytes(b.array());
        }

        void writeDouble(double v) {
            ByteBuffer b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(v);
            out.writeBytes(b.array());
        }

        void writeFString(String s) {
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            writeInt32(utf8.length + 1);
            out.writeBytes(utf8);
            out.write(0);
        }
    }
}
