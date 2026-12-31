package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GLCapabilities;

/** Direct LWJGL OpenGL 3.3–4.6 implementation of {@link LumenGpuTexture} (owned or wrapped external GL texture). */
public final class DirectGlTexture implements LumenGpuTexture {
    private final int glId;
    private final int target;
    private final int usage;
    private final String label;
    private final @Nullable LumenGpuFormat format;
    private final int width;
    private final int height;
    private final int depthOrLayers;
    private final int mipLevels;
    private final boolean owned;
    private final int externalFboId;
    private final @Nullable Object storageMetadata;
    private boolean closed;

    public static DirectGlTexture wrapExternal(int glId, String label, int usage, LumenGpuFormat format,
                                               int width, int height) {
        return wrapExternal(glId, label, usage, format, width, height, 0);
    }

    public static DirectGlTexture wrapExternal(int glId, String label, int usage, LumenGpuFormat format,
                                               int width, int height, int externalFboId) {
        return new DirectGlTexture(glId, GL11C.GL_TEXTURE_2D, usage, label, format, width, height, 1, 1, false, externalFboId, null);
    }

    public static DirectGlTexture adopt(int glId, int glTarget, @Nullable String label, int usage,
                                        @Nullable LumenGpuFormat format, int width, int height,
                                        int depthOrLayers, int mipLevels, boolean owned,
                                        @Nullable Object storageMetadata) {
        return new DirectGlTexture(glId, glTarget, usage, label, format, width, height, depthOrLayers, mipLevels, owned, 0, storageMetadata);
    }

    public static DirectGlTexture createOwned(String label, int usage, LumenGpuFormat format,
                                              int width, int height, int depthOrLayers, int mipLevels) {
        boolean cube = (usage & USAGE_CUBEMAP_COMPATIBLE) != 0 && depthOrLayers == 6;
        boolean array = !cube && depthOrLayers > 1;
        int target = cube ? GL13C.GL_TEXTURE_CUBE_MAP : (array ? GL30C.GL_TEXTURE_2D_ARRAY : GL11C.GL_TEXTURE_2D);
        int id = GL11C.glGenTextures();
        int bindingQuery = cube ? GL13C.GL_TEXTURE_BINDING_CUBE_MAP
                : (array ? GL30C.GL_TEXTURE_BINDING_2D_ARRAY : GL11C.GL_TEXTURE_BINDING_2D);
        int prev = GL11C.glGetInteger(bindingQuery);
        GL11C.glBindTexture(target, id);
        try {
            GL11C.glTexParameteri(target, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(target, GL12C.GL_TEXTURE_MAX_LEVEL, Math.max(0, mipLevels - 1));
            GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MIN_FILTER,
                    mipLevels > 1 ? GL11C.GL_LINEAR_MIPMAP_LINEAR : GL11C.GL_LINEAR);
            GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
            GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);

            GLCapabilities caps = GL.getCapabilities();
            boolean immutable = DirectGlDispatch.textureStorageRoute(caps) != DirectGlDispatch.Route.FALLBACK;
            int internal = format.glInternalFormat();
            if (immutable) {
                if (array) {
                    DirectGlDispatch.texStorage3D(caps, target, mipLevels, internal, width, height, depthOrLayers);
                } else {
                    DirectGlDispatch.texStorage2D(caps, target, mipLevels, internal, width, height);
                }
            } else {
                try (var unpack = GlPixelUnpack.tight(array)) {
                    int external = format.glExternalFormat();
                    int type = format.glType();
                    for (int mip = 0; mip < mipLevels; mip++) {
                        int mw = Math.max(1, width >> mip);
                        int mh = Math.max(1, height >> mip);
                        if (cube) {
                            for (int face = 0; face < 6; face++) {
                                GL11C.glTexImage2D(GL13C.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face,
                                        mip, internal, mw, mh, 0, external, type, (ByteBuffer) null);
                            }
                        } else if (array) {
                            GL12C.glTexImage3D(target, mip, internal, mw, mh, depthOrLayers, 0, external, type, (ByteBuffer) null);
                        } else {
                            GL11C.glTexImage2D(target, mip, internal, mw, mh, 0, external, type, (ByteBuffer) null);
                        }
                    }
                }
            }
        } finally {
            GL11C.glBindTexture(target, prev);
        }
        return new DirectGlTexture(id, target, usage, label, format, width, height, depthOrLayers, mipLevels, true, 0, null);
    }

    private DirectGlTexture(int glId, int target, int usage, String label, @Nullable LumenGpuFormat format,
                            int width, int height, int depthOrLayers, int mipLevels, boolean owned,
                            int externalFboId, @Nullable Object storageMetadata) {
        this.glId = glId;
        this.target = target;
        this.usage = usage;
        this.label = label == null ? "lumenfx_gl_texture" : label;
        this.format = format;
        this.width = width;
        this.height = height;
        this.depthOrLayers = Math.max(1, depthOrLayers);
        this.mipLevels = Math.max(1, mipLevels);
        this.owned = owned;
        this.externalFboId = externalFboId;
        this.storageMetadata = storageMetadata;
    }

    public boolean isOwned() { return owned; }
    public int externalFboId() { return externalFboId; }

    @Override public int glTarget() { return target; }
    @Override public @Nullable Object sampledStorageMetadata() { return storageMetadata; }

    @Override public int getWidth(int mipLevel) { return Math.max(1, width >> mipLevel); }
    @Override public int getHeight(int mipLevel) { return Math.max(1, height >> mipLevel); }
    @Override public int getDepthOrLayers() { return depthOrLayers; }
    @Override public int getMipLevels() { return mipLevels; }
    @Override public LumenGpuFormat getFormat() {
        if (format == null) {
            throw new UnsupportedOperationException("Sample-only source storage has no host LumenGpuFormat: " + storageMetadata);
        }
        return format;
    }
    @Override public int usage() { return usage; }
    @Override public String getLabel() { return label; }
    @Override public int glHandle() { return glId; }
    @Override public boolean isClosed() { return closed; }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (owned && glId != 0) {
            GL11C.glDeleteTextures(glId);
        }
    }
}
