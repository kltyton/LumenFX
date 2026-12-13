package com.kltyton.lumenfx.client.render.material.overlay;

import com.kltyton.lumenfx.api.client.material.MaterialSlotOverlayProfile;
import com.kltyton.lumenfx.api.client.material.MaterialSlotOverlayProfile.BindingKey;
import com.kltyton.lumenfx.api.client.material.MaterialSlotOverlayState;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Manages cached per-target RenderTypes and frame-scoped GPU uniform uploads on MC 26.3. */
public final class MaterialSlotOverlayRegistry {
    private static final int INITIAL_UNIFORM_CAPACITY = 16;
    private static final long TIME_ORIGIN_NANOS = System.nanoTime();
    private static final double TIME_WRAP_SECONDS = 3600.0;

    private static final WeakHashMap<Object, Map<BindingKey, RenderType>> TARGET_RENDER_TYPES = new WeakHashMap<>();
    private static final Map<BindingKey, TransientPool> TRANSIENT_POOLS = new HashMap<>();
    private static final Set<BindingKey> REGISTERED_BINDING_KEYS = new LinkedHashSet<>();

    private static @Nullable DynamicGpuDataStorage<OverlayUniform> uniformStorage;

    private MaterialSlotOverlayRegistry() { }

    public static synchronized @Nullable RenderType resolveForTarget(
            Object targetKey, MaterialSlotOverlayProfile profile) {
        MaterialSlotOverlayState state = profile.evaluate(targetKey);
        if (state == null) return null;
        BindingKey bindingKey = profile.bindingKey();
        Map<BindingKey, RenderType> perTarget = TARGET_RENDER_TYPES.computeIfAbsent(targetKey, ignored -> new HashMap<>(2));
        RenderType renderType = perTarget.computeIfAbsent(bindingKey, MaterialSlotOverlayRegistry::createRenderType);
        attachState(renderType, state);
        return renderType;
    }

    public static synchronized @Nullable RenderType resolveForStrength(
            float strength, MaterialSlotOverlayProfile profile) {
        MaterialSlotOverlayState state = profile.evaluate(strength);
        if (state == null) return null;
        BindingKey bindingKey = profile.bindingKey();
        TransientPool pool = TRANSIENT_POOLS.computeIfAbsent(bindingKey, TransientPool::new);
        RenderType renderType = pool.acquire();
        attachState(renderType, state);
        return renderType;
    }

    public static GpuBufferSlice uploadUniform(MaterialSlotOverlayState state) {
        DynamicGpuDataStorage<OverlayUniform> storage = ensureUniformStorage();
        float timeSeconds = (float) (((System.nanoTime() - TIME_ORIGIN_NANOS) * 1.0e-9) % TIME_WRAP_SECONDS);
        return storage.writeData(new OverlayUniform(state, timeSeconds));
    }

    public static synchronized void endFrame() {
        for (TransientPool pool : TRANSIENT_POOLS.values()) pool.resetFrame();
        if (uniformStorage != null) uniformStorage.endFrame();
    }

    public static synchronized void clearTarget(Object targetKey) { TARGET_RENDER_TYPES.remove(targetKey); }

    public static synchronized void clearAll() {
        TARGET_RENDER_TYPES.clear();
        TRANSIENT_POOLS.clear();
    }

    public static synchronized void registerProfile(MaterialSlotOverlayProfile profile) {
        REGISTERED_BINDING_KEYS.add(Objects.requireNonNull(profile, "profile").bindingKey());
    }

    public static synchronized void prewarm() {
        if (!RenderSystem.isOnRenderThread() || com.kltyton.lumenfx.gpu.LumenGpu.tryGetDevice() == null) return;
        ensureUniformStorage();
        var device = RenderSystem.getDevice();
        MaterialSlotOverlayPipelines.register(pipeline ->
                com.kltyton.lumenfx.client.graphics.RenderPearlCompat.precompilePipeline(device, pipeline));

        var texturesToWarm = new LinkedHashSet<Identifier>();
        texturesToWarm.add(MaterialSlotOverlayProfile.DEFAULT_FLAT_NORMAL_MAP);
        texturesToWarm.add(MaterialSlotOverlayProfile.DEFAULT_WHITE_TEXTURE);
        for (BindingKey key : REGISTERED_BINDING_KEYS) collectBindingTextures(key, texturesToWarm);
        for (BindingKey key : TRANSIENT_POOLS.keySet()) collectBindingTextures(key, texturesToWarm);
        for (Map<BindingKey, RenderType> perTarget : TARGET_RENDER_TYPES.values()) {
            for (BindingKey key : perTarget.keySet()) collectBindingTextures(key, texturesToWarm);
        }
        var mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null) {
            var textureManager = mc.getTextureManager();
            var resourceManager = mc.getResourceManager();
            for (Identifier id : texturesToWarm) {
                if (resourceManager == null || resourceManager.getResource(id).isPresent()) textureManager.getTexture(id);
            }
        }

        for (boolean additive : new boolean[] { true, false }) {
            for (boolean doubleSided : new boolean[] { true, false }) {
                for (boolean depthOffset : new boolean[] { false, true }) {
                    BindingKey canonical = new BindingKey(
                            MaterialSlotOverlayProfile.DEFAULT_FLAT_NORMAL_MAP,
                            MaterialSlotOverlayProfile.DEFAULT_WHITE_TEXTURE,
                            MaterialSlotOverlayProfile.DEFAULT_WHITE_TEXTURE,
                            additive, doubleSided, depthOffset);
                    TRANSIENT_POOLS.computeIfAbsent(canonical, TransientPool::new).prewarm();
                }
            }
        }
        for (BindingKey key : REGISTERED_BINDING_KEYS) TRANSIENT_POOLS.computeIfAbsent(key, TransientPool::new).prewarm();
    }

    private static void collectBindingTextures(BindingKey key, Set<Identifier> out) {
        out.add(key.normalMap());
        out.add(key.detailNoiseMap());
        out.add(key.areaMaskMap());
    }

    public static synchronized void onResourceReload() {
        TARGET_RENDER_TYPES.clear();
        TRANSIENT_POOLS.clear();
    }

    public static synchronized void close() {
        TARGET_RENDER_TYPES.clear();
        TRANSIENT_POOLS.clear();
        if (uniformStorage != null) {
            uniformStorage.close();
            uniformStorage = null;
        }
    }

    private static DynamicGpuDataStorage<OverlayUniform> ensureUniformStorage() {
        DynamicGpuDataStorage<OverlayUniform> storage = uniformStorage;
        if (storage == null) {
            storage = new DynamicGpuDataStorageMapped<>(
                    "LumenFX Material Slot Overlay UBO",
                    MaterialSlotOverlayState.STD140_BYTES,
                    INITIAL_UNIFORM_CAPACITY,
                    GpuBuffer.USAGE_UNIFORM);
            uniformStorage = storage;
        }
        return storage;
    }

    private static void attachState(RenderType renderType, MaterialSlotOverlayState state) {
        ((MaterialSlotOverlayAccess) (Object) renderType).lumenfx$setOverlayState(state);
    }

    private static RenderType createRenderType(BindingKey key) {
        RenderPipeline pipeline = MaterialSlotOverlayPipelines.select(key.additive(), key.doubleSided());
        RenderSetup.RenderSetupBuilder builder = RenderSetup.builder(pipeline)
                .withTexture("Sampler0", key.normalMap(),
                        () -> RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR))
                .withTexture("Sampler1", key.detailNoiseMap(),
                        () -> RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR))
                .withTexture("Sampler3", key.areaMaskMap(),
                        () -> RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR))
                .useLightmap();
        if (key.depthOffset()) builder.setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING);
        if (!key.additive()) builder.sortOnUpload();
        String name = "lumenfx_material_slot_overlay_" + (key.additive() ? "add" : "alpha")
                + (key.doubleSided() ? "_2s" : "_1s");
        return RenderType.create(name, builder.createRenderSetup());
    }

    private record OverlayUniform(MaterialSlotOverlayState state, float timeSeconds)
            implements DynamicGpuDataStorage.DynamicGpuData {
        @Override
        public void write(ByteBuffer buffer) { state.writeStd140(buffer, timeSeconds); }
    }

    private static final class TransientPool {
        private final BindingKey key;
        private final List<RenderType> entries = new ArrayList<>(4);
        private int cursor;

        private TransientPool(BindingKey key) { this.key = key; }

        private RenderType acquire() {
            if (cursor < entries.size()) return entries.get(cursor++);
            RenderType created = createRenderType(key);
            entries.add(created);
            cursor++;
            return created;
        }

        private void prewarm() { if (entries.isEmpty()) entries.add(createRenderType(key)); }

        private void resetFrame() { cursor = 0; }
    }
}
