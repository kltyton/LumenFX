package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.EntitySurfaceShaderSource;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.irisshaders.iris.pipeline.programs.PartialShader;
import net.irisshaders.iris.pipeline.programs.ShaderCreator;
import org.spongepowered.asm.mixin.Mixin;
import com.mojang.logging.LogUtils;

/** Patches the completed Iris GLSL input at Iris 1.11's link boundary. */
@Mixin(value = ShaderCreator.class, remap = false)
abstract class IrisSurfaceShaderCreatorMixin {
    @WrapMethod(method = "link", remap = false)
    private static PartialShader lumenfx$linkSurfaceShader(String name, String vertex, String geometry,
            String tessControl, String tessEval, String fragment, VertexFormat format, boolean isFallback,
            Operation<PartialShader> original) {
        var surface = EntitySurfaceShaderSource.prepareShaders(name, vertex, fragment,
                geometry != null || tessControl != null || tessEval != null, isFallback);
        PartialShader shader;
        boolean patched = surface != null;
        try {
            shader = original.call(name, patched ? surface.vertex() : vertex, geometry, tessControl, tessEval,
                    patched ? surface.fragment() : fragment, format, isFallback);
        } catch (RuntimeException ex) {
            if (!patched) throw ex;
            LogUtils.getLogger().warn("Entity surface shader failed to link for {}", name, ex);
            shader = original.call(name, vertex, geometry, tessControl, tessEval, fragment, format, isFallback);
            patched = false;
        }
        if (patched) IrisEntitySurfaceProgram.registerProgram(shader.program());
        return shader;
    }
}
