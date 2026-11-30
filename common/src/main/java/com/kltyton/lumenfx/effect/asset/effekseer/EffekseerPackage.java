package com.kltyton.lumenfx.effect.asset.effekseer;

import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.ColorRgba;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.RandomFloat;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.RandomInt;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.RandomVec2;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.RandomVec3;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.RectF;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.Vec2;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.Vec3;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Pure-Java binary parser for Effekseer {@code .efkefc} ({@code EFKE} container) and raw {@code .efk}
 * ({@code SKFE} payload) effect binaries across Effekseer binary versions {@code 0..1810} (v1.4–v1.8).
 *
 * <p>Implements the upstream {@code effekseer/Effekseer} binary specification directly in Java so
 * Effekseer assets run uniformly on all LumenFX OpenGL and Vulkan targets without native DLLs.</p>
 */
public final class EffekseerPackage {
    public static final int VERSION_15 = 1500;
    public static final int VERSION_16_ALPHA1 = 1600;
    public static final int VERSION_16_ALPHA3 = 1602;
    public static final int VERSION_16_ALPHA4 = 1603;
    public static final int VERSION_16_ALPHA5 = 1604;
    public static final int VERSION_16_ALPHA6 = 1605;
    public static final int VERSION_16_ALPHA7 = 1606;
    public static final int VERSION_16_ALPHA8 = 1607;
    public static final int VERSION_16 = 1610;
    public static final int VERSION_17_ALPHA1 = 1700;
    public static final int VERSION_17_ALPHA3 = 1702;
    public static final int VERSION_17_ALPHA4 = 1703;
    public static final int VERSION_17_ALPHA5 = 1704;
    public static final int VERSION_17 = 1710;
    public static final int VERSION_18_ALPHA1 = 1800;
    public static final int VERSION_18_ALPHA2 = 1801;
    public static final int VERSION_18_ALPHA3 = 1802;
    public static final int VERSION_18 = 1810;

    public enum NodeType {
        ROOT(-1),
        NONE(0),
        SPRITE(2),
        RIBBON(3),
        RING(4),
        MODEL(5),
        TRACK(6);

        public final int id;
        NodeType(int id) { this.id = id; }

        public static NodeType fromId(int id) {
            for (NodeType t : values()) {
                if (t.id == id) return t;
            }
            throw new IllegalArgumentException("Unknown Effekseer EffectNodeType: " + id);
        }
    }

    public enum AlphaBlend {
        OPACITY(0), BLEND(1), ADD(2), SUB(3), MUL(4);

        public final int id;
        AlphaBlend(int id) { this.id = id; }

        public static AlphaBlend fromId(int id) {
            for (AlphaBlend b : values()) {
                if (b.id == id) return b;
            }
            return BLEND;
        }
    }

    public record CullingSphere(boolean enabled, float radius, Vec3 center) {
        public static final CullingSphere NONE = new CullingSphere(false, 0f, Vec3.ZERO);
    }

    public record CommonValues(
            int maxGeneration,
            int translationBindType,
            int rotationBindType,
            int scalingBindType,
            boolean removeWhenLifeIsExtinct,
            boolean removeWhenParentIsRemoved,
            boolean removeWhenAllChildrenAreRemoved,
            RandomInt lifeFrames,
            RandomFloat generationTimeFrames,
            RandomFloat generationTimeOffsetFrames,
            RandomInt burstCount,
            boolean infiniteGeneration
    ) { }

    public record TranslationParam(
            int type,
            Vec3 positionMin,
            Vec3 positionMax,
            Vec3 velocityMin,
            Vec3 velocityMax,
            Vec3 accelerationMin,
            Vec3 accelerationMax,
            int nurbsCurveIndex,
            float nurbsScale,
            float nurbsMoveSpeed
    ) {
        public static final TranslationParam ZERO = new TranslationParam(
                0, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, -1, 1f, 0f);
    }

    public record ForceFieldParam(
            int type, // 1=Force, 2=Wind, 3=Vortex, 4=Turbulence, 5=Drag, 6=Gravity, 7=AttractiveForce
            float power,
            Vec3 position,
            Vec3 rotation,
            Vec3 gravity,
            float turbulenceScale,
            float turbulenceStrength
    ) { }

    public record RotationParam(
            int type,
            Vec3 rotationMin,
            Vec3 rotationMax,
            Vec3 angularVelocityMin,
            Vec3 angularVelocityMax,
            boolean velocityAligned
    ) {
        public static final RotationParam ZERO = new RotationParam(0, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, false);
    }

    public record ScalingParam(
            int type,
            Vec3 scaleMin,
            Vec3 scaleMax,
            Vec3 velocityMin,
            Vec3 velocityMax,
            Vec3 endScaleMin,
            Vec3 endScaleMax,
            boolean hasEndScale
    ) {
        public static final ScalingParam ONE = new ScalingParam(0, Vec3.ONE, Vec3.ONE, Vec3.ZERO, Vec3.ZERO, Vec3.ONE, Vec3.ONE, false);
    }

    public record SpawnShape(
            int type, // 0=Point, 1=Sphere, 2=Model, 3=Circle, 4=Line
            boolean effectsRotation,
            Vec3 pointMin,
            Vec3 pointMax,
            float radiusMin,
            float radiusMax,
            int modelIndex,
            Vec3 lineStart,
            Vec3 lineEnd
    ) {
        public static final SpawnShape POINT = new SpawnShape(0, false, Vec3.ZERO, Vec3.ZERO, 0f, 0f, -1, Vec3.ZERO, Vec3.ZERO);
    }

    public record UvAnimation(
            int type, // 0=Default, 1=Fixed, 2=Animation, 3=Scroll, 4=FCurve
            RectF rect,
            int frameLength,
            int countX,
            int countY,
            int loopType,
            int startFrameMin,
            int startFrameMax,
            Vec2 scrollSpeed
    ) {
        public static final UvAnimation DEFAULT = new UvAnimation(0, new RectF(0, 0, 1, 1), 1, 1, 1, 0, 0, 0, new Vec2(0, 0));
    }

    public record RendererCommon(
            int materialType, // 0=Default, 1=BackDistortion, 2=Lighting, 128=File
            float emissiveScaling,
            int colorTextureIndex,
            int normalTextureIndex,
            int materialIndex,
            AlphaBlend alphaBlend,
            boolean zTest,
            boolean zWrite,
            boolean fadeInEnabled,
            float fadeInFrames,
            boolean fadeOutEnabled,
            float fadeOutFrames,
            UvAnimation uv,
            float distortionIntensity
    ) {
        public static final RendererCommon DEFAULT = new RendererCommon(
                0, 1.0f, -1, -1, -1, AlphaBlend.BLEND, true, false,
                false, 0f, false, 0f, UvAnimation.DEFAULT, 0f);
    }

    public record ColorCurveParam(
            int type, // 0=Fixed, 1=Random, 2=Easing, 3=FCurve, 4=Gradient
            ColorRgba startColor,
            ColorRgba endColor,
            boolean hasEndColor,
            List<ColorStop> stops
    ) {
        public record ColorStop(float time, float r, float g, float b, float a) { }
        public static final ColorCurveParam WHITE = new ColorCurveParam(0, ColorRgba.WHITE, ColorRgba.WHITE, false, List.of());
    }

    public record SpriteData(int billboard, ColorCurveParam allColor, float width, float height) { }

    public record RibbonData(boolean viewpointDependent, ColorCurveParam allColor, float leftPos, float rightPos, int splineDivision) { }

    public record RingData(
            int billboard,
            boolean crescent,
            int vertexCount,
            float viewingAngleDeg,
            float outerRadius,
            float outerY,
            float innerRadius,
            float innerY,
            float centerRatio,
            ColorCurveParam outerColor,
            ColorCurveParam centerColor,
            ColorCurveParam innerColor
    ) { }

    public record ModelData(int mode, int modelIndex, int billboard, int culling, ColorCurveParam allColor) { }

    public record TrackData(
            float sizeFront,
            float sizeMiddle,
            float sizeBack,
            int splineDivision,
            ColorCurveParam centerColor
    ) { }

    public record EffectNode(
            NodeType type,
            boolean rendered,
            int renderingPriority,
            @Nullable CommonValues commonValues,
            TranslationParam translation,
            List<ForceFieldParam> forceFields,
            RotationParam rotation,
            ScalingParam scaling,
            SpawnShape spawnShape,
            float softParticleDistance,
            RendererCommon rendererCommon,
            @Nullable SpriteData sprite,
            @Nullable RibbonData ribbon,
            @Nullable RingData ring,
            @Nullable ModelData model,
            @Nullable TrackData track,
            List<EffectNode> children
    ) { }

    private final boolean fromEfkEfcContainer;
    private final int containerVersion;
    private final int binaryVersion;
    private final List<String> colorTextures;
    private final List<String> normalTextures;
    private final List<String> distortionTextures;
    private final List<String> sounds;
    private final List<String> models;
    private final List<String> materials;
    private final List<String> curves;
    private final float[] dynamicInputs;
    private final float magnification;
    private final int defaultRandomSeed;
    private final CullingSphere culling;
    private final float[] lodDistances;
    private final EffectNode root;
    private final List<String> parseWarnings;

    private EffekseerPackage(
            boolean fromEfkEfcContainer,
            int containerVersion,
            int binaryVersion,
            List<String> colorTextures,
            List<String> normalTextures,
            List<String> distortionTextures,
            List<String> sounds,
            List<String> models,
            List<String> materials,
            List<String> curves,
            float[] dynamicInputs,
            float magnification,
            int defaultRandomSeed,
            CullingSphere culling,
            float[] lodDistances,
            EffectNode root,
            List<String> parseWarnings
    ) {
        this.fromEfkEfcContainer = fromEfkEfcContainer;
        this.containerVersion = containerVersion;
        this.binaryVersion = binaryVersion;
        this.colorTextures = colorTextures;
        this.normalTextures = normalTextures;
        this.distortionTextures = distortionTextures;
        this.sounds = sounds;
        this.models = models;
        this.materials = materials;
        this.curves = curves;
        this.dynamicInputs = dynamicInputs;
        this.magnification = magnification;
        this.defaultRandomSeed = defaultRandomSeed;
        this.culling = culling;
        this.lodDistances = lodDistances;
        this.root = root;
        this.parseWarnings = parseWarnings;
    }

    public boolean fromEfkEfcContainer() { return fromEfkEfcContainer; }
    public int containerVersion() { return containerVersion; }
    public int binaryVersion() { return binaryVersion; }
    public List<String> colorTextures() { return colorTextures; }
    public List<String> normalTextures() { return normalTextures; }
    public List<String> distortionTextures() { return distortionTextures; }
    public List<String> sounds() { return sounds; }
    public List<String> models() { return models; }
    public List<String> materials() { return materials; }
    public List<String> curves() { return curves; }
    public float[] dynamicInputs() { return dynamicInputs.clone(); }
    public float magnification() { return magnification; }
    public int defaultRandomSeed() { return defaultRandomSeed; }
    public CullingSphere culling() { return culling; }
    public float[] lodDistances() { return lodDistances.clone(); }
    public EffectNode root() { return root; }
    public List<String> parseWarnings() { return parseWarnings; }

    /** Parses either an {@code .efkefc} ({@code EFKE}) container or a raw {@code .efk} ({@code SKFE}) binary. */
    public static EffekseerPackage parse(byte[] bytes) {
        if (bytes == null || bytes.length < 8) {
            throw new IllegalArgumentException("Effekseer binary too short: " + (bytes == null ? 0 : bytes.length));
        }
        EffekseerBinaryReader top = new EffekseerBinaryReader(bytes);
        String magic = top.readFourCc();
        boolean fromContainer = false;
        int containerVersion = 0;
        byte[] skfePayload;

        if ("EFKE".equals(magic)) {
            fromContainer = true;
            containerVersion = top.readInt32();
            byte[] bestBinChunk = null;
            int bestSkfeVersion = Integer.MIN_VALUE;
            while (top.remaining() >= 8) {
                String chunkId = top.readFourCc();
                int chunkSize = top.readInt32();
                if (chunkSize < 0 || chunkSize > top.remaining()) {
                    throw new IllegalArgumentException("Invalid EFKE chunk '" + chunkId + "' size: " + chunkSize);
                }
                if ("BIN_".equals(chunkId)) {
                    byte[] candidate = top.readBytes(chunkSize);
                    int candidateVersion = peekSkfeVersion(candidate);
                    if (bestBinChunk == null || candidateVersion > bestSkfeVersion) {
                        bestBinChunk = candidate;
                        bestSkfeVersion = candidateVersion;
                    }
                } else {
                    top.skip(chunkSize);
                }
            }
            if (bestBinChunk == null) {
                throw new IllegalArgumentException("Effekseer .efkefc container is missing BIN_ runtime chunk");
            }
            skfePayload = bestBinChunk;
        } else if ("SKFE".equals(magic)) {
            skfePayload = bytes;
        } else {
            throw new IllegalArgumentException("Unrecognized Effekseer magic header: '" + magic + "' (expected EFKE or SKFE)");
        }

        return parseSkfe(skfePayload, fromContainer, containerVersion);
    }

    private static int peekSkfeVersion(byte[] chunk) {
        if (chunk.length < 8) return Integer.MIN_VALUE;
        if (chunk[0] != 'S' || chunk[1] != 'K' || chunk[2] != 'F' || chunk[3] != 'E') {
            return Integer.MIN_VALUE;
        }
        return (chunk[4] & 0xFF)
                | ((chunk[5] & 0xFF) << 8)
                | ((chunk[6] & 0xFF) << 16)
                | ((chunk[7] & 0xFF) << 24);
    }

    private static EffekseerPackage parseSkfe(byte[] skfeBytes, boolean fromContainer, int containerVersion) {
        EffekseerBinaryReader r = new EffekseerBinaryReader(skfeBytes);
        String magic = r.readFourCc();
        if (!"SKFE".equals(magic)) {
            throw new IllegalArgumentException("Expected SKFE payload magic, found '" + magic + "'");
        }
        int version = r.readInt32();
        List<String> warnings = new ArrayList<>();
        if (version < 0 || version > 2500) {
            throw new IllegalArgumentException("Unsupported Effekseer SKFE binary version: " + version);
        }
        if (version > VERSION_18) {
            warnings.add("Effekseer binary version " + version + " is newer than tested v1.8 (1810); attempting forward-compatible parse");
        }

        List<String> colorTextures = r.readUtf16StringList(4096);
        List<String> normalTextures = version >= 9 ? r.readUtf16StringList(4096) : List.of();
        List<String> distortionTextures = version >= 9 ? r.readUtf16StringList(4096) : List.of();
        List<String> sounds = version >= 1 ? r.readUtf16StringList(4096) : List.of();
        List<String> models = version >= 6 ? r.readUtf16StringList(4096) : List.of();
        List<String> materials = version >= 15 ? r.readUtf16StringList(4096) : List.of();

        List<String> curves = List.of();
        if (version >= VERSION_16_ALPHA8) {
            curves = r.readUtf16StringList(4096);
            skipProceduralModels(r, version, warnings);
        }

        float[] dynamicInputs = new float[4];
        if (version >= 14) {
            int inputCount = r.readInt32();
            if (inputCount < 0 || inputCount > 1024) {
                throw new IllegalArgumentException("Invalid Effekseer dynamicInputCount: " + inputCount);
            }
            for (int i = 0; i < inputCount; i++) {
                float v = r.readFloat();
                if (i < 4) dynamicInputs[i] = v;
            }
            int eqCount = r.readInt32();
            if (eqCount < 0 || eqCount > 4096) {
                throw new IllegalArgumentException("Invalid Effekseer dynamicEquationCount: " + eqCount);
            }
            for (int i = 0; i < eqCount; i++) {
                int byteSize = r.readInt32();
                if (byteSize < 0 || byteSize > 1_048_576) {
                    throw new IllegalArgumentException("Invalid Effekseer dynamic equation size: " + byteSize);
                }
                r.skip(byteSize);
            }
        }

        if (version >= VERSION_16_ALPHA1 && version < VERSION_16_ALPHA8) {
            curves = r.readUtf16StringList(4096);
            skipProceduralModels(r, version, warnings);
        }

        if (version >= 13) {
            r.skip(8); // renderingNodesCount, renderingNodesThreshold
        }
        float magnification = version >= 2 ? r.readFloat() : 1.0f;
        if (!Float.isFinite(magnification) || magnification <= 0f) magnification = 1.0f;
        int defaultRandomSeed = version >= 11 ? r.readInt32() : -1;

        CullingSphere culling = CullingSphere.NONE;
        if (version >= 9) {
            int cullingShape = r.readInt32();
            if (cullingShape == 1) {
                float radius = r.readFloat() * magnification;
                float cx = r.readFloat() * magnification;
                float cy = r.readFloat() * magnification;
                float cz = r.readFloat() * magnification;
                culling = new CullingSphere(true, Math.max(0f, radius), new Vec3(cx, cy, cz));
            }
        }

        float[] lodDistances = new float[0];
        if (version >= VERSION_17_ALPHA3) {
            lodDistances = new float[] { r.readFloat(), r.readFloat(), r.readFloat() };
        }

        EffectNode root = readNode(r, version, 0, warnings);
        return new EffekseerPackage(
                fromContainer, containerVersion, version,
                colorTextures, normalTextures, distortionTextures, sounds, models, materials, curves,
                dynamicInputs, magnification, defaultRandomSeed, culling, lodDistances, root, List.copyOf(warnings));
    }

    private static void skipProceduralModels(EffekseerBinaryReader r, int version, List<String> warnings) {
        int pmCount = r.readInt32();
        if (pmCount == 0) return;
        if (pmCount < 0 || pmCount > 1024) {
            throw new IllegalArgumentException("Invalid Effekseer proceduralModelCount: " + pmCount);
        }
        for (int i = 0; i < pmCount; i++) {
            int type = r.readInt32(); // 0=Mesh, 1=Ribbon
            int meshType = r.readInt32();
            if (type == 0) {
                // Mesh: angleBegin, angleEnd, divisions[2], rotate, ...
                if (meshType == 0) r.skip(4 * 4); // RotatedSphere (radius, depthMin, depthMax, ...)
                else if (meshType == 1) r.skip(4 * 4); // Cone
                else if (meshType == 2) r.skip(4 * 4); // Cylinder
                else r.skip(4 * 12); // Spline4
            } else {
                // Ribbon: crossSectionType + params
                r.skip(4 * 8);
            }
            // Common noise/color/UV params
            r.skip(version >= VERSION_16_ALPHA8 ? 4 * 26 : 4 * 20);
        }
        warnings.add("Effekseer procedural models (" + pmCount + ") encountered; procedural geometry uses fallback mesh");
    }

    private static EffectNode readNode(EffekseerBinaryReader r, int version, int depth, List<String> warnings) {
        if (depth > 64) {
            throw new IllegalArgumentException("Effekseer node hierarchy exceeds maximum depth (64)");
        }
        int typeId = r.readInt32();
        NodeType nodeType = NodeType.fromId(typeId);
        if (nodeType == NodeType.ROOT) {
            List<EffectNode> children = readChildren(r, version, depth, warnings);
            return new EffectNode(NodeType.ROOT, false, 0, null, TranslationParam.ZERO, List.of(),
                    RotationParam.ZERO, ScalingParam.ONE, SpawnShape.POINT, 0f, RendererCommon.DEFAULT,
                    null, null, null, null, null, children);
        }

        boolean rendered = version < 10 || r.readInt32() != 0;
        int priority = version >= 13 ? r.readInt32() : 0;

        CommonValues common = readCommonValues(r, version);

        // Steering behavior (v >= 1600 when TranslationBindType == 4 or 5)
        if (version >= VERSION_16_ALPHA1
                && (common.translationBindType() == 4 || common.translationBindType() == 5)) {
            r.skip(16); // random_float maxFollowSpeed + steeringSpeed
        }

        // TriggerParam (1700 <= v < 1802)
        if (version >= VERSION_17_ALPHA1 && version < VERSION_18_ALPHA3) {
            int flags = r.readUint8();
            if ((flags & 1) != 0) r.skip(2);
            if ((flags & 2) != 0) r.skip(2);
            if ((flags & 4) != 0) r.skip(2);
        }

        // LODsParam (v >= 1702)
        if (version >= VERSION_17_ALPHA3) {
            r.skip(8); // MatchingLODs, LODBehaviour
        }

        TranslationParam translation = readTranslation(r, version);
        List<ForceFieldParam> forceFields = readLocalForceFields(r, version);
        RotationParam rotation = readRotation(r, version);
        ScalingParam scaling = readScaling(r, version);
        SpawnShape spawnShape = readGenerationLocation(r, version);

        float softParticle = 0f;
        if (version >= 12) {
            r.skip(4); // DepthOffset
            r.skip(8); // IsScaledWithCamera, IsScaledWithParticleScale
            if (version >= 15) r.skip(8); // SuppressionOfScalingByDepth, DepthClipping
            if (version >= 13) r.skip(8); // ZSort, DrawingPriority
            softParticle = Math.max(0f, r.readFloat());
        }

        if (version >= VERSION_17_ALPHA5) {
            readKillParam(r);
        }

        if (version >= VERSION_18_ALPHA2) {
            r.skip(40); // CollisionsParameter
        }

        RendererCommon rendererCommon = version >= 3
                ? readRendererCommon(r, version)
                : RendererCommon.DEFAULT;

        if (version >= VERSION_16_ALPHA1) {
            readAlphaCutoff(r, version);
        }
        if (version >= VERSION_16_ALPHA3) {
            int falloffFlag = r.readInt32();
            if (falloffFlag == 1) r.skip(16);
        }
        if (version >= VERSION_16_ALPHA4) {
            float farDist = r.readFloat();
            if (farDist > 0f) softParticle = Math.max(softParticle, farDist);
        }
        if (version >= VERSION_16_ALPHA5) {
            float nearDist = r.readFloat();
            r.skip(4); // SoftParticleDistanceNearOffset
            if (nearDist > 0f && softParticle <= 0f) softParticle = nearDist;
        }

        SpriteData spriteData = null;
        RibbonData ribbonData = null;
        RingData ringData = null;
        ModelData modelData = null;
        TrackData trackData = null;

        int rendererTypeId = r.readInt32();
        if (rendererTypeId != nodeType.id) {
            warnings.add("Node renderer type mismatch: expected " + nodeType.id + ", got " + rendererTypeId);
        }
        LegacyRendererHint legacyHint = version < 3 ? new LegacyRendererHint() : null;
        switch (nodeType) {
            case NONE -> { /* no extra fields */ }
            case SPRITE -> spriteData = readSpriteData(r, version, legacyHint);
            case RIBBON -> ribbonData = readRibbonData(r, version, legacyHint);
            case RING -> ringData = readRingData(r, version, legacyHint);
            case MODEL -> modelData = readModelData(r, version);
            case TRACK -> trackData = readTrackData(r, version);
            case ROOT -> { /* handled above */ }
        }
        if (legacyHint != null) {
            rendererCommon = new RendererCommon(
                    0, 1.0f, legacyHint.colorTextureIndex, -1, -1,
                    legacyHint.alphaBlend, true, false,
                    false, 0f, false, 0f, UvAnimation.DEFAULT, 0f);
        }

        if (version >= 1) {
            int soundType = r.readInt32();
            if (soundType == 1) {
                r.skip(44); // WaveId(4) + Vol(8) + Pitch(8) + PanType(4) + Pan(8) + Dist(4) + Delay(8)
            }
        }

        if (version >= VERSION_18_ALPHA1) {
            int gpuEnabled = r.readInt32();
            if (gpuEnabled != 0) {
                warnings.add("Effekseer 1.8 GPU Particles block encountered; using CPU/LumenFX emitter mapping");
                // Cannot safely guess variable GPU payload size if non-empty; stop reading trailing children of this node
                return new EffectNode(nodeType, rendered, priority, common, translation, forceFields,
                        rotation, scaling, spawnShape, softParticle, rendererCommon,
                        spriteData, ribbonData, ringData, modelData, trackData, List.of());
            }
        }

        List<EffectNode> children = readChildren(r, version, depth, warnings);
        return new EffectNode(nodeType, rendered, priority, common, translation, forceFields,
                rotation, scaling, spawnShape, softParticle, rendererCommon,
                spriteData, ribbonData, ringData, modelData, trackData, children);
    }

    private static List<EffectNode> readChildren(EffekseerBinaryReader r, int version, int depth, List<String> warnings) {
        if (r.remaining() < 4) return List.of();
        int count = r.readInt32();
        if (count < 0 || count > 1024) {
            throw new IllegalArgumentException("Invalid Effekseer child node count: " + count);
        }
        List<EffectNode> children = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            children.add(readNode(r, version, depth + 1, warnings));
        }
        return List.copyOf(children);
    }

    private static CommonValues readCommonValues(EffekseerBinaryReader r, int version) {
        int size = r.readInt32();
        int start = r.position();
        int end = start + size;
        if (size < 0 || size > r.remaining()) {
            throw new IllegalArgumentException("Invalid Effekseer CommonValues size: " + size);
        }

        int maxGen;
        int transBind, rotBind, scaleBind;
        boolean remLife, remParent, remChildren;
        RandomInt life;
        RandomFloat genTime, genOffset;
        RandomInt burst = new RandomInt(1, 1);

        if (version >= VERSION_18_ALPHA3) {
            r.skip(4); // RefEqMaxGeneration
            r.skip(32); // 4x RefMinMax (Life, Interval, Offset, Burst)
            maxGen = r.readInt32();
            transBind = r.readInt32();
            rotBind = r.readInt32();
            scaleBind = r.readInt32();
            r.skip(4); // GenerationType (0=Continuous, 1=Triggered)
            int removalFlags = r.readInt32();
            remLife = (removalFlags & 1) != 0;
            remParent = (removalFlags & 2) != 0;
            remChildren = (removalFlags & 4) != 0;
            life = r.readRandomInt();
            genTime = r.readRandomFloat();
            genOffset = r.readRandomFloat();
            burst = r.readRandomInt();
            // remaining 8B: 4x uint16 triggers (skipped via end jump)
        } else if (version >= 14) {
            r.skip(4); // RefEqMaxGeneration
            r.skip(24); // 3x RefMinMax (Life, GenTime, GenTimeOffset)
            maxGen = r.readInt32();
            transBind = r.readInt32();
            rotBind = r.readInt32();
            scaleBind = r.readInt32();
            remLife = r.readInt32() != 0;
            remParent = r.readInt32() != 0;
            remChildren = r.readInt32() != 0;
            life = r.readRandomInt();
            genTime = r.readRandomFloat();
            genOffset = r.readRandomFloat();
        } else if (version >= 9) {
            maxGen = r.readInt32();
            transBind = r.readInt32();
            rotBind = r.readInt32();
            scaleBind = r.readInt32();
            remLife = r.readInt32() != 0;
            remParent = r.readInt32() != 0;
            remChildren = r.readInt32() != 0;
            life = r.readRandomInt();
            genTime = r.readRandomFloat();
            genOffset = r.readRandomFloat();
        } else {
            maxGen = r.readInt32();
            transBind = r.readInt32();
            rotBind = r.readInt32();
            scaleBind = r.readInt32();
            remLife = r.readInt32() != 0;
            remParent = r.readInt32() != 0;
            remChildren = r.readInt32() != 0;
            life = r.readRandomInt();
            float gt = r.readFloat();
            float go = r.readFloat();
            genTime = new RandomFloat(gt, gt);
            genOffset = new RandomFloat(go, go);
        }

        r.position(end);
        boolean infinite = maxGen <= 0 || maxGen == Integer.MAX_VALUE;
        return new CommonValues(Math.max(1, infinite ? 64 : maxGen), transBind, rotBind, scaleBind,
                remLife, remParent, remChildren, life, genTime, genOffset, burst, infinite);
    }

    private static TranslationParam readTranslation(EffekseerBinaryReader r, int version) {
        int type = r.readInt32();
        if (type == 4) { // NurbsCurve (no size prefix)
            int idx = r.readInt32();
            float scale = r.readFloat();
            float speed = r.readFloat();
            r.skip(4); // loopType
            return new TranslationParam(type, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, idx, scale, speed);
        }
        if (type == 5) { // ViewOffset (no size prefix)
            r.skip(8);
            return new TranslationParam(type, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, -1, 1f, 0f);
        }
        int size = r.readInt32();
        int end = r.position() + size;
        if (size < 0 || size > r.remaining()) {
            throw new IllegalArgumentException("Invalid Effekseer TranslationParam size: " + size);
        }
        TranslationParam out = TranslationParam.ZERO;
        if (type == 0) { // Fixed
            if (version >= 14) r.skip(4); // RefEq
            Vec3 pos = r.readVec3();
            out = new TranslationParam(0, pos, pos, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, -1, 1f, 0f);
        } else if (type == 1) { // PVA
            if (version >= 14) r.skip(24); // 3x RefMinMax
            RandomVec3 loc = r.readRandomVec3();
            RandomVec3 vel = r.readRandomVec3();
            RandomVec3 acc = r.readRandomVec3();
            out = new TranslationParam(1, loc.min(), loc.max(), vel.min(), vel.max(), acc.min(), acc.max(), -1, 1f, 0f);
        } else if (type == 2) { // Easing
            if (version >= 14) r.skip(16); // 2x RefMinMax
            if (r.position() + 48 <= end) {
                RandomVec3 start = r.readRandomVec3();
                RandomVec3 finish = r.readRandomVec3();
                // Represent easing delta as approximate velocity (resolved over lifetime in mapper)
                Vec3 deltaMin = new Vec3(finish.min().x() - start.min().x(), finish.min().y() - start.min().y(), finish.min().z() - start.min().z());
                Vec3 deltaMax = new Vec3(finish.max().x() - start.max().x(), finish.max().y() - start.max().y(), finish.max().z() - start.max().z());
                out = new TranslationParam(2, start.min(), start.max(), deltaMin, deltaMax, Vec3.ZERO, Vec3.ZERO, -1, 1f, 0f);
            }
        }
        r.position(end);
        return out;
    }

    private static final class LegacyRendererHint {
        AlphaBlend alphaBlend = AlphaBlend.BLEND;
        int colorTextureIndex = -1;
    }

    private static List<ForceFieldParam> readLocalForceFields(EffekseerBinaryReader r, int version) {
        List<ForceFieldParam> fields = new ArrayList<>();
        if (version >= VERSION_16_ALPHA1) {
            // Effekseer v1.6+ (version >= 1600): each slot starts directly with type/power/pos/rot/isGlobal (36B).
            // Empty slots (type == 0) have no type-specific payload and no falloff section.
            int count = r.readInt32();
            if (count < 0 || count > 16) {
                throw new IllegalArgumentException("Invalid Effekseer local force field count: " + count);
            }
            for (int i = 0; i < count; i++) {
                int type = r.readInt32();
                float power = r.readFloat();
                Vec3 pos = r.readVec3();
                Vec3 rot = r.readVec3();
                r.skip(4); // IsGlobal
                if (type == 0) continue;
                readForceFieldBody(r, version, type, power, pos, rot, fields);
            }
            return List.copyOf(fields);
        }
        if (version >= VERSION_15) {
            // Effekseer v1.5 (1500..1599): hasField flag precedes each slot, AND legacy LocationAbs still follows.
            int count = r.readInt32();
            if (count < 0 || count > 16) {
                throw new IllegalArgumentException("Invalid Effekseer local force field count: " + count);
            }
            for (int i = 0; i < count; i++) {
                int hasField = r.readInt32();
                if (hasField == 0) continue;
                int type = r.readInt32();
                float power = r.readFloat();
                Vec3 pos = r.readVec3();
                Vec3 rot = r.readVec3();
                if (type == 0) continue;
                readForceFieldBody(r, version, type, power, pos, rot, fields);
            }
        }
        // Legacy LocationAbsParameter (present in all versions < 1600, including v1.5 / 1500)
        int locAbsType = r.readInt32();
        int size = r.readInt32();
        int end = r.position() + size;
        if (locAbsType == 1 && size >= 12) { // Gravity
            Vec3 g = r.readVec3();
            fields.add(new ForceFieldParam(6, 1.0f, Vec3.ZERO, Vec3.ZERO, g, 0f, 0f));
        }
        r.position(end);
        return List.copyOf(fields);
    }

    private static void readForceFieldBody(EffekseerBinaryReader r, int version, int type, float power,
                                           Vec3 pos, Vec3 rot, List<ForceFieldParam> fields) {
        Vec3 gravity = Vec3.ZERO;
        float turbScale = 1f;
        float turbStrength = 0f;
        switch (type) {
            case 1 -> r.skip(4); // Force: Gravitation
            case 2, 5 -> { /* Wind, Drag: no extra params */ }
            case 3 -> { // Vortex
                if (version >= VERSION_16_ALPHA1) r.skip(4); // VortexType
            }
            case 4 -> { // Turbulence
                r.skip(8); // Type, Seed
                turbScale = r.readFloat();
                turbStrength = r.readFloat();
                r.skip(4); // Octave
            }
            case 6 -> gravity = r.readVec3(); // Gravity
            case 7 -> r.skip(16); // AttractiveForce: Force, Control, MinRange, MaxRange
            default -> { }
        }
        int falloffType = r.readInt32();
        if (falloffType != 0) {
            r.skip(12); // Power, MaxDist, MinDist
            if (falloffType == 2 || falloffType == 3) {
                r.skip(12); // Tube radius or Cone angle falloff
            }
        }
        fields.add(new ForceFieldParam(type, power, pos, rot, gravity, turbScale, turbStrength));
    }

    private static RotationParam readRotation(EffekseerBinaryReader r, int version) {
        int type = r.readInt32();
        int size = r.readInt32();
        int end = r.position() + size;
        if (size < 0 || size > r.remaining()) {
            throw new IllegalArgumentException("Invalid Effekseer RotationParam size: " + size);
        }
        RotationParam out = RotationParam.ZERO;
        if (type == 0) { // Fixed
            if (version >= 14) r.skip(4);
            Vec3 rot = r.readVec3();
            out = new RotationParam(0, rot, rot, Vec3.ZERO, Vec3.ZERO, false);
        } else if (type == 1) { // PVA
            if (version >= 14) r.skip(24);
            RandomVec3 rot = r.readRandomVec3();
            RandomVec3 vel = r.readRandomVec3();
            r.readRandomVec3(); // acc
            out = new RotationParam(1, rot.min(), rot.max(), vel.min(), vel.max(), false);
        } else if (type == 7) { // Velocity
            out = new RotationParam(7, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, true);
        }
        r.position(end);
        return out;
    }

    private static ScalingParam readScaling(EffekseerBinaryReader r, int version) {
        int type = r.readInt32();
        int size = r.readInt32();
        int end = r.position() + size;
        if (size < 0 || size > r.remaining()) {
            throw new IllegalArgumentException("Invalid Effekseer ScalingParam size: " + size);
        }
        ScalingParam out = ScalingParam.ONE;
        if (type == 0) { // Fixed
            if (version >= 14) r.skip(4);
            Vec3 s = r.readVec3();
            out = new ScalingParam(0, s, s, Vec3.ZERO, Vec3.ZERO, s, s, false);
        } else if (type == 1) { // PVA
            if (version >= 14) r.skip(24);
            RandomVec3 s = r.readRandomVec3();
            RandomVec3 v = r.readRandomVec3();
            out = new ScalingParam(1, s.min(), s.max(), v.min(), v.max(), s.min(), s.max(), false);
        } else if (type == 2) { // Easing
            if (version >= 14) r.skip(16);
            if (r.position() + 48 <= end) {
                RandomVec3 s = r.readRandomVec3();
                RandomVec3 e = r.readRandomVec3();
                out = new ScalingParam(2, s.min(), s.max(), Vec3.ZERO, Vec3.ZERO, e.min(), e.max(), true);
            }
        } else if (type == 3) { // SinglePVA
            RandomFloat s = r.readRandomFloat();
            RandomFloat v = r.readRandomFloat();
            out = new ScalingParam(3,
                    new Vec3(s.min(), s.min(), s.min()), new Vec3(s.max(), s.max(), s.max()),
                    new Vec3(v.min(), v.min(), v.min()), new Vec3(v.max(), v.max(), v.max()),
                    new Vec3(s.min(), s.min(), s.min()), new Vec3(s.max(), s.max(), s.max()), false);
        } else if (type == 4) { // SingleEasing
            if (version >= 14) r.skip(16);
            if (r.position() + 16 <= end) {
                RandomFloat s = r.readRandomFloat();
                RandomFloat e = r.readRandomFloat();
                out = new ScalingParam(4,
                        new Vec3(s.min(), s.min(), s.min()), new Vec3(s.max(), s.max(), s.max()),
                        Vec3.ZERO, Vec3.ZERO,
                        new Vec3(e.min(), e.min(), e.min()), new Vec3(e.max(), e.max(), e.max()), true);
            }
        }
        r.position(end);
        return out;
    }

    private static SpawnShape readGenerationLocation(EffekseerBinaryReader r, int version) {
        boolean effectsRot = r.readInt32() != 0;
        int type = r.readInt32();
        return switch (type) {
            case 0 -> { // POINT
                RandomVec3 loc = r.readRandomVec3();
                yield new SpawnShape(0, effectsRot, loc.min(), loc.max(), 0f, 0f, -1, Vec3.ZERO, Vec3.ZERO);
            }
            case 1 -> { // SPHERE
                RandomFloat rad = r.readRandomFloat();
                r.readRandomFloat(); // rotX
                r.readRandomFloat(); // rotY
                yield new SpawnShape(1, effectsRot, Vec3.ZERO, Vec3.ZERO, rad.min(), rad.max(), -1, Vec3.ZERO, Vec3.ZERO);
            }
            case 2 -> { // MODEL
                if (version >= VERSION_16_ALPHA3) r.skip(4); // Reference
                int modelIdx = r.readInt32();
                r.skip(4); // modelType
                if (version >= VERSION_18_ALPHA3) r.skip(4); // CoordinateSpace
                yield new SpawnShape(2, effectsRot, Vec3.ZERO, Vec3.ZERO, 0f, 0f, modelIdx, Vec3.ZERO, Vec3.ZERO);
            }
            case 3 -> { // CIRCLE
                r.skip(4); // division
                RandomFloat rad = r.readRandomFloat();
                r.readRandomFloat(); // angleStart
                r.readRandomFloat(); // angleEnd
                r.skip(4); // circleType
                if (version >= 10) {
                    r.skip(4); // axisDirection
                    r.readRandomFloat(); // angleNoise
                }
                yield new SpawnShape(3, effectsRot, Vec3.ZERO, Vec3.ZERO, rad.min(), rad.max(), -1, Vec3.ZERO, Vec3.ZERO);
            }
            case 4 -> { // LINE
                r.skip(4); // division
                RandomVec3 start = r.readRandomVec3();
                RandomVec3 end = r.readRandomVec3();
                r.readRandomFloat(); // noise
                r.skip(4); // lineType
                yield new SpawnShape(4, effectsRot, Vec3.ZERO, Vec3.ZERO, 0f, 0f, -1, start.mid(), end.mid());
            }
            default -> SpawnShape.POINT;
        };
    }

    private static void readKillParam(EffekseerBinaryReader r) {
        int killType = r.readInt32();
        r.skip(4); // IsScaleAndRotationApplied
        if (killType == 1) r.skip(28); // Box
        else if (killType == 2) r.skip(16); // Plane
        else if (killType == 3) r.skip(20); // Sphere
    }

    private static RendererCommon readRendererCommon(EffekseerBinaryReader r, int version) {
        int materialType = 0;
        float emissiveScaling = 1.0f;
        int colorTexIdx = -1;
        int normalTexIdx = -1;
        int materialIdx = -1;

        if (version >= 15) {
            materialType = r.readInt32();
            if ((materialType == 0 || materialType == 2) && version >= VERSION_16_ALPHA1) {
                emissiveScaling = r.readFloat();
            }
            if (materialType == 0 || materialType == 1 || materialType == 2) {
                colorTexIdx = r.readInt32();
                normalTexIdx = r.readInt32();
                if (version >= VERSION_16_ALPHA1) {
                    r.skip(20); // Alpha, UVDistortion, Blend, BlendAlpha, BlendUVDistortion tex indices
                }
            } else { // File (128)
                materialIdx = r.readInt32();
                int texCount = r.readInt32();
                for (int i = 0; i < texCount; i++) {
                    int texType = r.readInt32(); // 0=Color, 1=Value
                    int texIdx = r.readInt32();
                    if (i == 0 && texType == 0) colorTexIdx = texIdx;
                }
                int uniCount = r.readInt32();
                r.skip(uniCount * 16);
                if (version >= VERSION_17_ALPHA4) {
                    int gradCount = r.readInt32();
                    for (int i = 0; i < gradCount; i++) skipGradient(r);
                }
            }
        } else {
            colorTexIdx = r.readInt32();
        }

        AlphaBlend alphaBlend = AlphaBlend.fromId(r.readInt32());
        r.skip(8); // Filter[0], Wrap[0]
        if (version >= 15) r.skip(8); // Filter[1], Wrap[1]
        if (version >= VERSION_16_ALPHA1) r.skip(40); // Filter[2..6], Wrap[2..6]

        boolean zTest = true;
        boolean zWrite = false;
        if (version >= 5) {
            zTest = r.readInt32() != 0;
            zWrite = r.readInt32() != 0;
        }

        int fadeInType = r.readInt32();
        boolean fadeIn = fadeInType != 0;
        float fadeInFrames = 0f;
        if (fadeIn) {
            fadeInFrames = r.readFloat();
            r.skip(12); // easing_float_without_random
        }

        int fadeOutType = r.readInt32();
        boolean fadeOut = fadeOutType != 0;
        float fadeOutFrames = 0f;
        if (fadeOut) {
            fadeOutFrames = r.readFloat();
            r.skip(12); // easing_float_without_random
        }

        UvAnimation uv0 = readUvParam(r, version, 0);
        if (version >= VERSION_16_ALPHA1) {
            readUvParam(r, version, 1);
            readUvParam(r, version, 2);
            r.skip(4); // UVDistortionIntensity
            readUvParam(r, version, 3);
            r.skip(4); // TextureBlendType
            readUvParam(r, version, 4);
            readUvParam(r, version, 5);
            r.skip(4); // BlendUVDistortionIntensity
        }

        if (version >= VERSION_18_ALPHA2) {
            r.skip(4); // UVHorizontalFlipProbability
        }
        if (version >= 10) {
            r.skip(4); // ColorBindType
        }
        float distortion = 0f;
        if (version >= 9) {
            if (version < 15) r.skip(4); // distortionFlag
            distortion = r.readFloat();
        }
        if (version >= 15) {
            skipCustomData(r);
            skipCustomData(r);
        }

        return new RendererCommon(materialType, emissiveScaling, colorTexIdx, normalTexIdx, materialIdx,
                alphaBlend, zTest, zWrite, fadeIn, fadeInFrames, fadeOut, fadeOutFrames, uv0, distortion);
    }

    private static UvAnimation readUvParam(EffekseerBinaryReader r, int version, int uvIndex) {
        int type = r.readInt32();
        return switch (type) {
            case 0 -> UvAnimation.DEFAULT;
            case 1 -> new UvAnimation(1, r.readRectF(), 1, 1, 1, 0, 0, 0, new Vec2(0, 0));
            case 2 -> {
                RectF rect = r.readRectF();
                int frameLen = r.readInt32();
                int countX = r.readInt32();
                int countY = r.readInt32();
                int loopType = r.readInt32();
                RandomInt startFrame = r.readRandomInt();
                if (version >= VERSION_16_ALPHA1 && uvIndex == 0) {
                    r.skip(4); // InterpType
                }
                yield new UvAnimation(2, rect, Math.max(1, frameLen), Math.max(1, countX), Math.max(1, countY),
                        loopType, startFrame.min(), startFrame.max(), new Vec2(0, 0));
            }
            case 3 -> {
                r.readRandomVec2(); // start
                RandomVec2 speed = r.readRandomVec2();
                r.readRandomVec2(); // size
                yield new UvAnimation(3, new RectF(0, 0, 1, 1), 1, 1, 1, 0, 0, 0, speed.mid());
            }
            case 4 -> {
                skipFCurveVector2D(r);
                skipFCurveVector2D(r);
                yield UvAnimation.DEFAULT;
            }
            default -> UvAnimation.DEFAULT;
        };
    }

    private static void skipCustomData(EffekseerBinaryReader r) {
        int type = r.readInt32();
        switch (type) {
            case 1 -> r.skip(16); // Fixed4D
            case 2 -> { // Fixed2D / Random / Easing
                r.skip(32);
            }
            case 3 -> { // DynamicInput
                // no payload
            }
            case 4 -> skipFCurveVector2D(r);
            default -> { }
        }
    }

    private static void readAlphaCutoff(EffekseerBinaryReader r, int version) {
        int flag = 1;
        if (version >= VERSION_16_ALPHA6) {
            flag = r.readInt32();
        }
        if (flag == 1) {
            r.skip(4); // EType
            int bufSize = r.readInt32();
            if (bufSize > 0) r.skip(bufSize);
            r.skip(4); // EdgeThreshold
            r.skip(4); // EdgeColor
            r.skip(4); // EdgeColorScaling (float in >=1606, int32 in <1606)
        }
    }

    private static SpriteData readSpriteData(EffekseerBinaryReader r, int version, @Nullable LegacyRendererHint legacyHint) {
        r.skip(4); // RenderingOrder
        if (version < 3) {
            AlphaBlend blend = AlphaBlend.fromId(r.readInt32());
            if (legacyHint != null) legacyHint.alphaBlend = blend;
        }
        int billboard = r.readInt32();
        ColorCurveParam allColor = readAllTypeColor(r, version);
        int spriteColorType = r.readInt32();
        if (spriteColorType == 1) r.skip(16); // 4x Color
        int spritePosType = r.readInt32();
        float width = 1.0f;
        float height = 1.0f;
        if (spritePosType == 1 || (spritePosType == 0 && version >= 8)) {
            Vec2 ll = r.readVec2();
            Vec2 lr = r.readVec2();
            Vec2 ul = r.readVec2();
            Vec2 ur = r.readVec2();
            float minX = Math.min(Math.min(ll.x(), lr.x()), Math.min(ul.x(), ur.x()));
            float maxX = Math.max(Math.max(ll.x(), lr.x()), Math.max(ul.x(), ur.x()));
            float minY = Math.min(Math.min(ll.y(), lr.y()), Math.min(ul.y(), ur.y()));
            float maxY = Math.max(Math.max(ll.y(), lr.y()), Math.max(ul.y(), ur.y()));
            width = Math.max(0.01f, maxX - minX);
            height = Math.max(0.01f, maxY - minY);
        }
        if (version < 3) {
            int texIdx = r.readInt32();
            if (legacyHint != null) legacyHint.colorTextureIndex = texIdx;
        }
        return new SpriteData(billboard, allColor, width, height);
    }

    private static RibbonData readRibbonData(EffekseerBinaryReader r, int version, @Nullable LegacyRendererHint legacyHint) {
        if (version >= 15) skipTextureUvType(r);
        if (version >= VERSION_17_ALPHA1) r.skip(4); // TimeType
        if (version < 3) {
            AlphaBlend blend = AlphaBlend.fromId(r.readInt32());
            if (legacyHint != null) legacyHint.alphaBlend = blend;
        }
        boolean viewpointDependent = r.readInt32() != 0;
        ColorCurveParam allColor = readAllTypeColor(r, version);
        int ribbonColorType = r.readInt32();
        if (ribbonColorType == 1) r.skip(8); // Color l, r
        int ribbonPosType = r.readInt32();
        float left = -0.5f, right = 0.5f;
        if (ribbonPosType == 1 || (ribbonPosType == 0 && version >= 8)) {
            left = r.readFloat();
            right = r.readFloat();
        }
        int splineDiv = version >= 13 ? r.readInt32() : 1;
        if (version < 3) {
            int texIdx = r.readInt32();
            if (legacyHint != null) legacyHint.colorTextureIndex = texIdx;
        }
        return new RibbonData(viewpointDependent, allColor, left, right, Math.max(1, splineDiv));
    }

    private static RingData readRingData(EffekseerBinaryReader r, int version, @Nullable LegacyRendererHint legacyHint) {
        r.skip(4); // RenderingOrder
        if (version < 3) {
            AlphaBlend blend = AlphaBlend.fromId(r.readInt32());
            if (legacyHint != null) legacyHint.alphaBlend = blend;
        }
        int billboard = r.readInt32();
        boolean crescent = false;
        if (version >= 15) {
            int shapeType = r.readInt32();
            if (shapeType == 1) {
                crescent = true;
                r.skip(8); // StartingFade, EndingFade
                readRingSingleParam(r, version); // StartingAngle
                readRingSingleParam(r, version); // EndingAngle
            }
        }
        int vertexCount = r.readInt32();
        float viewingAngle = readRingSingleParam(r, VERSION_15); // always loaded with Version15 rules
        Vec2 outer = readRingLocationParam(r, version);
        Vec2 inner = readRingLocationParam(r, version);
        float centerRatio = readRingSingleParam(r, version);
        ColorCurveParam outerColor = readAllTypeColor(r, version);
        ColorCurveParam centerColor = readAllTypeColor(r, version);
        ColorCurveParam innerColor = readAllTypeColor(r, version);
        if (version < 3) {
            int texIdx = r.readInt32();
            if (legacyHint != null) legacyHint.colorTextureIndex = texIdx;
        }
        return new RingData(billboard, crescent, Math.max(3, vertexCount),
                viewingAngle > 0f ? viewingAngle : 360f,
                Math.max(0.05f, Math.abs(outer.x())), outer.y(),
                Math.max(0.0f, Math.abs(inner.x())), inner.y(),
                centerRatio > 0f && centerRatio < 1f ? centerRatio : 0.5f,
                outerColor, centerColor, innerColor);
    }

    private static ModelData readModelData(EffekseerBinaryReader r, int version) {
        int mode = version >= VERSION_16_ALPHA3 ? r.readInt32() : 0;
        int modelIdx = -1;
        if (mode == 0) { // File
            if (version >= 7) r.skip(4); // Magnification (read & discarded)
            modelIdx = r.readInt32();
            if (version < 15) r.skip(4); // NormalTextureIndex
        } else if (mode == 1) { // Procedural
            modelIdx = r.readInt32();
        } else if (mode == 2) { // External
            if (version >= VERSION_18_ALPHA3) modelIdx = r.readInt32();
        }
        int billboard = version >= 12 ? r.readInt32() : 3;
        if (version < 15) r.skip(4); // Lighting
        int culling = r.readInt32();
        ColorCurveParam allColor = readAllTypeColor(r, version);
        if (version >= VERSION_16_ALPHA1 && version < VERSION_16_ALPHA3) {
            int falloffFlag = r.readInt32();
            if (falloffFlag == 1) r.skip(16);
        }
        return new ModelData(mode, modelIdx, billboard, culling, allColor);
    }

    private static TrackData readTrackData(EffekseerBinaryReader r, int version) {
        if (version >= 15) skipTextureUvType(r);
        float front = readTrackSize(r);
        float mid = readTrackSize(r);
        float back = readTrackSize(r);
        int splineDiv = version >= 13 ? r.readInt32() : 1;
        if (version >= VERSION_17_ALPHA1) r.skip(8); // SmoothingType, TimeType
        readAllTypeColor(r, version); // Left
        readAllTypeColor(r, version); // LeftMiddle
        ColorCurveParam center = readAllTypeColor(r, version); // Center
        readAllTypeColor(r, version); // CenterMiddle
        readAllTypeColor(r, version); // Right
        readAllTypeColor(r, version); // RightMiddle
        return new TrackData(front, mid, back, Math.max(1, splineDiv), center);
    }

    private static float readTrackSize(EffekseerBinaryReader r) {
        int type = r.readInt32();
        return type == 0 ? r.readFloat() : 1.0f;
    }

    private static void skipTextureUvType(EffekseerBinaryReader r) {
        int type = r.readInt32();
        if (type == 1) r.skip(16);
        else if (type == 2) r.skip(4);
    }

    private static float readRingSingleParam(EffekseerBinaryReader r, int version) {
        int type = r.readInt32();
        return switch (type) {
            case 0 -> r.readFloat();
            case 1 -> r.readRandomFloat().mid();
            case 2 -> {
                if (version >= VERSION_16_ALPHA1) r.skip(16); // RefMinMax start/end if v16+
                RandomFloat start = r.readRandomFloat();
                r.readRandomFloat(); // end
                skipEasingParams(r, version, 1);
                yield start.mid();
            }
            default -> 0f;
        };
    }

    private static Vec2 readRingLocationParam(EffekseerBinaryReader r, int version) {
        int type = r.readInt32();
        return switch (type) {
            case 0 -> r.readVec2();
            case 1 -> {
                RandomVec2 loc = r.readRandomVec2();
                r.readRandomVec2(); // vel
                r.readRandomVec2(); // acc
                yield loc.mid();
            }
            case 2 -> {
                if (version >= VERSION_16_ALPHA1) r.skip(16);
                RandomVec2 start = r.readRandomVec2();
                r.readRandomVec2(); // end
                skipEasingParams(r, version, 2);
                yield start.mid();
            }
            default -> new Vec2(1f, 0f);
        };
    }

    private static ColorCurveParam readAllTypeColor(EffekseerBinaryReader r, int version) {
        int type = r.readInt32();
        return switch (type) {
            case 0 -> new ColorCurveParam(0, r.readColorRgba(), ColorRgba.WHITE, false, List.of());
            case 1 -> {
                if (version >= 4) r.skip(2); // random_color mode + pad (RGB/HSV)
                ColorRgba max = r.readColorRgba();
                ColorRgba min = r.readColorRgba();
                ColorRgba mid = new ColorRgba(
                        (max.r() + min.r()) / 2, (max.g() + min.g()) / 2,
                        (max.b() + min.b()) / 2, (max.a() + min.a()) / 2);
                yield new ColorCurveParam(1, mid, mid, false, List.of());
            }
            case 2 -> { // Easing (start random_color, end random_color, a/b/c floats)
                if (version >= 4) r.skip(2);
                ColorRgba startMax = r.readColorRgba();
                ColorRgba startMin = r.readColorRgba();
                if (version >= 4) r.skip(2);
                ColorRgba endMax = r.readColorRgba();
                ColorRgba endMin = r.readColorRgba();
                r.skip(12); // easingA, easingB, easingC (always 3 floats in AllTypeColorParameter::Easing)
                ColorRgba start = new ColorRgba((startMax.r() + startMin.r()) / 2, (startMax.g() + startMin.g()) / 2,
                        (startMax.b() + startMin.b()) / 2, (startMax.a() + startMin.a()) / 2);
                ColorRgba end = new ColorRgba((endMax.r() + endMin.r()) / 2, (endMax.g() + endMin.g()) / 2,
                        (endMax.b() + endMin.b()) / 2, (endMax.a() + endMin.a()) / 2);
                yield new ColorCurveParam(2, start, end, true, List.of());
            }
            case 3 -> { // FCurve RGBA
                skipFCurveScalar(r);
                skipFCurveScalar(r);
                skipFCurveScalar(r);
                skipFCurveScalar(r);
                yield ColorCurveParam.WHITE;
            }
            case 4 -> { // Gradient
                List<ColorCurveParam.ColorStop> stops = readGradientStops(r);
                ColorRgba first = stops.isEmpty() ? ColorRgba.WHITE : stopToColor(stops.get(0));
                ColorRgba last = stops.isEmpty() ? ColorRgba.WHITE : stopToColor(stops.get(stops.size() - 1));
                yield new ColorCurveParam(4, first, last, stops.size() > 1, stops);
            }
            default -> ColorCurveParam.WHITE;
        };
    }

    private static ColorRgba stopToColor(ColorCurveParam.ColorStop s) {
        return new ColorRgba(
                Math.max(0, Math.min(255, Math.round(s.r() * 255f))),
                Math.max(0, Math.min(255, Math.round(s.g() * 255f))),
                Math.max(0, Math.min(255, Math.round(s.b() * 255f))),
                Math.max(0, Math.min(255, Math.round(s.a() * 255f))));
    }

    private static void skipEasingParams(EffekseerBinaryReader r, int version, int channels) {
        if (version >= VERSION_16_ALPHA1) {
            int easingType = r.readInt32();
            if (easingType == 0) {
                r.skip(12); // a, b, c
            } else {
                int isIndividual = r.readInt32();
                r.skip(isIndividual != 0 ? channels * 4 : 4);
            }
        } else {
            r.skip(12); // easingA, easingB, easingC
        }
    }

    private static List<ColorCurveParam.ColorStop> readGradientStops(EffekseerBinaryReader r) {
        int colorCount = r.readInt32();
        if (colorCount < 0 || colorCount > 64) {
            throw new IllegalArgumentException("Invalid Effekseer gradient colorCount: " + colorCount);
        }
        float[] cPos = new float[colorCount];
        float[] cR = new float[colorCount];
        float[] cG = new float[colorCount];
        float[] cB = new float[colorCount];
        for (int i = 0; i < colorCount; i++) {
            cPos[i] = r.readFloat();
            float red = r.readFloat();
            float green = r.readFloat();
            float blue = r.readFloat();
            float intensity = r.readFloat();
            cR[i] = red * intensity;
            cG[i] = green * intensity;
            cB[i] = blue * intensity;
        }
        int alphaCount = r.readInt32();
        if (alphaCount < 0 || alphaCount > 64) {
            throw new IllegalArgumentException("Invalid Effekseer gradient alphaCount: " + alphaCount);
        }
        float[] aPos = new float[alphaCount];
        float[] aVal = new float[alphaCount];
        for (int i = 0; i < alphaCount; i++) {
            aPos[i] = r.readFloat();
            aVal[i] = r.readFloat();
        }
        List<ColorCurveParam.ColorStop> stops = new ArrayList<>(Math.max(colorCount, 1));
        for (int i = 0; i < colorCount; i++) {
            float alpha = samplePiecewise(aPos, aVal, cPos[i], 1.0f);
            stops.add(new ColorCurveParam.ColorStop(Math.max(0f, Math.min(1f, cPos[i])), cR[i], cG[i], cB[i], alpha));
        }
        return List.copyOf(stops);
    }

    private static void skipGradient(EffekseerBinaryReader r) {
        readGradientStops(r);
    }

    private static float samplePiecewise(float[] xs, float[] ys, float x, float fallback) {
        if (xs.length == 0) return fallback;
        if (x <= xs[0]) return ys[0];
        for (int i = 1; i < xs.length; i++) {
            if (x <= xs[i]) {
                float span = xs[i] - xs[i - 1];
                float t = span > 1e-6f ? (x - xs[i - 1]) / span : 0f;
                return ys[i - 1] + (ys[i] - ys[i - 1]) * t;
            }
        }
        return ys[ys.length - 1];
    }

    private static void skipFCurveScalar(EffekseerBinaryReader r) {
        r.skip(1); // flags
        r.skip(4); // offsetType
        r.skip(8); // offsetMax, offsetMin
        int keyCount = r.readInt32();
        int valueCount = r.readInt32();
        if (keyCount < 0 || keyCount > 4096 || valueCount < 0 || valueCount > 65536) {
            throw new IllegalArgumentException("Invalid Effekseer FCurve counts: keys=" + keyCount + ", vals=" + valueCount);
        }
        r.skip(valueCount * 4);
    }

    private static void skipFCurveVector2D(EffekseerBinaryReader r) {
        skipFCurveScalar(r);
        skipFCurveScalar(r);
    }
}
