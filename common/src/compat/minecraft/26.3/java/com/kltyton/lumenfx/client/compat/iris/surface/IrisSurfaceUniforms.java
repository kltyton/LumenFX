package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.compat.iris.mixin.IrisGlProgramAccessor;
import com.mojang.renderpearl.backend.opengl.GlProgram;
import com.mojang.renderpearl.backend.opengl.Uniform;

final class IrisSurfaceUniforms {
    private IrisSurfaceUniforms() {}

    static Iterable<Uniform> of(GlProgram program) {
        return ((IrisGlProgramAccessor) (Object) program).lumenfx$uniforms();
    }
}
