package com.kltyton.lumenfx.client.render.compute;

import com.mojang.logging.LogUtils;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.ARBGLSPIRV;
import org.lwjgl.opengl.ARBParallelShaderCompile;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

/** A single GL-context-owned compile and link. No program leaves this object before validation. */
final class GlProgramLink implements AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static WeakReference<GLCapabilities> compilerContext = new WeakReference<>(null);
    private final ShaderProgram source;
    private int shader;
    private int program;

    GlProgramLink(ShaderProgram source) {
        this.source = source;
        shader = GL20C.glCreateShader(GL43C.GL_COMPUTE_SHADER);
        if (shader == 0) throw new IllegalStateException("Could not create GL compute shader for " + source.name());
        try {
            String glsl = source.openglGlsl();
            if (glsl == null) specialize(source.openglSpirvBytes(), source.openglEntryPoint());
            else {
                GL20C.glShaderSource(shader, glsl);
                GL20C.glCompileShader(shader);
            }
        } catch (RuntimeException | Error error) {
            close();
            throw error;
        }
    }

    static boolean canPoll() {
        var capabilities = GL.getCapabilities();
        return capabilities.GL_ARB_parallel_shader_compile || capabilities.GL_KHR_parallel_shader_compile;
    }

    /** Render thread only. NVIDIA can report the unlimited default but serialize the first
     * batch until the ARB hint is explicitly submitted. Reassert that same value once per
     * context, without replacing a host limit or draining the compiler on each reload. */
    static void prepareParallelCompiler() {
        var capabilities = GL.getCapabilities();
        if (!capabilities.GL_ARB_parallel_shader_compile || compilerContext.get() == capabilities) return;
        if (needsCompilerHint(GL11C.glGetString(GL11C.GL_VENDOR),
                GL11C.glGetInteger(ARBParallelShaderCompile.GL_MAX_SHADER_COMPILER_THREADS_ARB))) {
            ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(-1);
        }
        compilerContext = new WeakReference<>(capabilities);
    }

    static boolean needsCompilerHint(String vendor, int current) {
        return current == -1 && "NVIDIA Corporation".equals(vendor);
    }

    /** Both extensions use the same completion enum. Querying the result itself may wait on the driver. */
    boolean advance(boolean poll) {
        int completion = ARBParallelShaderCompile.GL_COMPLETION_STATUS_ARB;
        if (program == 0) {
            if (poll && GL20C.glGetShaderi(shader, completion) == 0) return false;
            if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == 0) {
                throw failure(source.openglGlsl() == null ? "specialize" : "compile",
                        GL20C.glGetShaderInfoLog(shader, 32768));
            }
            program = GL20C.glCreateProgram();
            if (program == 0) throw new IllegalStateException("Could not create GL compute program for " + source.name());
            GL20C.glAttachShader(program, shader);
            GL20C.glLinkProgram(program);
        }
        if (poll && GL20C.glGetProgrami(program, completion) == 0) return false;
        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == 0) {
            throw failure("link", GL20C.glGetProgramInfoLog(program, 32768));
        }
        GL20C.glDetachShader(program, shader);
        GL20C.glDeleteShader(shader);
        shader = 0;
        // Finish native realization now so combat never receives an unready pipeline.
        if (GL.getCapabilities().OpenGL41) GL20C.glGetProgrami(program, GL41C.GL_PROGRAM_BINARY_LENGTH);
        return true;
    }

    private IllegalStateException failure(String operation, String log) {
        LOGGER.error("Could not {} GL compute shader {}: {}", operation, source.name(), log);
        return new IllegalStateException("Could not " + operation + " GL compute shader " + source.name() + ": " + log);
    }

    int take() {
        if (shader != 0 || program == 0) throw new IllegalStateException("GL compute program is not ready: " + source.name());
        int ready = program;
        program = 0;
        return ready;
    }

    @Override public void close() {
        if (program != 0) GL20C.glDeleteProgram(program);
        if (shader != 0) GL20C.glDeleteShader(shader);
        program = shader = 0;
    }

    private void specialize(byte[] spirv, String entryPoint) {
        final ByteBuffer binary = MemoryUtil.memAlloc(spirv.length);
        try {
            binary.put(spirv).flip();
            final GLCapabilities capabilities = GL.getCapabilities();
            if (capabilities.OpenGL46) {
                GL41C.glShaderBinary(
                        new int[]{shader},
                        GL46C.GL_SHADER_BINARY_FORMAT_SPIR_V,
                        binary
                );
                GL46C.glSpecializeShader(shader, entryPoint, new int[0], new int[0]);
            } else {
                GL41C.glShaderBinary(
                        new int[]{shader},
                        ARBGLSPIRV.GL_SHADER_BINARY_FORMAT_SPIR_V_ARB,
                        binary
                );
                ARBGLSPIRV.glSpecializeShaderARB(shader, entryPoint, new int[0], new int[0]);
            }
        } finally {
            MemoryUtil.memFree(binary);
        }
    }
}
