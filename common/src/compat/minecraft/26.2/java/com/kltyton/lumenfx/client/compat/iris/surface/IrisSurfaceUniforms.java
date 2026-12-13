package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.compat.iris.mixin.IrisGlProgramAccessor;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.Uniform;

final class IrisSurfaceUniforms {
    private IrisSurfaceUniforms() {}

    static Iterable<Uniform> of(GlProgram program) {
        return ((IrisGlProgramAccessor) (Object) program).lumenfx$uniformsByName().values();
    }
}
