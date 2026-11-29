package com.kltyton.lumenfx.client.render.light.forward;

import com.kltyton.lumenfx.client.render.light.shadow.PointShadowMatrices;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer.VolumeShadow;
import com.kltyton.lumenfx.client.render.texture.cube.CubeDepthCopy;
import com.kltyton.lumenfx.client.render.texture.cube.CubeDepthTarget;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Copies each live point-shadow face into a sampleable 2D atlas for forward translucent lights. */
final class ForwardPointShadowAtlas implements AutoCloseable {
    private static final String ATLAS = "LfxForwardPointShadowAtlas";
    private static final String DATA = "LfxForwardPointShadowData";
    private static final int FACE_COUNT = 6;
    private static final int MATRICES_OFFSET = 8;
    private static final int INVERSE_MATRICES_OFFSET = MATRICES_OFFSET + FACE_COUNT * 4;
    private static final int SLOT_TEXELS = INVERSE_MATRICES_OFFSET + FACE_COUNT * 4;
    private static final long SLOT_BYTES = SLOT_TEXELS * 4L * Float.BYTES;

    record Slot(int index) { }
    record Frame(LumenGpuTextureView texture, LumenGpuBufferSlice data, Map<ScenePointLight, Slot> slots) {
        void bind(LumenRenderPass pass) {
            pass.setUniform(DATA, data);
            pass.bindTexture(ATLAS, texture, LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
        }
    }

    private record Source(ScenePointLight light, VolumeShadow shadow, CubeDepthTarget depth) { }

    private @Nullable LumenGpuTexture atlas;
    private @Nullable LumenGpuTextureView atlasView;
    private int atlasWidth, atlasHeight;
    private @Nullable LumenGpuTexture fallback;
    private @Nullable LumenGpuTextureView fallbackView;
    private @Nullable LumenGpuBuffer metadata;

    static void layout(LumenBindGroupLayout.Builder layout) {
        layout.withUniform(DATA, LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.RGBA32_FLOAT).withSampler(ATLAS);
    }

    Frame prepare(LumenCommandEncoder encoder, List<ScenePointLight> visible,
                  Map<ScenePointLight, VolumeShadow> shadows, int requestedMaximum) {
        LumenGpu.assertOnRenderThread();
        var sources = new ArrayList<Source>();
        for (var light : visible) {
            var shadow = shadows.get(light);
            if (shadow == null || shadow.matrices().spot() || shadow.depth().viewCount() != FACE_COUNT) continue;
            if (!(shadow.depth() instanceof CubeDepthTarget cube))
                throw new IllegalStateException("Forward point shadow capture must retain its six-face cube depth target");
            Objects.requireNonNull(shadow.projectionSettings(), "Forward point shadows require the captured projection settings");
            sources.add(new Source(light, shadow, cube));
        }
        if (sources.isEmpty()) return new Frame(fallback(encoder), writeData(encoder, sources, List.of()), Map.of());

        var device = LumenGpu.getDevice();
        int maximum = Math.min(requestedMaximum, device.getDeviceInfo().limits().maxTextureSizeForFormat(LumenGpuFormat.D32_FLOAT));
        var rectangles = new ArrayList<ForwardShadowAtlasLayout.Rectangle>(Math.multiplyExact(sources.size(), FACE_COUNT));
        for (var source : sources) {
            int size = source.depth().size();
            for (int face = 0; face < FACE_COUNT; face++) rectangles.add(new ForwardShadowAtlasLayout.Rectangle(size, size));
        }
        var layout = ForwardShadowAtlasLayout.pack(rectangles, maximum);
        ensureAtlas(layout.width(), layout.height());
        var texture = Objects.requireNonNull(atlas);
        var slots = new IdentityHashMap<ScenePointLight, Slot>();
        for (int sourceIndex = 0; sourceIndex < sources.size(); sourceIndex++) {
            var source = sources.get(sourceIndex);
            int[] x = new int[FACE_COUNT], y = new int[FACE_COUNT];
            for (int face = 0; face < FACE_COUNT; face++) {
                var placement = layout.placements().get(sourceIndex * FACE_COUNT + face);
                x[face] = placement.x();
                y[face] = placement.y();
            }
            CubeDepthCopy.copyToAtlas(source.depth(), texture, x, y);
            slots.put(source.light(), new Slot(sourceIndex));
        }
        var data = writeData(encoder, sources, layout.placements());
        return new Frame(Objects.requireNonNull(atlasView), data, Collections.unmodifiableMap(slots));
    }

    private LumenGpuBufferSlice writeData(LumenCommandEncoder encoder, List<Source> sources,
                                     List<ForwardShadowAtlasLayout.Placement> placements) {
        long bytes = Math.max(SLOT_BYTES, Math.multiplyExact((long)sources.size(), SLOT_BYTES));
        var device = LumenGpu.getDevice();
        if (bytes > device.getDeviceInfo().limits().maxMemoryAllocationSize())
            throw new IllegalStateException("Forward point-shadow metadata exceeds the device's single-allocation limit");
        metadata = reserve(metadata, bytes);
        var target = Objects.requireNonNull(metadata);
        if (sources.isEmpty()) return target.slice(0, SLOT_BYTES);
        LumenGpuBufferSlice staging;
        try (var mapped = encoder.transientMemory().allocateGpuMapped(bytes, 16, LumenGpuBuffer.USAGE_COPY_SRC)) {
            var data = mapped.data().order(ByteOrder.nativeOrder());
            for (int index = 0; index < sources.size(); index++) {
                var source = sources.get(index);
                int faceSize = source.depth().size();
                for (int face = 0; face < FACE_COUNT; face++) {
                    var placement = placements.get(index * FACE_COUNT + face);
                    data.putFloat(placement.x()).putFloat(placement.y()).putFloat(faceSize).putFloat(0f);
                }
                var settings = Objects.requireNonNull(source.shadow().projectionSettings());
                data.putFloat(settings.depthBias()).putFloat(settings.slopeBias())
                        .putFloat(settings.maximumSlopeBias()).putFloat(settings.sharpen());
                data.putFloat(settings.fade()).putFloat(settings.quality()).putFloat(1f / faceSize).putFloat(0f);
                var sampling = source.shadow().matrices();
                for (int face = 0; face < FACE_COUNT; face++) matrix(data, sampling.sampling(face));
                for (int face = 0; face < FACE_COUNT; face++) matrix(data, new Matrix4f(sampling.sampling(face)).invert());
            }
            staging = mapped.slice();
        }
        var output = target.slice(0, bytes);
        encoder.copyToBuffer(staging, output);
        return output;
    }

    private static LumenGpuBuffer reserve(@Nullable LumenGpuBuffer previous, long bytes) {
        if (previous != null && previous.size() >= bytes) return previous;
        var device = LumenGpu.getDevice();
        var replacement = device.createBuffer(() -> "LumenFX forward point-shadow metadata",
                LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | LumenGpuBuffer.USAGE_COPY_DST, bytes);
        if (previous != null) previous.close();
        return replacement;
    }

    private static void matrix(ByteBuffer destination, Matrix4fc matrix) {
        int offset = destination.position();
        matrix.get(offset, destination);
        destination.position(offset + 16 * Float.BYTES);
    }

    private LumenGpuTextureView fallback(LumenCommandEncoder encoder) {
        if (fallbackView != null) return fallbackView;
        var device = LumenGpu.getDevice();
        var texture = device.createTexture("LumenFX forward no point-shadow depth",
                LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_DST,
                LumenGpuFormat.D32_FLOAT, 1, 1, 1, 1);
        fallback = texture;
        try {
            encoder.clearDepthTexture(texture, 0.0);
            var view = device.createTextureView(texture);
            fallbackView = view;
            return view;
        } catch (RuntimeException | Error failure) {
            texture.close();
            fallback = null;
            throw failure;
        }
    }

    private void ensureAtlas(int width, int height) {
        if (atlas != null && atlasWidth == width && atlasHeight == height) return;
        var device = LumenGpu.getDevice();
        long bytes = Math.multiplyExact(Math.multiplyExact((long)width, height), LumenGpuFormat.D32_FLOAT.blockSize());
        if (bytes > device.getDeviceInfo().limits().maxMemoryAllocationSize())
            throw new IllegalStateException("Forward point-shadow atlas exceeds the device's single-allocation limit");
        var next = device.createTexture("LumenFX forward point-shadow atlas",
                LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_COPY_DST,
                LumenGpuFormat.D32_FLOAT, width, height, 1, 1);
        LumenGpuTextureView nextView = null;
        try {
            nextView = device.createTextureView(next);
        } catch (RuntimeException | Error failure) {
            next.close();
            throw failure;
        }
        if (atlasView != null) atlasView.close();
        if (atlas != null) atlas.close();
        atlas = next;
        atlasView = nextView;
        atlasWidth = width;
        atlasHeight = height;
    }

    @Override public void close() {
        if (atlasView != null) { atlasView.close(); atlasView = null; }
        if (atlas != null) { atlas.close(); atlas = null; }
        if (fallbackView != null) { fallbackView.close(); fallbackView = null; }
        if (fallback != null) { fallback.close(); fallback = null; }
        if (metadata != null) { metadata.close(); metadata = null; }
        atlasWidth = atlasHeight = 0;
    }
}
