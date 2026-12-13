package com.kltyton.lumenfx.client.compat.iris.surface;

/** Duck interface exposing the last bound {@code Sampler0} OpenGL texture ID on a {@code GlRenderPass} with zero GL readbacks. */
public interface IrisGlRenderPassSamplerAccess {
    int lumenfx$sampler0GlId();
}
