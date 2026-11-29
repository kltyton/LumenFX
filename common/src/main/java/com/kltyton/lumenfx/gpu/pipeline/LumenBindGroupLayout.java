package com.kltyton.lumenfx.gpu.pipeline;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Declarative uniform and sampler binding group layout for a {@link LumenRenderPipeline}. */
public final class LumenBindGroupLayout {
    public static final LumenBindGroupLayout MATRICES_PROJECTION = builder()
            .withUniform("DynamicTransforms", LumenUniformType.UNIFORM_BUFFER)
            .withUniform("Projection", LumenUniformType.UNIFORM_BUFFER)
            .build();
    public static final LumenBindGroupLayout GLOBALS = builder()
            .withUniform("Globals", LumenUniformType.UNIFORM_BUFFER)
            .build();
    public static final LumenBindGroupLayout FOG = builder()
            .withUniform("Fog", LumenUniformType.UNIFORM_BUFFER)
            .build();

    public record UniformDescription(String name, LumenUniformType type, @Nullable LumenGpuFormat gpuFormat) {
        public UniformDescription {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
        }

        public UniformDescription(String name, LumenUniformType type) {
            this(name, type, null);
        }

        public UniformDescription(String name, LumenGpuFormat format) {
            this(name, LumenUniformType.TEXEL_BUFFER, format);
        }
    }

    private final List<String> samplers;
    private final List<UniformDescription> uniforms;

    private LumenBindGroupLayout(List<String> samplers, List<UniformDescription> uniforms) {
        this.samplers = List.copyOf(samplers);
        this.uniforms = List.copyOf(uniforms);
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<String> getSamplers() { return samplers; }
    public List<UniformDescription> getUniforms() { return uniforms; }

    public static List<String> flattenSamplers(List<LumenBindGroupLayout> layouts) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < layouts.size(); i++) {
            out.addAll(layouts.get(i).samplers);
        }
        return out;
    }

    public static List<UniformDescription> flattenUniforms(List<LumenBindGroupLayout> layouts) {
        List<UniformDescription> out = new ArrayList<>();
        for (int i = 0; i < layouts.size(); i++) {
            out.addAll(layouts.get(i).uniforms);
        }
        return out;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof LumenBindGroupLayout other)) return false;
        return samplers.equals(other.samplers) && uniforms.equals(other.uniforms);
    }

    @Override
    public int hashCode() {
        return 31 * samplers.hashCode() + uniforms.hashCode();
    }

    public static final class Builder {
        private final List<String> samplers = new ArrayList<>();
        private final List<UniformDescription> uniforms = new ArrayList<>();

        public Builder withSampler(String name) {
            samplers.add(Objects.requireNonNull(name, "name"));
            return this;
        }

        public Builder withUniform(String name, LumenUniformType type) {
            uniforms.add(new UniformDescription(name, type, null));
            return this;
        }

        public Builder withUniform(String name, LumenUniformType type, @Nullable LumenGpuFormat format) {
            uniforms.add(new UniformDescription(name, type, format));
            return this;
        }

        public LumenBindGroupLayout build() {
            return new LumenBindGroupLayout(samplers, uniforms);
        }
    }
}
