package com.kltyton.lumenfx.client.render.compute;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;

/**
 * Exact GL state touched by a compute dispatch.
 *
 * <p>The host caches the active program and 2D texture bindings outside GlStateManager. This class
 * restores the actual GL objects instead of invalidating those caches, so the host cache remains
 * truthful after the dispatch.</p>
 */
public final class GlComputeState {
    static final byte TARGET_2D = 1;
    static final byte TARGET_2D_ARRAY = 2;
    static final byte TARGET_3D = 4;
    static final byte TARGET_CUBE = 8;
    static final byte TARGET_CUBE_ARRAY = 16;
    static final byte TARGET_BUFFER = 32;
    static final byte TARGET_SAMPLER = 64;

    /** Immutable per-kernel binding capture plan built once at kernel creation to avoid per-dispatch allocations and unused GL queries. */
    static final class CapturePlan {
        final int[] textureUnits;
        final byte[] textureTargetMasks;
        final int[] uniformBuffers;
        final int[] storageBuffers;
        final int[] images;
        final boolean samplesCube;

        private CapturePlan(
                int[] textureUnits,
                byte[] textureTargetMasks,
                int[] uniformBuffers,
                int[] storageBuffers,
                int[] images,
                boolean samplesCube
        ) {
            this.textureUnits = textureUnits;
            this.textureTargetMasks = textureTargetMasks;
            this.uniformBuffers = uniformBuffers;
            this.storageBuffers = storageBuffers;
            this.images = images;
            this.samplesCube = samplesCube;
        }

        static CapturePlan of(final List<ShaderBinding> metadata) {
            final TreeMap<Integer, Integer> textureMasks = new TreeMap<>();
            final TreeSet<Integer> uniformBuffers = new TreeSet<>();
            final TreeSet<Integer> storageBuffers = new TreeSet<>();
            final TreeSet<Integer> images = new TreeSet<>();
            boolean samplesCube = false;

            for (ShaderBinding binding : metadata) {
                if (binding instanceof ShaderBinding.SampledTexture texture) {
                    int targetBit;
                    if (texture.volume()) targetBit = TARGET_3D;
                    else if (texture.cube() && texture.array()) targetBit = TARGET_CUBE_ARRAY;
                    else if (texture.cube()) targetBit = TARGET_CUBE;
                    else if (texture.array()) targetBit = TARGET_2D_ARRAY;
                    else targetBit = TARGET_2D;
                    textureMasks.merge(texture.glBinding(), targetBit | TARGET_SAMPLER, (a, b) -> a | b);
                    samplesCube |= texture.cube();
                } else if (binding instanceof ShaderBinding.UniformBuffer uniform) {
                    uniformBuffers.add(uniform.glBinding());
                } else if (binding instanceof ShaderBinding.StorageBuffer storage) {
                    if (storage.openGlTexelView() == null) {
                        storageBuffers.add(storage.glBinding());
                    } else {
                        textureMasks.merge(storage.openGlTexelView().unit(), (int) TARGET_BUFFER, (a, b) -> a | b);
                    }
                } else if (binding instanceof ShaderBinding.StorageImage image) {
                    images.add(image.glBinding());
                }
            }

            final int[] texUnits = new int[textureMasks.size()];
            final byte[] texMasks = new byte[textureMasks.size()];
            int ti = 0;
            for (var entry : textureMasks.entrySet()) {
                texUnits[ti] = entry.getKey();
                texMasks[ti] = entry.getValue().byteValue();
                ti++;
            }
            return new CapturePlan(
                    texUnits,
                    texMasks,
                    toIntArray(uniformBuffers),
                    toIntArray(storageBuffers),
                    toIntArray(images),
                    samplesCube
            );
        }

        boolean coversBuffers(CapturePlan required) {
            return textureUnits.length == 0 && images.length == 0
                    && required.textureUnits.length == 0 && required.images.length == 0
                    && contains(uniformBuffers, required.uniformBuffers)
                    && contains(storageBuffers, required.storageBuffers);
        }

        // Both lists are sorted, unique binding numbers. A count alone misses sparse layouts.
        private static boolean contains(int[] available, int[] required) {
            int cursor = 0;
            for (int index : required) {
                while (cursor < available.length && available[cursor] < index) cursor++;
                if (cursor == available.length || available[cursor++] != index) return false;
            }
            return true;
        }

        private static int[] toIntArray(TreeSet<Integer> set) {
            int[] out = new int[set.size()];
            int i = 0;
            for (int v : set) out[i++] = v;
            return out;
        }
    }

    private final int previousProgram;
    private final int previousActiveTexture;
    private final boolean capturedIndirect;
    private final int previousDispatchIndirectBuffer;
    private final int previousUniformBuffer;
    private final int previousStorageBuffer;
    private final TextureUnitState[] textureUnits;
    private final BufferState[] uniformBuffers;
    private final BufferState[] storageBuffers;
    private final ImageState[] images;
    private final boolean enabledCubeSeamless;
    private final List<MipRangeState> mipRanges = new ArrayList<>();
    private final List<Integer> temporaryTextures = new ArrayList<>();

    private GlComputeState(
            final int previousProgram,
            final int previousActiveTexture,
            final boolean capturedIndirect,
            final int previousDispatchIndirectBuffer,
            final int previousUniformBuffer,
            final int previousStorageBuffer,
            final TextureUnitState[] textureUnits,
            final BufferState[] uniformBuffers,
            final BufferState[] storageBuffers,
            final ImageState[] images,
            final boolean enabledCubeSeamless
    ) {
        this.previousProgram = previousProgram;
        this.previousActiveTexture = previousActiveTexture;
        this.capturedIndirect = capturedIndirect;
        this.previousDispatchIndirectBuffer = previousDispatchIndirectBuffer;
        this.previousUniformBuffer = previousUniformBuffer;
        this.previousStorageBuffer = previousStorageBuffer;
        this.textureUnits = textureUnits;
        this.uniformBuffers = uniformBuffers;
        this.storageBuffers = storageBuffers;
        this.images = images;
        this.enabledCubeSeamless = enabledCubeSeamless;
    }

    public static GlComputeState capture(final List<ShaderBinding> metadata) {
        return capture(CapturePlan.of(metadata), true);
    }

    static GlComputeState capture(final CapturePlan plan, final boolean indirect) {
        final int previousProgram = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        final int previousActiveTexture = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        final int previousDispatchIndirectBuffer = indirect ? GL11C.glGetInteger(GL43C.GL_DISPATCH_INDIRECT_BUFFER_BINDING) : 0;
        final int previousUniformBuffer = plan.uniformBuffers.length == 0 ? 0 : GL11C.glGetInteger(GL31C.GL_UNIFORM_BUFFER_BINDING);
        final int previousStorageBuffer = plan.storageBuffers.length == 0 ? 0 : GL11C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);

        final int texCount = plan.textureUnits.length;
        final TextureUnitState[] textureStates = new TextureUnitState[texCount];
        if (texCount > 0) {
            try {
                for (int i = 0; i < texCount; i++) {
                    int unit = plan.textureUnits[i];
                    byte mask = plan.textureTargetMasks[i];
                    GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
                    textureStates[i] = new TextureUnitState(
                            unit,
                            mask,
                            (mask & TARGET_2D) != 0 ? GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D) : 0,
                            (mask & TARGET_2D_ARRAY) != 0 ? GL11C.glGetInteger(GL30C.GL_TEXTURE_BINDING_2D_ARRAY) : 0,
                            (mask & TARGET_3D) != 0 ? GL11C.glGetInteger(GL12C.GL_TEXTURE_BINDING_3D) : 0,
                            (mask & TARGET_CUBE) != 0 ? GL11C.glGetInteger(GL13C.GL_TEXTURE_BINDING_CUBE_MAP) : 0,
                            (mask & TARGET_CUBE_ARRAY) != 0 ? GL11C.glGetInteger(GL40C.GL_TEXTURE_BINDING_CUBE_MAP_ARRAY) : 0,
                            (mask & TARGET_BUFFER) != 0 ? GL11C.glGetInteger(GL31C.GL_TEXTURE_BINDING_BUFFER) : 0,
                            (mask & TARGET_SAMPLER) != 0 ? GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING) : 0
                    );
                }
            } finally {
                GL13C.glActiveTexture(previousActiveTexture);
            }
        }

        final long[] scratch64 = (plan.uniformBuffers.length > 0 || plan.storageBuffers.length > 0) ? new long[1] : null;
        final BufferState[] uniformStates = new BufferState[plan.uniformBuffers.length];
        for (int u = 0; u < plan.uniformBuffers.length; u++) {
            int index = plan.uniformBuffers[u];
            int buf = GL30C.glGetIntegeri(GL31C.GL_UNIFORM_BUFFER_BINDING, index);
            long start = buf == 0 ? 0L : getInteger64i(GL31C.GL_UNIFORM_BUFFER_START, index, scratch64);
            long size = buf == 0 ? 0L : getInteger64i(GL31C.GL_UNIFORM_BUFFER_SIZE, index, scratch64);
            uniformStates[u] = new BufferState(index, buf, start, size);
        }

        final BufferState[] storageStates = new BufferState[plan.storageBuffers.length];
        for (int s = 0; s < plan.storageBuffers.length; s++) {
            int index = plan.storageBuffers[s];
            int buf = GL30C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, index);
            long start = buf == 0 ? 0L : getInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_START, index, scratch64);
            long size = buf == 0 ? 0L : getInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_SIZE, index, scratch64);
            storageStates[s] = new BufferState(index, buf, start, size);
        }

        final ImageState[] imageStates = new ImageState[plan.images.length];
        for (int m = 0; m < plan.images.length; m++) {
            int index = plan.images[m];
            int name = GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_NAME, index);
            if (name == 0) {
                imageStates[m] = new ImageState(index, 0, 0, 0, 0, 0, 0);
            } else {
                imageStates[m] = new ImageState(
                        index,
                        name,
                        GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_LEVEL, index),
                        GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_LAYERED, index),
                        GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_LAYER, index),
                        GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_ACCESS, index),
                        GL30C.glGetIntegeri(GL42C.GL_IMAGE_BINDING_FORMAT, index)
                );
            }
        }

        boolean enableCubeSeamless = plan.samplesCube && !GL11C.glIsEnabled(GL32C.GL_TEXTURE_CUBE_MAP_SEAMLESS);
        var state = new GlComputeState(
                previousProgram,
                previousActiveTexture,
                indirect,
                previousDispatchIndirectBuffer,
                previousUniformBuffer,
                previousStorageBuffer,
                textureStates,
                uniformStates,
                storageStates,
                imageStates,
                enableCubeSeamless
        );
        if (enableCubeSeamless) GL11C.glEnable(GL32C.GL_TEXTURE_CUBE_MAP_SEAMLESS);
        return state;
    }

    void recordMipRange(final int target, final int textureId, final int baseLevel, final int maxLevel) {
        for (MipRangeState existing : this.mipRanges) {
            if (existing.textureId == textureId && existing.target == target) {
                return;
            }
        }
        this.mipRanges.add(new MipRangeState(target, textureId, baseLevel, maxLevel));
    }

    void releaseTextureAfterDispatch(int textureId) {
        temporaryTextures.add(textureId);
    }

    void releaseTemporaryTextures() {
        for (int texture : temporaryTextures) GL11C.glDeleteTextures(texture);
        temporaryTextures.clear();
    }

    public void restore() {
        for (int i = this.mipRanges.size() - 1; i >= 0; i--) {
            MipRangeState mip = this.mipRanges.get(i);
            GL11C.glBindTexture(mip.target, mip.textureId);
            GL11C.glTexParameteri(mip.target, GL12C.GL_TEXTURE_BASE_LEVEL, mip.baseLevel);
            GL11C.glTexParameteri(mip.target, GL12C.GL_TEXTURE_MAX_LEVEL, mip.maxLevel);
        }
        if (enabledCubeSeamless) GL11C.glDisable(GL32C.GL_TEXTURE_CUBE_MAP_SEAMLESS);
        for (TextureUnitState state : this.textureUnits) {
            byte mask = state.mask;
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + state.unit);
            if ((mask & TARGET_2D) != 0) GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, state.texture2d);
            if ((mask & TARGET_2D_ARRAY) != 0) GL11C.glBindTexture(GL30C.GL_TEXTURE_2D_ARRAY, state.texture2dArray);
            if ((mask & TARGET_3D) != 0) GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, state.texture3d);
            if ((mask & TARGET_CUBE) != 0) GL11C.glBindTexture(GL13C.GL_TEXTURE_CUBE_MAP, state.textureCube);
            if ((mask & TARGET_CUBE_ARRAY) != 0) GL11C.glBindTexture(GL40C.GL_TEXTURE_CUBE_MAP_ARRAY, state.textureCubeArray);
            if ((mask & TARGET_BUFFER) != 0) GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, state.textureBuffer);
            if ((mask & TARGET_SAMPLER) != 0) GL33C.glBindSampler(state.unit, state.sampler);
        }
        releaseTemporaryTextures();

        for (BufferState state : this.uniformBuffers) {
            restoreBuffer(GL31C.GL_UNIFORM_BUFFER, state);
        }
        for (BufferState state : this.storageBuffers) {
            restoreBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, state);
        }
        if (this.uniformBuffers.length != 0) GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, this.previousUniformBuffer);
        if (this.storageBuffers.length != 0) GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, this.previousStorageBuffer);
        for (ImageState state : this.images) {
            if (state.name == 0) {
                GL42C.glBindImageTexture(
                        state.unit,
                        0,
                        0,
                        false,
                        0,
                        GL15C.GL_READ_ONLY,
                        GL30C.GL_R8
                );
            } else {
                GL42C.glBindImageTexture(
                        state.unit,
                        state.name,
                        state.level,
                        state.layered != 0,
                        state.layer,
                        state.access,
                        state.format
                );
            }
        }

        if (this.capturedIndirect) {
            GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, this.previousDispatchIndirectBuffer);
        }
        GL20C.glUseProgram(this.previousProgram);
        GL13C.glActiveTexture(this.previousActiveTexture);
    }

    private static void restoreBuffer(final int target, final BufferState state) {
        if (state.buffer == 0) {
            GL30C.glBindBufferBase(target, state.index, 0);
        } else if (state.size > 0L) {
            GL30C.glBindBufferRange(target, state.index, state.buffer, state.offset, state.size);
        } else {
            GL30C.glBindBufferBase(target, state.index, state.buffer);
        }
    }

    private static long getInteger64i(final int name, final int index, final long[] scratch) {
        GL32C.glGetInteger64i_v(name, index, scratch);
        return scratch[0];
    }

    private record TextureUnitState(
            int unit,
            byte mask,
            int texture2d,
            int texture2dArray,
            int texture3d,
            int textureCube,
            int textureCubeArray,
            int textureBuffer,
            int sampler
    ) {
    }

    private record BufferState(int index, int buffer, long offset, long size) {
    }

    private record ImageState(
            int unit,
            int name,
            int level,
            int layered,
            int layer,
            int access,
            int format
    ) {
    }

    private record MipRangeState(int target, int textureId, int baseLevel, int maxLevel) {
    }
}
