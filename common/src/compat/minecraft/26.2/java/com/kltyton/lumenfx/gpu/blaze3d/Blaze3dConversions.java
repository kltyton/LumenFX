package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendEquation;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenPolygonMode;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormatElement;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.host.LumenId;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendEquation;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.platform.BlendOp;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.platform.PolygonMode;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/** O(1) bidirectional conversions and cached pipeline translation between LumenGpu HAL and MC 26.2/26.3 Blaze3D. */
public final class Blaze3dConversions {
    private static final GpuFormat[] TO_NATIVE_FORMAT;
    private static final LumenGpuFormat[] FROM_NATIVE_FORMAT;
    private static final Map<LumenRenderPipeline, RenderPipeline> PIPELINE_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<LumenVertexFormat, VertexFormat> VERTEX_FORMAT_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<LumenBindGroupLayout, BindGroupLayout> BIND_GROUP_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    static {
        LumenGpuFormat[] lumenValues = LumenGpuFormat.values();
        TO_NATIVE_FORMAT = new GpuFormat[lumenValues.length];
        for (int i = 0; i < lumenValues.length; i++) {
            TO_NATIVE_FORMAT[i] = GpuFormat.valueOf(lumenValues[i].name());
        }
        GpuFormat[] nativeValues = GpuFormat.values();
        FROM_NATIVE_FORMAT = new LumenGpuFormat[nativeValues.length];
        for (int i = 0; i < nativeValues.length; i++) {
            FROM_NATIVE_FORMAT[i] = LumenGpuFormat.valueOf(nativeValues[i].name());
        }
    }

    private Blaze3dConversions() { }

    public static GpuFormat toNative(LumenGpuFormat format) { return TO_NATIVE_FORMAT[format.ordinal()]; }
    public static LumenGpuFormat fromNative(GpuFormat format) { return FROM_NATIVE_FORMAT[format.ordinal()]; }

    public static Identifier toIdentifier(LumenId id) {
        return Identifier.fromNamespaceAndPath(id.namespace(), id.path());
    }

    public static LumenId fromIdentifier(Identifier id) {
        return new LumenId(id.getNamespace(), id.getPath());
    }

    public static AddressMode toNative(LumenAddressMode mode) {
        return mode == LumenAddressMode.REPEAT ? AddressMode.REPEAT : AddressMode.CLAMP_TO_EDGE;
    }

    public static LumenAddressMode fromNative(AddressMode mode) {
        return mode == AddressMode.REPEAT ? LumenAddressMode.REPEAT : LumenAddressMode.CLAMP_TO_EDGE;
    }

    public static FilterMode toNative(LumenFilterMode mode) {
        return mode == LumenFilterMode.NEAREST ? FilterMode.NEAREST : FilterMode.LINEAR;
    }

    public static LumenFilterMode fromNative(FilterMode mode) {
        return mode == FilterMode.NEAREST ? LumenFilterMode.NEAREST : LumenFilterMode.LINEAR;
    }

    public static PrimitiveTopology toNative(LumenPrimitiveTopology topology) {
        return PrimitiveTopology.valueOf(topology.name());
    }

    public static LumenPrimitiveTopology fromNative(PrimitiveTopology topology) {
        return LumenPrimitiveTopology.valueOf(topology.name());
    }

    public static IndexType toNative(LumenIndexType type) {
        return type == LumenIndexType.SHORT ? IndexType.SHORT : IndexType.INT;
    }

    public static LumenIndexType fromNative(IndexType type) {
        return type == IndexType.SHORT ? LumenIndexType.SHORT : LumenIndexType.INT;
    }

    public static PolygonMode toNative(LumenPolygonMode mode) {
        return mode == LumenPolygonMode.WIREFRAME ? PolygonMode.WIREFRAME : PolygonMode.FILL;
    }

    public static LumenPolygonMode fromNative(PolygonMode mode) {
        return mode == PolygonMode.WIREFRAME ? LumenPolygonMode.WIREFRAME : LumenPolygonMode.FILL;
    }

    public static ProjectionType toNative(LumenProjectionType type) {
        return type == LumenProjectionType.ORTHOGRAPHIC ? ProjectionType.ORTHOGRAPHIC : ProjectionType.PERSPECTIVE;
    }

    public static LumenProjectionType fromNative(ProjectionType type) {
        return type == ProjectionType.ORTHOGRAPHIC ? LumenProjectionType.ORTHOGRAPHIC : LumenProjectionType.PERSPECTIVE;
    }

    public static BlendFactor toNative(LumenBlendFactor factor) { return BlendFactor.valueOf(factor.name()); }
    public static BlendOp toNative(LumenBlendOp op) { return BlendOp.valueOf(op.name()); }
    public static CompareOp toNative(LumenCompareOp op) { return CompareOp.valueOf(op.name()); }
    public static UniformType toNative(LumenUniformType type) {
        return type == LumenUniformType.TEXEL_BUFFER ? UniformType.TEXEL_BUFFER : UniformType.UNIFORM_BUFFER;
    }
    public static ShaderType toNative(LumenShaderType type) {
        return type == LumenShaderType.VERTEX ? ShaderType.VERTEX : ShaderType.FRAGMENT;
    }
    public static LumenShaderType fromNative(ShaderType type) {
        return type == ShaderType.VERTEX ? LumenShaderType.VERTEX : LumenShaderType.FRAGMENT;
    }

    public static BlendEquation toNative(LumenBlendEquation eq) {
        return new BlendEquation(toNative(eq.sourceFactor()), toNative(eq.destFactor()), toNative(eq.op()));
    }

    public static final BlendFunction DUAL_SOURCE_SCENE = new BlendFunction(
            BlendFactor.ONE, BlendFactor.SRC_COLOR, BlendFactor.ONE, BlendFactor.SRC_ALPHA);
    public static final BlendFunction DUAL_SOURCE_SEPARATE = new BlendFunction(
            BlendFactor.ONE, BlendFactor.SRC_COLOR, BlendFactor.ZERO, BlendFactor.ONE);

    public static BlendFunction toNative(LumenBlendFunction fn) {
        if (fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SCENE) {
            return DUAL_SOURCE_SCENE;
        }
        if (fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SEPARATE) {
            return DUAL_SOURCE_SEPARATE;
        }
        return new BlendFunction(toNative(fn.color()), toNative(fn.alpha()));
    }

    public static ColorTargetState toNative(LumenColorTargetState state) {
        return new ColorTargetState(
                state.blendFunction().map(Blaze3dConversions::toNative),
                toNative(state.format()),
                state.writeMask()
        );
    }

    public static DepthStencilState toNative(LumenDepthStencilState state) {
        return new DepthStencilState(
                toNative(state.depthTest()),
                state.writeDepth(),
                state.depthBiasScaleFactor(),
                state.depthBiasConstant()
        );
    }

    public static com.mojang.blaze3d.shaders.ShaderSource toNative(LumenShaderSource source) {
        return (id, type) -> source.get(id, fromNative(type));
    }

    public static VertexFormat toNative(LumenVertexFormat format) {
        return VERTEX_FORMAT_CACHE.computeIfAbsent(format, f -> {
            VertexFormat.Builder builder = VertexFormat.builder(f.getStepRate());
            List<LumenVertexFormatElement> elements = f.getElements();
            int n = elements.size();
            int vertexSize = f.getVertexSize();
            int widestSingle = -1;
            int widestEnd = -1;
            for (int i = 0; i < n; ) {
                LumenVertexFormatElement first = elements.get(i);
                int count = 1;
                int step = first.format().blockSize();
                if (i + 1 < n
                        && elements.get(i + 1).name().equals(first.name())
                        && elements.get(i + 1).format() == first.format()) {
                    step = elements.get(i + 1).offset() - first.offset();
                    count = 2;
                    while (i + count < n
                            && elements.get(i + count).name().equals(first.name())
                            && elements.get(i + count).format() == first.format()
                            && elements.get(i + count).offset() - elements.get(i + count - 1).offset() == step) {
                        count++;
                    }
                }
                if (count == 1) {
                    int end = first.offset() + first.format().blockSize();
                    if (end >= widestEnd) {
                        widestEnd = end;
                        widestSingle = i;
                    }
                }
                i += count;
            }
            for (int i = 0; i < n; ) {
                LumenVertexFormatElement first = elements.get(i);
                int count = 1;
                int colStride = first.format().blockSize();
                if (i + 1 < n
                        && elements.get(i + 1).name().equals(first.name())
                        && elements.get(i + 1).format() == first.format()) {
                    colStride = elements.get(i + 1).offset() - first.offset();
                    count = 2;
                    while (i + count < n
                            && elements.get(i + count).name().equals(first.name())
                            && elements.get(i + count).format() == first.format()
                            && elements.get(i + count).offset() - elements.get(i + count - 1).offset() == colStride) {
                        count++;
                    }
                }
                if (count == 1 && i == widestSingle) {
                    colStride = Math.max(colStride, vertexSize - first.offset());
                }
                builder.addAttribute(first.name(), first.offset(), colStride, toNative(first.format()), count);
                i += count;
            }
            return builder.build();
        });
    }

    public static LumenVertexFormat fromNative(VertexFormat vf) {
        LumenVertexFormat.Builder vfb = LumenVertexFormat.builder(vf.getStepRate());
        var elements = vf.getElements();
        int n = elements.size();
        int vertexSize = vf.getVertexSize();
        int widest = -1;
        int widestEnd = -1;
        for (int i = 0; i < n; i++) {
            var el = elements.get(i);
            LumenGpuFormat fmt = fromNative(el.format());
            int end = el.offset() + fmt.blockSize();
            if (end >= widestEnd) {
                widestEnd = end;
                widest = i;
            }
        }
        for (int i = 0; i < n; i++) {
            var el = elements.get(i);
            LumenGpuFormat fmt = fromNative(el.format());
            int colStride = i == widest ? Math.max(fmt.blockSize(), vertexSize - el.offset()) : fmt.blockSize();
            vfb.addAttribute(el.name(), el.offset(), colStride, fmt, 1);
        }
        return vfb.build();
    }

    public static BindGroupLayout toNative(LumenBindGroupLayout layout) {
        return BIND_GROUP_CACHE.computeIfAbsent(layout, l -> {
            BindGroupLayout.Builder builder = BindGroupLayout.builder();
            for (String sampler : l.getSamplers()) {
                builder.withSampler(sampler);
            }
            for (LumenBindGroupLayout.UniformDescription u : l.getUniforms()) {
                if (u.gpuFormat() != null) {
                    builder.withUniform(u.name(), toNative(u.type()), toNative(u.gpuFormat()));
                } else {
                    builder.withUniform(u.name(), toNative(u.type()));
                }
            }
            return builder.build();
        });
    }

    public static LumenShaderDefines fromNative(net.minecraft.client.renderer.ShaderDefines defines) {
        if (defines == null || (defines.values().isEmpty() && defines.flags().isEmpty())) {
            return LumenShaderDefines.EMPTY;
        }
        LumenShaderDefines.Builder b = LumenShaderDefines.builder();
        for (Map.Entry<String, String> e : defines.values().entrySet()) {
            b.define(e.getKey(), e.getValue());
        }
        for (String flag : defines.flags()) {
            b.define(flag);
        }
        return b.build();
    }

    public static RenderPipeline toNative(LumenRenderPipeline pipeline) {
        return PIPELINE_CACHE.computeIfAbsent(pipeline, lp -> {
            RenderPipeline.Builder builder = RenderPipeline.builder()
                    .withLocation(lp.getLocation())
                    .withVertexShader(lp.getVertexShader())
                    .withFragmentShader(lp.getFragmentShader())
                    .withPolygonMode(toNative(lp.getPolygonMode()))
                    .withCull(lp.isCull())
                    .withPrimitiveTopology(toNative(lp.getPrimitiveTopology()));
            for (Map.Entry<String, String> entry : lp.getShaderDefines().values().entrySet()) {
                String val = entry.getValue();
                try {
                    builder.withShaderDefine(entry.getKey(), Integer.parseInt(val));
                } catch (NumberFormatException e1) {
                    try {
                        builder.withShaderDefine(entry.getKey(), Float.parseFloat(val));
                    } catch (NumberFormatException e2) {
                        builder.withShaderDefine(entry.getKey() + " " + val);
                    }
                }
            }
            for (String flag : lp.getShaderDefines().flags()) {
                builder.withShaderDefine(flag);
            }
            for (LumenBindGroupLayout bgl : lp.getBindGroupLayouts()) {
                builder.withBindGroupLayout(toNative(bgl));
            }
            LumenColorTargetState[] targets = lp.getColorTargetStates();
            for (int i = 0; i < targets.length; i++) {
                if (targets[i] == null) {
                    builder.withUnusedColorTargetState(i);
                } else {
                    builder.withColorTargetState(i, toNative(targets[i]));
                }
            }
            LumenDepthStencilState ds = lp.getDepthStencilState();
            builder.withDepthStencilState(ds == null ? Optional.empty() : Optional.of(toNative(ds)));
            LumenVertexFormat[] vbs = lp.getVertexFormatBindings();
            for (int i = 0; i < vbs.length; i++) {
                if (vbs[i] != null) {
                    builder.withVertexBinding(i, toNative(vbs[i]));
                }
            }
            return builder.build();
        });
    }

    public static @Nullable RenderPipeline peekNativePipeline(LumenRenderPipeline pipeline) {
        return PIPELINE_CACHE.get(pipeline);
    }

    public static void forgetPipeline(LumenRenderPipeline pipeline) {
        PIPELINE_CACHE.remove(pipeline);
    }

    public static com.mojang.blaze3d.systems.GpuDevice toNative(com.kltyton.lumenfx.gpu.LumenGpuDevice device) {
        return (com.mojang.blaze3d.systems.GpuDevice) device.nativeHandle();
    }

    public static GpuBuffer toNative(LumenGpuBuffer buffer) {
        return (GpuBuffer) buffer.nativeHandle();
    }

    public static GpuBufferSlice toNative(LumenGpuBufferSlice slice) {
        if (slice.nativeHandle() instanceof GpuBufferSlice existing) {
            if (existing.offset() == slice.offset() && existing.length() == slice.length()) {
                return existing;
            }
            long relOffset = slice.offset() - existing.offset();
            if (relOffset >= 0L && relOffset + slice.length() <= existing.length()) {
                return existing.slice(relOffset, slice.length());
            }
        }
        return new GpuBufferSlice(toNative(slice.buffer()), slice.offset(), slice.length());
    }

    public static @Nullable LumenGpuBufferSlice fromNative(@Nullable GpuBufferSlice slice) {
        if (slice == null) return null;
        return new LumenGpuBufferSlice(new Blaze3dGpuBuffer(slice.buffer()), slice.offset(), slice.length(), slice);
    }

    public static LumenGpuBufferSlice.MappedView fromNative(GpuBufferSlice.MappedView view) {
        LumenGpuBufferSlice slice = fromNative(view.slice());
        return new LumenGpuBufferSlice.MappedView(slice, view.data(), view::close);
    }

    public static GpuTexture toNative(LumenGpuTexture texture) {
        return (GpuTexture) texture.nativeHandle();
    }

    public static GpuTextureView toNative(LumenGpuTextureView view) {
        return (GpuTextureView) view.nativeHandle();
    }

    public static GpuSampler toNative(LumenGpuSampler sampler) {
        return (GpuSampler) sampler.nativeHandle();
    }

    public static RenderPass.RenderArea toNative(LumenRenderPass.RenderArea area) {
        return new RenderPass.RenderArea(area.x(), area.y(), area.width(), area.height());
    }

    public static com.mojang.blaze3d.systems.RenderPassDescriptor toNative(LumenRenderPassDescriptor descriptor) {
        com.mojang.blaze3d.systems.RenderPassDescriptor out = com.mojang.blaze3d.systems.RenderPassDescriptor.create(descriptor.label());
        List<LumenRenderPassDescriptor.Attachment<Optional<Vector4fc>>> colors = descriptor.colorAttachments();
        for (int i = 0; i < colors.size(); i++) {
            LumenRenderPassDescriptor.Attachment<Optional<Vector4fc>> att = colors.get(i);
            if (att.textureView() == null) {
                out.withUnusedColorAttachment();
            } else {
                out.withColorAttachment(toNative(att.textureView()), att.clearValue());
            }
        }
        LumenRenderPassDescriptor.Attachment<java.util.OptionalDouble> depth = descriptor.depthAttachment();
        if (depth != null && depth.textureView() != null) {
            out.withDepthAttachment(toNative(depth.textureView()), depth.clearValue());
        }
        if (descriptor.renderArea() != null) {
            out.withRenderArea(toNative(descriptor.renderArea()));
        }
        return out;
    }

    public static LumenRenderPassDescriptor fromNative(com.mojang.blaze3d.systems.RenderPassDescriptor descriptor) {
        LumenRenderPassDescriptor out = LumenRenderPassDescriptor.create(descriptor.label());
        for (var att : descriptor.colorAttachments()) {
            if (att == null || att.textureView() == null) {
                out.withUnusedColorAttachment();
            } else {
                out.withColorAttachment(new Blaze3dGpuTextureView(att.textureView()), att.clearValue());
            }
        }
        var depth = descriptor.depthAttachment();
        if (depth != null && depth.textureView() != null) {
            out.withDepthAttachment(new Blaze3dGpuTextureView(depth.textureView()), depth.clearValue());
        }
        if (descriptor.renderArea != null) {
            var a = descriptor.renderArea;
            out.withRenderArea(new LumenRenderPass.RenderArea(a.x(), a.y(), a.width(), a.height()));
        }
        return out;
    }

    private static final Map<RenderPipeline, LumenRenderPipeline> REVERSE_PIPELINE_CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    public static LumenRenderPipeline fromNative(RenderPipeline pipeline) {
        return REVERSE_PIPELINE_CACHE.computeIfAbsent(pipeline, p -> {
            LumenRenderPipeline.Builder b = LumenRenderPipeline.builder()
                    .withLocation(p.getLocation())
                    .withVertexShader(p.getVertexShader())
                    .withFragmentShader(p.getFragmentShader())
                    .withPolygonMode(fromNative(p.getPolygonMode()))
                    .withCull(p.isCull())
                    .withPrimitiveTopology(fromNative(p.getPrimitiveTopology()));
            var defs = p.getShaderDefines();
            for (var e : defs.values().entrySet()) b.withShaderDefine(e.getKey(), e.getValue());
            for (String f : defs.flags()) b.withShaderDefine(f);
            for (BindGroupLayout bgl : p.getBindGroupLayouts()) {
                b.withBindGroupLayout(Blaze3dPipelineCacheOps.fromNativeBindGroup(bgl));
            }
            var cts = p.getColorTargetStates();
            for (int i = 0; i < cts.length; i++) {
                if (cts[i] == null) b.withUnusedColorTargetState(i);
                else {
                    var ct = cts[i];
                    Optional<LumenBlendFunction> blend = ct.blendFunction().map(bf -> new LumenBlendFunction(
                            new LumenBlendEquation(
                                    LumenBlendFactor.valueOf(bf.color().sourceFactor().name()),
                                    LumenBlendFactor.valueOf(bf.color().destFactor().name()),
                                    LumenBlendOp.valueOf(bf.color().op().name())),
                            new LumenBlendEquation(
                                    LumenBlendFactor.valueOf(bf.alpha().sourceFactor().name()),
                                    LumenBlendFactor.valueOf(bf.alpha().destFactor().name()),
                                    LumenBlendOp.valueOf(bf.alpha().op().name()))));
                    b.withColorTargetState(i, new LumenColorTargetState(blend, fromNative(ct.format()), ct.writeMask()));
                }
            }
            var ds = p.getDepthStencilState();
            b.withDepthStencilState(ds == null ? Optional.empty() : Optional.of(new LumenDepthStencilState(
                    LumenCompareOp.valueOf(ds.depthTest().name()), ds.writeDepth(),
                    ds.depthBiasScaleFactor(), ds.depthBiasConstant())));
            var vbs = p.getVertexFormatBindings();
            for (int i = 0; i < vbs.length; i++) {
                if (vbs[i] != null) {
                    b.withVertexBinding(i, fromNative(vbs[i]));
                }
            }
            return b.build();
        });
    }

    public static LumenColorTargetState fromNative(ColorTargetState ct) {
        Optional<LumenBlendFunction> blend = ct.blendFunction().map(bf -> new LumenBlendFunction(
                new LumenBlendEquation(
                        LumenBlendFactor.valueOf(bf.color().sourceFactor().name()),
                        LumenBlendFactor.valueOf(bf.color().destFactor().name()),
                        LumenBlendOp.valueOf(bf.color().op().name())),
                new LumenBlendEquation(
                        LumenBlendFactor.valueOf(bf.alpha().sourceFactor().name()),
                        LumenBlendFactor.valueOf(bf.alpha().destFactor().name()),
                        LumenBlendOp.valueOf(bf.alpha().op().name()))));
        return new LumenColorTargetState(blend, fromNative(ct.format()), ct.writeMask());
    }

    public static net.minecraft.client.renderer.ShaderDefines toNative(LumenShaderDefines defines) {
        var b = net.minecraft.client.renderer.ShaderDefines.builder();
        for (String f : defines.flags()) b.define(f);
        for (var e : defines.values().entrySet()) {
            String raw = e.getValue();
            try {
                b.define(e.getKey(), Integer.parseInt(raw));
            } catch (NumberFormatException notInt) {
                try {
                    b.define(e.getKey(), Float.parseFloat(raw));
                } catch (NumberFormatException notFloat) {
                    b.define(e.getKey());
                }
            }
        }
        return b.build();
    }
}
