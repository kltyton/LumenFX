package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.NormalMapFilter;
import com.kltyton.lumenfx.api.client.surface.SurfaceMaterialPreset;
import com.kltyton.lumenfx.api.client.surface.UnrealSurfaceMaterial;
import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.samplers.ProgramSamplers;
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
import org.lwjgl.system.MemoryUtil;

/**
 * Dual-backend (Vulkan and OpenGL) RenderPearl entity surface program runtime for Iris 1.12+.
 *
 * <p>Supplies the {@value EntitySurfaceShaderSource#UBO_BLOCK_NAME} std140 UBO slice via Iris's
 * {@code drawResources} map and binds the four dynamic surface textures through Iris's draw
 * {@link ProgramSamplers} bindings without issuing raw OpenGL calls.</p>
 */
public final class IrisEntitySurfaceProgram {
    private static final AtomicInteger PATCHED_PROGRAM_COUNT = new AtomicInteger();

    private static final Matrix4f TEMP_PROJ_INV = new Matrix4f();
    private static final Matrix3f TEMP_VIEW_TO_WORLD = new Matrix3f();
    private static final float[] FRAME_PROJ_INV_MAT16 = new float[16];
    private static final float[] FRAME_VIEW_TO_WORLD_MAT9 = new float[9];
    private static final Vector3f TEMP_VEC = new Vector3f();

    private static long currentFrameId = 0L;
    private static long frameCameraComputedId = -1L;
    private static float frameVw = 1280.0F;
    private static float frameVh = 720.0F;
    private static boolean frameProjInvValid = false;
    private static boolean frameMvValid = false;
    private static float frameUpX;
    private static float frameUpY = 1.0F;
    private static float frameUpZ;
    private static float frameSunX = 0.72F;
    private static float frameSunY = 0.62F;
    private static float frameSunZ = 0.25F;
    private static float frameSunInt = 0.75F;
    private static @Nullable Matrix4fc frameModelView;
    private static double frameCamX;
    private static double frameCamY;
    private static double frameCamZ;

    private static @Nullable GpuBuffer inactiveUboBuffer;
    private static @Nullable GpuBufferSlice inactiveUboSlice;
    private static @Nullable GpuTexture fallbackWhiteTexture;
    private static @Nullable GpuTextureView fallbackWhiteView;

    public static void beginFrame(long frameIndex) {
        currentFrameId = frameIndex;
        frameCameraComputedId = -1L;
        ensureFallbackWhiteTexture();
    }

    public static boolean hasPatchedEntityPrograms() {
        return PATCHED_PROGRAM_COUNT.get() > 0;
    }

    public static void onProgramPatched() {
        PATCHED_PROGRAM_COUNT.incrementAndGet();
    }

    public static void onProgramClosed() {
        PATCHED_PROGRAM_COUNT.updateAndGet(v -> Math.max(0, v - 1));
    }

    public static void registerDrawSamplers(
            ProgramSamplers samplers,
            Supplier<@Nullable DynamicSurfaceRenderBinding> activeBinding
    ) {
        samplers.addDrawTextureSampler(
                new SamplerHolder.TextureBinding(
                        "lumenfx/surface_zones",
                        () -> resolveView(activeBinding.get(), 0),
                        () -> null,
                        IrisEntitySurfaceProgram::nearestSampler
                ),
                false,
                "lfxSurf_ZonesTex"
        );
        samplers.addDrawTextureSampler(
                new SamplerHolder.TextureBinding(
                        "lumenfx/surface_spec",
                        () -> resolveView(activeBinding.get(), 1),
                        () -> null,
                        IrisEntitySurfaceProgram::nearestSampler
                ),
                false,
                "lfxSurf_SpecTex"
        );
        samplers.addDrawTextureSampler(
                new SamplerHolder.TextureBinding(
                        "lumenfx/surface_normal",
                        () -> resolveView(activeBinding.get(), 2),
                        () -> null,
                        () -> resolveNormalSampler(activeBinding.get())
                ),
                false,
                "lfxSurf_NormalTex"
        );
        samplers.addDrawTextureSampler(
                new SamplerHolder.TextureBinding(
                        "lumenfx/surface_flow",
                        () -> resolveView(activeBinding.get(), 3),
                        () -> null,
                        IrisEntitySurfaceProgram::linearSampler
                ),
                false,
                "lfxSurf_FlowTex"
        );
    }

    public static Map<String, Object> prepareDraw(
            Map<String, Object> drawResources,
            Consumer<@Nullable DynamicSurfaceRenderBinding> bindingSetter
    ) {
        DynamicSurfaceRenderBinding binding = resolveActiveBinding(drawResources);
        bindingSetter.accept(binding);
        GpuBufferSlice slice = binding == null
                ? ensureInactiveUboSlice()
                : uploadActiveUboSlice(binding, NativeSpriteSurfaceContext.currentDraw());
        Map<String, Object> enriched = new HashMap<>(drawResources.size() + 2);
        enriched.putAll(drawResources);
        enriched.put(EntitySurfaceShaderSource.UBO_BLOCK_NAME, slice);
        return enriched;
    }

    private static @Nullable DynamicSurfaceRenderBinding resolveActiveBinding(Map<String, Object> drawResources) {
        if (!EntitySurfaceCoordinator.hasRenderBindings() || ShadowRenderingState.areShadowsCurrentlyBeingRendered()) {
            return null;
        }
        GpuTexture boundAlbedo = findSampler0Texture(drawResources);
        if (boundAlbedo == null) {
            return null;
        }
        NativeSpriteSurfaceContext.Draw sprite = NativeSpriteSurfaceContext.currentDraw();
        if (sprite != null) {
            return EntitySurfaceCoordinator.lookupSpriteRenderBinding(sprite.entityId(), sprite.baseTextureId());
        }
        DynamicSurfaceRenderBinding binding = EntitySurfaceCoordinator.lookupRenderBinding(boundAlbedo);
        if (binding != null) {
            return binding;
        }
        if (boundAlbedo instanceof GlTexture glTexture && glTexture.glId() > 0) {
            return EntitySurfaceCoordinator.lookupRenderBinding(glTexture.glId());
        }
        return null;
    }

    private static @Nullable GpuTexture findSampler0Texture(Map<String, Object> drawResources) {
        Object candidate = drawResources.get("Sampler0");
        if (!(candidate instanceof TextureViewAndSampler)) {
            candidate = drawResources.get("u_BlockTex");
        }
        if (!(candidate instanceof TextureViewAndSampler)) {
            candidate = drawResources.get("u_MainSampler");
        }
        if (candidate instanceof TextureViewAndSampler binding && binding.view() != null) {
            return binding.view().texture();
        }
        return null;
    }

    private static GpuBufferSlice ensureInactiveUboSlice() {
        if (inactiveUboSlice != null && inactiveUboBuffer != null && !inactiveUboBuffer.isClosed()) {
            return inactiveUboSlice;
        }
        ByteBuffer zeros = MemoryUtil.memCalloc(EntitySurfaceShaderSource.UBO_BYTE_SIZE);
        try {
            inactiveUboBuffer = RenderSystem.getDevice().createBuffer(
                    () -> "LumenFX Iris EntitySurface Inactive UBO",
                    GpuBuffer.USAGE_UNIFORM,
                    zeros
            );
            inactiveUboSlice = inactiveUboBuffer.slice();
            return inactiveUboSlice;
        } finally {
            MemoryUtil.memFree(zeros);
        }
    }

    private static GpuBufferSlice uploadActiveUboSlice(
            DynamicSurfaceRenderBinding binding,
            NativeSpriteSurfaceContext.@Nullable Draw sprite
    ) {
        ensureFrameCameraComputed();
        long align = Math.max(16L, LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment());
        try (var mapped = LumenGpu.getDevice().createCommandEncoder().transientMemory()
                .allocateGpuMapped(EntitySurfaceShaderSource.UBO_BYTE_SIZE, align, LumenGpuBuffer.USAGE_UNIFORM)) {
            ByteBuffer data = mapped.data().order(ByteOrder.LITTLE_ENDIAN);
            writeEntitySurfaceUbo(data, binding, sprite);
            return (GpuBufferSlice) mapped.slice().nativeHandle();
        }
    }

    private static void writeEntitySurfaceUbo(
            ByteBuffer buf,
            DynamicSurfaceRenderBinding binding,
            NativeSpriteSurfaceContext.@Nullable Draw sprite
    ) {
        EntitySurfaceProfile p = binding.profile();
        int flags = binding.irisSurfaceFlags();

        // Header: 4 ints (offset 0..16)
        buf.putInt(1);
        buf.putInt(p.materialPreset().shaderId());
        buf.putInt(0);
        buf.putInt(0);

        // lfxSurf_State0 (16..32)
        putVec4(buf, binding.wetness(), binding.rainExposure(), binding.submersion(), binding.dropletActivity());
        // lfxSurf_State1 (32..48)
        putVec4(buf, binding.sheenBoost(), binding.frostLevel(), binding.timeSeconds(), binding.entitySeed());
        // lfxSurf_WetParams (48..64)
        putVec4(buf, p.maxDarkening(), p.saturationBoost(), p.wetSmoothnessTarget(), p.wetF0());
        // lfxSurf_DropParams0 (64..80)
        putVec4(buf, p.dropletScale(), p.dropletStrength(), p.dropletSpeed(), p.microDropletScale());
        // lfxSurf_DropParams1 (80..96)
        putVec4(buf, p.streakStrength(), p.dropletRefractionDarken(), p.stainContrast(), p.normalCompensation());
        // lfxSurf_ModeParams (96..112)
        putVec4(buf, p.staticSheenScale(),
                binding.effectiveStyle() == DropletStyle.PIXEL_ALIGNED ? 1.0F : 0.0F,
                (float) p.pixelGridSize(),
                (float) flags);
        // lfxSurf_MaterialPresetParams (112..128)
        putVec4(buf, p.materialPreset().perceptualSmoothness(), p.materialPreset().labPbrF0Normalized(),
                p.materialPreset().porosityNormalized(), 1.0F);
        // lfxSurf_MaterialPresetAccentParams (128..144)
        SurfaceMaterialPreset accent = p.materialPreset().albedoAccent();
        putVec4(buf, accent.perceptualSmoothness(), accent.labPbrF0Normalized(), accent.porosityNormalized(), 1.0F);
        // lfxSurf_AtlasParams_Pad (144..160)
        putVec4(buf, p.uvPatternScale(), p.heightScale(), 0.0F, 0.0F);
        // UE5 parameters (160..224)
        UnrealSurfaceMaterial ue5 = p.ue5Material();
        putVec4(buf, ue5.hairAngelRingScale(), ue5.faceSssScale(), ue5.stockingSheerScale(), ue5.satinReflectScale());
        putVec4(buf, ue5.subsurfaceTintR(), ue5.subsurfaceTintG(), ue5.subsurfaceTintB(), ue5.fuzzScale());
        putVec4(buf, ue5.baseRoughness(), ue5.clearCoat(), ue5.anisotropy(), ue5.specular());
        putVec4(buf, ue5.clearCoatRoughness(), 0.0F, 0.0F, 0.0F);
        // View parameters (224..272)
        putVec4(buf, frameVw, frameVh, 1.0F / frameVw, 1.0F / frameVh);
        putVec4(buf, frameUpX, frameUpY, frameUpZ, 0.0F);
        putVec4(buf, frameSunX, frameSunY, frameSunZ, frameSunInt);
        // lfxSurf_ProjInv (272..336)
        if (frameProjInvValid) {
            for (int i = 0; i < 16; i++) {
                buf.putFloat(FRAME_PROJ_INV_MAT16[i]);
            }
        } else {
            for (int i = 0; i < 16; i++) {
                buf.putFloat((i % 5 == 0) ? 1.0F : 0.0F);
            }
        }
        // lfxSurf_ViewToWorld0..2 (336..384)
        if (frameMvValid) {
            putVec4(buf, FRAME_VIEW_TO_WORLD_MAT9[0], FRAME_VIEW_TO_WORLD_MAT9[1], FRAME_VIEW_TO_WORLD_MAT9[2], 0.0F);
            putVec4(buf, FRAME_VIEW_TO_WORLD_MAT9[3], FRAME_VIEW_TO_WORLD_MAT9[4], FRAME_VIEW_TO_WORLD_MAT9[5], 0.0F);
            putVec4(buf, FRAME_VIEW_TO_WORLD_MAT9[6], FRAME_VIEW_TO_WORLD_MAT9[7], FRAME_VIEW_TO_WORLD_MAT9[8], 0.0F);
        } else {
            putVec4(buf, 1.0F, 0.0F, 0.0F, 0.0F);
            putVec4(buf, 0.0F, 1.0F, 0.0F, 0.0F);
            putVec4(buf, 0.0F, 0.0F, 1.0F, 0.0F);
        }
        // lfxSurf_EntityBounds (384..400) & lfxSurf_SoakState (400..416)
        float soakH = binding.soakedHeight();
        boolean hasBounds = binding.hasPerEntityBounds() && frameMvValid && frameModelView != null;
        if (hasBounds) {
            TEMP_VEC.set(
                    (float) (binding.entityWorldX() - frameCamX),
                    (float) (binding.entityWorldY() - frameCamY),
                    (float) (binding.entityWorldZ() - frameCamZ));
            frameModelView.transformPosition(TEMP_VEC);
            float invH = 1.0F / Math.max(binding.entityHeight(), 0.25F);
            putVec4(buf, TEMP_VEC.x, TEMP_VEC.y, TEMP_VEC.z, invH);
            putVec4(buf, soakH, binding.rainWetness(), 1.0F, binding.entityBodyYawRad());
        } else {
            putVec4(buf, 0.0F, 0.0F, 0.0F, 0.0F);
            putVec4(buf, soakH, binding.rainWetness(), 0.0F, 0.0F);
        }
        // lfxSurf_MergeParams (416..432)
        putVec4(buf,
                binding.mergeEnabled() ? 1.0F : 0.0F,
                binding.mergeContinuousCoords() ? 1.0F : 0.0F,
                binding.mergeSmoothNormals() ? 1.0F : 0.0F,
                binding.mergeWorldScale());
        // lfxSurf_SpriteRect (432..448)
        if (sprite != null) {
            putVec4(buf, sprite.u0(), sprite.v0(), sprite.u1() - sprite.u0(), sprite.v1() - sprite.v0());
        } else {
            putVec4(buf, 0.0F, 0.0F, 0.0F, 0.0F);
        }
        // lfxSurf_Contacts[16] (448..704)
        float[] contacts = binding.hasPerEntityBounds()
                ? WorldSurfaceOverlayRuntime.entityContactPaths(binding.entityId())
                : null;
        for (int i = 0; i < 64; i++) {
            buf.putFloat(contacts != null && i < contacts.length ? contacts[i] : 0.0F);
        }
    }

    private static void putVec4(ByteBuffer buf, float x, float y, float z, float w) {
        buf.putFloat(x).putFloat(y).putFloat(z).putFloat(w);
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
            TEMP_VEC.set(0.0F, 1.0F, 0.0F);
            mv.transformDirection(TEMP_VEC).normalize();
            frameUpX = TEMP_VEC.x;
            frameUpY = TEMP_VEC.y;
            frameUpZ = TEMP_VEC.z;
            computeViewSun(mv, mc);
        } else {
            frameMvValid = false;
        }
    }

    private static void computeViewSun(Matrix4fc mv, @Nullable Minecraft mc) {
        float sunX = 0.72F;
        float sunY = 0.62F;
        float sunZ = 0.25F;
        float sunIntensity = 0.75F;
        if (mc != null && mc.level != null) {
            ClientLevel level = mc.level;
            long dayTime = level.getOverworldClockTime() % 24000L;
            double rad = ((dayTime / 24000.0) - 0.25) * Math.PI * 2.0;
            sunX = (float) Math.cos(rad);
            sunY = (float) Math.sin(rad);
            sunZ = 0.18F;
            if (sunY < 0.08F) {
                sunX = -sunX * 0.5F;
                sunY = Math.max(0.35F, -sunY);
                sunIntensity = 0.30F;
            } else {
                float rain = level.getRainLevel(1.0F);
                sunIntensity = 0.85F * (1.0F - rain * 0.55F);
            }
        }
        TEMP_VEC.set(sunX, sunY, sunZ).normalize();
        mv.transformDirection(TEMP_VEC).normalize();
        frameSunX = TEMP_VEC.x;
        frameSunY = TEMP_VEC.y;
        frameSunZ = TEMP_VEC.z;
        frameSunInt = sunIntensity;
    }

    private static GpuTextureView resolveView(@Nullable DynamicSurfaceRenderBinding binding, int slot) {
        if (binding != null) {
            Object raw = switch (slot) {
                case 0 -> binding.zonesGpuView();
                case 1 -> binding.specGpuView();
                case 2 -> binding.normalGpuView();
                case 3 -> binding.flowGpuView();
                default -> null;
            };
            if (raw instanceof GpuTextureView view && !view.isClosed()) {
                return view;
            }
        }
        return ensureFallbackWhiteTexture();
    }

    private static GpuSampler resolveNormalSampler(@Nullable DynamicSurfaceRenderBinding binding) {
        if (binding != null && binding.profile().normalFilter() == NormalMapFilter.NEAREST) {
            return nearestSampler();
        }
        return linearSampler();
    }

    private static GpuSampler nearestSampler() {
        return RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
    }

    private static GpuSampler linearSampler() {
        return RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
    }

    private static GpuTextureView ensureFallbackWhiteTexture() {
        if (fallbackWhiteView != null && !fallbackWhiteView.isClosed()
                && fallbackWhiteTexture != null && !fallbackWhiteTexture.isClosed()) {
            return fallbackWhiteView;
        }
        GpuDevice device = RenderSystem.getDevice();
        fallbackWhiteTexture = device.createTexture(
                () -> "LumenFX Iris EntitySurface Fallback White",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM,
                1, 1, 1, 1
        );
        ByteBuffer pixel = MemoryUtil.memAlloc(4);
        try {
            pixel.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
            device.createCommandEncoder().writeToTexture(fallbackWhiteTexture, pixel, 0, 0, 0, 0, 1, 1);
        } finally {
            MemoryUtil.memFree(pixel);
        }
        fallbackWhiteView = device.createTextureView(fallbackWhiteTexture);
        return fallbackWhiteView;
    }
}
