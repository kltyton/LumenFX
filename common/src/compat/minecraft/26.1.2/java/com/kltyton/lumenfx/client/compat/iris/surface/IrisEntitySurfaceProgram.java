package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;

import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.compat.iris.state.LegacyIrisSurfaceGlState;
import java.util.BitSet;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;
import net.minecraft.resources.Identifier;

/** Runtime uniform and mask-texture bindings for Iris entity shaders on direct-GL targets. */
public final class IrisEntitySurfaceProgram {
    private static final Int2ObjectOpenHashMap<Program> PROGRAMS = new Int2ObjectOpenHashMap<>();
    private static Program active;
    private static long currentFrame;
    private IrisEntitySurfaceProgram() { }

    public static void beginFrame(long frameId) { currentFrame = frameId; }
    public static boolean hasPatchedEntityPrograms() { return !PROGRAMS.isEmpty(); }

    public static void registerProgram(int id) {
        if (id <= 0) return;
        int enabled = GL20C.glGetUniformLocation(id, "lfxSurf_Active");
        if (enabled < 0) return;
        Program p = new Program(id);
        p.active = enabled;
        p.contacts = loc(id, "lfxSurf_Contacts[0]");
        p.state0 = loc(id, "lfxSurf_State0"); p.state1 = loc(id, "lfxSurf_State1");
        p.wet = loc(id, "lfxSurf_WetParams"); p.drop0 = loc(id, "lfxSurf_DropParams0");
        p.drop1 = loc(id, "lfxSurf_DropParams1"); p.mode = loc(id, "lfxSurf_ModeParams");
        p.preset = loc(id, "lfxSurf_MaterialPreset"); p.presetParams = loc(id, "lfxSurf_MaterialPresetParams");
        p.accentParams = loc(id, "lfxSurf_MaterialPresetAccentParams"); p.atlasParams = loc(id, "lfxSurf_AtlasParams");
        p.ue5 = loc(id, "lfxSurf_Ue5Params"); p.ue5Tint = loc(id, "lfxSurf_Ue5Tint");
        p.ue5Surface = loc(id, "lfxSurf_Ue5Surface"); p.ue5Coat = loc(id, "lfxSurf_Ue5Coat");
        p.viewParams = loc(id, "lfxSurf_ViewParams"); p.viewUp = loc(id, "lfxSurf_ViewUp");
        p.viewSun = loc(id, "lfxSurf_ViewSun"); p.projInv = loc(id, "lfxSurf_ProjInv");
        p.viewToWorld = loc(id, "lfxSurf_ViewToWorld"); p.spriteRect = loc(id, "lfxSurf_SpriteRect");
        p.sunPosition = loc(id, "sunPosition"); p.shadowLightPosition = loc(id, "shadowLightPosition");
        p.merge = loc(id, "lfxSurf_MergeParams"); p.entityBounds = loc(id, "lfxSurf_EntityBounds");
        p.soak = loc(id, "lfxSurf_SoakState");
        p.zones = sampler(id, "lfxSurf_ZonesTex"); p.spec = sampler(id, "lfxSurf_SpecTex");
        p.normal = sampler(id, "lfxSurf_NormalTex"); p.flow = sampler(id, "lfxSurf_FlowTex");
        p.albedoUnit = samplerUnit(id, "Sampler0", "iris_Sampler0", "tex", "gtexture", "texture", "gcolor", "colortex0", "u_MainSampler");
        p.units = allocateMaskUnits(id);
        if (p.units.length == 4) {
            int previousProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
            GL20C.glUseProgram(id);
            GL20C.glUniform1i(p.zones, p.units[0]); GL20C.glUniform1i(p.spec, p.units[1]);
            GL20C.glUniform1i(p.normal, p.units[2]); GL20C.glUniform1i(p.flow, p.units[3]);
            GL20C.glUseProgram(previousProgram);
        }
        PROGRAMS.put(id, p);
    }

    /** Called after Iris has applied its shader and bound the actual material samplers. */
    public static void beginDraw(int programId) {
        Program p = PROGRAMS.get(programId);
        if (p == null) return;
        int unit = p.albedoUnit < 0 ? 0 : p.albedoUnit;
        beginDraw(programId, LegacyIrisSurfaceGlState.boundTexture(unit), 0.0f, 0.0f, 1.0f, 1.0f);
    }

    /** Called by render-pass targets with the exact albedo view bound for this draw. */
    public static void beginDraw(int programId, int albedoId) {
        beginDraw(programId, albedoId, 0.0f, 0.0f, 1.0f, 1.0f);
    }

    /** Called when the draw source is an atlas sprite; UVs are exact normalized bounds from the submitted sprite. */
    public static void beginDraw(int programId, int albedoId, float spriteU, float spriteV,
            float spriteWidth, float spriteHeight) {
        beginDraw(programId, albedoId, EntitySurfaceCoordinator.lookupRenderBinding(albedoId),
                spriteU, spriteV, spriteWidth, spriteHeight);
    }

    /** Resolves atlas submissions by the entity and source texture observed at the actual sprite draw site. */
    public static void beginSpriteDraw(int programId, int entityId, Identifier sourceTexture,
            float spriteU, float spriteV, float spriteWidth, float spriteHeight) {
        beginDraw(programId, 0, EntitySurfaceCoordinator.lookupSpriteRenderBinding(entityId, sourceTexture),
                spriteU, spriteV, spriteWidth, spriteHeight);
    }

    private static void beginDraw(int programId, int expectedAlbedoId, DynamicSurfaceRenderBinding binding,
            float spriteU, float spriteV, float spriteWidth, float spriteHeight) {
        if (active != null) endDraw();
        Program p = PROGRAMS.get(programId);
        if (p == null || p.units.length != 4) return;
        if (binding == null || (expectedAlbedoId > 0 && binding.albedoGlId() != expectedAlbedoId)) {
            GL20C.glUseProgram(programId); GL20C.glUniform1i(p.active, 0);
            return;
        }
        EntitySurfaceProfile profile = binding.profile();
        if (profile == null) {
            GL20C.glUseProgram(programId); GL20C.glUniform1i(p.active, 0);
            return;
        }
        GL20C.glUseProgram(programId);
        GL20C.glUniform1i(p.active, 1);
        if (p.contacts >= 0 && binding.hasPerEntityBounds()) {
            GL20C.glUniform4fv(p.contacts, WorldSurfaceOverlayRuntime.entityContactPaths(binding.entityId()));
        }
        GL20C.glUniform4f(p.state0, binding.wetness(), binding.rainExposure(), binding.submersion(), binding.dropletActivity());
        GL20C.glUniform4f(p.state1, binding.sheenBoost(), binding.frostLevel(), binding.timeSeconds(), binding.entitySeed());
        GL20C.glUniform4f(p.wet, profile.maxDarkening(), profile.saturationBoost(), profile.wetSmoothnessTarget(), profile.wetF0());
        GL20C.glUniform4f(p.drop0, profile.dropletScale(), profile.dropletStrength(), profile.dropletSpeed(), profile.microDropletScale());
        GL20C.glUniform4f(p.drop1, profile.streakStrength(), profile.dropletRefractionDarken(), profile.stainContrast(), profile.normalCompensation());
        GL20C.glUniform4f(p.mode, profile.staticSheenScale(), binding.effectiveStyle().ordinal() == 1 ? 1.0f : 0.0f,
                (float) profile.pixelGridSize(), binding.irisSurfaceFlags());
        GL20C.glUniform1i(p.preset, profile.materialPreset().shaderId());
        GL20C.glUniform4f(p.presetParams, profile.materialPreset().perceptualSmoothness(),
                profile.materialPreset().labPbrF0Normalized(), profile.materialPreset().porosityNormalized(), 1.0f);
        var accent = profile.materialPreset().albedoAccent();
        GL20C.glUniform4f(p.accentParams, accent.perceptualSmoothness(), accent.labPbrF0Normalized(), accent.porosityNormalized(), 1.0f);
        GL20C.glUniform2f(p.atlasParams, profile.uvPatternScale(), profile.heightScale());
        var ue5 = profile.ue5Material();
        GL20C.glUniform4f(p.ue5, ue5.hairAngelRingScale(), ue5.faceSssScale(), ue5.stockingSheerScale(), ue5.satinReflectScale());
        GL20C.glUniform4f(p.ue5Tint, ue5.subsurfaceTintR(), ue5.subsurfaceTintG(), ue5.subsurfaceTintB(), ue5.fuzzScale());
        GL20C.glUniform4f(p.ue5Surface, ue5.baseRoughness(), ue5.clearCoat(), ue5.anisotropy(), ue5.specular());
        GL20C.glUniform4f(p.ue5Coat, ue5.clearCoatRoughness(), 0.0f, 0.0f, 0.0f);
        uploadViewUniforms(p);
        GL20C.glUniform4f(p.spriteRect, spriteU, spriteV, spriteWidth, spriteHeight);
        GL20C.glUniform4f(p.merge, binding.mergeEnabled() ? 1 : 0, binding.mergeContinuousCoords() ? 1 : 0,
                binding.mergeSmoothNormals() ? 1 : 0, binding.mergeWorldScale());
        uploadWaterline(p, binding);
        int[] tex = {binding.zonesGlId(), binding.specGlId(), binding.normalGlId(), binding.flowGlId()};
        for (int i = 0; i < 4; i++) {
            int targetUnit = p.units[i];
            p.previousTextures[i] = LegacyIrisSurfaceGlState.boundTexture(targetUnit);
            p.previousSamplers[i] = LegacyIrisSurfaceGlState.boundSampler(targetUnit);
            LegacyIrisSurfaceGlState.bindTexture(targetUnit, tex[i]);
            LegacyIrisSurfaceGlState.bindSampler(targetUnit, SurfaceMapSamplers.forMap(i, profile.normalFilter()));
        }
        p.previousActiveTexture = LegacyIrisSurfaceGlState.activeTexture();
        active = p;
    }

    public static void endDraw() {
        Program p = active;
        if (p == null) return;
        for (int i = 0; i < 4; i++) {
            LegacyIrisSurfaceGlState.bindTexture(p.units[i], p.previousTextures[i]);
            LegacyIrisSurfaceGlState.bindSampler(p.units[i], p.previousSamplers[i]);
        }
        LegacyIrisSurfaceGlState.restoreActiveTexture(p.previousActiveTexture);
        int previousProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        if (previousProgram != p.id) GL20C.glUseProgram(p.id);
        GL20C.glUniform1i(p.active, 0);
        if (previousProgram != p.id) GL20C.glUseProgram(previousProgram);
        active = null;
    }

    public static void removeProgram(int id) {
        if (active != null && active.id == id) endDraw();
        if (PROGRAMS.remove(id) != null && PROGRAMS.isEmpty()) SurfaceMapSamplers.release();
    }

    private static void uploadWaterline(Program p, DynamicSurfaceRenderBinding binding) {
        float soaked = binding.soakedHeight();
        if (binding.hasPerEntityBounds()) {
            var mc = net.minecraft.client.Minecraft.getInstance();
            var camera = mc == null || mc.gameRenderer == null ? null : mc.gameRenderer.getMainCamera();
            var mv = net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE.getGbufferModelView();
            if (camera != null && mv != null) {
                var cameraPosition = camera.position();
                org.joml.Vector3f pos = new org.joml.Vector3f((float)(binding.entityWorldX() - cameraPosition.x),
                        (float)(binding.entityWorldY() - cameraPosition.y), (float)(binding.entityWorldZ() - cameraPosition.z));
                mv.transformPosition(pos);
                GL20C.glUniform4f(p.entityBounds, pos.x, pos.y, pos.z, 1.0f / Math.max(binding.entityHeight(), 0.25f));
                GL20C.glUniform4f(p.soak, soaked, binding.rainWetness(), 1.0f, binding.entityBodyYawRad());
                return;
            }
        }
        GL20C.glUniform4f(p.entityBounds, 0, 0, 0, 0);
        GL20C.glUniform4f(p.soak, soaked, binding.rainWetness(), 0, 0);
    }

    private static void uploadViewUniforms(Program p) {
        if (p.viewFrame == currentFrame) return;
        var captured = net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE;
        Matrix4fc modelView = captured.getGbufferModelView();
        Matrix4fc projection = captured.getGbufferProjection();
        if (modelView == null || projection == null) return;

        Matrix4f viewToWorld4 = new Matrix4f(modelView).invert();
        Matrix3f viewToWorld3 = viewToWorld4.get3x3(new Matrix3f());
        Matrix4f projectionInverse = new Matrix4f(projection).invert();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var projectionValues = stack.mallocFloat(16);
            // JOML writes at the current position without advancing the buffer.
            projectionInverse.get(projectionValues);
            GL20C.glUniformMatrix4fv(p.projInv, false, projectionValues);

            var viewValues = stack.mallocFloat(9);
            viewToWorld3.get(viewValues);
            GL20C.glUniformMatrix3fv(p.viewToWorld, false, viewValues);

            Vector3f up = modelView.transformDirection(new Vector3f(0.0f, 1.0f, 0.0f)).normalize();
            GL20C.glUniform4f(p.viewUp, up.x, up.y, up.z, 0.0f);

            // Iris exposes its actual view-space celestial vector to shaderpack programs as sunPosition.
            // Query the active program's value so pack-specific sun path rotation and day/night state are retained.
            Vector3f sun = readUniformVector(p.id, p.sunPosition, stack);
            if (sun == null) sun = readUniformVector(p.id, p.shadowLightPosition, stack);
            Vector3f worldSun;
            if (sun != null && sun.lengthSquared() > 1.0e-8f) sun.normalize();
            else sun = sunDirectionFromWorld(modelView);
            worldSun = viewToWorld4.transformDirection(new Vector3f(sun)).normalize();
            float celestialStrength = 0.30f + 0.58f * Math.max(0.0f, worldSun.y);
            GL20C.glUniform4f(p.viewSun, sun.x, sun.y, sun.z, celestialStrength);

            var viewport = stack.mallocInt(4);
            GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, viewport);
            int width = Math.max(1, viewport.get(2));
            int height = Math.max(1, viewport.get(3));
            GL20C.glUniform4f(p.viewParams, width, height, 1.0f / width, 1.0f / height);
        }
        p.viewFrame = currentFrame;
    }

    private static Vector3f readUniformVector(int program, int location, MemoryStack stack) {
        if (location < 0) return null;
        var values = stack.mallocFloat(4);
        GL20C.glGetUniformfv(program, location, values);
        return new Vector3f(values.get(0), values.get(1), values.get(2));
    }

    private static Vector3f sunDirectionFromWorld(Matrix4fc modelView) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        var level = mc == null ? null : mc.level;
        if (level == null) return modelView.transformDirection(new Vector3f(0.0f, 1.0f, 0.0f)).normalize();

        float skyAngle = (level.getDefaultClockTime()
                + net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE.getTickDelta()) / 24000.0f - 0.25f;
        skyAngle -= (float) Math.floor(skyAngle);
        float sunPathRotation = 0.0f;
        var pipeline = net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
        if (pipeline != null) sunPathRotation = pipeline.getSunPathRotation();
        Matrix4f celestial = new Matrix4f().rotateY((float) Math.toRadians(-90.0))
                .rotateZ((float) Math.toRadians(sunPathRotation)).rotateX(skyAngle * (float) (Math.PI * 2.0));
        Vector3f worldSun = celestial.transformDirection(new Vector3f(0.0f, 1.0f, 0.0f)).normalize();
        return modelView.transformDirection(worldSun).normalize();
    }

    private static int loc(int p, String n) { return GL20C.glGetUniformLocation(p, n); }
    private static int sampler(int p, String n) { return loc(p, n); }
    private static int samplerUnit(int p, String... names) {
        for (String n : names) { int l = loc(p, n); if (l >= 0) return GL20C.glGetUniformi(p, l); }
        return 0;
    }
    private static int[] allocateMaskUnits(int p) {
        int max = GL11C.glGetInteger(GL20C.GL_MAX_TEXTURE_IMAGE_UNITS);
        BitSet occupied = new BitSet(max);
        int count = GL20C.glGetProgrami(p, GL20C.GL_ACTIVE_UNIFORMS);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < count; i++) {
                var size = stack.mallocInt(1); var type = stack.mallocInt(1);
                String name = GL20C.glGetActiveUniform(p, i, size, type);
                if (isSampler(type.get(0))) {
                    int location = GL20C.glGetUniformLocation(p, name);
                    if (location >= 0) occupied.set(GL20C.glGetUniformi(p, location));
                }
            }
        }
        int[] result = new int[4]; int found = 0;
        for (int unit = max - 1; unit >= 0 && found < 4; unit--) if (!occupied.get(unit)) result[found++] = unit;
        return found == 4 ? result : new int[0];
    }
    private static boolean isSampler(int type) {
        return type == GL20C.GL_SAMPLER_2D || type == GL20C.GL_SAMPLER_CUBE || type == GL30C.GL_SAMPLER_2D_ARRAY
                || type == GL20C.GL_SAMPLER_2D_SHADOW || type == GL30C.GL_SAMPLER_2D_ARRAY_SHADOW;
    }
    private static final class Program {
        final int id; int active, contacts, state0, state1, wet, drop0, drop1, mode, preset, presetParams, accentParams, atlasParams, ue5, ue5Tint, merge, entityBounds, soak;
        int zones, spec, normal, flow, albedoUnit, ue5Surface, ue5Coat;
        int viewParams, viewUp, viewSun, projInv, viewToWorld, spriteRect; int[] units = new int[0];
        int sunPosition, shadowLightPosition;
        long viewFrame = Long.MIN_VALUE;
        final int[] previousTextures = new int[4], previousSamplers = new int[4]; int previousActiveTexture;
        Program(int id) { this.id = id; }
    }
}
