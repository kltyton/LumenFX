package com.kltyton.lumenfx.client.render.texture.virtual;

import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionLogLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import java.util.List;

/** Shared graphics storage buffer layout constants (Vulkan SPIR-V reflection override lives in 26.2). */
public final class VirtualTextureFeedbackLayout {
    public static final String NAME = "LfxVirtualTextureFeedback";
    public static final int GL_SLOT = 0;
    public static final List<String> GRAPHICS_STORAGE_BUFFERS = List.of(NAME, TranslucentMotionLogLayout.NAME);

    private VirtualTextureFeedbackLayout() { }

    public static void add(LumenBindGroupLayout.Builder layout) {
        layout.withUniform(NAME, LumenUniformType.UNIFORM_BUFFER);
    }

    public static boolean isGraphicsStorageBuffer(String name) {
        return NAME.equals(name) || TranslucentMotionLogLayout.NAME.equals(name);
    }
}
