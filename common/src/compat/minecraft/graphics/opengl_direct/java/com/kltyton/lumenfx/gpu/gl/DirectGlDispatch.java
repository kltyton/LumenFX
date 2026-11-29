package com.kltyton.lumenfx.gpu.gl;

import java.nio.ByteBuffer;
import org.lwjgl.opengl.ARBBaseInstance;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBCopyImage;
import org.lwjgl.opengl.ARBDrawBuffersBlend;
import org.lwjgl.opengl.ARBDrawIndirect;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.ARBMultiDrawIndirect;
import org.lwjgl.opengl.ARBSamplerObjects;
import org.lwjgl.opengl.ARBTextureBufferRange;
import org.lwjgl.opengl.ARBTextureStorage;
import org.lwjgl.opengl.ARBTextureView;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Capability-gated OpenGL 3.2–4.6 entry-point dispatcher.
 * Always prefers core GL 3.3+ entry points when the active context exposes them,
 * seamlessly dispatches to matching ARB extension entry points on OpenGL 3.2 Core contexts
 * (such as Fabric 1.20.1 / 1.21.1 on NVIDIA 3.2.0), and reports when software fallback is required.
 */
public final class DirectGlDispatch {
    public enum Route {
        CORE,
        ARB,
        FALLBACK
    }

    private DirectGlDispatch() { }

    public static Route instancedArraysRoute(GLCapabilities caps) {
        if (caps.OpenGL33) return Route.CORE;
        if (caps.GL_ARB_instanced_arrays) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route samplerObjectsRoute(GLCapabilities caps) {
        if (caps.OpenGL33) return Route.CORE;
        if (caps.GL_ARB_sampler_objects) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route drawBuffersBlendRoute(GLCapabilities caps) {
        if (caps.OpenGL40) return Route.CORE;
        if (caps.GL_ARB_draw_buffers_blend) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route baseInstanceRoute(GLCapabilities caps) {
        if (caps.OpenGL42) return Route.CORE;
        if (caps.GL_ARB_base_instance) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route drawIndirectRoute(GLCapabilities caps) {
        if (caps.OpenGL40) return Route.CORE;
        if (caps.GL_ARB_draw_indirect) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route multiDrawIndirectRoute(GLCapabilities caps) {
        if (caps.OpenGL43) return Route.CORE;
        if (caps.GL_ARB_multi_draw_indirect) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route bufferStorageRoute(GLCapabilities caps) {
        if (caps.OpenGL44) return Route.CORE;
        if (caps.GL_ARB_buffer_storage) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route textureStorageRoute(GLCapabilities caps) {
        if (caps.OpenGL42) return Route.CORE;
        if (caps.GL_ARB_texture_storage) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route texBufferRangeRoute(GLCapabilities caps) {
        if (caps.OpenGL43) return Route.CORE;
        if (caps.GL_ARB_texture_buffer_range) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route copyImageRoute(GLCapabilities caps) {
        if (caps.OpenGL43) return Route.CORE;
        if (caps.GL_ARB_copy_image) return Route.ARB;
        return Route.FALLBACK;
    }

    public static Route textureViewRoute(GLCapabilities caps) {
        if (caps.OpenGL43) return Route.CORE;
        if (caps.GL_ARB_texture_view) return Route.ARB;
        return Route.FALLBACK;
    }

    public static boolean supportsDualSourceBlend(GLCapabilities caps) {
        return caps.OpenGL33 || caps.GL_ARB_blend_func_extended;
    }

    /** Dispatches {@code glVertexAttribDivisor}; returns {@code false} if caller must step instances in software. */
    public static boolean vertexAttribDivisor(GLCapabilities caps, int location, int divisor) {
        Route route = instancedArraysRoute(caps);
        if (route == Route.CORE) {
            GL33C.glVertexAttribDivisor(location, divisor);
            return true;
        }
        if (route == Route.ARB) {
            ARBInstancedArrays.glVertexAttribDivisorARB(location, divisor);
            return true;
        }
        return divisor == 0;
    }

    public static int genSampler(GLCapabilities caps) {
        Route route = samplerObjectsRoute(caps);
        if (route == Route.CORE) return GL33C.glGenSamplers();
        if (route == Route.ARB) return ARBSamplerObjects.glGenSamplers();
        return 0;
    }

    public static void samplerParameteri(GLCapabilities caps, int sampler, int pname, int param) {
        Route route = samplerObjectsRoute(caps);
        if (route == Route.CORE) GL33C.glSamplerParameteri(sampler, pname, param);
        else if (route == Route.ARB) ARBSamplerObjects.glSamplerParameteri(sampler, pname, param);
    }

    public static void samplerParameterf(GLCapabilities caps, int sampler, int pname, float param) {
        Route route = samplerObjectsRoute(caps);
        if (route == Route.CORE) GL33C.glSamplerParameterf(sampler, pname, param);
        else if (route == Route.ARB) ARBSamplerObjects.glSamplerParameterf(sampler, pname, param);
    }

    public static void bindSampler(GLCapabilities caps, int unit, int sampler) {
        Route route = samplerObjectsRoute(caps);
        if (route == Route.CORE) GL33C.glBindSampler(unit, sampler);
        else if (route == Route.ARB) ARBSamplerObjects.glBindSampler(unit, sampler);
    }

    public static void deleteSampler(GLCapabilities caps, int sampler) {
        if (sampler == 0) return;
        Route route = samplerObjectsRoute(caps);
        if (route == Route.CORE) GL33C.glDeleteSamplers(sampler);
        else if (route == Route.ARB) ARBSamplerObjects.glDeleteSamplers(sampler);
    }

    public static void blendFuncSeparatei(GLCapabilities caps, int buf, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        Route route = drawBuffersBlendRoute(caps);
        if (route == Route.CORE) GL40C.glBlendFuncSeparatei(buf, srcRgb, dstRgb, srcAlpha, dstAlpha);
        else if (route == Route.ARB) ARBDrawBuffersBlend.glBlendFuncSeparateiARB(buf, srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public static void blendEquationSeparatei(GLCapabilities caps, int buf, int modeRgb, int modeAlpha) {
        Route route = drawBuffersBlendRoute(caps);
        if (route == Route.CORE) GL40C.glBlendEquationSeparatei(buf, modeRgb, modeAlpha);
        else if (route == Route.ARB) ARBDrawBuffersBlend.glBlendEquationSeparateiARB(buf, modeRgb, modeAlpha);
    }

    public static void drawArraysInstancedBaseInstance(GLCapabilities caps, int mode, int firstVertex,
                                                       int vertexCount, int instanceCount, int baseInstance) {
        Route route = baseInstanceRoute(caps);
        if (route == Route.CORE) {
            GL42C.glDrawArraysInstancedBaseInstance(mode, firstVertex, vertexCount, instanceCount, baseInstance);
        } else if (route == Route.ARB) {
            ARBBaseInstance.glDrawArraysInstancedBaseInstance(mode, firstVertex, vertexCount, instanceCount, baseInstance);
        }
    }

    public static void drawElementsInstancedBaseVertexBaseInstance(GLCapabilities caps, int mode, int indexCount,
                                                                   int glIdxType, long byteOffset,
                                                                   int instanceCount, int baseVertex, int baseInstance) {
        Route route = baseInstanceRoute(caps);
        if (route == Route.CORE) {
            GL42C.glDrawElementsInstancedBaseVertexBaseInstance(mode, indexCount, glIdxType,
                    byteOffset, instanceCount, baseVertex, baseInstance);
        } else if (route == Route.ARB) {
            ARBBaseInstance.glDrawElementsInstancedBaseVertexBaseInstance(mode, indexCount, glIdxType,
                    byteOffset, instanceCount, baseVertex, baseInstance);
        }
    }

    public static void drawArraysIndirect(GLCapabilities caps, int mode, long indirectOffset) {
        Route route = drawIndirectRoute(caps);
        if (route == Route.CORE) GL40C.glDrawArraysIndirect(mode, indirectOffset);
        else if (route == Route.ARB) ARBDrawIndirect.glDrawArraysIndirect(mode, indirectOffset);
    }

    public static void drawElementsIndirect(GLCapabilities caps, int mode, int glIdxType, long indirectOffset) {
        Route route = drawIndirectRoute(caps);
        if (route == Route.CORE) GL40C.glDrawElementsIndirect(mode, glIdxType, indirectOffset);
        else if (route == Route.ARB) ARBDrawIndirect.glDrawElementsIndirect(mode, glIdxType, indirectOffset);
    }

    public static void multiDrawArraysIndirect(GLCapabilities caps, int mode, long indirectOffset, int drawCount, int stride) {
        Route route = multiDrawIndirectRoute(caps);
        if (route == Route.CORE) GL43C.glMultiDrawArraysIndirect(mode, indirectOffset, drawCount, stride);
        else if (route == Route.ARB) ARBMultiDrawIndirect.glMultiDrawArraysIndirect(mode, indirectOffset, drawCount, stride);
    }

    public static void multiDrawElementsIndirect(GLCapabilities caps, int mode, int glIdxType,
                                                 long indirectOffset, int drawCount, int stride) {
        Route route = multiDrawIndirectRoute(caps);
        if (route == Route.CORE) GL43C.glMultiDrawElementsIndirect(mode, glIdxType, indirectOffset, drawCount, stride);
        else if (route == Route.ARB) ARBMultiDrawIndirect.glMultiDrawElementsIndirect(mode, glIdxType, indirectOffset, drawCount, stride);
    }

    public static void bufferStorage(GLCapabilities caps, int target, ByteBuffer data, int flags) {
        Route route = bufferStorageRoute(caps);
        if (route == Route.CORE) GL44C.glBufferStorage(target, data, flags);
        else if (route == Route.ARB) ARBBufferStorage.glBufferStorage(target, data, flags);
    }

    public static void bufferStorage(GLCapabilities caps, int target, long size, int flags) {
        Route route = bufferStorageRoute(caps);
        if (route == Route.CORE) GL44C.glBufferStorage(target, size, flags);
        else if (route == Route.ARB) ARBBufferStorage.glBufferStorage(target, size, flags);
    }

    public static void texStorage2D(GLCapabilities caps, int target, int levels, int internalFormat, int width, int height) {
        Route route = textureStorageRoute(caps);
        if (route == Route.CORE) GL42C.glTexStorage2D(target, levels, internalFormat, width, height);
        else if (route == Route.ARB) ARBTextureStorage.glTexStorage2D(target, levels, internalFormat, width, height);
    }

    public static void texStorage3D(GLCapabilities caps, int target, int levels, int internalFormat,
                                    int width, int height, int depth) {
        Route route = textureStorageRoute(caps);
        if (route == Route.CORE) GL42C.glTexStorage3D(target, levels, internalFormat, width, height, depth);
        else if (route == Route.ARB) ARBTextureStorage.glTexStorage3D(target, levels, internalFormat, width, height, depth);
    }

    public static void texBufferRange(GLCapabilities caps, int target, int internalFormat, int buffer, long offset, long size) {
        Route route = texBufferRangeRoute(caps);
        if (route == Route.CORE) GL43C.glTexBufferRange(target, internalFormat, buffer, offset, size);
        else if (route == Route.ARB) ARBTextureBufferRange.glTexBufferRange(target, internalFormat, buffer, offset, size);
    }

    public static void copyImageSubData(GLCapabilities caps,
                                        int srcName, int srcTarget, int srcLevel, int srcX, int srcY, int srcZ,
                                        int dstName, int dstTarget, int dstLevel, int dstX, int dstY, int dstZ,
                                        int srcWidth, int srcHeight, int srcDepth) {
        Route route = copyImageRoute(caps);
        if (route == Route.CORE) {
            GL43C.glCopyImageSubData(srcName, srcTarget, srcLevel, srcX, srcY, srcZ,
                    dstName, dstTarget, dstLevel, dstX, dstY, dstZ, srcWidth, srcHeight, srcDepth);
        } else if (route == Route.ARB) {
            ARBCopyImage.glCopyImageSubData(srcName, srcTarget, srcLevel, srcX, srcY, srcZ,
                    dstName, dstTarget, dstLevel, dstX, dstY, dstZ, srcWidth, srcHeight, srcDepth);
        }
    }

    public static void textureView(GLCapabilities caps, int texture, int target, int origTexture, int internalFormat,
                                   int minLevel, int numLevels, int minLayer, int numLayers) {
        Route route = textureViewRoute(caps);
        if (route == Route.CORE) {
            GL43C.glTextureView(texture, target, origTexture, internalFormat, minLevel, numLevels, minLayer, numLayers);
        } else if (route == Route.ARB) {
            ARBTextureView.glTextureView(texture, target, origTexture, internalFormat, minLevel, numLevels, minLayer, numLayers);
        } else {
            throw new UnsupportedOperationException("glTextureView requires OpenGL 4.3 or GL_ARB_texture_view");
        }
    }
}
