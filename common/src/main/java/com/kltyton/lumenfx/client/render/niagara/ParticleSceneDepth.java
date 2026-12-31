package com.kltyton.lumenfx.client.render.niagara;

import com.kltyton.lumenfx.client.render.diagnostic.PixelTrace;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;

import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.joml.Matrix4fc;

/** A sampleable snapshot of the scene depth preceding a particle draw. */
public final class ParticleSceneDepth implements AutoCloseable {
    private final LumenGpuTexturePool.StagingTexture snapshot = new LumenGpuTexturePool.StagingTexture(
            "Niagara.SceneDepth", PixelTrace.ENABLED ? LumenGpuTexture.USAGE_COPY_SRC : 0);
    private long lastReadOnlyFrame = Long.MIN_VALUE;
    private LumenGpuTextureView lastReadOnlySource;

    public void capture(LumenCommandEncoder encoder, LumenRenderTarget source) {
        LumenGpuTextureView depth = source.getDepthTextureView();
        if (depth == null) throw new IllegalStateException("Particle material requires scene depth");
        lastReadOnlyFrame = Long.MIN_VALUE;
        lastReadOnlySource = null;
        if (snapshot.stageFull(encoder, depth) == null) {
            throw new IllegalStateException("Particle material cannot sample the current scene depth");
        }
    }

    /** Captures a read-only depth attachment once per frame/source across non-depth-writing translucency stages. */
    public void captureReadOnly(LumenCommandEncoder encoder, LumenGpuTextureView depth, long frameSequence) {
        if (depth == null) throw new IllegalStateException("Particle material requires scene depth");
        if (lastReadOnlyFrame == frameSequence && lastReadOnlySource == depth && snapshot.currentView() != null) {
            return;
        }
        if (snapshot.stageFull(encoder, depth) == null) {
            throw new IllegalStateException("Particle material cannot sample the current scene depth");
        }
        lastReadOnlyFrame = frameSequence;
        lastReadOnlySource = depth;
    }

    public LumenGpuTextureView view() {
        var view = snapshot.currentView();
        if (view == null) throw new IllegalStateException("Particle scene depth has not been captured");
        return view;
    }

    public static float[] depthTransform(Matrix4fc projection, boolean zZeroToOne) {
        if (projection.m33() < 1f)
            return NiagaraViewMath.inverseDeviceZToWorldZTransform(projection, 100f, zZeroToOne);
        float alpha = zZeroToOne ? 1f : .5f, beta = zZeroToOne ? 0f : .5f;
        float scale = alpha * projection.m22(), bias = beta + alpha * projection.m32();
        if (scale == 0f) throw new IllegalArgumentException("Orthographic projection has no depth scale");
        return new float[] {-100f / scale, 100f * bias / scale + 1f, 0f, 1f};
    }

    @Override public void close() {
        lastReadOnlyFrame = Long.MIN_VALUE;
        lastReadOnlySource = null;
        snapshot.close();
    }
}
