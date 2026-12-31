package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompiledPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormatElement;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL31C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Compiled OpenGL graphics shader program + cached uniform block bindings, sampler units,
 * texel buffer formats, and vertex attribute locations for a {@link LumenRenderPipeline}.
 */
public final class DirectGlCompiledPipeline implements LumenCompiledPipeline {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectGlCompiledPipeline.class);

    public record VertexAttributeBinding(int location, int bufferSlot, int offset, int stride,
                                         int stepRate, LumenGpuFormat format) { }

    public record TexelBinding(int textureUnit, int glInternalFormat) { }

    private final LumenRenderPipeline pipeline;
    private final int programId;
    private final Map<String, Integer> uboBindings;
    private final Map<String, Integer> samplerUnits;
    private final Map<String, TexelBinding> texelBindings;
    private final List<VertexAttributeBinding> vertexAttributes;
    private boolean closed;

    private DirectGlCompiledPipeline(LumenRenderPipeline pipeline, int programId,
                                     Map<String, Integer> uboBindings,
                                     Map<String, Integer> samplerUnits,
                                     Map<String, TexelBinding> texelBindings,
                                     List<VertexAttributeBinding> vertexAttributes) {
        this.pipeline = pipeline;
        this.programId = programId;
        this.uboBindings = uboBindings;
        this.samplerUnits = samplerUnits;
        this.texelBindings = texelBindings;
        this.vertexAttributes = vertexAttributes;
    }

    public static DirectGlCompiledPipeline compile(LumenRenderPipeline pipeline, LumenShaderSource shaderSource,
                                                   Function<Identifier, @Nullable String> includeResolver) {
        String vsSrc;
        String fsSrc;
        try {
            String rawVs = shaderSource.get(pipeline.getVertexShader(), LumenShaderType.VERTEX);
            String rawFs = shaderSource.get(pipeline.getFragmentShader(), LumenShaderType.FRAGMENT);
            if (rawVs == null || rawFs == null) {
                LOGGER.warn("Missing shader source for pipeline {} (vs={}, fs={})",
                        pipeline.getLocation(), rawVs != null, rawFs != null);
                return invalid(pipeline);
            }
            vsSrc = DirectGlShaderPreprocessor.preprocess(rawVs, pipeline.getVertexShader(),
                    pipeline.getShaderDefines(), includeResolver);
            fsSrc = DirectGlShaderPreprocessor.preprocess(rawFs, pipeline.getFragmentShader(),
                    pipeline.getShaderDefines(), includeResolver);
        } catch (RuntimeException ex) {
            LOGGER.warn("Failed to preprocess shaders for pipeline {}: {}", pipeline.getLocation(), ex.getMessage());
            return invalid(pipeline);
        }

        int vs = compileShader(GL20C.GL_VERTEX_SHADER, vsSrc, pipeline.getLocation() + " [VS]");
        if (vs == 0) return invalid(pipeline);
        int fs = compileShader(GL20C.GL_FRAGMENT_SHADER, fsSrc, pipeline.getLocation() + " [FS]");
        if (fs == 0) {
            GL20C.glDeleteShader(vs);
            return invalid(pipeline);
        }

        int program = GL20C.glCreateProgram();
        GL20C.glAttachShader(program, vs);
        GL20C.glAttachShader(program, fs);
        GL20C.glLinkProgram(program);
        GL20C.glDeleteShader(vs);
        GL20C.glDeleteShader(fs);

        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == GL11C.GL_FALSE) {
            String log = GL20C.glGetProgramInfoLog(program);
            LOGGER.warn("Failed to link GL pipeline {}: {}", pipeline.getLocation(), log);
            GL20C.glDeleteProgram(program);
            return invalid(pipeline);
        }

        Map<String, Integer> uboBindings = new HashMap<>();
        Map<String, Integer> samplerUnits = new HashMap<>();
        Map<String, TexelBinding> texelBindings = new HashMap<>();

        int prevProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        GL20C.glUseProgram(program);
        try {
            int nextUboSlot = 0;
            int nextTexUnit = 0;
            for (LumenBindGroupLayout layout : pipeline.getBindGroupLayouts()) {
                for (LumenBindGroupLayout.UniformDescription u : layout.getUniforms()) {
                    if (u.type() == LumenUniformType.UNIFORM_BUFFER) {
                        int blockIdx = GL31C.glGetUniformBlockIndex(program, u.name());
                        if (blockIdx != GL31C.GL_INVALID_INDEX && !uboBindings.containsKey(u.name())) {
                            int assigned = nextUboSlot++;
                            GL31C.glUniformBlockBinding(program, blockIdx, assigned);
                            uboBindings.put(u.name(), assigned);
                        }
                    } else if (u.type() == LumenUniformType.TEXEL_BUFFER) {
                        int loc = GL20C.glGetUniformLocation(program, u.name());
                        if (loc >= 0) {
                            int unit = nextTexUnit++;
                            GL20C.glUniform1i(loc, unit);
                            int glInternal = u.gpuFormat() != null
                                    ? u.gpuFormat().glInternalFormat()
                                    : LumenGpuFormat.R32_FLOAT.glInternalFormat();
                            texelBindings.put(u.name(), new TexelBinding(unit, glInternal));
                        }
                    }
                }
                for (String sampler : layout.getSamplers()) {
                    int loc = GL20C.glGetUniformLocation(program, sampler);
                    if (loc >= 0) {
                        int unit = nextTexUnit++;
                        GL20C.glUniform1i(loc, unit);
                        samplerUnits.put(sampler, unit);
                    }
                }
            }
        } finally {
            GL20C.glUseProgram(prevProgram);
        }

        List<VertexAttributeBinding> attrs = new ArrayList<>();
        LumenVertexFormat[] formats = pipeline.getVertexFormatBindings();
        Map<String, Integer> columnCounts = new HashMap<>();
        for (int slot = 0; slot < formats.length; slot++) {
            LumenVertexFormat fmt = formats[slot];
            if (fmt == null) continue;
            for (LumenVertexFormatElement el : fmt.getElements()) {
                int baseLoc = GL20C.glGetAttribLocation(program, el.name());
                if (baseLoc >= 0) {
                    int colIdx = columnCounts.getOrDefault(el.name(), 0);
                    columnCounts.put(el.name(), colIdx + 1);
                    attrs.add(new VertexAttributeBinding(baseLoc + colIdx, slot, el.offset(), fmt.getVertexSize(),
                            fmt.getStepRate(), el.format()));
                }
            }
        }
        return new DirectGlCompiledPipeline(pipeline, program, uboBindings, samplerUnits, texelBindings, attrs);
    }

    private static int compileShader(int type, String source, String debugName) {
        int shader = GL20C.glCreateShader(type);
        GL20C.glShaderSource(shader, source);
        GL20C.glCompileShader(shader);
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == GL11C.GL_FALSE) {
            String log = GL20C.glGetShaderInfoLog(shader);
            LOGGER.warn("GL shader compile error ({}): {}", debugName, log);
            GL20C.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private static DirectGlCompiledPipeline invalid(LumenRenderPipeline pipeline) {
        return new DirectGlCompiledPipeline(pipeline, 0, Map.of(), Map.of(), Map.of(), List.of());
    }

    public LumenRenderPipeline pipeline() { return pipeline; }
    public int programId() { return programId; }
    public @Nullable Integer uboSlot(String name) { return uboBindings.get(name); }
    public @Nullable Integer samplerUnit(String name) { return samplerUnits.get(name); }
    public @Nullable TexelBinding texelBinding(String name) { return texelBindings.get(name); }
    public Map<String, Integer> uboBindings() { return uboBindings; }
    public Map<String, Integer> samplerUnits() { return samplerUnits; }
    public Map<String, TexelBinding> texelBindings() { return texelBindings; }
    public List<VertexAttributeBinding> vertexAttributes() { return vertexAttributes; }

    @Override
    public boolean isValid() {
        return !closed && programId != 0;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (programId != 0) {
            GL20C.glDeleteProgram(programId);
        }
    }
}
