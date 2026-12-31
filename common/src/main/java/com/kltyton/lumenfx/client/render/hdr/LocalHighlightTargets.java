package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.effect.HighlightMapping;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/**
 * Lazy offscreen translucency targets for effects that explicitly opt into local highlight mapping.
 *
 * <p>Allocates zero GPU textures unless an opted-in effect actually renders on a native UNORM display pass.</p>
 */
final class LocalHighlightTargets implements AutoCloseable {
    private static final Vector4f TRANSLUCENCY_CLEAR = new Vector4f(0, 0, 0, 1);
    private static final Vector4f MODULATION_IDENTITY = new Vector4f(1, 1, 1, 1);

    private record SlotKey(TranslucencyPass stage, HighlightMapping mapping) { }

    static final class Slot {
        final HighlightMapping mapping;
        LumenTextureTarget layer;
        @Nullable LumenTextureTarget modulation;
        boolean ready;
        boolean depthInitialized;
        boolean modulationActive;

        Slot(HighlightMapping mapping, LumenTextureTarget layer) {
            this.mapping = mapping;
            this.layer = layer;
        }

        void resetFrame() {
            ready = false;
            depthInitialized = false;
            modulationActive = false;
        }

        void destroy() {
            if (layer != null) {
                layer.destroyBuffers();
                layer = null;
            }
            if (modulation != null) {
                modulation.destroyBuffers();
                modulation = null;
            }
            resetFrame();
        }
    }

    record ActiveLayer(HighlightMapping mapping, LumenGpuTextureView color, @Nullable LumenGpuTextureView modulation) { }

    private final Map<SlotKey, Slot> slots = new LinkedHashMap<>();
    private final EnumMap<TranslucencyPass, List<Slot>> activeByStage = new EnumMap<>(TranslucencyPass.class);
    private @Nullable LumenTextureTarget lightLayer;

    LumenTextureTarget beginLightLayer(int width, int height, LumenGpuFormat format) {
        if (lightLayer != null && lightLayer.getColorTexture().getFormat() != format) {
            lightLayer.destroyBuffers();
            lightLayer = null;
        }
        if (lightLayer == null) {
            lightLayer = new LumenTextureTarget("LumenFX local highlight light layer", width, height, false, format);
        } else if (lightLayer.width != width || lightLayer.height != height) {
            lightLayer.resize(width, height);
        }
        LumenGpu.getDevice().createCommandEncoder().clearColorTexture(lightLayer.getColorTexture(), TRANSLUCENCY_CLEAR);
        return lightLayer;
    }

    Slot ensureSlot(TranslucencyPass stage, HighlightMapping mapping, int width, int height, LumenGpuFormat format) {
        var key = new SlotKey(stage, mapping);
        Slot slot = slots.get(key);
        if (slot != null && slot.layer.getColorTexture().getFormat() != format) {
            slot.destroy();
            slots.remove(key);
            slot = null;
        }
        if (slot == null) {
            var layer = new LumenTextureTarget("LumenFX " + stage + " local highlight layer", width, height, true, format);
            slot = new Slot(mapping, layer);
            slots.put(key, slot);
        } else if (slot.layer.width != width || slot.layer.height != height) {
            slot.layer.resize(width, height);
            slot.ready = false;
            slot.depthInitialized = false;
            if (slot.modulation != null) {
                slot.modulation.resize(width, height);
                slot.modulationActive = false;
            }
        }
        return slot;
    }

    void markReady(TranslucencyPass stage, Slot slot) {
        if (!slot.ready) {
            LumenGpu.getDevice().createCommandEncoder().clearColorTexture(slot.layer.getColorTexture(), TRANSLUCENCY_CLEAR);
            slot.ready = true;
            activeByStage.computeIfAbsent(stage, k -> new ArrayList<>(2)).add(slot);
        }
    }

    LumenRenderTarget beginModulation(TranslucencyPass stage, HighlightMapping mapping, LumenRenderTarget colorLayer) {
        var slot = slots.get(new SlotKey(stage, mapping));
        if (slot == null || !slot.ready || slot.layer != colorLayer) {
            throw new IllegalStateException("Local highlight modulation requires the active local highlight layer");
        }
        LumenGpuFormat format = colorLayer.getColorTexture().getFormat();
        if (slot.modulation != null && slot.modulation.getColorTexture().getFormat() != format) {
            slot.modulation.destroyBuffers();
            slot.modulation = null;
            slot.modulationActive = false;
        }
        if (slot.modulation == null) {
            slot.modulation = new LumenTextureTarget(
                    "LumenFX " + stage + " local highlight modulation", colorLayer.width, colorLayer.height, true, format);
        } else if (slot.modulation.width != colorLayer.width || slot.modulation.height != colorLayer.height) {
            slot.modulation.resize(colorLayer.width, colorLayer.height);
            slot.modulationActive = false;
        }
        if (!slot.modulationActive) {
            LumenGpu.getDevice().createCommandEncoder().clearColorTexture(slot.modulation.getColorTexture(), MODULATION_IDENTITY);
            slot.modulationActive = true;
        }
        slot.modulation.copyDepthFrom(colorLayer);
        return slot.modulation;
    }

    boolean hasStage(TranslucencyPass stage) {
        var list = activeByStage.get(stage);
        return list != null && !list.isEmpty();
    }

    List<ActiveLayer> activeLayers(TranslucencyPass stage) {
        var list = activeByStage.get(stage);
        if (list == null || list.isEmpty()) return List.of();
        var result = new ArrayList<ActiveLayer>(list.size());
        for (Slot slot : list) {
            if (!slot.ready) continue;
            LumenGpuTextureView modView = slot.modulationActive && slot.modulation != null
                    ? slot.modulation.getColorTextureView() : null;
            result.add(new ActiveLayer(slot.mapping, slot.layer.getColorTextureView(), modView));
        }
        return result;
    }

    void reset() {
        for (Slot slot : slots.values()) {
            slot.resetFrame();
        }
        activeByStage.clear();
    }

    @Override
    public void close() {
        for (Slot slot : slots.values()) {
            slot.destroy();
        }
        slots.clear();
        activeByStage.clear();
        if (lightLayer != null) {
            lightLayer.destroyBuffers();
            lightLayer = null;
        }
    }
}
