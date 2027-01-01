package com.kltyton.lumenfx.effect.asset.effekseer;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.effekseer.EffekseerEmitterInfo;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.MaterialBlendOp;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end verification of pure-Java Effekseer {@code .efkefc} / {@code .efk}, {@code .efkmodel},
 * {@code .efkcurve}, and {@code .efkmat} parsing, {@link EffekseerEffectMapper}, {@link EffectJson#read},
 * {@link EffekseerConverterCli}, and {@link EffekseerEmitterInfo}.
 */
class EffekseerPipelineTest {

    @Test
    void parsesFullMultiNodeEfkEfcAndMapsIntoValidLumenFxEffectDefinition() {
        byte[] efkModelV6 = buildSyntheticEfkModel(6);
        StaticMeshAsset loadedModel = EffekseerModelLoader.loadAsset(efkModelV6);
        assertEquals(1, loadedModel.lods().size());

        byte[] efkCurve = buildSyntheticEfkCurve();
        EffekseerCurveLoader.ParsedCurve parsedCurve = EffekseerCurveLoader.parse(efkCurve);
        assertEquals(3, parsedCurve.controlPoints().size());
        EffekseerBinaryReader.Vec3 p0 = parsedCurve.sample(0.0);
        EffekseerBinaryReader.Vec3 pMid = parsedCurve.sample(0.5);
        EffekseerBinaryReader.Vec3 p1 = parsedCurve.sample(1.0);
        assertEquals(0f, p0.x(), 1e-4f);
        assertEquals(2f, p1.x(), 1e-4f);
        assertTrue(pMid.y() > 0.25f, "Expected NURBS midpoint arch above baseline: " + pMid);

        byte[] efkMat = buildSyntheticEfkMat();
        EffekseerMaterialInspector.MaterialInfo matInfo = EffekseerMaterialInspector.inspect(efkMat);
        assertTrue(matInfo.lit());
        assertTrue(matInfo.hasRefraction());
        assertEquals(1, matInfo.customData1Count());
        assertEquals(2, matInfo.customData2Count());
        assertEquals(List.of("ColorTex"), matInfo.textureNames());
        assertEquals(List.of("Intensity"), matInfo.uniformNames());

        byte[] efkefc = buildSyntheticEfkEfcV1710();
        EffekseerPackage pkg = EffekseerPackage.parse(efkefc);
        assertTrue(pkg.fromEfkEfcContainer());
        assertEquals(EffekseerPackage.VERSION_17, pkg.binaryVersion());
        assertEquals(2.0f, pkg.magnification(), 1e-5f);
        assertEquals(1, pkg.colorTextures().size());
        assertEquals("Texture/Spark.png", pkg.colorTextures().get(0));
        assertEquals(1, pkg.models().size());
        assertEquals(5, pkg.root().children().size());

        Identifier sparkTex = Identifier.fromNamespaceAndPath("test", "effeks/slash/texture/spark.png");
        EffekseerEffectMapper.AssetResolver resolver = new EffekseerEffectMapper.AssetResolver() {
            @Override public Identifier resolveTexture(String rel) { return sparkTex; }
            @Override public StaticMeshAsset resolveModel(String rel) { return loadedModel; }
            @Override public EffekseerCurveLoader.ParsedCurve resolveCurve(String rel) { return parsedCurve; }
            @Override public EffekseerMaterialInspector.MaterialInfo resolveMaterial(String rel) { return matInfo; }
        };

        EffekseerEffectMapper.MappedEffect mapped = EffekseerEffectMapper.map(pkg, "slash/combo", resolver);
        assertEquals(5, mapped.mappedEmitterCount());
        assertEquals(2, mapped.inlineMeshes().size(), "Expected procedural Ring mesh + loaded .efkmodel mesh");
        assertTrue(mapped.warnings().isEmpty(), "Unexpected warnings: " + mapped.warnings());

        Map<Identifier, StaticMeshAsset> meshes = mapped.inlineMeshes();
        EffectDefinition def = EffectJson.read(
                mapped.effectJson(),
                id -> null,
                meshes::get,
                id -> null, id -> null, id -> null, id -> null, id -> null, id -> null, id -> null);
        assertEquals(5, def.emitters().size());

        // 0: Sprite (Add, 4x2 flipbook, soft particle, gravity + drag + turbulence)
        EmitterDefinition sprite = def.emitters().get(0);
        assertEquals(EmitterDefinition.Renderer.SPRITE, sprite.renderer());
        assertEquals(4, sprite.atlasColumns());
        assertEquals(2, sprite.atlasRows());
        assertTrue(sprite.acceleration().y < -1.0, "Expected downward gravity acceleration");
        assertTrue(sprite.noise().strength().length() > 0.1, "Expected turbulence noise strength");
        MaterialDefinition spriteMat = def.materials().get(sprite.material());
        assertEquals(MaterialDefinition.Blend.ADDITIVE, spriteMat.blend());
        assertTrue(spriteMat.sceneDepth());
        assertTrue(spriteMat.depthProjection());
        assertTrue(spriteMat.renderSettings().hdr());
        assertEquals(sparkTex, spriteMat.textures().get("Sampler0"));

        // 1: Ribbon (Sub -> additive + reverse_subtract)
        EmitterDefinition ribbon = def.emitters().get(1);
        assertEquals(EmitterDefinition.Renderer.RIBBON, ribbon.renderer());
        MaterialDefinition ribbonMat = def.materials().get(ribbon.material());
        assertEquals(MaterialDefinition.Blend.ADDITIVE, ribbonMat.blend());
        assertEquals(MaterialBlendOp.REVERSE_SUBTRACT, ribbonMat.blendOp());

        // 2: Ring (procedural Crescent mesh, Mul -> modulate)
        EmitterDefinition ring = def.emitters().get(2);
        assertEquals(EmitterDefinition.Renderer.MESH, ring.renderer());
        assertNotNull(ring.meshSettings());
        assertEquals(MaterialDefinition.Blend.MODULATE, def.materials().get(ring.material()).blend());

        // 3: Model (.efkmodel v6, Opacity -> opaque)
        EmitterDefinition model = def.emitters().get(3);
        assertEquals(EmitterDefinition.Renderer.MESH, model.renderer());
        assertNotNull(model.meshSettings());
        assertEquals(MaterialDefinition.Blend.OPAQUE, def.materials().get(model.material()).blend());

        // 4: Track (mapped to ribbon, Blend -> alpha)
        EmitterDefinition track = def.emitters().get(4);
        assertEquals(EmitterDefinition.Renderer.RIBBON, track.renderer());
        assertEquals(MaterialDefinition.Blend.ALPHA, def.materials().get(track.material()).blend());
    }

    @Test
    void modelLoaderParsesLegacyVersion1AndCliConvertsEfkEfc(@TempDir Path tempDir) throws IOException {
        EffekseerModelLoader.ParsedModel v1 = EffekseerModelLoader.parse(buildSyntheticEfkModel(1));
        assertEquals(1, v1.version());
        assertEquals(1, v1.frameCount());
        assertEquals(3, v1.firstFrame().vertexCount());
        assertEquals(3, v1.firstFrame().indexCount());

        Path efkPath = tempDir.resolve("FireSlash.efkefc");
        Path outJson = tempDir.resolve("out/fire_slash.json");
        Files.write(efkPath, buildSyntheticEfkEfcV1710());
        Files.createDirectories(tempDir.resolve("Model"));
        Files.write(tempDir.resolve("Model/Blade.efkmodel"), buildSyntheticEfkModel(6));

        EffekseerConverterCli.ConversionResult res = EffekseerConverterCli.convertFile(efkPath, outJson);
        assertEquals(5, res.emitterCount());
        assertTrue(Files.isRegularFile(outJson));
        String text = Files.readString(outJson, StandardCharsets.UTF_8);
        assertTrue(text.contains("\"format_version\": 1"));
        assertTrue(text.contains("\"effekseer_metadata\""));
        assertTrue(text.contains("\"reverse_subtract\""));
        assertTrue(text.contains("\"modulate\""));
    }

    @Test
    void emitterInfoComputesYxzPoseAndValidatesSlots() {
        EffekseerEmitterInfo info = EffekseerEmitterInfo.create(Identifier.fromNamespaceAndPath("test", "slash"))
                .position(1.0, 2.0, 3.0)
                .rotation(0.25f, 1.5f, -0.5f)
                .scale(1.5f, 2.0f, 1.0f)
                .color(1.0f, 0.8f, 0.4f, 0.9f)
                .dynamicInput(0, 3.5f)
                .trigger(2)
                .seed(42L);
        EffectHandle.Pose pose = info.toPose(info.position());
        assertEquals(new Vec3(1.0, 2.0, 3.0), pose.position());
        assertEquals(1.5f, pose.scaleX(), 1e-5f);
        assertEquals(2.0f, pose.scaleY(), 1e-5f);
        assertEquals(1.0f, pose.scaleZ(), 1e-5f);
        assertTrue(info.hasDynamicInput(0));
        assertEquals(3.5f, info.dynamicInputs()[0], 1e-5f);
        assertTrue(info.hasTrigger(2));
        assertThrows(IndexOutOfBoundsException.class, () -> info.dynamicInput(4, 1f));
        assertThrows(IndexOutOfBoundsException.class, () -> info.trigger(-1));
    }

    /** Synthesizes a valid Effekseer v1.7 (1710) {@code .efkefc} with Sprite, Ribbon, Ring, Model, and Track children. */
    private static byte[] buildSyntheticEfkEfcV1710() {
        byte[] skfe = buildPayload(w -> {
            w.writeAscii("SKFE");
            w.writeInt32(EffekseerPackage.VERSION_17);
            w.writeUtf16List(List.of("Texture/Spark.png")); // color textures
            w.writeUtf16List(List.of()); // normal textures
            w.writeUtf16List(List.of()); // distortion textures
            w.writeUtf16List(List.of()); // sounds
            w.writeUtf16List(List.of("Model/Blade.efkmodel")); // models
            w.writeUtf16List(List.of("Material/Slash.efkmat")); // materials
            w.writeUtf16List(List.of("Curve/Arc.efkcurve")); // curves (v >= 1607)
            w.writeInt32(0); // procedural models count
            w.writeInt32(4); // dynamic inputs
            w.writeFloat(1f); w.writeFloat(0.5f); w.writeFloat(0f); w.writeFloat(0f);
            w.writeInt32(0); // dynamic equations count
            w.writeInt32(5); w.writeInt32(5); // renderingNodesCount, threshold
            w.writeFloat(2.0f); // magnification
            w.writeInt32(12345); // defaultRandomSeed
            w.writeInt32(1); // culling = Sphere
            w.writeFloat(3.0f); w.writeFloat(0f); w.writeFloat(1f); w.writeFloat(0f);
            w.writeFloat(10f); w.writeFloat(20f); w.writeFloat(40f); // LOD distances (v >= 1702)

            // Root node (-1) with 5 visual children
            w.writeInt32(-1);
            w.writeInt32(5);

            // Child 0: Sprite (Add, 4x2 flipbook, soft particle, force fields)
            writeNodeCommonPrefix(w, 2, 10, 60, 2.0f, 1.5f, 2, 0, true, true);
            w.writeInt32(2); // repeated Sprite type
            w.writeInt32(0); // RenderingOrder
            w.writeInt32(0); // Billboard
            w.writeInt32(0); w.writeRgba(255, 200, 100, 255); // SpriteAllColor Fixed
            w.writeInt32(0); // SpriteColor Default
            w.writeInt32(0); // SpritePosition Default (v>=8 writes 4x Vec2)
            w.writeVec2(-0.5f, -0.5f); w.writeVec2(0.5f, -0.5f); w.writeVec2(-0.5f, 0.5f); w.writeVec2(0.5f, 0.5f);
            w.writeInt32(0); // Sound None
            w.writeInt32(0); // 0 children

            // Child 1: Ribbon (Sub blend)
            writeNodeCommonPrefix(w, 3, 20, 45, 1.0f, 0.0f, 3, 0, false, false);
            w.writeInt32(3); // repeated Ribbon type
            w.writeInt32(0); // TextureUVType Stretch
            w.writeInt32(0); // TimeType (v>=1700)
            w.writeInt32(1); // ViewpointDependent
            w.writeInt32(0); w.writeRgba(120, 200, 255, 255); // RibbonAllColor Fixed
            w.writeInt32(0); // RibbonColor Default
            w.writeInt32(1); w.writeFloat(-0.4f); w.writeFloat(0.4f); // RibbonPosition Fixed
            w.writeInt32(4); // SplineDivision
            w.writeInt32(0); // Sound None
            w.writeInt32(0); // 0 children

            // Child 2: Ring (Crescent, Mul blend)
            writeNodeCommonPrefix(w, 4, 1, 30, 1.0f, 0.0f, 4, -1, false, false);
            w.writeInt32(4); // repeated Ring type
            w.writeInt32(0); // RenderingOrder
            w.writeInt32(0); // Billboard
            w.writeInt32(1); // Crescent
            w.writeFloat(10f); w.writeFloat(10f); // StartingFade, EndingFade
            w.writeInt32(0); w.writeFloat(0f); // StartingAngle Fixed
            w.writeInt32(0); w.writeFloat(180f); // EndingAngle Fixed
            w.writeInt32(24); // VertexCount
            w.writeInt32(0); w.writeFloat(180f); // ViewingAngle Fixed
            w.writeInt32(0); w.writeVec2(2.0f, 0.0f); // OuterLocation Fixed
            w.writeInt32(0); w.writeVec2(1.0f, 0.0f); // InnerLocation Fixed
            w.writeInt32(0); w.writeFloat(0.5f); // CenterRatio Fixed
            w.writeInt32(0); w.writeRgba(255, 255, 255, 0); // OuterColor
            w.writeInt32(0); w.writeRgba(255, 180, 50, 255); // CenterColor
            w.writeInt32(0); w.writeRgba(255, 255, 255, 0); // InnerColor
            w.writeInt32(0); // Sound None
            w.writeInt32(0); // 0 children

            // Child 3: Model (File mode, Opacity blend)
            writeNodeCommonPrefix(w, 5, 1, 60, 1.0f, 0.0f, 0, 0, false, false);
            w.writeInt32(5); // repeated Model type
            w.writeInt32(0); // Mode = File
            w.writeFloat(1.0f); // discarded mag
            w.writeInt32(0); // ModelIndex = 0
            w.writeInt32(3); // Billboard = Fixed
            w.writeInt32(1); // Culling = Back
            w.writeInt32(0); w.writeRgba(255, 255, 255, 255); // AllColor
            w.writeInt32(0); // Sound None
            w.writeInt32(0); // 0 children

            // Child 4: Track (Blend mode)
            writeNodeCommonPrefix(w, 6, 8, 40, 1.0f, 0.0f, 1, -1, false, false);
            w.writeInt32(6); // repeated Track type
            w.writeInt32(0); // TextureUVType Stretch
            w.writeInt32(0); w.writeFloat(0.2f); // TrackSizeFor
            w.writeInt32(0); w.writeFloat(0.6f); // TrackSizeMiddle
            w.writeInt32(0); w.writeFloat(0.1f); // TrackSizeBack
            w.writeInt32(2); // SplineDivision
            w.writeInt32(0); w.writeInt32(0); // SmoothingType, TimeType
            for (int c = 0; c < 6; c++) {
                w.writeInt32(0); w.writeRgba(200, 150, 255, 255);
            }
            w.writeInt32(0); // Sound None
            w.writeInt32(0); // 0 children
        });

        return buildPayload(w -> {
            w.writeAscii("EFKE");
            w.writeInt32(1);
            w.writeAscii("INFO");
            w.writeInt32(4);
            w.writeInt32(0);
            w.writeAscii("BIN_");
            w.writeInt32(skfe.length);
            w.writeBytes(skfe);
        });
    }

    private static void writeNodeCommonPrefix(
            ByteWriter w, int nodeType, int maxGen, int lifeFrames,
            float emissive, float softDist, int alphaBlend, int colorTexIdx,
            boolean withForceFields, boolean withFlipbook
    ) {
        w.writeInt32(nodeType);
        w.writeInt32(1); // rendered
        w.writeInt32(0); // priority

        // CommonValues (v17: 80 bytes)
        w.writeInt32(80);
        w.writeInt32(-1); // RefEqMaxGen
        w.writeZeros(24); // 3x RefMinMax
        w.writeInt32(maxGen);
        w.writeInt32(0); w.writeInt32(0); w.writeInt32(0); // Trans/Rot/ScaleBind
        w.writeInt32(1); w.writeInt32(0); w.writeInt32(0); // RemLife/Parent/Children
        w.writeInt32(lifeFrames); w.writeInt32(lifeFrames); // random_int life (max, min)
        w.writeFloat(2.0f); w.writeFloat(2.0f); // GenTime
        w.writeFloat(0.0f); w.writeFloat(0.0f); // GenTimeOffset

        // TriggerParam (v1700..1801)
        w.writeByte(0);
        // LODsParam (v>=1702)
        w.writeInt32(15); w.writeInt32(0);

        // TranslationParam: Fixed (0), size 16 (v>=14: RefEq + Vec3)
        w.writeInt32(0);
        w.writeInt32(16);
        w.writeInt32(-1);
        w.writeVec3(0f, 0.5f, 0f);

        // LocalForceFields (v>=1600: direct type/power/pos/rot/isGlobal, no hasField prefix)
        if (withForceFields) {
            w.writeInt32(3);
            // Field 0: Gravity (6)
            w.writeInt32(6); w.writeFloat(1.0f);
            w.writeVec3(0, 0, 0); w.writeVec3(0, 0, 0); w.writeInt32(0);
            w.writeVec3(0f, -0.005f, 0f);
            w.writeInt32(0); // falloff None
            // Field 1: Drag (5)
            w.writeInt32(5); w.writeFloat(0.02f);
            w.writeVec3(0, 0, 0); w.writeVec3(0, 0, 0); w.writeInt32(0);
            w.writeInt32(0); // falloff None
            // Field 2: Turbulence (4)
            w.writeInt32(4); w.writeFloat(1.0f);
            w.writeVec3(0, 0, 0); w.writeVec3(0, 0, 0); w.writeInt32(0);
            w.writeInt32(0); w.writeInt32(1); w.writeFloat(2.0f); w.writeFloat(0.5f); w.writeInt32(2);
            w.writeInt32(0); // falloff None
        } else {
            w.writeInt32(0);
        }

        // RotationParam: Fixed (0), size 16
        w.writeInt32(0); w.writeInt32(16); w.writeInt32(-1); w.writeVec3(0, 0, 0);
        // ScalingParam: Fixed (0), size 16
        w.writeInt32(0); w.writeInt32(16); w.writeInt32(-1); w.writeVec3(1, 1, 1);

        // GenerationLocation: Point (0)
        w.writeInt32(0); // EffectsRotation
        w.writeInt32(0); // Point
        w.writeVec3(0, 0, 0); w.writeVec3(0, 0, 0);

        // DepthValues (v>=15): 4 + 8 + 8 + 8 + 4 = 32B
        w.writeFloat(0f); w.writeInt32(0); w.writeInt32(0);
        w.writeFloat(0f); w.writeFloat(100f);
        w.writeInt32(0); w.writeInt32(0);
        w.writeFloat(0f);

        // KillParam (v>=1704): None (0)
        w.writeInt32(0); w.writeInt32(0);

        // RendererCommon (v17)
        w.writeInt32(0); // MaterialType = Default
        w.writeFloat(emissive); // EmissiveScaling (v>=1600)
        w.writeInt32(colorTexIdx); // ColorTexIdx
        w.writeInt32(-1); // NormalTexIdx
        w.writeInt32(-1); w.writeInt32(-1); w.writeInt32(-1); w.writeInt32(-1); w.writeInt32(-1); // 5 v16 tex indices
        w.writeInt32(alphaBlend);
        w.writeZeros(8 + 8 + 40); // Filter/Wrap[0..6]
        w.writeInt32(1); // ZTest
        w.writeInt32(alphaBlend == 0 ? 1 : 0); // ZWrite
        w.writeInt32(1); w.writeFloat(6.0f); w.writeZeros(12); // FadeIn 6 frames
        w.writeInt32(1); w.writeFloat(12.0f); w.writeZeros(12); // FadeOut 12 frames
        // UV[0]
        if (withFlipbook) {
            w.writeInt32(2); // Animation
            w.writeFloat(0f); w.writeFloat(0f); w.writeFloat(0.25f); w.writeFloat(0.5f);
            w.writeInt32(2); // FrameLen
            w.writeInt32(4); // CountX
            w.writeInt32(2); // CountY
            w.writeInt32(0); // LoopType
            w.writeInt32(0); w.writeInt32(0); // StartFrame max, min
            w.writeInt32(0); // InterpType (v>=1600 && uvIndex==0)
        } else {
            w.writeInt32(0); // Default
        }
        // UVs[1..5] + UVDistortionIntensity + TextureBlendType + BlendUVDistortionIntensity
        w.writeInt32(0); w.writeInt32(0); w.writeFloat(0f);
        w.writeInt32(0); w.writeInt32(0);
        w.writeInt32(0); w.writeInt32(0); w.writeFloat(0f);
        w.writeInt32(0); // ColorBindType
        w.writeFloat(0f); // DistortionIntensity
        w.writeInt32(0); w.writeInt32(0); // CustomData1, CustomData2 = None

        // AlphaCutoff (v>=1605): flag = 0
        w.writeInt32(0);
        // Falloff (v>=1602): flag = 0
        w.writeInt32(0);
        // SoftParticle v1603/1604
        w.writeFloat(softDist);
        w.writeFloat(0f);
        w.writeFloat(0f);
    }

    private static byte[] buildSyntheticEfkModel(int version) {
        return buildPayload(w -> {
            w.writeInt32(version);
            if (version == 2 || version >= 5) w.writeInt32(1); // scale
            w.writeInt32(1); // modelCount
            if (version >= 5) w.writeInt32(1); // frameCount
            w.writeInt32(3); // 3 vertices
            float[][] pos = {{0, 0, 0}, {1, 0, 0}, {0, 1, 0}};
            for (int i = 0; i < 3; i++) {
                w.writeVec3(pos[i][0], pos[i][1], pos[i][2]); // Pos
                w.writeVec3(0, 0, 1); // Norm
                w.writeVec3(0, 1, 0); // Binorm
                w.writeVec3(1, 0, 0); // Tan
                w.writeVec2(i * 0.5f, i == 2 ? 1f : 0f); // UV1
                if (version >= 6) w.writeVec2(0f, 0f); // UV2
                if (version >= 1) w.writeRgba(255, 255, 255, 255); // VColor
            }
            w.writeInt32(1); // 1 face
            w.writeInt32(0); w.writeInt32(1); w.writeInt32(2);
        });
    }

    private static byte[] buildSyntheticEfkCurve() {
        return buildPayload(w -> {
            w.writeInt32(1); // version = 1
            w.writeInt32(3); // 3 control points (quadratic Bezier arch)
            w.writeDouble(0.0); w.writeDouble(0.0); w.writeDouble(0.0); w.writeDouble(1.0);
            w.writeDouble(1.0); w.writeDouble(1.0); w.writeDouble(0.0); w.writeDouble(1.0);
            w.writeDouble(2.0); w.writeDouble(0.0); w.writeDouble(0.0); w.writeDouble(1.0);
            w.writeInt32(6); // knotCount = cpCount(3) + order(3)
            w.writeDouble(0.0); w.writeDouble(0.0); w.writeDouble(0.0);
            w.writeDouble(1.0); w.writeDouble(1.0); w.writeDouble(1.0);
            w.writeInt32(3); // order (degree 2)
            w.writeInt32(10); // step
            w.writeInt32(0); // type
            w.writeInt32(3); // dimension
        });
    }

    @Test
    void realMaterialLayoutSkipsIdAndRespectsParameterBoundaries() {
        for (int version : List.of(3, 1703, 1800)) {
            byte[] params = buildPayload(w -> {
                w.writeInt32(1);
                w.writeZeros(8);
                w.writeInt32(1);
                w.writeInt32(0);
                if (version >= 1703) {
                    w.writeInt32(1);
                    w.writeInt32(3);
                }
                w.writeInt32(2);
                for (String name : List.of("Body", "Glow")) {
                    w.writeAsciiLenPrefixed(name);
                    w.writeAsciiLenPrefixed("binding");
                    w.writeAsciiLenPrefixed("body.png");
                    w.writeZeros(20);
                }
                w.writeInt32(2);
                for (String name : List.of("Gain", "Scale")) {
                    w.writeAsciiLenPrefixed(name);
                    w.writeAsciiLenPrefixed("uniform");
                    w.writeZeros(28);
                }
                if (version >= 1703) w.writeZeros(8);
            });
            byte[] material = buildPayload(w -> {
                w.writeAscii("EFKM");
                w.writeInt32(version);
                w.writeZeros(8);
                w.writeAscii("DESC");
                w.writeInt32(0);
                w.writeAscii("PRM_");
                w.writeInt32(params.length);
                w.writeBytes(params);
                w.writeAscii("DATA");
                w.writeInt32(2);
                w.writeAscii("{}");
            });
            var info = EffekseerMaterialInspector.inspect(material);
            assertEquals(List.of("Body", "Glow"), info.textureNames());
            assertEquals(List.of("Gain", "Scale"), info.uniformNames());
            assertFalse(info.lit());
            assertEquals(1, info.customData1Count());
            // The final uniform must not be allowed to read into the DATA chunk.
            ByteBuffer.wrap(material).order(ByteOrder.LITTLE_ENDIAN).putInt(28, params.length - 12);
            assertThrows(IllegalArgumentException.class, () -> EffekseerMaterialInspector.inspect(material));
        }
        assertEquals(List.of("Intensity"), EffekseerMaterialInspector.inspect(buildSyntheticEfkMat()).uniformNames());
    }

    private static byte[] buildSyntheticEfkMat() {
        byte[] prm = buildPayload(w -> {
            w.writeInt32(0); // Lit
            w.writeInt32(1); // hasNormal
            w.writeInt32(1); // hasRefraction
            w.writeInt32(1); // customData1
            w.writeInt32(2); // customData2
            w.writeInt32(1); // 1 texture
            w.writeAsciiLenPrefixed("ColorTex");
            w.writeAsciiLenPrefixed("Texture/Spark.png");
            w.writeZeros(12);
            w.writeInt32(1); // 1 uniform
            w.writeAsciiLenPrefixed("Intensity");
            w.writeZeros(24);
        });
        return buildPayload(w -> {
            w.writeAscii("EFKM");
            w.writeInt32(1710);
            w.writeAscii("PRM_");
            w.writeInt32(prm.length);
            w.writeBytes(prm);
        });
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
        byte[] toByteArray() { return out.toByteArray(); }
        void writeByte(int b) { out.write(b & 0xFF); }
        void writeBytes(byte[] b) { out.writeBytes(b); }
        void writeZeros(int n) { for (int i = 0; i < n; i++) out.write(0); }
        void writeAscii(String s) { out.writeBytes(s.getBytes(StandardCharsets.US_ASCII)); }
        void writeInt32(int v) { out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()); }
        void writeFloat(float v) { out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array()); }
        void writeDouble(double v) { out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(v).array()); }
        void writeVec2(float x, float y) { writeFloat(x); writeFloat(y); }
        void writeVec3(float x, float y, float z) { writeFloat(x); writeFloat(y); writeFloat(z); }
        void writeRgba(int r, int g, int b, int a) { writeByte(r); writeByte(g); writeByte(b); writeByte(a); }
        void writeAsciiLenPrefixed(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            writeInt32(b.length);
            writeBytes(b);
        }
        void writeUtf16List(List<String> list) {
            writeInt32(list.size());
            for (String s : list) {
                String nul = s + "\0";
                writeInt32(nul.length());
                writeBytes(nul.getBytes(StandardCharsets.UTF_16LE));
            }
        }
    }
}
