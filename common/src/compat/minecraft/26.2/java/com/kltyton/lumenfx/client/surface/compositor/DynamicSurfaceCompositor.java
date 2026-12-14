package com.kltyton.lumenfx.client.surface.compositor;

import com.kltyton.lumenfx.client.surface.flow.RainRunoffShader;
import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceLayer;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.NormalMapFilter;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.api.client.surface.SurfaceMaterialPreset;
import com.kltyton.lumenfx.api.client.surface.UnrealSurfaceMaterial;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantTextureSet;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry.ResolvedProfile;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.joml.Vector4f;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Single-pass OpenGL MRT GPU compositor that synthesizes LabPBR 1.3 Albedo, Normal ({@code _n}),
 * and Specular ({@code _s}) textures into pooled {@link DynamicSurfaceSlot} targets.
 *
 * <p>Designed to execute strictly outside active Blaze3D/Iris render passes (during
 * {@code RenderFrameEvent.Pre}) with full OpenGL state preservation.</p>
 */
public final class DynamicSurfaceCompositor implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/SurfaceCompositor");
    private static final Identifier VERT_SHADER_ID = LumenFx.id("shaders/surface/fullscreen_tri.vsh");
    private static final Identifier FRAG_SHADER_ID = LumenFx.id("shaders/surface/entity_pbr_composite.fsh");
    private static final int[] DRAW_BUFFERS = {
            GL30C.GL_COLOR_ATTACHMENT0,
            GL30C.GL_COLOR_ATTACHMENT1,
            GL30C.GL_COLOR_ATTACHMENT2
    };

    private int programId;
    private int fboId;
    private int emptyVaoId;
    private int fallbackWhiteTexId;
    private int linearSamplerId;
    private int nearestSamplerId;
    private boolean initialized;
    private boolean failedCompile;

    // Uniform locations
    private int uBaseAlbedo = -1;
    private int uBaseNormal = -1;
    private int uBaseSpecular = -1;
    private int uSurfaceZones = -1;
    private int uFlowMap = -1;
    private int uVibrantMer = -1;
    private int uState0 = -1;
    private int uState1 = -1;
    private int uWetParams = -1;
    private int uDropParams0 = -1;
    private int uDropParams1 = -1;
    private int uModeParams = -1;
    private int uInputFlags = -1;
    private int uSamplingParams = -1;
    private int uVibrantUniforms = -1;
    private int uMaterialPreset = -1;
    private int uMaterialPresetParams = -1;
    private int uMaterialPresetAccentParams = -1;
    private int uUe5Surface = -1;
    private int uUe5Coat = -1;

    private boolean batchActive;
    private int prevDrawFbo;
    private int prevReadFbo;
    private int prevProgram;
    private int prevVao;
    private int prevActiveTex;
    private final int[] prevTex2D = new int[6];
    private final int[] prevSamplers = new int[6];
    private final int[] prevViewport = new int[4];
    private boolean prevBlend;
    private boolean prevDepth;
    private boolean prevCull;
    private boolean prevScissor;
    private final boolean[] prevColorMask = new boolean[4];

    public boolean ensureInitialized() {
        RenderSystem.assertOnRenderThread();
        if (initialized) {
            return true;
        }
        if (failedCompile) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getResourceManager() == null) {
            return false;
        }
        try {
            String vertSrc = readShaderSource(mc.getResourceManager(), VERT_SHADER_ID);
            String fragSrc = RainRunoffShader.expand(readShaderSource(mc.getResourceManager(), FRAG_SHADER_ID));
            int vs = compileShader(GL20C.GL_VERTEX_SHADER, vertSrc, VERT_SHADER_ID);
            int fs = compileShader(GL20C.GL_FRAGMENT_SHADER, fragSrc, FRAG_SHADER_ID);
            int prog = GL20C.glCreateProgram();
            GL20C.glAttachShader(prog, vs);
            GL20C.glAttachShader(prog, fs);
            GL20C.glLinkProgram(prog);
            GL20C.glDeleteShader(vs);
            GL20C.glDeleteShader(fs);
            if (GL20C.glGetProgrami(prog, GL20C.GL_LINK_STATUS) == GL11C.GL_FALSE) {
                String log = GL20C.glGetProgramInfoLog(prog);
                GL20C.glDeleteProgram(prog);
                throw new IllegalStateException("Failed to link entity PBR compositor shader: " + log);
            }

            this.programId = prog;
            this.fboId = GL30C.glGenFramebuffers();
            this.emptyVaoId = GL30C.glGenVertexArrays();
            this.fallbackWhiteTexId = create1x1Texture(0xFFFFFFFF);
            this.linearSamplerId = createInputSampler(GL11C.GL_LINEAR);
            this.nearestSamplerId = createInputSampler(GL11C.GL_NEAREST);
            cacheUniformLocations(prog);
            this.initialized = true;
            LOGGER.info("Initialized GPU Entity PBR Surface Compositor (program={})", prog);
            return true;
        } catch (Exception ex) {
            failedCompile = true;
            LOGGER.error("Failed to initialize Entity PBR Surface Compositor", ex);
            return false;
        }
    }

    public void onResourceReload() {
        // Recompile shaders cleanly on F3+T so shader edits or pack reloads take effect immediately.
        close();
        failedCompile = false;
    }

    public boolean beginBatch() {
        if (batchActive) {
            return true;
        }
        if (!LumenGpu.getDevice().isOpenGl()) {
            batchActive = true;
            return true;
        }
        if (!ensureInitialized()) {
            return false;
        }
        prevDrawFbo = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        prevReadFbo = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        prevProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        prevVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        prevActiveTex = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var vp = stack.mallocInt(4);
            GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, vp);
            for (int i = 0; i < 4; i++) prevViewport[i] = vp.get(i);
            var cm = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, cm);
            for (int i = 0; i < 4; i++) prevColorMask[i] = cm.get(i) != 0;
        }
        for (int unit = 0; unit < 6; unit++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            prevTex2D[unit] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            prevSamplers[unit] = GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
            GL33C.glBindSampler(unit, 0);
        }
        prevBlend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        prevDepth = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        prevCull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        prevScissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);

        GL30C.glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fboId);
        GL20C.glDrawBuffers(DRAW_BUFFERS);
        GL11C.glDisable(GL11C.GL_BLEND);
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        GL11C.glColorMask(true, true, true, true);
        GL20C.glUseProgram(programId);
        GL30C.glBindVertexArray(emptyVaoId);

        GL20C.glUniform1i(uBaseAlbedo, 0);
        GL20C.glUniform1i(uBaseNormal, 1);
        GL20C.glUniform1i(uBaseSpecular, 2);
        GL20C.glUniform1i(uSurfaceZones, 3);
        GL20C.glUniform1i(uFlowMap, 4);
        GL20C.glUniform1i(uVibrantMer, 5);

        batchActive = true;
        return true;
    }

    public boolean compositeSlot(
            DynamicSurfaceSlot slot,
            ResolvedProfile resolved,
            Identifier runtimeBaseAlbedoId,
            EntitySurfaceState state,
            EntitySurfaceLayer.UniformSink sink,
            DropletStyle effectiveStyle) {
        if (!batchActive) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return false;
        }
        TextureManager texMgr = mc.getTextureManager();
        EntitySurfaceProfile profile = resolved.profile();

        Identifier albedoSourceId = profile.albedoOverride() != null ? profile.albedoOverride() : runtimeBaseAlbedoId;
        TexRef baseAlbedo = resolveGlTexture(texMgr, albedoSourceId);
        if (baseAlbedo.glId <= 0) {
            return false;
        }

        TexRef baseNormal = resolveGlTexture(texMgr, slot.normalSource());
        Identifier specularId = profile.specularMapFor(runtimeBaseAlbedoId);
        TexRef baseSpecular = resolveGlTexture(texMgr, specularId);
        TexRef surfaceZones = resolveGlTexture(texMgr, profile.surfaceZonesMap());
        TexRef flowMap = resolveGlTexture(texMgr, profile.flowMap());
        TexRef vibrantMer = resolveGlTexture(texMgr, resolved.vibrantMerTexture());
        boolean useVibrant = resolved.vibrantTextureSet() != null && specularId == null;

        int albedoOut = slot.albedoGlId();
        int normalOut = slot.normalGlId();
        int specOut = slot.specularGlId();
        if (albedoOut <= 0 || normalOut <= 0 || specOut <= 0) {
            return false;
        }

        // Attach the 3 MRT output textures for this slot
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, albedoOut, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, normalOut, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT2, GL11C.GL_TEXTURE_2D, specOut, 0);
        if (GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            return false;
        }

        GL11C.glViewport(0, 0, slot.width(), slot.height());

        boolean snapCrisp = profile.crispPixelAlbedo();
        int crispOrLinear = snapCrisp ? nearestSamplerId : linearSamplerId;
        bindInputUnit(0, baseAlbedo.glId, crispOrLinear);
        bindInputUnit(1, baseNormal.glId > 0 ? baseNormal.glId : fallbackWhiteTexId,
                profile.normalFilter() == NormalMapFilter.NEAREST ? nearestSamplerId : linearSamplerId);
        // LabPBR G contains discrete metal IDs and B switches representation at 64/65.
        // Keep these integer classifications exact for every albedo style and resolution.
        bindInputUnit(2, baseSpecular.glId > 0 ? baseSpecular.glId : fallbackWhiteTexId, nearestSamplerId);
        bindInputUnit(3, surfaceZones.glId > 0 ? surfaceZones.glId : fallbackWhiteTexId, crispOrLinear);
        bindInputUnit(4, flowMap.glId > 0 ? flowMap.glId : fallbackWhiteTexId, linearSamplerId);
        bindInputUnit(5, vibrantMer.glId > 0 ? vibrantMer.glId : fallbackWhiteTexId, crispOrLinear);

        GL20C.glUniform4f(uState0, sink.wetness, sink.rainExposure, sink.submersion, sink.dropletActivity);
        GL20C.glUniform4f(uState1, sink.sheenBoost, sink.frostLevel, state.timeSeconds(), state.entitySeed());
        GL20C.glUniform4f(uWetParams, profile.maxDarkening(), profile.saturationBoost(), profile.wetSmoothnessTarget(), profile.wetF0());
        GL20C.glUniform4f(uDropParams0, profile.dropletScale(), profile.dropletStrength(), profile.dropletSpeed(), profile.microDropletScale());
        GL20C.glUniform4f(uDropParams1, profile.streakStrength(), profile.dropletRefractionDarken(), profile.stainContrast(), profile.normalCompensation());
        GL20C.glUniform4f(uModeParams,
                profile.staticSheenScale(),
                effectiveStyle == DropletStyle.PIXEL_ALIGNED ? 1.0f : 0.0f,
                (float) profile.pixelGridSize(),
                useVibrant ? 1.0f : 0.0f);
        GL20C.glUniform4f(uInputFlags,
                baseNormal.glId > 0 ? 1.0f : 0.0f,
                useVibrant ? (vibrantMer.glId > 0 ? 1.0f : 0.0f) : (baseSpecular.glId > 0 ? 1.0f : 0.0f),
                surfaceZones.glId > 0 ? 1.0f : 0.0f,
                flowMap.glId > 0 ? 1.0f : 0.0f);
        SurfaceMaterialPreset materialPreset = profile.materialPreset();
        if (uMaterialPreset >= 0) GL20C.glUniform1i(uMaterialPreset, materialPreset.shaderId());
        if (uMaterialPresetParams >= 0) {
            GL20C.glUniform4f(uMaterialPresetParams, materialPreset.perceptualSmoothness(),
                    materialPreset.labPbrF0Normalized(), materialPreset.porosityNormalized(), 1.0f);
        }
        if (uMaterialPresetAccentParams >= 0) {
            SurfaceMaterialPreset accent = materialPreset.albedoAccent();
            GL20C.glUniform4f(uMaterialPresetAccentParams, accent.perceptualSmoothness(),
                    accent.labPbrF0Normalized(), accent.porosityNormalized(), 1.0f);
        }
        UnrealSurfaceMaterial ue5 = profile.ue5Material();
        if (uUe5Surface >= 0) {
            GL20C.glUniform4f(uUe5Surface, ue5.baseRoughness(), ue5.clearCoat(), ue5.anisotropy(), ue5.specular());
        }
        if (uUe5Coat >= 0) {
            GL20C.glUniform4f(uUe5Coat, ue5.clearCoatRoughness(), 0.0f, 0.0f, 0.0f);
        }

        GL20C.glUniform4f(uSamplingParams,
                snapCrisp ? 1.0f : 0.0f,
                (float) baseAlbedo.width,
                (float) baseAlbedo.height,
                (float) slot.width());

        VibrantTextureSet vset = resolved.vibrantTextureSet();
        if (vset != null) {
            GL20C.glUniform4f(uVibrantUniforms, vset.metalness(), vset.emissive(), vset.roughness(), vset.subsurface());
        } else {
            GL20C.glUniform4f(uVibrantUniforms, 0.0f, 0.0f, 1.0f, 0.0f);
        }

        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);

        // For crisp pixel-art / alpha-cutout albedo slots (any resolution 64..1024px+), keep
        // exact GL_NEAREST min/mag and disable mipmaps so transparent (0,0,0,0) background texels
        // never bleed dark fringes into cutout edges (leaves, wings, frills).
        if (snapCrisp) {
            configureCrispNoMip(albedoOut);
        } else if (slot.mipLevels() > 1) {
            generateMips(albedoOut, slot.mipLevels(), GL11C.GL_LINEAR);
        }
        if (slot.mipLevels() > 1) {
            generateMips(normalOut, slot.mipLevels(), GL11C.GL_LINEAR);
            // G carries exact LabPBR metal IDs; linear mip generation would create invalid IDs.
            setMaxMipLevel(specOut, 0);
        }
        return true;
    }

    /**
     * One-time native-resolution passthrough copy for per-fragment Endfield rendering mode:
     * preserves exact untouched native pixels in the entity's dedicated slot (so each instance has
     * a unique {@code albedoGlId} for per-instance state isolation with minimal VRAM & zero per-frame FBO cost).
     */
    public boolean compositeNativePassthrough(
            DynamicSurfaceSlot slot,
            ResolvedProfile resolved,
            Identifier runtimeBaseAlbedoId) {
        if (!LumenGpu.getDevice().isOpenGl()) {
            return copyPassthroughNative(slot, resolved, runtimeBaseAlbedoId);
        }
        EntitySurfaceState dryState = EntitySurfaceState.dry(0.0f, 0.0f, 0.0);
        EntitySurfaceLayer.UniformSink zeroSink = new EntitySurfaceLayer.UniformSink();
        zeroSink.reset();
        return compositeSlot(slot, resolved, runtimeBaseAlbedoId, dryState, zeroSink, DropletStyle.HIGH_RES_SMOOTH);
    }

    private boolean copyPassthroughNative(
            DynamicSurfaceSlot slot,
            ResolvedProfile resolved,
            Identifier runtimeBaseAlbedoId) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return false;
        }
        GpuTexture dstAlbedo = slot.albedoGpu();
        GpuTexture dstNormal = slot.normalGpu();
        GpuTexture dstSpec = slot.specularGpu();
        if (dstAlbedo == null || dstNormal == null || dstSpec == null) {
            return false;
        }
        TextureManager texMgr = mc.getTextureManager();
        EntitySurfaceProfile profile = resolved.profile();
        Identifier albedoSourceId = profile.albedoOverride() != null ? profile.albedoOverride() : runtimeBaseAlbedoId;
        TexRef baseAlbedo = resolveGlTexture(texMgr, albedoSourceId);
        if (baseAlbedo.gpuTexture() == null) {
            return false;
        }
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        copyOrClearTexture(encoder, baseAlbedo.gpuTexture(), dstAlbedo, new Vector4f(1.0f, 1.0f, 1.0f, 1.0f));
        TexRef baseNormal = resolveGlTexture(texMgr, slot.normalSource());
        copyOrClearTexture(encoder, baseNormal.gpuTexture(), dstNormal, new Vector4f(0.5f, 0.5f, 1.0f, 1.0f));
        TexRef baseSpec = resolveGlTexture(texMgr, profile.specularMapFor(runtimeBaseAlbedoId));
        copyOrClearTexture(encoder, baseSpec.gpuTexture(), dstSpec, new Vector4f(0.0f, 0.0f, 0.0f, 0.0f));
        return true;
    }

    private static void copyOrClearTexture(
            CommandEncoder encoder,
            @Nullable GpuTexture src,
            GpuTexture dst,
            Vector4f fallbackClear) {
        int w = dst.getWidth(0);
        int h = dst.getHeight(0);
        if (src != null && !src.isClosed()
                && src.getWidth(0) == w && src.getHeight(0) == h
                && src.getFormat() == dst.getFormat()
                && (src.usage() & GpuTexture.USAGE_COPY_SRC) != 0
                && (dst.usage() & GpuTexture.USAGE_COPY_DST) != 0) {
            encoder.copyTextureToTexture(src, dst, 0, 0, 0, 0, 0, w, h);
        } else {
            encoder.clearColorTexture(dst, fallbackClear);
        }
    }

    public static TexRef resolveTexture(@Nullable Identifier id) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return TexRef.NONE;
        }
        return resolveGlTexture(mc.getTextureManager(), id);
    }

    public void endBatch() {
        if (!batchActive) {
            return;
        }
        batchActive = false;
        if (!LumenGpu.getDevice().isOpenGl()) {
            return;
        }

        // Detach MRT textures before restoring previous FBO
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT1, GL11C.GL_TEXTURE_2D, 0, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT2, GL11C.GL_TEXTURE_2D, 0, 0);

        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevReadFbo);
        GL20C.glUseProgram(prevProgram);
        GL30C.glBindVertexArray(prevVao);
        GL11C.glViewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3]);
        GL11C.glColorMask(prevColorMask[0], prevColorMask[1], prevColorMask[2], prevColorMask[3]);
        setEnabled(GL11C.GL_BLEND, prevBlend);
        setEnabled(GL11C.GL_DEPTH_TEST, prevDepth);
        setEnabled(GL11C.GL_CULL_FACE, prevCull);
        setEnabled(GL11C.GL_SCISSOR_TEST, prevScissor);
        for (int unit = 0; unit < 6; unit++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex2D[unit]);
            GL33C.glBindSampler(unit, prevSamplers[unit]);
        }
        GL13C.glActiveTexture(prevActiveTex);
    }

    /**
     * Dumps a slot's composited Albedo, Normal, and Specular textures to PNG files for offline
     * inspection and debugging.
     */
    public boolean dumpSlotToDirectory(DynamicSurfaceSlot slot, Path outDir) throws IOException {
        RenderSystem.assertOnRenderThread();
        if (!slot.hasRenderedContent()) {
            return false;
        }
        Files.createDirectories(outDir);
        dumpGlTextureToPng(slot.albedoGlId(), slot.width(), slot.height(), outDir.resolve("slot_" + slot.index() + "_albedo.png"));
        dumpGlTextureToPng(slot.normalGlId(), slot.width(), slot.height(), outDir.resolve("slot_" + slot.index() + "_n.png"));
        dumpGlTextureToPng(slot.specularGlId(), slot.width(), slot.height(), outDir.resolve("slot_" + slot.index() + "_s.png"));
        return true;
    }

    @Override
    public void close() {
        if (batchActive) {
            endBatch();
        }
        if (programId != 0) {
            GL20C.glDeleteProgram(programId);
            programId = 0;
        }
        if (fboId != 0) {
            GL30C.glDeleteFramebuffers(fboId);
            fboId = 0;
        }
        if (emptyVaoId != 0) {
            GL30C.glDeleteVertexArrays(emptyVaoId);
            emptyVaoId = 0;
        }
        if (fallbackWhiteTexId != 0) {
            GL11C.glDeleteTextures(fallbackWhiteTexId);
            fallbackWhiteTexId = 0;
        }
        if (linearSamplerId != 0) {
            GL33C.glDeleteSamplers(linearSamplerId);
            linearSamplerId = 0;
        }
        if (nearestSamplerId != 0) {
            GL33C.glDeleteSamplers(nearestSamplerId);
            nearestSamplerId = 0;
        }
        initialized = false;
    }

    private void cacheUniformLocations(int prog) {
        uBaseAlbedo = GL20C.glGetUniformLocation(prog, "uBaseAlbedo");
        uBaseNormal = GL20C.glGetUniformLocation(prog, "uBaseNormal");
        uBaseSpecular = GL20C.glGetUniformLocation(prog, "uBaseSpecular");
        uSurfaceZones = GL20C.glGetUniformLocation(prog, "uSurfaceZones");
        uFlowMap = GL20C.glGetUniformLocation(prog, "uFlowMap");
        uVibrantMer = GL20C.glGetUniformLocation(prog, "uVibrantMer");
        uState0 = GL20C.glGetUniformLocation(prog, "uState0");
        uState1 = GL20C.glGetUniformLocation(prog, "uState1");
        uWetParams = GL20C.glGetUniformLocation(prog, "uWetParams");
        uDropParams0 = GL20C.glGetUniformLocation(prog, "uDropParams0");
        uDropParams1 = GL20C.glGetUniformLocation(prog, "uDropParams1");
        uModeParams = GL20C.glGetUniformLocation(prog, "uModeParams");
        uInputFlags = GL20C.glGetUniformLocation(prog, "uInputFlags");
        uSamplingParams = GL20C.glGetUniformLocation(prog, "uSamplingParams");
        uVibrantUniforms = GL20C.glGetUniformLocation(prog, "uVibrantUniforms");
        uMaterialPreset = GL20C.glGetUniformLocation(prog, "uMaterialPreset");
        uMaterialPresetParams = GL20C.glGetUniformLocation(prog, "uMaterialPresetParams");
        uMaterialPresetAccentParams = GL20C.glGetUniformLocation(prog, "uMaterialPresetAccentParams");
        uUe5Surface = GL20C.glGetUniformLocation(prog, "uUe5Surface");
        uUe5Coat = GL20C.glGetUniformLocation(prog, "uUe5Coat");
    }

    private static void bindInputUnit(int unit, int glTexId, int samplerId) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexId);
        GL33C.glBindSampler(unit, samplerId);
    }

    private static int createInputSampler(int filter) {
        int sampler = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        return sampler;
    }

    private static void setMaxMipLevel(int textureId, int maxLevel) {
        int previous = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, textureId);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, maxLevel);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, previous);
    }

    private static void configureCrispNoMip(int glTexId) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GL33C.glBindSampler(0, 0);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexId);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
    }

    private static void generateMips(int glTexId, int mipLevels, int magFilter) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GL33C.glBindSampler(0, 0);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexId);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, Math.max(0, mipLevels - 1));
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, magFilter);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
    }

    private static TexRef resolveGlTexture(TextureManager texMgr, @Nullable Identifier id) {
        if (id == null) {
            return TexRef.NONE;
        }
        try {
            AbstractTexture tex = texMgr.getTexture(id);
            if (tex == null) {
                return TexRef.NONE;
            }
            GpuTexture gpu = tex.getTexture();
            if (gpu != null && !gpu.isClosed()) {
                int glId = gpu instanceof GlTexture gl ? gl.glId() : 0;
                GpuTextureView view = tex.getTextureView();
                return new TexRef(glId, gpu, view, gpu.getWidth(0), gpu.getHeight(0));
            }
        } catch (Exception ignored) {
        }
        return TexRef.NONE;
    }

    private static void dumpGlTextureToPng(int glTexId, int width, int height, Path path) throws IOException {
        if (glTexId <= 0 || width <= 0 || height <= 0) {
            return;
        }
        int prevActive = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        int prevTex = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        int prevPackPbo = GL11C.glGetInteger(GL21C.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevPackAlign = GL11C.glGetInteger(GL11C.GL_PACK_ALIGNMENT);
        int prevPackRowLen = GL11C.glGetInteger(GL11C.GL_PACK_ROW_LENGTH);
        int prevPackSkipRows = GL11C.glGetInteger(GL11C.GL_PACK_SKIP_ROWS);
        int prevPackSkipPixels = GL11C.glGetInteger(GL11C.GL_PACK_SKIP_PIXELS);
        ByteBuffer buf = MemoryUtil.memAlloc(width * height * 4);
        try {
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
            GL11C.glPixelStorei(GL11C.GL_PACK_ALIGNMENT, 1);
            GL11C.glPixelStorei(GL11C.GL_PACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL11C.GL_PACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL11C.GL_PACK_SKIP_PIXELS, 0);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, glTexId);
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, buf);
            try (NativeImage img = new NativeImage(width, height, false)) {
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int idx = (y * width + x) * 4;
                        int r = buf.get(idx) & 0xFF;
                        int g = buf.get(idx + 1) & 0xFF;
                        int b = buf.get(idx + 2) & 0xFF;
                        int a = buf.get(idx + 3) & 0xFF;
                        int argb = (a << 24) | (r << 16) | (g << 8) | b;
                        img.setPixel(x, y, argb);
                    }
                }
                img.writeToFile(path);
            }
        } finally {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex);
            GL13C.glActiveTexture(prevActive);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, prevPackPbo);
            GL11C.glPixelStorei(GL11C.GL_PACK_ALIGNMENT, prevPackAlign);
            GL11C.glPixelStorei(GL11C.GL_PACK_ROW_LENGTH, prevPackRowLen);
            GL11C.glPixelStorei(GL11C.GL_PACK_SKIP_ROWS, prevPackSkipRows);
            GL11C.glPixelStorei(GL11C.GL_PACK_SKIP_PIXELS, prevPackSkipPixels);
            MemoryUtil.memFree(buf);
        }
    }

    private static int create1x1Texture(int abgr) {
        int id = GL11C.glGenTextures();
        int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var px = stack.ints(abgr);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, 1, 1, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
        }
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
        return id;
    }

    private static String readShaderSource(ResourceManager manager, Identifier id) throws IOException {
        Optional<Resource> res = manager.getResource(id);
        if (res.isEmpty()) {
            throw new IOException("Missing entity PBR compositor shader resource: " + id);
        }
        try (var in = res.get().open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static int compileShader(int type, String source, Identifier id) {
        int shader = GL20C.glCreateShader(type);
        GL20C.glShaderSource(shader, source);
        GL20C.glCompileShader(shader);
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == GL11C.GL_FALSE) {
            String log = GL20C.glGetShaderInfoLog(shader);
            GL20C.glDeleteShader(shader);
            throw new IllegalStateException("Failed to compile " + id + ": " + log);
        }
        return shader;
    }

    private static void setEnabled(int cap, boolean enable) {
        if (enable) GL11C.glEnable(cap);
        else GL11C.glDisable(cap);
    }

    public record TexRef(int glId, @Nullable GpuTexture gpuTexture, @Nullable GpuTextureView gpuView, int width, int height) {
        public static final TexRef NONE = new TexRef(0, null, null, 0, 0);
    }
}
