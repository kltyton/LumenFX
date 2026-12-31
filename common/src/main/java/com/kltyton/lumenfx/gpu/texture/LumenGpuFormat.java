package com.kltyton.lumenfx.gpu.texture;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL41C;

/**
 * Backend-agnostic GPU pixel / vertex attribute format matching Blaze3D / RenderPearl and LWJGL OpenGL 3.3–4.6.
 */
public enum LumenGpuFormat {
    R8_UNORM(1, 1, ComponentType.UNORM_8, 1, true, false, false, GL30C.GL_R8, GL11C.GL_RED, GL11C.GL_UNSIGNED_BYTE),
    R8_SNORM(1, 1, ComponentType.SNORM_8, 1, true, false, false, GL31C.GL_R8_SNORM, GL11C.GL_RED, GL11C.GL_BYTE),
    RG8_UNORM(2, 1, ComponentType.UNORM_8, 2, true, false, false, GL30C.GL_RG8, GL30C.GL_RG, GL11C.GL_UNSIGNED_BYTE),
    RG8_SNORM(2, 1, ComponentType.SNORM_8, 2, true, false, false, GL31C.GL_RG8_SNORM, GL30C.GL_RG, GL11C.GL_BYTE),
    RGB8_UNORM(3, 1, ComponentType.UNORM_8, 3, true, false, false, GL11C.GL_RGB8, GL11C.GL_RGB, GL11C.GL_UNSIGNED_BYTE),
    RGB8_SNORM(3, 1, ComponentType.SNORM_8, 3, true, false, false, GL31C.GL_RGB8_SNORM, GL11C.GL_RGB, GL11C.GL_BYTE),
    RGBA8_UNORM(4, 1, ComponentType.UNORM_8, 4, true, false, false, GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE),
    RGBA8_SNORM(4, 1, ComponentType.SNORM_8, 4, true, false, false, GL31C.GL_RGBA8_SNORM, GL11C.GL_RGBA, GL11C.GL_BYTE),

    R16_UNORM(2, 2, ComponentType.UNORM_16, 1, true, false, false, GL30C.GL_R16, GL11C.GL_RED, GL11C.GL_UNSIGNED_SHORT),
    R16_SNORM(2, 2, ComponentType.SNORM_16, 1, true, false, false, GL31C.GL_R16_SNORM, GL11C.GL_RED, GL11C.GL_SHORT),
    RG16_UNORM(4, 2, ComponentType.UNORM_16, 2, true, false, false, GL30C.GL_RG16, GL30C.GL_RG, GL11C.GL_UNSIGNED_SHORT),
    RG16_SNORM(4, 2, ComponentType.SNORM_16, 2, true, false, false, GL31C.GL_RG16_SNORM, GL30C.GL_RG, GL11C.GL_SHORT),
    RGB16_UNORM(6, 2, ComponentType.UNORM_16, 3, true, false, false, GL11C.GL_RGB16, GL11C.GL_RGB, GL11C.GL_UNSIGNED_SHORT),
    RGB16_SNORM(6, 2, ComponentType.SNORM_16, 3, true, false, false, GL31C.GL_RGB16_SNORM, GL11C.GL_RGB, GL11C.GL_SHORT),
    RGBA16_UNORM(8, 2, ComponentType.UNORM_16, 4, true, false, false, GL11C.GL_RGBA16, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_SHORT),
    RGBA16_SNORM(8, 2, ComponentType.SNORM_16, 4, true, false, false, GL31C.GL_RGBA16_SNORM, GL11C.GL_RGBA, GL11C.GL_SHORT),

    R8_UINT(1, 1, ComponentType.UINT_8, 1, true, false, false, GL30C.GL_R8UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_BYTE),
    R8_SINT(1, 1, ComponentType.SINT_8, 1, true, false, false, GL30C.GL_R8I, GL30C.GL_RED_INTEGER, GL11C.GL_BYTE),
    RG8_UINT(2, 1, ComponentType.UINT_8, 2, true, false, false, GL30C.GL_RG8UI, GL30C.GL_RG_INTEGER, GL11C.GL_UNSIGNED_BYTE),
    RG8_SINT(2, 1, ComponentType.SINT_8, 2, true, false, false, GL30C.GL_RG8I, GL30C.GL_RG_INTEGER, GL11C.GL_BYTE),
    RGB8_UINT(3, 1, ComponentType.UINT_8, 3, true, false, false, GL30C.GL_RGB8UI, GL30C.GL_RGB_INTEGER, GL11C.GL_UNSIGNED_BYTE),
    RGB8_SINT(3, 1, ComponentType.SINT_8, 3, true, false, false, GL30C.GL_RGB8I, GL30C.GL_RGB_INTEGER, GL11C.GL_BYTE),
    RGBA8_UINT(4, 1, ComponentType.UINT_8, 4, true, false, false, GL30C.GL_RGBA8UI, GL30C.GL_RGBA_INTEGER, GL11C.GL_UNSIGNED_BYTE),
    RGBA8_SINT(4, 1, ComponentType.SINT_8, 4, true, false, false, GL30C.GL_RGBA8I, GL30C.GL_RGBA_INTEGER, GL11C.GL_BYTE),

    R16_UINT(2, 2, ComponentType.UINT_16, 1, true, false, false, GL30C.GL_R16UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_SHORT),
    R16_SINT(2, 2, ComponentType.SINT_16, 1, true, false, false, GL30C.GL_R16I, GL30C.GL_RED_INTEGER, GL11C.GL_SHORT),
    RG16_UINT(4, 2, ComponentType.UINT_16, 2, true, false, false, GL30C.GL_RG16UI, GL30C.GL_RG_INTEGER, GL11C.GL_UNSIGNED_SHORT),
    RG16_SINT(4, 2, ComponentType.SINT_16, 2, true, false, false, GL30C.GL_RG16I, GL30C.GL_RG_INTEGER, GL11C.GL_SHORT),
    RGB16_UINT(6, 2, ComponentType.UINT_16, 3, true, false, false, GL30C.GL_RGB16UI, GL30C.GL_RGB_INTEGER, GL11C.GL_UNSIGNED_SHORT),
    RGB16_SINT(6, 2, ComponentType.SINT_16, 3, true, false, false, GL30C.GL_RGB16I, GL30C.GL_RGB_INTEGER, GL11C.GL_SHORT),
    RGBA16_UINT(8, 2, ComponentType.UINT_16, 4, true, false, false, GL30C.GL_RGBA16UI, GL30C.GL_RGBA_INTEGER, GL11C.GL_UNSIGNED_SHORT),
    RGBA16_SINT(8, 2, ComponentType.SINT_16, 4, true, false, false, GL30C.GL_RGBA16I, GL30C.GL_RGBA_INTEGER, GL11C.GL_SHORT),

    R32_UINT(4, 4, ComponentType.UINT_32, 1, true, false, false, GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT),
    R32_SINT(4, 4, ComponentType.SINT_32, 1, true, false, false, GL30C.GL_R32I, GL30C.GL_RED_INTEGER, GL11C.GL_INT),
    RG32_UINT(8, 4, ComponentType.UINT_32, 2, true, false, false, GL30C.GL_RG32UI, GL30C.GL_RG_INTEGER, GL11C.GL_UNSIGNED_INT),
    RG32_SINT(8, 4, ComponentType.SINT_32, 2, true, false, false, GL30C.GL_RG32I, GL30C.GL_RG_INTEGER, GL11C.GL_INT),
    RGB32_UINT(12, 4, ComponentType.UINT_32, 3, true, false, false, GL30C.GL_RGB32UI, GL30C.GL_RGB_INTEGER, GL11C.GL_UNSIGNED_INT),
    RGB32_SINT(12, 4, ComponentType.SINT_32, 3, true, false, false, GL30C.GL_RGB32I, GL30C.GL_RGB_INTEGER, GL11C.GL_INT),
    RGBA32_UINT(16, 4, ComponentType.UINT_32, 4, true, false, false, GL30C.GL_RGBA32UI, GL30C.GL_RGBA_INTEGER, GL11C.GL_UNSIGNED_INT),
    RGBA32_SINT(16, 4, ComponentType.SINT_32, 4, true, false, false, GL30C.GL_RGBA32I, GL30C.GL_RGBA_INTEGER, GL11C.GL_INT),

    R16_FLOAT(2, 2, ComponentType.FLOAT_16, 1, true, false, false, GL30C.GL_R16F, GL11C.GL_RED, GL30C.GL_HALF_FLOAT),
    RG16_FLOAT(4, 2, ComponentType.FLOAT_16, 2, true, false, false, GL30C.GL_RG16F, GL30C.GL_RG, GL30C.GL_HALF_FLOAT),
    RGB16_FLOAT(6, 2, ComponentType.FLOAT_16, 3, true, false, false, GL30C.GL_RGB16F, GL11C.GL_RGB, GL30C.GL_HALF_FLOAT),
    RGBA16_FLOAT(8, 2, ComponentType.FLOAT_16, 4, true, false, false, GL30C.GL_RGBA16F, GL11C.GL_RGBA, GL30C.GL_HALF_FLOAT),

    R32_FLOAT(4, 4, ComponentType.FLOAT_32, 1, true, false, false, GL30C.GL_R32F, GL11C.GL_RED, GL11C.GL_FLOAT),
    RG32_FLOAT(8, 4, ComponentType.FLOAT_32, 2, true, false, false, GL30C.GL_RG32F, GL30C.GL_RG, GL11C.GL_FLOAT),
    RGB32_FLOAT(12, 4, ComponentType.FLOAT_32, 3, true, false, false, GL30C.GL_RGB32F, GL11C.GL_RGB, GL11C.GL_FLOAT),
    RGBA32_FLOAT(16, 4, ComponentType.FLOAT_32, 4, true, false, false, GL30C.GL_RGBA32F, GL11C.GL_RGBA, GL11C.GL_FLOAT),

    RGB10A2_UNORM(4, 4, ComponentType.OPAQUE_32, 4, true, false, false, GL11C.GL_RGB10_A2, GL11C.GL_RGBA, GL12C.GL_UNSIGNED_INT_2_10_10_10_REV),
    RGB10A2_UINT(4, 4, ComponentType.OPAQUE_32, 4, true, false, false, GL33C.GL_RGB10_A2UI, GL30C.GL_RGBA_INTEGER, GL12C.GL_UNSIGNED_INT_2_10_10_10_REV),
    RG11B10_FLOAT(4, 4, ComponentType.OPAQUE_32, 3, true, false, false, GL30C.GL_R11F_G11F_B10F, GL11C.GL_RGB, GL30C.GL_UNSIGNED_INT_10F_11F_11F_REV),

    D32_FLOAT(4, 4, ComponentType.FLOAT_32, 1, false, true, false, GL30C.GL_DEPTH_COMPONENT32F, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT),
    D32_FLOAT_S8_UINT(8, 4, ComponentType.OPAQUE_64, 2, false, true, true, GL30C.GL_DEPTH32F_STENCIL8, GL30C.GL_DEPTH_STENCIL, GL30C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV),
    D24_UNORM_S8_UINT(4, 4, ComponentType.OPAQUE_32, 2, false, true, true, GL30C.GL_DEPTH24_STENCIL8, GL30C.GL_DEPTH_STENCIL, GL30C.GL_UNSIGNED_INT_24_8),
    D16_UNORM(2, 2, ComponentType.UNORM_16, 1, false, true, false, GL14C.GL_DEPTH_COMPONENT16, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_UNSIGNED_SHORT),
    S8_UINT(1, 1, ComponentType.UINT_8, 1, false, false, true, GL30C.GL_STENCIL_INDEX8, GL11C.GL_STENCIL_INDEX, GL11C.GL_UNSIGNED_BYTE),

    // Packed scene attachments exposed by Iris 1.12 on RenderPearl. Preserve the native pixel layout.
    RGB565_UNORM(2, 2, ComponentType.OPAQUE_16, 3, true, false, false, GL41C.GL_RGB565, GL11C.GL_RGB, GL12C.GL_UNSIGNED_SHORT_5_6_5),
    RGB5A1_UNORM(2, 2, ComponentType.OPAQUE_16, 4, true, false, false, GL11C.GL_RGB5_A1, GL12C.GL_BGRA, GL12C.GL_UNSIGNED_SHORT_1_5_5_5_REV),
    RGBA4_UNORM(2, 2, ComponentType.OPAQUE_16, 4, true, false, false, GL11C.GL_RGBA4, GL11C.GL_RGBA, GL12C.GL_UNSIGNED_SHORT_4_4_4_4),
    RGB9E5_FLOAT(4, 4, ComponentType.OPAQUE_32, 3, true, false, false, GL30C.GL_RGB9_E5, GL11C.GL_RGB, GL30C.GL_UNSIGNED_INT_5_9_9_9_REV);

    public enum ComponentType {
        UNORM_8(1), SNORM_8(1), UINT_8(1), SINT_8(1),
        UNORM_16(2), SNORM_16(2), UINT_16(2), SINT_16(2), FLOAT_16(2),
        UINT_32(4), SINT_32(4), FLOAT_32(4),
        OPAQUE_8(1), OPAQUE_16(2), OPAQUE_32(4), OPAQUE_64(8);

        private final int byteSize;

        ComponentType(int byteSize) {
            this.byteSize = byteSize;
        }

        public int byteSize() {
            return byteSize;
        }
    }

    private final int blockSize;
    private final int byteAlignment;
    private final ComponentType componentType;
    private final int componentCount;
    private final boolean colorAspect;
    private final boolean depthAspect;
    private final boolean stencilAspect;
    private final int glInternalFormat;
    private final int glExternalFormat;
    private final int glType;

    LumenGpuFormat(int blockSize, int byteAlignment, ComponentType componentType, int componentCount,
                   boolean colorAspect, boolean depthAspect, boolean stencilAspect,
                   int glInternalFormat, int glExternalFormat, int glType) {
        this.blockSize = blockSize;
        this.byteAlignment = byteAlignment;
        this.componentType = componentType;
        this.componentCount = componentCount;
        this.colorAspect = colorAspect;
        this.depthAspect = depthAspect;
        this.stencilAspect = stencilAspect;
        this.glInternalFormat = glInternalFormat;
        this.glExternalFormat = glExternalFormat;
        this.glType = glType;
    }

    public int blockSize() { return blockSize; }
    public int byteAlignment() { return byteAlignment; }
    public ComponentType componentType() { return componentType; }
    public int componentCount() { return componentCount; }
    public boolean hasColorAspect() { return colorAspect; }
    public boolean hasDepthAspect() { return depthAspect; }
    public boolean hasStencilAspect() { return stencilAspect; }
    public int glInternalFormat() { return glInternalFormat; }
    public int glExternalFormat() { return glExternalFormat; }
    public int glType() { return glType; }
}
