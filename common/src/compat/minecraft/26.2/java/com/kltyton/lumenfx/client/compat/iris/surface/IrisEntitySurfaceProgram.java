package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;

import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.NormalMapFilter;
import com.kltyton.lumenfx.api.client.surface.SurfaceMaterialPreset;
import com.kltyton.lumenfx.api.client.surface.UnrealSurfaceMaterial;
import com.kltyton.lumenfx.client.compat.iris.mixin.IrisExtendedShaderAccessor;
import com.kltyton.lumenfx.client.compat.iris.mixin.IrisProgramSamplersAccessor;
import com.kltyton.lumenfx.client.compat.iris.mixin.IrisSamplerBindingAccessor;
import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.GlRenderPass;
import com.mojang.blaze3d.opengl.Uniform;
import com.mojang.blaze3d.pipeline.RenderTarget;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.BitSet;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL45C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shaderpack-agnostic Iris entity/hand fragment augmentation engine.
 *
 * <p>Injects LumenFX's infinite-resolution Endfield per-fragment surface evaluation library
 * ({@code entity_endfield_fragment.glsl}) strictly into non-shadow entity and hand fragment shaders
 * during {@code ShaderCreator.link}. A matching vertex stage supplies metric positions when there
 * are no intermediate stages. Geometry and tessellation pipelines use fragment reconstruction.</p>
 *
 * <p>When {@code lfxSurf_Active == 0} (default for all vanilla/non-profiled entities), every wrapper
 * returns the original texture sample immediately with negligible cost.</p>
 */
public final class IrisEntitySurfaceProgram {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/IrisSurfaceProg");
    private static final int IRIS_TRACKED_TEXTURE_UNITS = 128;


    private static final Int2ObjectOpenHashMap<ProgramHandle> PROGRAMS = new Int2ObjectOpenHashMap<>();
    private static final Matrix4f TEMP_PROJ_INV = new Matrix4f();
    private static final Matrix3f TEMP_VIEW_TO_WORLD = new Matrix3f();
    private static final float[] FRAME_PROJ_INV_MAT16 = new float[16];
    private static final float[] FRAME_VIEW_TO_WORLD_MAT9 = new float[9];
    private static final Vector3f TEMP_VEC = new Vector3f();

    private static boolean glDsaChecked = false;
    private static boolean glDsaSupported = false;
    private static long currentFrameId = 0L;
    private static long frameCameraComputedId = -1L;
    private static float frameVw = 1280.0f;
    private static float frameVh = 720.0f;
    private static boolean frameProjInvValid = false;
    private static boolean frameMvValid = false;
    private static float frameUpX, frameUpY = 1.0f, frameUpZ;
    private static float frameSunX = 0.72f, frameSunY = 0.62f, frameSunZ = 0.25f, frameSunInt = 0.75f;
    private static @Nullable Matrix4fc frameModelView;
    private static double frameCamX, frameCamY, frameCamZ;

    private static int nearestSamplerId;
    private static int linearSamplerId;
    private static int fallbackWhiteTexId;

    private static int activeProgramId;
    private static @Nullable ProgramHandle activeHandle;

    private IrisEntitySurfaceProgram() { }

    public static void beginFrame(long frameIndex) {
        currentFrameId = frameIndex;
        frameCameraComputedId = -1L;
    }

    public static boolean hasPatchedEntityPrograms() {
        return !PROGRAMS.isEmpty();
    }


    public static void registerProgram(int programId) {
        if (programId <= 0) {
            return;
        }
        int locActive = GL20C.glGetUniformLocation(programId, "lfxSurf_Active");
        if (locActive < 0) {
            return;
        }
        ProgramHandle handle = new ProgramHandle(
                programId,
                locActive,
                GL20C.glGetUniformLocation(programId, "lfxSurf_State0"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_State1"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_WetParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_DropParams0"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_DropParams1"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ModeParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_MaterialPreset"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_MaterialPresetParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_MaterialPresetAccentParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_AtlasParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_Ue5Params"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_Ue5Tint"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_Ue5Surface"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_Ue5Coat"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ViewParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ViewUp"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ViewSun"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ProjInv"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ViewToWorld"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_EntityBounds"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_SoakState"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_MergeParams"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_ZonesTex"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_SpecTex"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_NormalTex"),
                GL20C.glGetUniformLocation(programId, "lfxSurf_FlowTex"));
        PROGRAMS.put(programId, handle);
        GL41C.glProgramUniform1i(programId, locActive, 0);
    }

    public static void removeProgram(int programId) {
        if (activeProgramId == programId) {
            activeProgramId = 0;
            activeHandle = null;
        }
        PROGRAMS.remove(programId);
    }

    /**
     * Invoked inside {@code IrisMaterialDrawMixin.lumenfx$materialTargets} immediately after Iris
     * sets up the draw program & textures. Activates infinite-resolution Endfield fragment shading
     * ONLY when the currently bound {@code Sampler0} texture belongs to an active entity surface slot.
     */
    public static void beginDraw(GlProgram program) {
        beginDraw(null, program);
    }

    public static void beginDraw(@Nullable GlRenderPass pass, GlProgram program) {
        if (program == null || PROGRAMS.isEmpty() || !EntitySurfaceCoordinator.hasRenderBindings()
                || ShadowRenderingState.areShadowsCurrentlyBeingRendered()) {
            return;
        }
        int programId = program.getProgramId();
        ProgramHandle handle = PROGRAMS.get(programId);
        if (handle == null) {
            return;
        }

        // Zero-GL-stall Sampler0 lookup directly from GlRenderPass shadow state!
        int boundAlbedoGlId = 0;
        if (pass != null) {
            boundAlbedoGlId = ((IrisGlRenderPassSamplerAccess) (Object) pass).lumenfx$sampler0GlId();
        }
        if (boundAlbedoGlId <= 0) {
            return;
        }

        NativeSpriteSurfaceContext.Draw sprite = NativeSpriteSurfaceContext.currentDraw();
        DynamicSurfaceRenderBinding binding = sprite == null
                ? EntitySurfaceCoordinator.lookupRenderBinding(boundAlbedoGlId)
                : EntitySurfaceCoordinator.lookupSpriteRenderBinding(sprite.entityId(), sprite.baseTextureId());
        if (binding == null) {
            return;
        }

        ensureSharedGlObjects();
        handle.ensureUnitsAssigned(program);
        if (!handle.unitsValid) {
            return;
        }

        if (handle.locSpriteRect >= 0 && (sprite != null || handle.lastSpriteDraw)) {
            if (sprite == null) {
                GL41C.glProgramUniform4f(programId, handle.locSpriteRect, 0f, 0f, 0f, 0f);
            } else {
                GL41C.glProgramUniform4f(programId, handle.locSpriteRect, sprite.u0(), sprite.v0(),
                        sprite.u1() - sprite.u0(), sprite.v1() - sprite.v0());
            }
            handle.lastSpriteDraw = sprite != null;
        }

        EntitySurfaceProfile p = binding.profile();
        int flags = binding.irisSurfaceFlags();

        // Bind native-res material masks via direct GL 4.5 DSA (ZERO glGetInteger, ZERO glActiveTexture, ZERO stale Iris cache!)
        bindMaskUnit(handle.zonesUnit, binding.zonesGlId() > 0 ? binding.zonesGlId() : fallbackWhiteTexId, nearestSamplerId);
        bindMaskUnit(handle.specUnit, binding.specGlId() > 0 ? binding.specGlId() : fallbackWhiteTexId, nearestSamplerId);
        bindMaskUnit(handle.normalUnit, binding.normalGlId() > 0 ? binding.normalGlId() : fallbackWhiteTexId,
                p.normalFilter() == NormalMapFilter.NEAREST ? nearestSamplerId : linearSamplerId);
        bindMaskUnit(handle.flowUnit, binding.flowGlId() > 0 ? binding.flowGlId() : fallbackWhiteTexId, linearSamplerId);
        if (!glDsaSupported) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        }

        // Activate & upload dynamic per-entity state
        GL41C.glProgramUniform1i(programId, handle.locActive, 1);
        if (handle.locContacts >= 0 && binding.hasPerEntityBounds()) {
            GL41C.glProgramUniform4fv(programId, handle.locContacts,
                    WorldSurfaceOverlayRuntime.entityContactPaths(binding.entityId()));
        }
        if (handle.locState0 >= 0) {
            GL41C.glProgramUniform4f(programId, handle.locState0,
                    binding.wetness(), binding.rainExposure(), binding.submersion(), binding.dropletActivity());
        }
        if (handle.locState1 >= 0) {
            GL41C.glProgramUniform4f(programId, handle.locState1,
                    binding.sheenBoost(), binding.frostLevel(), binding.timeSeconds(), binding.entitySeed());
        }

        // Upload static profile, UE5 & block-merge uniforms ONLY when profile or mode/override changed on this program
        int mergeBits = (binding.mergeEnabled() ? 1 : 0)
                | (binding.mergeContinuousCoords() ? 2 : 0)
                | (binding.mergeSmoothNormals() ? 4 : 0)
                | ((Math.round(binding.mergeWorldScale() * 100.0f) & 0x3FF) << 3);
        int modeKey = (binding.effectiveStyle() == DropletStyle.PIXEL_ALIGNED ? 1 : 0)
                | (flags << 1)
                | (mergeBits << 8);
        if (handle.lastProfile != p || handle.lastModeKey != modeKey) {
            handle.lastProfile = p;
            handle.lastModeKey = modeKey;
            if (handle.locWetParams >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locWetParams,
                        p.maxDarkening(), p.saturationBoost(), p.wetSmoothnessTarget(), p.wetF0());
            }
            if (handle.locDropParams0 >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locDropParams0,
                        p.dropletScale(), p.dropletStrength(), p.dropletSpeed(), p.microDropletScale());
            }
            if (handle.locDropParams1 >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locDropParams1,
                        p.streakStrength(), p.dropletRefractionDarken(), p.stainContrast(), p.normalCompensation());
            }
            if (handle.locAtlasParams >= 0) {
                GL41C.glProgramUniform2f(programId, handle.locAtlasParams, p.uvPatternScale(), p.heightScale());
            }
            if (handle.locModeParams >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locModeParams,
                        p.staticSheenScale(),
                        binding.effectiveStyle() == DropletStyle.PIXEL_ALIGNED ? 1.0f : 0.0f,
                        (float) p.pixelGridSize(),
                        (float) flags);
            }
            if (handle.locMaterialPreset >= 0) {
                GL41C.glProgramUniform1i(programId, handle.locMaterialPreset, p.materialPreset().shaderId());
            }
            if (handle.locMaterialPresetParams >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locMaterialPresetParams,
                        p.materialPreset().perceptualSmoothness(), p.materialPreset().labPbrF0Normalized(),
                        p.materialPreset().porosityNormalized(), 1.0f);
            }
            if (handle.locMaterialPresetAccentParams >= 0) {
                SurfaceMaterialPreset accent = p.materialPreset().albedoAccent();
                GL41C.glProgramUniform4f(programId, handle.locMaterialPresetAccentParams,
                        accent.perceptualSmoothness(), accent.labPbrF0Normalized(), accent.porosityNormalized(), 1.0f);
            }
            UnrealSurfaceMaterial ue5 = p.ue5Material();
            if (handle.locUe5Params >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locUe5Params,
                        ue5.hairAngelRingScale(), ue5.faceSssScale(), ue5.stockingSheerScale(), ue5.satinReflectScale());
            }
            if (handle.locUe5Tint >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locUe5Tint,
                        ue5.subsurfaceTintR(), ue5.subsurfaceTintG(), ue5.subsurfaceTintB(), ue5.fuzzScale());
            }
            if (handle.locUe5Surface >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locUe5Surface,
                        ue5.baseRoughness(), ue5.clearCoat(), ue5.anisotropy(), ue5.specular());
            }
            if (handle.locUe5Coat >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locUe5Coat, ue5.clearCoatRoughness(), 0, 0, 0);
            }
            if (handle.locMergeParams >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locMergeParams,
                        binding.mergeEnabled() ? 1.0f : 0.0f,
                        binding.mergeContinuousCoords() ? 1.0f : 0.0f,
                        binding.mergeSmoothNormals() ? 1.0f : 0.0f,
                        binding.mergeWorldScale());
            }
        }

        // Compute & upload camera/frame-invariant uniforms ONCE per frame per program (ZERO glGetIntegerv(GL_VIEWPORT)!)
        ensureFrameCameraComputed();
        if (handle.lastCameraFrameId != currentFrameId) {
            handle.lastCameraFrameId = currentFrameId;
            if (handle.locViewParams >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locViewParams, frameVw, frameVh, 1.0f / frameVw, 1.0f / frameVh);
            }
            if (handle.locProjInv >= 0 && frameProjInvValid) {
                GL41C.glProgramUniformMatrix4fv(programId, handle.locProjInv, false, FRAME_PROJ_INV_MAT16);
            }
            if (frameMvValid) {
                if (handle.locViewUp >= 0) {
                    GL41C.glProgramUniform4f(programId, handle.locViewUp, frameUpX, frameUpY, frameUpZ, 0.0f);
                }
                if (handle.locViewSun >= 0) {
                    GL41C.glProgramUniform4f(programId, handle.locViewSun, frameSunX, frameSunY, frameSunZ, frameSunInt);
                }
                if (handle.locViewToWorld >= 0) {
                    GL41C.glProgramUniformMatrix3fv(programId, handle.locViewToWorld, false, FRAME_VIEW_TO_WORLD_MAT9);
                }
            }
        }

        // Per-entity 3D bounds for seamless 3D soaking blotches & wading waterline (active for every dedicated entity!)
        float soakH = binding.soakedHeight();
        boolean hasBounds = binding.hasPerEntityBounds() && frameMvValid && frameModelView != null;
        if (hasBounds) {
            TEMP_VEC.set(
                    (float) (binding.entityWorldX() - frameCamX),
                    (float) (binding.entityWorldY() - frameCamY),
                    (float) (binding.entityWorldZ() - frameCamZ));
            frameModelView.transformPosition(TEMP_VEC);
            float invH = 1.0f / Math.max(binding.entityHeight(), 0.25f);
            if (handle.locEntityBounds >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locEntityBounds, TEMP_VEC.x, TEMP_VEC.y, TEMP_VEC.z, invH);
            }
            if (handle.locSoakState >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locSoakState,
                        soakH, binding.rainWetness(), 1.0f, binding.entityBodyYawRad());
            }
            handle.lastSoakActive = true;
        } else if (handle.lastSoakActive || soakH > 0.002f) {
            if (handle.locEntityBounds >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locEntityBounds, 0.0f, 0.0f, 0.0f, 0.0f);
            }
            if (handle.locSoakState >= 0) {
                GL41C.glProgramUniform4f(programId, handle.locSoakState, soakH, binding.rainWetness(), 0.0f, 0.0f);
            }
            handle.lastSoakActive = soakH > 0.002f;
        }

        activeProgramId = programId;
        activeHandle = handle;
    }

    private static void ensureFrameCameraComputed() {
        if (frameCameraComputedId == currentFrameId) {
            return;
        }
        frameCameraComputedId = currentFrameId;

        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.gameRenderer != null) {
            RenderTarget rt = mc.gameRenderer.mainRenderTarget();
            if (rt != null && rt.width > 0 && rt.height > 0) {
                frameVw = (float) rt.width;
                frameVh = (float) rt.height;
            }
            if (mc.gameRenderer.mainCamera() != null) {
                Vec3 camPos = mc.gameRenderer.mainCamera().position();
                frameCamX = camPos.x;
                frameCamY = camPos.y;
                frameCamZ = camPos.z;
            }
        }

        Matrix4fc proj = CapturedRenderingState.INSTANCE.getGbufferProjection();
        if (proj != null) {
            proj.invert(TEMP_PROJ_INV);
            TEMP_PROJ_INV.get(FRAME_PROJ_INV_MAT16);
            frameProjInvValid = true;
        } else {
            frameProjInvValid = false;
        }

        Matrix4fc mv = CapturedRenderingState.INSTANCE.getGbufferModelView();
        frameModelView = mv;
        if (mv != null) {
            frameMvValid = true;
            mv.get3x3(TEMP_VIEW_TO_WORLD).transpose();
            TEMP_VIEW_TO_WORLD.get(FRAME_VIEW_TO_WORLD_MAT9);
            TEMP_VEC.set(0.0f, 1.0f, 0.0f);
            mv.transformDirection(TEMP_VEC).normalize();
            frameUpX = TEMP_VEC.x;
            frameUpY = TEMP_VEC.y;
            frameUpZ = TEMP_VEC.z;
            computeViewSun(mv, mc);
        } else {
            frameMvValid = false;
        }
    }

    public static void endDraw() {
        ProgramHandle handle = activeHandle;
        if (handle == null) {
            return;
        }
        GL41C.glProgramUniform1i(handle.programId, handle.locActive, 0);
        activeProgramId = 0;
        activeHandle = null;
    }

    private static void computeViewSun(Matrix4fc mv, @Nullable Minecraft mc) {
        float sunX = 0.72f;
        float sunY = 0.62f;
        float sunZ = 0.25f;
        float sunIntensity = 0.75f;
        if (mc != null && mc.level != null) {
            ClientLevel level = mc.level;
            long dayTime = level.getOverworldClockTime() % 24000L;
            double rad = ((dayTime / 24000.0) - 0.25) * Math.PI * 2.0;
            sunX = (float) Math.cos(rad);
            sunY = (float) Math.sin(rad);
            sunZ = 0.18f;
            if (sunY < 0.08f) {
                sunX = -sunX * 0.5f;
                sunY = Math.max(0.35f, -sunY);
                sunIntensity = 0.30f;
            } else {
                float rain = level.getRainLevel(1.0f);
                sunIntensity = 0.85f * (1.0f - rain * 0.55f);
            }
        }
        TEMP_VEC.set(sunX, sunY, sunZ).normalize();
        mv.transformDirection(TEMP_VEC).normalize();
        frameSunX = TEMP_VEC.x;
        frameSunY = TEMP_VEC.y;
        frameSunZ = TEMP_VEC.z;
        frameSunInt = sunIntensity;
    }

    private static void bindMaskUnit(int unit, int glTexId, int samplerId) {
        if (unit < 0 || unit >= IRIS_TRACKED_TEXTURE_UNITS) {
            return;
        }
        if (!glDsaChecked) {
            glDsaChecked = true;
            try {
                glDsaSupported = GL.getCapabilities().OpenGL45;
            } catch (Throwable ignored) {
                glDsaSupported = false;
            }
        }
        if (glDsaSupported) {
            // Direct GL 4.5 DSA: never touches GL_ACTIVE_TEXTURE, never stalls, never fooled by stale Iris/Blaze3D sampler caches!
            GL45C.glBindTextureUnit(unit, glTexId);
        } else {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexId);
        }
        GL33C.glBindSampler(unit, samplerId);
    }

    private static void ensureSharedGlObjects() {
        if (nearestSamplerId == 0) {
            nearestSamplerId = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(nearestSamplerId, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL33C.glSamplerParameteri(nearestSamplerId, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL33C.glSamplerParameteri(nearestSamplerId, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(nearestSamplerId, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        }
        if (linearSamplerId == 0) {
            linearSamplerId = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(linearSamplerId, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
            GL33C.glSamplerParameteri(linearSamplerId, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
            GL33C.glSamplerParameteri(linearSamplerId, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(linearSamplerId, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        }
        if (fallbackWhiteTexId == 0) {
            int prevActive = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
            int prevTex = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            fallbackWhiteTexId = GL11C.glGenTextures();
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, fallbackWhiteTexId);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            java.nio.ByteBuffer px = org.lwjgl.BufferUtils.createByteBuffer(4);
            px.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, 1, 1, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex);
            GL13C.glActiveTexture(prevActive);
        }
    }


    private static final class ProgramHandle {
        final int programId;
        final int locActive;
        final int locSpriteRect;
        boolean lastSpriteDraw;
        final int locContacts;
        final int locState0;
        final int locState1;
        final int locWetParams;
        final int locDropParams0;
        final int locDropParams1;
        final int locModeParams;
        final int locMaterialPreset;
        final int locMaterialPresetParams;
        final int locMaterialPresetAccentParams;
        final int locAtlasParams;
        final int locUe5Params;
        final int locUe5Tint;
        final int locUe5Surface;
        final int locUe5Coat;
        final int locViewParams;
        final int locViewUp;
        final int locViewSun;
        final int locProjInv;
        final int locViewToWorld;
        final int locEntityBounds;
        final int locSoakState;
        final int locMergeParams;
        final int locZonesTex;
        final int locSpecTex;
        final int locNormalTex;
        final int locFlowTex;

        boolean unitsAttempted;
        boolean unitsValid;
        int zonesUnit = -1;
        int specUnit = -1;
        int normalUnit = -1;
        int flowUnit = -1;
        long lastCameraFrameId = -1L;
        @Nullable EntitySurfaceProfile lastProfile;
        int lastModeKey = -1;
        boolean lastSoakActive = false;

        ProgramHandle(
                int programId, int locActive, int locState0, int locState1,
                int locWetParams, int locDropParams0, int locDropParams1, int locModeParams, int locMaterialPreset,
                int locMaterialPresetParams, int locMaterialPresetAccentParams, int locAtlasParams,
                int locUe5Params, int locUe5Tint, int locUe5Surface, int locUe5Coat,
                int locViewParams, int locViewUp, int locViewSun, int locProjInv,
                int locViewToWorld, int locEntityBounds, int locSoakState, int locMergeParams,
                int locZonesTex, int locSpecTex, int locNormalTex, int locFlowTex) {
            this.programId = programId;
            this.locActive = locActive;
            this.locSpriteRect = GL20C.glGetUniformLocation(programId, "lfxSurf_SpriteRect");
            this.locContacts = GL20C.glGetUniformLocation(programId, "lfxSurf_Contacts[0]");
            this.locState0 = locState0;
            this.locState1 = locState1;
            this.locWetParams = locWetParams;
            this.locDropParams0 = locDropParams0;
            this.locDropParams1 = locDropParams1;
            this.locModeParams = locModeParams;
            this.locMaterialPreset = locMaterialPreset;
            this.locMaterialPresetParams = locMaterialPresetParams;
            this.locMaterialPresetAccentParams = locMaterialPresetAccentParams;
            this.locAtlasParams = locAtlasParams;
            this.locUe5Params = locUe5Params;
            this.locUe5Tint = locUe5Tint;
            this.locUe5Surface = locUe5Surface;
            this.locUe5Coat = locUe5Coat;
            this.locViewParams = locViewParams;
            this.locViewUp = locViewUp;
            this.locViewSun = locViewSun;
            this.locProjInv = locProjInv;
            this.locViewToWorld = locViewToWorld;
            this.locEntityBounds = locEntityBounds;
            this.locSoakState = locSoakState;
            this.locMergeParams = locMergeParams;
            this.locZonesTex = locZonesTex;
            this.locSpecTex = locSpecTex;
            this.locNormalTex = locNormalTex;
            this.locFlowTex = locFlowTex;
        }

        void ensureUnitsAssigned(GlProgram program) {
            if (unitsAttempted) {
                return;
            }
            unitsAttempted = true;
            int maxUnits = Math.min(GL11C.glGetInteger(GL20C.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS),
                    IRIS_TRACKED_TEXTURE_UNITS);
            // Only allocate units within fragment-stage texture image unit limit!
            int fragMax = GL11C.glGetInteger(GL20C.GL_MAX_TEXTURE_IMAGE_UNITS);
            maxUnits = Math.min(maxUnits, fragMax);
            if (maxUnits < 8) {
                return;
            }
            BitSet occupied = new BitSet(maxUnits);
            occupied.set(0, Math.min(4, maxUnits));
            try {
                Iterable<Uniform> uniforms = IrisSurfaceUniforms.of(program);
                if (uniforms != null) {
                    for (Uniform u : uniforms) {
                        if (u instanceof Uniform.Sampler s && s.samplerIndex() < maxUnits) {
                            occupied.set(s.samplerIndex());
                        } else if (u instanceof Uniform.Utb utb && utb.samplerIndex() < maxUnits) {
                            occupied.set(utb.samplerIndex());
                        }
                    }
                }
                if (program instanceof ExtendedShader) {
                    var samplers = ((IrisExtendedShaderAccessor) (Object) program).lumenfx$samplers();
                    if (samplers != null) {
                        for (var b : ((IrisProgramSamplersAccessor) (Object) samplers).lumenfx$samplerBindings()) {
                            int unit = ((IrisSamplerBindingAccessor) (Object) b).lumenfx$textureUnit();
                            if (unit >= 0 && unit < maxUnits) {
                                occupied.set(unit);
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                LOGGER.warn("Fallback high texture units for program {}: {}", programId, t.getMessage());
            }

            // Pick 4 free units starting from the high end so we never collide with dynamic low-index bindings
            zonesUnit = allocHighFreeUnit(occupied, maxUnits);
            specUnit = allocHighFreeUnit(occupied, maxUnits);
            normalUnit = allocHighFreeUnit(occupied, maxUnits);
            flowUnit = allocHighFreeUnit(occupied, maxUnits);

            if (zonesUnit < 0 || specUnit < 0 || normalUnit < 0 || flowUnit < 0) {
                LOGGER.warn("No free fragment texture units for Iris entity surface program {} (max={})", programId, maxUnits);
                return;
            }
            if (locZonesTex >= 0) GL41C.glProgramUniform1i(programId, locZonesTex, zonesUnit);
            if (locSpecTex >= 0) GL41C.glProgramUniform1i(programId, locSpecTex, specUnit);
            if (locNormalTex >= 0) GL41C.glProgramUniform1i(programId, locNormalTex, normalUnit);
            if (locFlowTex >= 0) GL41C.glProgramUniform1i(programId, locFlowTex, flowUnit);
            unitsValid = true;
            LOGGER.info("Bound Iris entity surface program {} mask units (zones={}, spec={}, normal={}, flow={})",
                    programId, zonesUnit, specUnit, normalUnit, flowUnit);
        }

        private static int allocHighFreeUnit(BitSet occupied, int maxUnits) {
            for (int u = maxUnits - 1; u >= 4; u--) {
                if (!occupied.get(u)) {
                    occupied.set(u);
                    return u;
                }
            }
            return -1;
        }
    }
}
