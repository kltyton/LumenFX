package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenMaterialLinks;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.logging.LogUtils;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.ARBParallelShaderCompile;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20C;

/** Split the blocking part of Blaze3D 26.2's GlProgram.link across render slices.
 * The host still owns shader modules, uniform mapping, debug labels and completed programs. */
final class GlMaterialLinks implements LumenMaterialLinks {
    private final GlDevice device;
    private final ShaderSource shaders;
    private final int previous;
    private boolean changed;

    static @Nullable GlMaterialLinks open(GlDevice device) {
        if (!GL.getCapabilities().GL_ARB_parallel_shader_compile) return null;
        int previous = GL20C.glGetInteger(ARBParallelShaderCompile.GL_MAX_SHADER_COMPILER_THREADS_ARB);
        return previous == 0 ? null : new GlMaterialLinks(device, previous);
    }

    private GlMaterialLinks(GlDevice device, int previous) {
        this.device = device;
        this.shaders = Blaze3dConversions.toNative(LumenGpu.defaultShaderSource());
        this.previous = previous;
    }

    @Override public Link submit(LumenRenderPipeline pipeline) {
        var nativePipeline = Blaze3dConversions.toNative(pipeline);
        if (device.pipelineCache.containsKey(nativePipeline)) return new Pending(nativePipeline, 0);
        // The default unlimited hint serializes submissions on some drivers. An explicit host
        // limit takes precedence. Changing the hint per program drains the driver worker pool.
        if (!changed && previous == -1) {
            ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(8);
            changed = true;
        }
        var defines = nativePipeline.getShaderDefines();
        var vertex = device.getOrCompileShader(nativePipeline.getVertexShader(), ShaderType.VERTEX, defines, shaders);
        var fragment = device.getOrCompileShader(nativePipeline.getFragmentShader(), ShaderType.FRAGMENT, defines, shaders);
        if (vertex == GlShaderModule.INVALID_SHADER || fragment == GlShaderModule.INVALID_SHADER) {
            throw new IllegalStateException("Invalid material shader for " + nativePipeline.getLocation());
        }
        int program = GL20C.glCreateProgram();
        if (program == 0) throw new IllegalStateException("Could not create program for " + nativePipeline.getLocation());
        try {
            // Match GlProgram.link. Matrix attributes consume consecutive slots with the same name.
            int location = 0;
            String previousName = null;
            for (var binding : nativePipeline.getVertexFormatBindings()) {
                if (binding == null) continue;
                for (var attribute : binding.getElements()) {
                    if (!attribute.name().equals(previousName)) {
                        GL20C.glBindAttribLocation(program, location, attribute.name());
                    }
                    location++;
                    previousName = attribute.name();
                }
            }
            GL20C.glAttachShader(program, vertex.getShaderId());
            GL20C.glAttachShader(program, fragment.getShaderId());
            GL20C.glLinkProgram(program);
            return new Pending(nativePipeline, program);
        } catch (RuntimeException | Error failure) {
            GL20C.glDeleteProgram(program);
            throw failure;
        }
    }

    private final class Pending implements Link {
        private final RenderPipeline pipeline;
        private int program;

        Pending(RenderPipeline pipeline, int program) {
            this.pipeline = pipeline;
            this.program = program;
        }

        @Override public boolean poll() {
            // The host may have requested this pipeline between slices. Never replace a live program.
            var cached = device.pipelineCache.get(pipeline);
            if (cached != null) {
                if (!cached.isValid()) throw new IllegalStateException("Invalid cached pipeline " + pipeline.getLocation());
                Blaze3dPipelineCacheOps.realizeCompiledOpenGlProgram(cached);
                return true;
            }
            if (program == 0) throw new IllegalStateException("Pipeline cache cleared during reload " + pipeline.getLocation());
            if (GL20C.glGetProgrami(program, ARBParallelShaderCompile.GL_COMPLETION_STATUS_ARB) == 0) return false;
            int status = GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS);
            var log = GL20C.glGetProgramInfoLog(program, 32768);
            if (status == 0 || log.contains("Failed for unknown reason")) {
                throw new IllegalStateException("Failed to link " + pipeline.getLocation() + ": " + log);
            }
            if (!log.isEmpty()) LogUtils.getLogger().info("GL material link {}: {}", pipeline.getLocation(), log);
            var linked = new GlProgram(program, pipeline.getLocation().toString());
            linked.setupBindGroupLayouts(pipeline.getBindGroupLayouts());
            device.debugLabels().applyLabel(linked);
            var compiled = new GlRenderPipeline(pipeline, linked);
            Blaze3dPipelineCacheOps.realizeCompiledOpenGlProgram(compiled);
            device.pipelineCache.put(pipeline, compiled);
            program = 0;
            return true;
        }

        @Override public void close() {
            if (program != 0) GL20C.glDeleteProgram(program);
            program = 0;
        }
    }

    @Override public void close() {
        if (changed) {
            if (GL20C.glGetInteger(ARBParallelShaderCompile.GL_MAX_SHADER_COMPILER_THREADS_ARB) == 8) {
                ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(previous);
            }
            changed = false;
        }
    }
}
