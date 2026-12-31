package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.EntitySurfaceShaderSource;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisSingleUvMaterial;
import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.EnumMap;
import java.util.Map;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.samplers.ProgramSamplers;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Integrates LumenFX per-fragment dynamic entity PBR into Iris 1.12+ {@link ExtendedShader}
 * via a std140 UBO block and draw samplers that lower identically to Vulkan and OpenGL.
 */
@Mixin(value = ExtendedShader.class, remap = false)
abstract class IrisExtendedShaderMixin {
    @Shadow @Final private String name;
    @Shadow @Final private ProgramDirectives directives;
    @Shadow private boolean closed;

    @Unique private boolean lumenfx$entitySurfacePatched;
    @Unique private @Nullable DynamicSurfaceRenderBinding lumenfx$activeSurfaceBinding;

    @WrapOperation(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/irisshaders/iris/pipeline/transform/WorldShaderTransformer;patchMatrices(Ljava/util/Map;Z)Ljava/util/Map;"
            )
    )
    private Map<PatchShaderType, String> lumenfx$patchEntitySurfaceSources(
            Map<PatchShaderType, String> sources,
            boolean isIntensity,
            Operation<Map<PatchShaderType, String>> original
    ) {
        Map<PatchShaderType, String> patched = original.call(sources, isIntensity);
        if (this.directives == null || patched == null) {
            return patched;
        }
        String fragment = patched.get(PatchShaderType.FRAGMENT);
        String vertex = patched.get(PatchShaderType.VERTEX);
        if (fragment == null) {
            return patched;
        }
        boolean hasIntermediateStages = patched.containsKey(PatchShaderType.GEOMETRY)
                || patched.containsKey(PatchShaderType.TESS_CONTROL)
                || patched.containsKey(PatchShaderType.TESS_EVAL);
        EntitySurfaceShaderSource.SurfaceShaders surface = EntitySurfaceShaderSource.prepareUboShaders(
                this.name,
                vertex != null ? vertex : "",
                fragment,
                hasIntermediateStages,
                false
        );
        if (surface == null) {
            return patched;
        }
        Map<PatchShaderType, String> updated = new EnumMap<>(PatchShaderType.class);
        updated.putAll(patched);
        if (vertex != null) {
            updated.put(PatchShaderType.VERTEX, surface.vertex());
        }
        updated.put(PatchShaderType.FRAGMENT, IrisSingleUvMaterial.apply(surface.fragment()));
        this.lumenfx$entitySurfacePatched = true;
        IrisEntitySurfaceProgram.onProgramPatched();
        return updated;
    }

    @WrapOperation(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/irisshaders/iris/samplers/ProgramSamplers;finish()V"
            )
    )
    private void lumenfx$registerEntitySurfaceSamplers(ProgramSamplers samplers, Operation<Void> original,
                                                      @Local(argsOnly = true) IrisRenderingPipeline parent) {
        if (this.lumenfx$entitySurfacePatched) {
            IrisEntitySurfaceProgram.registerDrawSamplers(samplers, () -> this.lumenfx$activeSurfaceBinding,
                    parent.getWhitePixel()::getTextureView);
        }
        original.call(samplers);
    }

    @ModifyVariable(method = "apply", at = @At("HEAD"), argsOnly = true)
    private Map<String, Object> lumenfx$bindEntitySurfaceResources(Map<String, Object> drawResources) {
        if (!this.lumenfx$entitySurfacePatched) {
            return drawResources;
        }
        return IrisEntitySurfaceProgram.prepareDraw(drawResources, binding -> this.lumenfx$activeSurfaceBinding = binding);
    }

    @Inject(method = "apply", at = @At("RETURN"))
    private void lumenfx$clearEntitySurfaceBinding(CallbackInfo ci) {
        this.lumenfx$activeSurfaceBinding = null;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void lumenfx$onClose(CallbackInfo ci) {
        if (this.lumenfx$entitySurfacePatched && !this.closed) {
            IrisEntitySurfaceProgram.onProgramClosed();
        }
    }
}
