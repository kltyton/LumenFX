package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.util.List;

/** Offline-only access to the same kernels as GpuSkinning. */
public final class SkinProbePrograms {
    public static List<ShaderProgram> get() {
        var p = SkinKernels.compile();
        var morph = MorphKernels.compile();
        return List.of(p.palette(), p.deform(), p.attach(), p.positions(), p.swept(),
                morph.blend(), morph.normals());
    }

    private SkinProbePrograms() {}
}
