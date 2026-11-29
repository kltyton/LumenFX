package com.kltyton.lumenfx.client.resource.texture.target;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.api.client.parameter.TextureParameter;
import com.kltyton.lumenfx.api.client.parameter.TextureTarget;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeTexture;
import com.kltyton.lumenfx.client.render.compute.format.ComputeColorViews;
import com.kltyton.lumenfx.client.render.texture.target.TextureMipPrograms;
import com.kltyton.lumenfx.client.render.texture.NativeColorFormats;
import com.kltyton.lumenfx.client.resource.texture.EffectSamplerFactory;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureCreation;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/** Owns the resolved color image, source sampler and mip chain of a render-target asset. */
public final class RenderTargetTexture implements TextureTarget, AutoCloseable {
    private static final AtomicLong NEXT_PIPELINE = new AtomicLong();
    private static final class Allocation implements AutoCloseable {
        final LumenGpuTexture texture;
        final LumenGpuTextureView sampled;
        final List<LumenGpuTextureView> levels;
        final LumenGpuSampler sampler;
        final @Nullable LumenGpuSampler mipSampler;
        final @Nullable ComputeTexture storageTexture;
        private int references = 1;

        Allocation(Identifier id, RenderTargetTextureDefinition settings, @Nullable TextureMipPrograms mipPrograms) {
            this(id, settings, null, mipPrograms);
        }

        Allocation(Identifier id, RenderTargetTextureDefinition settings,
                   @Nullable ComputeRuntime runtime, @Nullable TextureMipPrograms mipPrograms) {
            var device = LumenGpu.getDevice();
            NativeTextureStorage storage = settings.storage();
            boolean automaticStorage = settings.autoMips() && settings.mipLevels() > 1 && mipPrograms != null && mipPrograms.supports(settings.format());
            if (runtime == null && mipPrograms != null && (settings.storageWritable() || automaticStorage)) runtime = mipPrograms.runtime();
            if (settings.storageWritable() || automaticStorage) {
                if (runtime == null) {
                    try (var allocationRuntime = ComputeRuntime.create(device)) {
                        storageTexture = allocationRuntime.createColorTarget2D(id.toString(), settings.format(), settings.width(),
                                settings.height(), settings.mipLevels(), settings.srgb() && settings.format() == LumenGpuFormat.RGBA8_UNORM);
                    }
                } else storageTexture = runtime.createColorTarget2D(id.toString(), settings.format(), settings.width(), settings.height(),
                        settings.mipLevels(), settings.srgb() && settings.format() == LumenGpuFormat.RGBA8_UNORM);
            } else storageTexture = null;
            int usage = LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST;
            texture = storageTexture != null ? storageTexture.texture()
                    : storage == null ? device.createTexture(id.toString(), usage, settings.format(), settings.width(), settings.height(), 1, settings.mipLevels())
                    : NativeTextureCreation.colorTarget(storage, () -> device.createTexture(id.toString(), usage, settings.format(), settings.width(), settings.height(), 1, settings.mipLevels()));
            LumenGpuTextureView view = null;
            LumenGpuSampler sampling = null, mipSampling = null;
            List<LumenGpuTextureView> views = new ArrayList<>();
            try {
                view = storageTexture != null ? storageTexture.sampledView()
                        : storage == null ? device.createTextureView(texture) : NativeTextureCreation.colorTarget(storage, () -> device.createTextureView(texture));
                for (int level = 0; level < settings.mipLevels(); level++) {
                    final int mip = level;
                    views.add(storageTexture != null
                            ? ComputeColorViews.colorView(texture, mip, 1, storageTexture.srgb())
                            : storage == null ? device.createTextureView(texture, mip, 1)
                            : NativeTextureCreation.colorTarget(storage, () -> device.createTextureView(texture, mip, 1)));
                }
                sampling = EffectSamplerFactory.create(settings.sampler(), settings.mipLevels());
                if (settings.mipLevels() > 1) mipSampling = EffectSamplerFactory.create(settings.mipSampler(), 1);
            } catch (RuntimeException | Error error) {
                if (mipSampling != null) mipSampling.close();
                if (sampling != null) sampling.close();
                views.forEach(LumenGpuTextureView::close);
                if (storageTexture != null) storageTexture.close();
                else { if (view != null) view.close(); texture.close(); }
                throw error;
            }
            sampled = view; levels = List.copyOf(views); sampler = sampling; mipSampler = mipSampling;
        }
        TextureParameter.Retention retain() {
            var hold = new TextureParameter.Retention(this::close);
            references = Math.incrementExact(references);
            return hold;
        }

        @Override public void close() {
            if (--references != 0) return;
            levels.forEach(LumenGpuTextureView::close); sampler.close(); if (mipSampler != null) mipSampler.close();
            if (storageTexture != null) storageTexture.close(); else { sampled.close(); texture.close(); }
        }
    }

    private final Identifier id;
    private final @Nullable TextureMipPrograms mipPrograms;
    private @Nullable LumenRenderPipeline mipPipeline;
    private RenderTargetTextureDefinition settings;
    private Allocation allocation;
    private boolean dirty, closed;

    public RenderTargetTexture(Identifier id, RenderTargetTextureDefinition settings) {
        this(id, settings, VfxEngine.INSTANCE.textureMipPrograms());
    }

    public RenderTargetTexture(Identifier id, RenderTargetTextureDefinition settings, @Nullable TextureMipPrograms mipPrograms) {
        LumenGpu.assertOnRenderThread();
        this.id = id; this.settings = settings;
        this.mipPrograms = mipPrograms == null ? null : mipPrograms.retain();
        Allocation created = null;
        try {
            mipPipeline = mipPipeline(settings);
            created = new Allocation(id, settings, mipPrograms);
            allocation = created;
            clear();
        } catch (RuntimeException | Error error) {
            if (created != null) created.close();
            if (this.mipPrograms != null) this.mipPrograms.releaseTarget();
            closed = true; throw error;
        }
    }

    private static @Nullable LumenRenderPipeline mipPipeline(RenderTargetTextureDefinition settings) {
        LumenRenderPipeline pipeline = !settings.autoMips() ? null : LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/texture_target_mips/" + NEXT_PIPELINE.getAndIncrement()))
                .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/texture_target_mip"))
                .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("MipIn").build())
                .withColorTargetState(new LumenColorTargetState(Optional.empty(), settings.format(), LumenColorTargetState.WRITE_ALL))
                .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
        if (pipeline != null && settings.allocationStorage() != null) NativeColorFormats.register(pipeline, settings.allocationStorage());
        return pipeline;
    }

    public Identifier id() { return id; }
    public boolean isClosed() { return closed; }
    public RenderTargetTextureDefinition settings() { ensureOpen(); return settings; }
    public @Nullable ComputeTexture storageImage() { ensureOpen(); return allocation.storageTexture; }

    public void configureStorage(ComputeRuntime runtime, RenderTargetTextureDefinition nextSettings) {
        ensureOpen();
        if (!nextSettings.storageWritable()) throw new IllegalArgumentException("Niagara render target requires writable storage");
        if (allocation.storageTexture != null && settings.width() == nextSettings.width() && settings.height() == nextSettings.height()
                && settings.format() == nextSettings.format() && settings.srgb() == nextSettings.srgb()
                && settings.targetFormat() == nextSettings.targetFormat() && settings.autoMips() == nextSettings.autoMips()
                && settings.filter().equals(nextSettings.filter()) && settings.sampler().equals(nextSettings.sampler())) return;
        var next = new Allocation(id, nextSettings, runtime, mipPrograms);
        var old = allocation; var previousSettings = settings; var previousPipeline = mipPipeline;
        allocation = next; settings = nextSettings;
        if (previousSettings.format() != nextSettings.format() || previousSettings.autoMips() != nextSettings.autoMips()
                || !Objects.equals(previousSettings.allocationStorage(), nextSettings.allocationStorage()))
            mipPipeline = mipPipeline(nextSettings);
        try { clear(); }
        catch (RuntimeException | Error error) {
            allocation = old; settings = previousSettings; mipPipeline = previousPipeline;
            next.close(); throw error;
        }
        old.close();
    }

    /** Niagara has applied its own PostStage/PostSimulate mip policy to the external image. */
    public void storageWritesCompleted() { ensureOpen(); dirty = false; }

    /** The producer closes its render pass before the image is resolved for a consumer. */
    public LumenGpuTextureView colorAttachment() { ensureOpen(); dirty = true; return com.kltyton.lumenfx.compat.LumenCollections.first(allocation.levels); }

    public TextureParameter.Snapshot snapshot() {
        ensureOpen();
        if (dirty) updateMips(LumenGpu.getDevice().createCommandEncoder(), allocation, settings);
        dirty = false;
        return TextureParameter.snapshot(allocation.sampled, allocation.sampler);
    }

    public TextureParameter.Snapshot preparedSnapshot() {
        ensureOpen();
        if (dirty) throw new IllegalStateException("Render target must be prepared before opening its consumer pass: " + id);
        return TextureParameter.snapshot(allocation.sampled, allocation.sampler);
    }

    @Override public TextureParameter.Snapshot resolve() { return snapshot(); }
    @Override public boolean retainsAcrossFrames() { return true; }

    @Override public TextureParameter.@Nullable Retention retain(TextureParameter.Snapshot snapshot) {
        LumenGpu.assertOnRenderThread();
        var selected = allocation;
        return closed || snapshot.view() != selected.sampled || snapshot.sampler() != selected.sampler
                ? null : selected.retain();
    }

    /** Retains the live storage allocation directly, including integer render targets that are not floating-sampled. */
    public TextureParameter.@Nullable Retention retainStorage() {
        LumenGpu.assertOnRenderThread();
        return closed || allocation.storageTexture == null ? null : allocation.retain();
    }

    public void clear() {
        ensureOpen();
        if (settings.format() == LumenGpuFormat.R32_SINT) {
            var texture = Objects.requireNonNull(allocation.storageTexture);
            int value = (int)settings.clearColor()[0];
            if (mipPrograms != null) mipPrograms.runtime().clearSignedImage2D(texture, value);
            else try (var runtime = ComputeRuntime.create(LumenGpu.getDevice())) { runtime.clearSignedImage2D(texture, value); }
            dirty = false;
            return;
        }
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        withColorSpace(settings, () -> {
            var color = settings.clearColor();
            try (var pass = encoder.createRenderPass(LumenRenderPassDescriptor.create(() -> "LumenFX render target clear")
                    .withColorAttachment(com.kltyton.lumenfx.compat.LumenCollections.first(allocation.levels), Optional.of(new Vector4f(color[0], color[1], color[2], color[3])))
                    .withRenderArea(new LumenRenderPass.RenderArea(0, 0, settings.width(), settings.height())))) { }
            updateMips(encoder, allocation, settings);
        });
        dirty = false;
    }

    public void resize(int width, int height) {
        ensureOpen();
        if (width == settings.width() && height == settings.height()) return;
        var nextSettings = settings.resized(width, height);
        var next = new Allocation(id, nextSettings, mipPrograms);
        var previous = allocation;
        var previousSettings = settings;
        allocation = next; settings = nextSettings;
        try { clear(); }
        catch (RuntimeException | Error error) {
            allocation = previous; settings = previousSettings;
            next.close();
            throw error;
        }
        previous.close();
    }

    private void updateMips(LumenCommandEncoder encoder, Allocation target, RenderTargetTextureDefinition definition) {
        if (definition.mipLevels() == 1) return;
        if (target.storageTexture != null && mipPrograms != null) {
            mipPrograms.generate(encoder, target.storageTexture, Objects.requireNonNull(target.mipSampler));
            return;
        }
        withColorSpace(definition, () -> {
            for (int mip = 1; mip < target.levels.size(); mip++) {
                final int level = mip;
                var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX render target mip " + level)
                        .withColorAttachment(target.levels.get(mip)).withRenderArea(new LumenRenderPass.RenderArea(0, 0,
                                Math.max(1, definition.width() >> mip), Math.max(1, definition.height() >> mip)));
                try (var pass = encoder.createRenderPass(descriptor)) {
                    pass.setPipeline(Objects.requireNonNull(mipPipeline));
                    pass.bindTexture("MipIn", target.levels.get(mip - 1), Objects.requireNonNull(target.mipSampler));
                    pass.draw(3, 1, 0, 0);
                }
            }
        });
    }

    private static void withColorSpace(RenderTargetTextureDefinition settings, Runnable action) {
        boolean gl = LumenGpu.getDevice().isOpenGl();
        boolean encoded = settings.storage() != null && settings.storage().srgb();
        boolean previous = gl && GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB);
        if (gl && encoded) GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB);
        try { action.run(); }
        finally { if (gl && encoded && !previous) GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB); }
    }

    private void ensureOpen() { LumenGpu.assertOnRenderThread(); if (closed) throw new IllegalStateException("Render target texture has been released: " + id); }
    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        if (closed) return;
        closed = true;
        try { allocation.close(); }
        finally { if (mipPrograms != null) mipPrograms.releaseTarget(); }
    }
}
