package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.EntitySurfaceShaderSource;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import java.util.EnumMap;
import java.util.Map;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderCreator;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Patches the transformed shader sources before Iris hands them to the GL program factory. */
@Mixin(value = ShaderCreator.class, remap = false)
abstract class IrisSurfaceShaderCreatorMixin {
    @WrapOperation(method = "create", remap = false, at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pipeline/transform/TransformPatcher;patchVanilla(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Lnet/irisshaders/iris/gl/blending/AlphaTest;ZZLnet/irisshaders/iris/gl/state/ShaderAttributeInputs;Lit/unimi/dsi/fastutil/objects/Object2ObjectMap;)Ljava/util/Map;"))
    private static Map<PatchShaderType, String> lumenfx$augmentTransformedEntityShaders(String name,
            String vertex, String geometry, String tessControl, String tessEval, String fragment,
            AlphaTest alphaTest, boolean firstFlag, boolean secondFlag, ShaderAttributeInputs inputs,
            Object2ObjectMap<?, String> textureMap, Operation<Map<PatchShaderType, String>> original) {
        Map<PatchShaderType, String> sources = original.call(name, vertex, geometry, tessControl, tessEval,
                fragment, alphaTest, firstFlag, secondFlag, inputs, textureMap);
        String transformedVertex = sources.get(PatchShaderType.VERTEX);
        String transformedFragment = sources.get(PatchShaderType.FRAGMENT);
        if (transformedVertex == null || transformedFragment == null) return sources;
        boolean intermediateStages = sources.get(PatchShaderType.GEOMETRY) != null
                || sources.get(PatchShaderType.TESS_CONTROL) != null
                || sources.get(PatchShaderType.TESS_EVAL) != null;
        var surface = EntitySurfaceShaderSource.prepareShaders(name, transformedVertex, transformedFragment,
                intermediateStages, false);
        if (surface == null) return sources;

        Map<PatchShaderType, String> patched = new EnumMap<>(PatchShaderType.class);
        patched.putAll(sources);
        patched.put(PatchShaderType.VERTEX, surface.vertex());
        patched.put(PatchShaderType.FRAGMENT, surface.fragment());
        return patched;
    }

    @Inject(method = "create", at = @At("RETURN"), remap = false)
    private static void lumenfx$registerSurfaceProgram(CallbackInfoReturnable<ExtendedShader> callback) {
        ExtendedShader shader = callback.getReturnValue();
        if (shader != null) IrisEntitySurfaceProgram.registerProgram(shader.getId());
    }
}
