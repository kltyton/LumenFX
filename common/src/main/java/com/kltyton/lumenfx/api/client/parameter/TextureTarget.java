package com.kltyton.lumenfx.api.client.parameter;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;

/** Borrowed producer access to the resolved color image of a prepared render-target asset. */
public interface TextureTarget extends TextureParameter {
    LumenGpuTextureView colorAttachment();
    void clear();
    void resize(int width, int height);
}
