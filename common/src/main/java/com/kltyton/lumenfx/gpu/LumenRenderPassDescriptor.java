package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/** Declarative descriptor for opening a {@link LumenRenderPass} with MRT color & depth attachments. */
public final class LumenRenderPassDescriptor {
    public record Attachment<T>(@Nullable LumenGpuTextureView textureView, T clearValue) { }

    private final Supplier<String> label;
    public final List<Attachment<Optional<Vector4fc>>> colorAttachments = new ArrayList<>(4);
    public @Nullable Attachment<OptionalDouble> depthAttachment;
    public LumenRenderPass.@Nullable RenderArea renderArea;

    private LumenRenderPassDescriptor(Supplier<String> label) {
        this.label = Objects.requireNonNull(label, "label");
    }

    public static LumenRenderPassDescriptor create(Supplier<String> label) {
        return new LumenRenderPassDescriptor(label);
    }

    public LumenRenderPassDescriptor withColorAttachment(LumenGpuTextureView color) {
        return withColorAttachment(color, Optional.empty());
    }

    public LumenRenderPassDescriptor withColorAttachment(LumenGpuTextureView color, Optional<Vector4fc> clearColor) {
        colorAttachments.add(new Attachment<>(Objects.requireNonNull(color, "color"),
                Objects.requireNonNull(clearColor, "clearColor")));
        return this;
    }

    public LumenRenderPassDescriptor withUnusedColorAttachment() {
        colorAttachments.add(new Attachment<>(null, Optional.empty()));
        return this;
    }

    public LumenRenderPassDescriptor withDepthAttachment(LumenGpuTextureView depth) {
        return withDepthAttachment(depth, OptionalDouble.empty());
    }

    public LumenRenderPassDescriptor withDepthAttachment(LumenGpuTextureView depth, OptionalDouble clearDepth) {
        this.depthAttachment = new Attachment<>(Objects.requireNonNull(depth, "depth"),
                Objects.requireNonNull(clearDepth, "clearDepth"));
        return this;
    }

    public LumenRenderPassDescriptor withRenderArea(LumenRenderPass.RenderArea area) {
        this.renderArea = Objects.requireNonNull(area, "area");
        return this;
    }

    public Supplier<String> label() { return label; }
    public List<Attachment<Optional<Vector4fc>>> colorAttachments() { return colorAttachments; }
    public @Nullable Attachment<OptionalDouble> depthAttachment() { return depthAttachment; }
    public LumenRenderPass.@Nullable RenderArea renderArea() { return renderArea; }
}
