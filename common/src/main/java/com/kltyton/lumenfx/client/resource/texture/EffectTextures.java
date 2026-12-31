package com.kltyton.lumenfx.client.resource.texture;

import com.kltyton.lumenfx.api.client.parameter.TextureParameter;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTextureArray;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTextureVolume;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTextureCube;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.playback.EffectTeardown;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTexture;

/**
 * Immutable render-thread snapshot. EffectResources owns the lifecycle; the
 * GPU renderer only looks up and binds the prepared texture and sampler.
 */
public final class EffectTextures {

    public static EffectTexture get(Identifier id) {
        return VfxEngine.INSTANCE.texture(id);
    }

    public static RenderTargetTexture target(Identifier id) {
        LumenGpu.assertOnRenderThread();
        return VfxEngine.INSTANCE.textureTarget(id);
    }

    public static TextureParameter.Snapshot snapshot(Identifier id) {
        LumenGpu.assertOnRenderThread();
        EffectTexture image = get(id);
        if (image != null) return image.snapshot();
        var target = VfxEngine.INSTANCE.textureTarget(id);
        if (target != null) return target.snapshot();
        throw new IllegalArgumentException("Niagara texture has not been prepared: " + id);
    }

    public static TextureParameter.@Nullable Retention retain(Identifier id, TextureParameter.Snapshot snapshot) {
        LumenGpu.assertOnRenderThread();
        EffectTexture image = get(id);
        if (image != null) return image.retain(snapshot);
        var target = target(id);
        return target == null ? null : target.retain(snapshot);
    }

    public static @Nullable RenderTargetTextureArray targetArray(Identifier id) {
        LumenGpu.assertOnRenderThread();
        var texture = get(id);
        return texture == null ? null : texture.targetArray();
    }

    public static @Nullable RenderTargetTextureVolume targetVolume(Identifier id) {
        LumenGpu.assertOnRenderThread();
        var texture = get(id);
        return texture == null ? null : texture.targetVolume();
    }
    public static @Nullable RenderTargetTextureCube targetCube(Identifier id) {
        LumenGpu.assertOnRenderThread();
        var texture = get(id);
        return texture == null ? null : texture.targetCube();
    }

    public static void releaseReplaced(VfxEngine.ReplacedTextures previous) {
        try (var cleanup = new EffectTeardown()) {
            cleanup.run(() -> releaseReplaced(previous.images()));
            previous.targets().forEach((id, target) -> {
                if (VfxEngine.INSTANCE.textureTarget(id) != target) cleanup.run(target::close);
            });
            if (previous.mipPrograms() != null && VfxEngine.INSTANCE.textureMipPrograms() != previous.mipPrograms())
                cleanup.run(previous.mipPrograms()::close);
        }
    }

    public static void install(Map<Identifier, EffectTexture> next) {
        LumenGpu.assertOnRenderThread();
        releaseReplaced(VfxEngine.INSTANCE.replaceTextures(next));
    }

    public static void releaseReplaced(Map<Identifier, EffectTexture> previous) {
        LumenGpu.assertOnRenderThread();
        try (var cleanup = new EffectTeardown()) {
            for (var entry : previous.entrySet())
                if (get(entry.getKey()) != entry.getValue()) cleanup.run(entry.getValue()::close);
        }
    }

    public static void clear() {
        var images = VfxEngine.INSTANCE.replaceTextures(Map.of());
        var targets = VfxEngine.INSTANCE.replaceTextureTargets(Map.of());
        var mipPrograms = VfxEngine.INSTANCE.replaceTextureMipPrograms(null);
        releaseReplaced(new VfxEngine.ReplacedTextures(images, targets, mipPrograms));
    }
}
