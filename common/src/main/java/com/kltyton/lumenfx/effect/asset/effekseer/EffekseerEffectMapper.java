package com.kltyton.lumenfx.effect.asset.effekseer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.ColorRgba;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.Vec3;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.AlphaBlend;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ColorCurveParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.CommonValues;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.EffectNode;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ForceFieldParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ModelData;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.NodeType;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.RendererCommon;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.RibbonData;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.RingData;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ScalingParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.SpawnShape;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.SpriteData;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.TrackData;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.TranslationParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.UvAnimation;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Translates a parsed {@link EffekseerPackage} into a standard LumenFX {@code format_version = 1}
 * effect {@link JsonObject} plus any inline procedural/loaded {@link StaticMeshAsset}s (from
 * {@code .efkmodel} and {@code EffectNodeRing} nodes), ready for {@code EffectJson.read(...)}.
 *
 * <p>All 60 FPS Effekseer frame timings are converted to seconds ({@code frames / 60.0}),
 * velocities to blocks/s, accelerations to blocks/s^2, and geometry scaled by {@code magnification}.</p>
 */
public final class EffekseerEffectMapper {
    public static final double EFFEKSEER_FPS = 60.0;
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Optional external resource resolver for textures, {@code .efkmodel}, {@code .efkcurve}, and {@code .efkmat}. */
    public interface AssetResolver {
        default @Nullable Identifier resolveTexture(String relativePath) { return null; }
        default @Nullable StaticMeshAsset resolveModel(String relativePath) { return null; }
        default EffekseerCurveLoader.@Nullable ParsedCurve resolveCurve(String relativePath) { return null; }
        default EffekseerMaterialInspector.@Nullable MaterialInfo resolveMaterial(String relativePath) { return null; }

        AssetResolver EMPTY = new AssetResolver() { };
    }

    public record MappedEffect(
            JsonObject effectJson,
            Map<Identifier, StaticMeshAsset> inlineMeshes,
            List<String> warnings,
            int mappedEmitterCount
    ) {
        public String toPrettyJson() {
            return PRETTY_GSON.toJson(effectJson);
        }
    }

    public static MappedEffect map(EffekseerPackage pkg, String effectIdPath) {
        return map(pkg, effectIdPath, AssetResolver.EMPTY);
    }

    public static MappedEffect map(EffekseerPackage pkg, String effectIdPath, @Nullable AssetResolver resolver) {
        AssetResolver res = resolver != null ? resolver : AssetResolver.EMPTY;
        List<String> warnings = new ArrayList<>(pkg.parseWarnings());
        Map<Identifier, StaticMeshAsset> inlineMeshes = new LinkedHashMap<>();

        JsonObject root = new JsonObject();
        root.addProperty("format_version", 1);

        JsonObject materials = new JsonObject();
        JsonArray emitters = new JsonArray();

        String safeBase = sanitizeIdSegment(effectIdPath == null || effectIdPath.isBlank() ? "effekseer" : effectIdPath);
        int[] ordinal = {0};

        traverseNode(pkg, pkg.root(), safeBase, res, Vec3.ZERO, 0.0,
                materials, emitters, inlineMeshes, warnings, ordinal);

        if (emitters.isEmpty()) {
            warnings.add("Effekseer package contained no rendered visual nodes; synthesized fallback sprite emitter");
            materials.add("efk_fallback", buildFallbackMaterial());
            emitters.add(buildFallbackEmitter(safeBase + "_fallback", "efk_fallback"));
        }

        root.add("materials", materials);
        root.add("emitters", emitters);

        float[] lods = pkg.lodDistances();
        if (lods.length >= 3 && (lods[0] > 0f || lods[1] > 0f || lods[2] > 0f)) {
            JsonObject lodObj = new JsonObject();
            JsonArray distArr = new JsonArray();
            distArr.add(lods[0]);
            distArr.add(lods[1]);
            distArr.add(lods[2]);
            lodObj.add("distances", distArr);
            root.add("lod", lodObj);
        }

        JsonObject meta = new JsonObject();
        meta.addProperty("from_efkefc", pkg.fromEfkEfcContainer());
        meta.addProperty("container_version", pkg.containerVersion());
        meta.addProperty("binary_version", pkg.binaryVersion());
        meta.addProperty("magnification", pkg.magnification());
        meta.addProperty("default_random_seed", pkg.defaultRandomSeed());
        JsonArray dynArr = new JsonArray();
        for (float v : pkg.dynamicInputs()) dynArr.add(v);
        meta.add("dynamic_inputs", dynArr);
        if (pkg.culling().enabled()) {
            JsonObject cull = new JsonObject();
            cull.addProperty("radius", pkg.culling().radius());
            cull.add("center", vec3Array(pkg.culling().center().x(), pkg.culling().center().y(), pkg.culling().center().z()));
            meta.add("culling_sphere", cull);
        }
        JsonArray warnArr = new JsonArray();
        warnings.forEach(warnArr::add);
        meta.add("warnings", warnArr);
        root.add("effekseer_metadata", meta);

        return new MappedEffect(root, Map.copyOf(inlineMeshes), List.copyOf(warnings), emitters.size());
    }

    private static void traverseNode(
            EffekseerPackage pkg,
            EffectNode node,
            String safeBase,
            AssetResolver resolver,
            Vec3 inheritedOffset,
            double inheritedDelaySec,
            JsonObject materials,
            JsonArray emitters,
            Map<Identifier, StaticMeshAsset> inlineMeshes,
            List<String> warnings,
            int[] ordinal
    ) {
        float mag = pkg.magnification();
        Vec3 localOffset = midVec3(node.translation().positionMin(), node.translation().positionMax()).scale(mag);
        Vec3 totalOffset = inheritedOffset.add(localOffset);
        double nodeDelaySec = inheritedDelaySec;
        if (node.commonValues() != null) {
            nodeDelaySec += Math.max(0.0, node.commonValues().generationTimeOffsetFrames().mid() / EFFEKSEER_FPS);
        }

        boolean isVisual = node.rendered()
                && node.type() != NodeType.ROOT
                && node.type() != NodeType.NONE;

        if (isVisual) {
            int idx = ordinal[0]++;
            String matKey = "efk_mat_" + idx;
            String emitterName = "efk_" + node.type().name().toLowerCase(Locale.ROOT) + "_" + idx;

            JsonObject matObj = buildMaterial(pkg, node, resolver, warnings);
            materials.add(matKey, matObj);

            JsonObject emObj = buildEmitter(pkg, node, emitterName, matKey, safeBase, idx,
                    totalOffset, nodeDelaySec, resolver, inlineMeshes, warnings);
            emitters.add(emObj);
        }

        for (EffectNode child : node.children()) {
            traverseNode(pkg, child, safeBase, resolver, totalOffset, nodeDelaySec,
                    materials, emitters, inlineMeshes, warnings, ordinal);
        }
    }

    private static JsonObject buildMaterial(
            EffekseerPackage pkg,
            EffectNode node,
            AssetResolver resolver,
            List<String> warnings
    ) {
        RendererCommon rc = node.rendererCommon();
        JsonObject mat = new JsonObject();

        Identifier resolvedTex = null;
        if (rc.colorTextureIndex() >= 0 && rc.colorTextureIndex() < pkg.colorTextures().size()) {
            String relPath = pkg.colorTextures().get(rc.colorTextureIndex());
            if (relPath != null && !relPath.isBlank()) {
                resolvedTex = resolver.resolveTexture(relPath);
                if (resolvedTex == null) {
                    warnings.add("Effekseer texture not found in resource pack (using untextured fallback): " + relPath);
                }
            }
        }
        if (rc.materialType() == 128 && rc.materialIndex() >= 0 && rc.materialIndex() < pkg.materials().size()) {
            String matPath = pkg.materials().get(rc.materialIndex());
            EffekseerMaterialInspector.MaterialInfo info = resolver.resolveMaterial(matPath);
            if (info != null) {
                if (info.hasRefraction()) {
                    mat.addProperty("scene_color", true);
                }
                if (info.lit()) {
                    mat.addProperty("lit", true);
                }
            } else {
                warnings.add("Missing or invalid Effekseer material: " + matPath);
            }
        }

        if (resolvedTex != null) {
            mat.addProperty("fragment_shader", "lumenfx:core/effect");
            JsonObject textures = new JsonObject();
            textures.addProperty("Sampler0", resolvedTex.toString());
            mat.add("textures", textures);
        } else {
            mat.addProperty("fragment_shader", "lumenfx:core/color");
        }

        AlphaBlend blend = rc.alphaBlend();
        switch (blend) {
            case OPACITY -> {
                mat.addProperty("blend", "opaque");
                mat.addProperty("depth_write", rc.zWrite());
            }
            case BLEND -> {
                mat.addProperty("blend", "alpha");
                mat.addProperty("depth_write", rc.zWrite());
            }
            case ADD -> {
                mat.addProperty("blend", "additive");
                mat.addProperty("depth_write", false);
            }
            case SUB -> {
                mat.addProperty("blend", "additive");
                mat.addProperty("blend_op", "reverse_subtract");
                mat.addProperty("depth_write", false);
            }
            case MUL -> {
                mat.addProperty("blend", "modulate");
                mat.addProperty("depth_write", false);
            }
        }

        mat.addProperty("depth_test", rc.zTest());
        boolean cull = node.model() != null && node.model().culling() != 2;
        mat.addProperty("cull", cull);

        if (node.softParticleDistance() > 0.001f) {
            mat.addProperty("soft_particles", true);
            mat.addProperty("soft_fade_distance", node.softParticleDistance() * pkg.magnification());
        }
        if (rc.emissiveScaling() > 1.01f) {
            mat.addProperty("hdr", true);
            mat.addProperty("emissive_scale", rc.emissiveScaling());
        }
        return mat;
    }

    private static JsonObject buildEmitter(
            EffekseerPackage pkg,
            EffectNode node,
            String emitterName,
            String matKey,
            String safeBase,
            int ordinal,
            Vec3 worldOffset,
            double delaySec,
            AssetResolver resolver,
            Map<Identifier, StaticMeshAsset> inlineMeshes,
            List<String> warnings
    ) {
        float mag = pkg.magnification();
        CommonValues cv = node.commonValues();
        RendererCommon rc = node.rendererCommon();
        TranslationParam tr = node.translation();
        ScalingParam sc = node.scaling();

        double lifeMin = cv != null ? Math.max(0.05, Math.min(cv.lifeFrames().min(), cv.lifeFrames().max()) / EFFEKSEER_FPS) : 1.0;
        double lifeMax = cv != null ? Math.max(lifeMin, Math.max(cv.lifeFrames().min(), cv.lifeFrames().max()) / EFFEKSEER_FPS) : 1.0;
        double lifeMid = 0.5 * (lifeMin + lifeMax);

        int maxGen = cv != null ? cv.maxGeneration() : 16;
        boolean infinite = cv != null && cv.infiniteGeneration();
        double genTimeFrames = cv != null ? Math.max(0.0, cv.generationTimeFrames().mid()) : 1.0;
        double burstMin = cv != null ? Math.max(1, Math.min(cv.burstCount().min(), cv.burstCount().max())) : 1;
        double burstMax = cv != null ? Math.max(burstMin, Math.max(cv.burstCount().min(), cv.burstCount().max())) : 1;
        double burstMid = 0.5 * (burstMin + burstMax);

        double intervalSec = genTimeFrames / EFFEKSEER_FPS;
        boolean singleShotBurst = !infinite && (maxGen <= 1 || intervalSec <= 1e-4);

        double duration;
        double rate;
        JsonArray bursts = new JsonArray();
        if (singleShotBurst) {
            duration = Math.max(0.25, lifeMax);
            rate = 0.0;
            JsonObject b = new JsonObject();
            b.addProperty("time", 0.0);
            b.addProperty("min", Math.max(1, (int) Math.round(maxGen * burstMin)));
            b.addProperty("max", Math.max(1, (int) Math.round(maxGen * burstMax)));
            b.addProperty("cycles", 1);
            bursts.add(b);
        } else {
            rate = Math.min(2000.0, (EFFEKSEER_FPS / Math.max(0.25, genTimeFrames)) * burstMid);
            duration = infinite ? Math.max(1.0, lifeMax) : Math.max(0.1, maxGen * intervalSec + 0.05);
        }

        JsonObject em = new JsonObject();
        em.addProperty("name", emitterName);
        em.addProperty("material", matKey);
        boolean localSpace = cv != null && cv.translationBindType() == 2; // Always follow parent
        em.addProperty("local_space", localSpace);
        em.addProperty("delay", Math.max(0.0, delaySec));
        em.addProperty("duration", duration);
        em.addProperty("loop", infinite);
        em.addProperty("max_particles", Math.max(16, Math.min(8192, infinite ? 512 : (int) Math.ceil(maxGen * burstMax) + 16)));
        em.addProperty("rate", rate);
        if (!bursts.isEmpty()) em.add("bursts", bursts);
        em.add("lifetime", scalarRange(lifeMin, lifeMax));
        em.addProperty("sort_order", node.renderingPriority());

        // Scale & dimensions
        Vec3 baseScale = midVec3(sc.scaleMin(), sc.scaleMax());
        float avgScale = Math.max(0.01f, (Math.abs(baseScale.x()) + Math.abs(baseScale.y()) + Math.abs(baseScale.z())) / 3.0f);

        ColorCurveParam colorParam = ColorCurveParam.WHITE;
        switch (node.type()) {
            case SPRITE -> {
                SpriteData sd = node.sprite();
                em.addProperty("renderer", "sprite");
                float w = (sd != null ? sd.width() : 1.0f) * Math.max(0.01f, Math.abs(baseScale.x())) * mag;
                float h = (sd != null ? sd.height() : 1.0f) * Math.max(0.01f, Math.abs(baseScale.y())) * mag;
                em.addProperty("width", Math.max(0.02, w));
                em.addProperty("height", Math.max(0.02, h));
                if (sd != null) colorParam = sd.allColor();
            }
            case RIBBON -> {
                RibbonData rd = node.ribbon();
                em.addProperty("renderer", "ribbon");
                float w = (rd != null ? Math.abs(rd.rightPos() - rd.leftPos()) : 1.0f) * avgScale * mag;
                em.addProperty("width", Math.max(0.02, w));
                em.addProperty("height", Math.max(0.02, w));
                JsonObject ribbon = new JsonObject();
                ribbon.addProperty("tension", rd != null && rd.splineDivision() > 1 ? 0.5 : 0.0);
                ribbon.addProperty("tessellation_mode", "Automatic");
                em.add("ribbon", ribbon);
                if (rd != null) colorParam = rd.allColor();
            }
            case TRACK -> {
                TrackData td = node.track();
                em.addProperty("renderer", "ribbon");
                float w = (td != null ? td.sizeMiddle() : 1.0f) * avgScale * mag;
                em.addProperty("width", Math.max(0.02, w));
                em.addProperty("height", Math.max(0.02, w));
                JsonObject ribbon = new JsonObject();
                ribbon.addProperty("tension", td != null && td.splineDivision() > 1 ? 0.5 : 0.0);
                ribbon.addProperty("tessellation_mode", "Automatic");
                em.add("ribbon", ribbon);
                if (td != null) colorParam = td.centerColor();
            }
            case RING -> {
                RingData rg = node.ring();
                em.addProperty("renderer", "mesh");
                em.addProperty("width", Math.max(0.05, avgScale * mag));
                em.addProperty("height", Math.max(0.05, avgScale * mag));
                Identifier ringMeshId = Identifier.fromNamespaceAndPath("lumenfx",
                        "effekseer_inline/" + safeBase + "/ring_" + ordinal);
                StaticMeshAsset ringAsset = rg != null
                        ? EffekseerModelLoader.buildRingAsset(
                                rg.vertexCount(),
                                rg.outerRadius() * mag, rg.outerY() * mag,
                                rg.innerRadius() * mag, rg.innerY() * mag,
                                rg.centerRatio(), rg.viewingAngleDeg(),
                                rg.outerColor().startColor(), rg.centerColor().startColor(), rg.innerColor().startColor())
                        : EffekseerModelLoader.buildRingAsset(16, 1.0f * mag, 0f, 0.5f * mag, 0f, 0.5f, 360f,
                                ColorRgba.WHITE, ColorRgba.WHITE, ColorRgba.WHITE);
                inlineMeshes.put(ringMeshId, ringAsset);
                em.add("mesh", buildMeshBlock(ringMeshId, matKey, baseScale));
                if (rg != null) colorParam = rg.centerColor();
            }
            case MODEL -> {
                ModelData md = node.model();
                em.addProperty("renderer", "mesh");
                em.addProperty("width", Math.max(0.05, avgScale * mag));
                em.addProperty("height", Math.max(0.05, avgScale * mag));
                Identifier meshId = Identifier.fromNamespaceAndPath("lumenfx",
                        "effekseer_inline/" + safeBase + "/model_" + ordinal);
                StaticMeshAsset resolvedModel = null;
                if (md != null && md.mode() == 0 && md.modelIndex() >= 0 && md.modelIndex() < pkg.models().size()) {
                    String modelRel = pkg.models().get(md.modelIndex());
                    resolvedModel = resolver.resolveModel(modelRel);
                    if (resolvedModel == null) {
                        warnings.add("Effekseer .efkmodel not found (using fallback mesh): " + modelRel);
                    }
                }
                inlineMeshes.put(meshId, resolvedModel != null ? resolvedModel : EffekseerModelLoader.buildFallbackMeshAsset());
                Vec3 modelScale = baseScale.scale(mag);
                em.add("mesh", buildMeshBlock(meshId, matKey, modelScale));
                if (md != null) colorParam = md.allColor();
            }
            default -> {
                em.addProperty("renderer", "sprite");
                em.addProperty("width", Math.max(0.05, avgScale * mag));
                em.addProperty("height", Math.max(0.05, avgScale * mag));
            }
        }

        // Size over life from ScalingParam (easing or velocity)
        if (sc.hasEndScale()) {
            Vec3 endS = midVec3(sc.endScaleMin(), sc.endScaleMax());
            float endAvg = Math.max(0.001f, (Math.abs(endS.x()) + Math.abs(endS.y()) + Math.abs(endS.z())) / 3.0f);
            float ratio = Math.max(0.01f, endAvg / Math.max(0.01f, avgScale));
            em.add("size_over_life", linearCurve(1.0, ratio));
        } else {
            Vec3 sv = midVec3(sc.velocityMin(), sc.velocityMax());
            float svAvg = (sv.x() + sv.y() + sv.z()) / 3.0f;
            if (Math.abs(svAvg) > 1e-4f) {
                double endFactor = Math.max(0.01, 1.0 + (svAvg * EFFEKSEER_FPS * lifeMid) / Math.max(0.01, avgScale));
                em.add("size_over_life", linearCurve(1.0, endFactor));
            }
        }

        // Velocity & acceleration (Effekseer units/frame -> blocks/s and blocks/s^2)
        double velScale = (tr.type() == 2) ? (mag / Math.max(0.05, lifeMid)) : (EFFEKSEER_FPS * mag);
        double vxMin = Math.min(tr.velocityMin().x(), tr.velocityMax().x()) * velScale;
        double vyMin = Math.min(tr.velocityMin().y(), tr.velocityMax().y()) * velScale;
        double vzMin = Math.min(tr.velocityMin().z(), tr.velocityMax().z()) * velScale;
        double vxMax = Math.max(tr.velocityMin().x(), tr.velocityMax().x()) * velScale;
        double vyMax = Math.max(tr.velocityMin().y(), tr.velocityMax().y()) * velScale;
        double vzMax = Math.max(tr.velocityMin().z(), tr.velocityMax().z()) * velScale;
        em.add("velocity_min", vec3Array(vxMin, vyMin, vzMin));
        em.add("velocity_max", vec3Array(vxMax, vyMax, vzMax));

        double accScale = EFFEKSEER_FPS * EFFEKSEER_FPS * mag;
        Vec3 accMid = midVec3(tr.accelerationMin(), tr.accelerationMax());
        double ax = accMid.x() * accScale;
        double ay = accMid.y() * accScale;
        double az = accMid.z() * accScale;
        double drag = 0.0;
        double turbStrength = 0.0;
        double turbFreq = 1.0;

        for (ForceFieldParam ff : node.forceFields()) {
            switch (ff.type()) {
                case 6 -> { // Gravity
                    ax += ff.gravity().x() * accScale * ff.power();
                    ay += ff.gravity().y() * accScale * ff.power();
                    az += ff.gravity().z() * accScale * ff.power();
                }
                case 2 -> { // Wind (default +Z rotated by field rotation)
                    double yaw = ff.rotation().y();
                    ax += Math.sin(yaw) * ff.power() * accScale * 0.25;
                    az += Math.cos(yaw) * ff.power() * accScale * 0.25;
                }
                case 5 -> drag += Math.max(0.0, ff.power() * EFFEKSEER_FPS); // Drag
                case 4 -> { // Turbulence
                    turbStrength += Math.abs(ff.turbulenceStrength() * ff.power()) * mag;
                    if (ff.turbulenceScale() > 1e-4f) turbFreq = Math.max(0.1, ff.turbulenceScale());
                }
                case 3 -> turbStrength += Math.abs(ff.power()) * mag * 0.5; // Vortex swirl approximation
                default -> { }
            }
        }
        em.add("acceleration", vec3Array(ax, ay, az));
        if (drag > 0.0) em.addProperty("drag", Math.min(20.0, drag));
        if (turbStrength > 1e-4) {
            JsonObject noise = new JsonObject();
            noise.add("strength", vec3Array(turbStrength, turbStrength, turbStrength));
            noise.addProperty("frequency", turbFreq);
            em.add("noise", noise);
        }

        // NURBS curve motion -> velocity_over_life curve
        if (tr.type() == 4 && tr.nurbsCurveIndex() >= 0 && tr.nurbsCurveIndex() < pkg.curves().size()) {
            String curveRel = pkg.curves().get(tr.nurbsCurveIndex());
            EffekseerCurveLoader.ParsedCurve curve = resolver.resolveCurve(curveRel);
            if (curve != null) {
                em.add("velocity_over_life", sampleNurbsVelocity(curve, tr.nurbsScale() * mag, lifeMid));
            } else {
                warnings.add("Effekseer .efkcurve not found: " + curveRel);
            }
        }

        // Rotation (Z-axis spin for sprites)
        Vec3 rotMid = midVec3(node.rotation().rotationMin(), node.rotation().rotationMax());
        Vec3 angVelMid = midVec3(node.rotation().angularVelocityMin(), node.rotation().angularVelocityMax());
        if (Math.abs(rotMid.z()) > 1e-5f) em.addProperty("rotation", rotMid.z());
        if (Math.abs(angVelMid.z()) > 1e-5f) em.addProperty("angular_velocity", angVelMid.z() * EFFEKSEER_FPS);

        // Spawn shape + inherited offset
        em.add("shape", buildShape(node.spawnShape(), worldOffset, mag));

        // Flipbook UV atlas animation
        UvAnimation uv = rc.uv();
        if (uv.type() == 2 && (uv.countX() > 1 || uv.countY() > 1)) {
            int cols = Math.max(1, uv.countX());
            int rows = Math.max(1, uv.countY());
            int totalFrames = cols * rows;
            em.addProperty("atlas_columns", cols);
            em.addProperty("atlas_rows", rows);
            double startF = Math.max(0, Math.min(totalFrames - 1, uv.startFrameMin()));
            em.add("atlas_frame", linearCurve(startF, totalFrames - 1));
        }

        // Color & FadeIn/FadeOut
        em.add("color", buildColorFunction(colorParam, rc, lifeMid));
        return em;
    }

    private static JsonObject buildMeshBlock(Identifier meshId, String matKey, Vec3 scale) {
        JsonObject mesh = new JsonObject();
        JsonArray entries = new JsonArray();
        JsonObject entry = new JsonObject();
        entry.addProperty("asset", meshId.toString());
        entry.add("scale", vec3Array(
                Math.max(0.01, Math.abs(scale.x())),
                Math.max(0.01, Math.abs(scale.y())),
                Math.max(0.01, Math.abs(scale.z()))));
        JsonArray mats = new JsonArray();
        JsonObject matBinding = new JsonObject();
        matBinding.addProperty("default_material", matKey);
        mats.add(matBinding);
        entry.add("materials", mats);
        entries.add(entry);
        mesh.add("entries", entries);
        return mesh;
    }

    private static JsonObject buildShape(SpawnShape shape, Vec3 worldOffset, float mag) {
        JsonObject out = new JsonObject();
        switch (shape.type()) {
            case 1 -> { // SPHERE
                out.addProperty("type", "sphere");
                double rad = Math.max(0.0, 0.5 * (Math.abs(shape.radiusMin()) + Math.abs(shape.radiusMax())) * mag);
                out.add("size", vec3Array(rad, rad, rad));
            }
            case 3 -> { // CIRCLE
                out.addProperty("type", "circle");
                double rad = Math.max(0.0, 0.5 * (Math.abs(shape.radiusMin()) + Math.abs(shape.radiusMax())) * mag);
                out.add("size", vec3Array(rad, rad, 0.0));
            }
            case 4 -> { // LINE
                out.addProperty("type", "edge");
                double dx = shape.lineEnd().x() - shape.lineStart().x();
                double dy = shape.lineEnd().y() - shape.lineStart().y();
                double dz = shape.lineEnd().z() - shape.lineStart().z();
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz) * mag;
                out.add("size", vec3Array(Math.max(0.0, len), 0.0, 0.0));
            }
            default -> {
                double sx = Math.abs(shape.pointMax().x() - shape.pointMin().x()) * 0.5 * mag;
                double sy = Math.abs(shape.pointMax().y() - shape.pointMin().y()) * 0.5 * mag;
                double sz = Math.abs(shape.pointMax().z() - shape.pointMin().z()) * 0.5 * mag;
                if (sx > 1e-4 || sy > 1e-4 || sz > 1e-4) {
                    out.addProperty("type", "box");
                    out.add("size", vec3Array(sx, sy, sz));
                } else {
                    out.addProperty("type", "point");
                }
            }
        }
        Vec3 pointCenter = midVec3(shape.pointMin(), shape.pointMax()).scale(mag);
        Vec3 totalPos = worldOffset.add(pointCenter);
        if (Math.abs(totalPos.x()) > 1e-4f || Math.abs(totalPos.y()) > 1e-4f || Math.abs(totalPos.z()) > 1e-4f) {
            JsonObject unity = new JsonObject();
            unity.add("position", vec3Array(totalPos.x(), totalPos.y(), totalPos.z()));
            unity.add("rotation", vec4Array(0.0, 0.0, 0.0, 1.0));
            out.add("unity", unity);
        }
        return out;
    }

    private static JsonObject buildColorFunction(ColorCurveParam color, RendererCommon rc, double lifeSec) {
        double fadeInT = rc.fadeInEnabled() ? Math.max(0.0, Math.min(0.49, (rc.fadeInFrames() / EFFEKSEER_FPS) / Math.max(0.05, lifeSec))) : 0.0;
        double fadeOutT = rc.fadeOutEnabled() ? Math.max(0.0, Math.min(0.49, (rc.fadeOutFrames() / EFFEKSEER_FPS) / Math.max(0.05, lifeSec))) : 0.0;

        List<double[]> stops = new ArrayList<>();
        if (!color.stops().isEmpty()) {
            for (ColorCurveParam.ColorStop s : color.stops()) {
                double a = s.a() * fadeMultiplier(s.time(), fadeInT, fadeOutT);
                stops.add(new double[] {s.time(), s.r(), s.g(), s.b(), a});
            }
        } else {
            ColorRgba c0 = color.startColor();
            ColorRgba c1 = color.hasEndColor() ? color.endColor() : c0;
            if (fadeInT > 1e-3) {
                stops.add(new double[] {0.0, c0.rf(), c0.gf(), c0.bf(), 0.0});
                stops.add(new double[] {fadeInT, lerp(c0.rf(), c1.rf(), fadeInT), lerp(c0.gf(), c1.gf(), fadeInT),
                        lerp(c0.bf(), c1.bf(), fadeInT), lerp(c0.af(), c1.af(), fadeInT)});
            } else {
                stops.add(new double[] {0.0, c0.rf(), c0.gf(), c0.bf(), c0.af()});
            }
            if (fadeOutT > 1e-3) {
                double tOut = 1.0 - fadeOutT;
                stops.add(new double[] {tOut, lerp(c0.rf(), c1.rf(), tOut), lerp(c0.gf(), c1.gf(), tOut),
                        lerp(c0.bf(), c1.bf(), tOut), lerp(c0.af(), c1.af(), tOut)});
                stops.add(new double[] {1.0, c1.rf(), c1.gf(), c1.bf(), 0.0});
            } else {
                stops.add(new double[] {1.0, c1.rf(), c1.gf(), c1.bf(), c1.af()});
            }
        }

        JsonObject obj = new JsonObject();
        JsonArray arr = new JsonArray();
        for (double[] s : stops) {
            JsonObject stop = new JsonObject();
            stop.addProperty("time", s[0]);
            JsonArray rgba = new JsonArray();
            rgba.add(s[1]);
            rgba.add(s[2]);
            rgba.add(s[3]);
            rgba.add(s[4]);
            stop.add("color", rgba);
            arr.add(stop);
        }
        obj.add("stops", arr);
        return obj;
    }

    private static double fadeMultiplier(double t, double fadeInT, double fadeOutT) {
        double m = 1.0;
        if (fadeInT > 1e-3 && t < fadeInT) m *= Math.max(0.0, t / fadeInT);
        if (fadeOutT > 1e-3 && t > 1.0 - fadeOutT) m *= Math.max(0.0, (1.0 - t) / fadeOutT);
        return m;
    }

    private static JsonArray sampleNurbsVelocity(EffekseerCurveLoader.ParsedCurve curve, double scale, double lifeSec) {
        int samples = 6;
        double dt = Math.max(0.05, lifeSec) / (samples - 1);
        JsonArray xKeys = new JsonArray();
        JsonArray yKeys = new JsonArray();
        JsonArray zKeys = new JsonArray();
        Vec3[] pts = new Vec3[samples];
        for (int i = 0; i < samples; i++) {
            pts[i] = curve.sample((double) i / (samples - 1));
        }
        for (int i = 0; i < samples; i++) {
            int a = Math.max(0, i - 1);
            int b = Math.min(samples - 1, i + 1);
            double span = (b - a) * dt;
            double vx = ((pts[b].x() - pts[a].x()) * scale) / span;
            double vy = ((pts[b].y() - pts[a].y()) * scale) / span;
            double vz = ((pts[b].z() - pts[a].z()) * scale) / span;
            double t = (double) i / (samples - 1);
            xKeys.add(curveKey(t, vx));
            yKeys.add(curveKey(t, vy));
            zKeys.add(curveKey(t, vz));
        }
        JsonArray channels = new JsonArray();
        channels.add(wrapCurve(xKeys));
        channels.add(wrapCurve(yKeys));
        channels.add(wrapCurve(zKeys));
        return channels;
    }

    private static JsonObject buildFallbackMaterial() {
        JsonObject mat = new JsonObject();
        mat.addProperty("fragment_shader", "lumenfx:core/color");
        mat.addProperty("blend", "additive");
        mat.addProperty("depth_test", true);
        mat.addProperty("depth_write", false);
        mat.addProperty("cull", false);
        return mat;
    }

    private static JsonObject buildFallbackEmitter(String name, String matKey) {
        JsonObject em = new JsonObject();
        em.addProperty("name", name);
        em.addProperty("renderer", "sprite");
        em.addProperty("material", matKey);
        em.addProperty("duration", 1.5);
        em.addProperty("loop", false);
        em.addProperty("max_particles", 64);
        em.addProperty("rate", 16.0);
        em.addProperty("lifetime", 1.0);
        em.addProperty("width", 0.4);
        em.addProperty("height", 0.4);
        em.add("color", vec4Array(1.0, 1.0, 1.0, 1.0));
        return em;
    }

    private static JsonObject scalarRange(double min, double max) {
        if (Math.abs(max - min) < 1e-5) {
            JsonObject k = new JsonObject();
            k.addProperty("min", min);
            k.addProperty("max", min);
            return k;
        }
        JsonObject obj = new JsonObject();
        obj.addProperty("min", min);
        obj.addProperty("max", max);
        return obj;
    }

    private static JsonObject linearCurve(double start, double end) {
        JsonArray keys = new JsonArray();
        keys.add(curveKey(0.0, start));
        keys.add(curveKey(1.0, end));
        return wrapCurve(keys);
    }

    private static JsonObject curveKey(double time, double value) {
        JsonObject key = new JsonObject();
        key.addProperty("time", time);
        key.addProperty("value", value);
        key.addProperty("interpolation", "linear");
        return key;
    }

    private static JsonObject wrapCurve(JsonArray keys) {
        JsonObject c = new JsonObject();
        c.add("keys", keys);
        c.addProperty("pre_wrap", "clamp");
        c.addProperty("post_wrap", "clamp");
        return c;
    }

    private static JsonArray vec3Array(double x, double y, double z) {
        JsonArray arr = new JsonArray();
        arr.add(Double.isFinite(x) ? x : 0.0);
        arr.add(Double.isFinite(y) ? y : 0.0);
        arr.add(Double.isFinite(z) ? z : 0.0);
        return arr;
    }

    private static JsonArray vec4Array(double r, double g, double b, double a) {
        JsonArray arr = new JsonArray();
        arr.add(r);
        arr.add(g);
        arr.add(b);
        arr.add(a);
        return arr;
    }

    private static Vec3 midVec3(Vec3 a, Vec3 b) {
        return new Vec3(0.5f * (a.x() + b.x()), 0.5f * (a.y() + b.y()), 0.5f * (a.z() + b.z()));
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static String sanitizeIdSegment(String raw) {
        String lower = raw.replace('\\', '/').toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '/' || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String out = sb.toString().replaceAll("/+", "/");
        while (out.startsWith("/")) out = out.substring(1);
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out.isEmpty() ? "effekseer" : out;
    }
}
