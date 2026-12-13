package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.IrisGlRenderPassSamplerAccess;
import com.mojang.renderpearl.backend.opengl.GlRenderPass;
import com.mojang.renderpearl.backend.opengl.GlRenderPipeline;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import net.irisshaders.iris.mixinterface.GlRenderPipelineAccess;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Reads the same indexed texture view as RenderPearl's draw. The sampler index belongs to the current pipeline. */
@Mixin(GlRenderPass.class)
abstract class IrisGlRenderPassSamplerMixin implements IrisGlRenderPassSamplerAccess {
    @Shadow protected GlRenderPipeline pipeline;
    @Shadow @Final protected ReferenceList<Object> uniforms;
    @Unique private @Nullable GlRenderPipeline lumenfx$lastPipeline;
    @Unique private int lumenfx$albedoIndex = -1;

    @Override
    public int lumenfx$sampler0GlId() {
        if (pipeline != lumenfx$lastPipeline) {
            lumenfx$lastPipeline = pipeline;
            lumenfx$albedoIndex = -1;
            var info = pipeline == null ? null : ((GlRenderPipelineAccess) (Object) pipeline).getCreateInfo();
            if (info != null) {
                var layout = info.uniforms();
                for (int i = 0; i < layout.size(); i++) {
                    if ("Sampler0".equals(layout.get(i).name())) {
                        lumenfx$albedoIndex = i;
                        break;
                    }
                }
            }
        }
        int index = lumenfx$albedoIndex;
        if (index < 0 || index >= uniforms.size() || !(uniforms.get(index) instanceof TextureViewAndSampler binding)) return 0;
        return binding.view().texture() instanceof GlTexture texture ? texture.glId() : 0;
    }
}
