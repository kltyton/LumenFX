package com.kltyton.lumenfx.client.render.material.overlay;

import com.kltyton.lumenfx.LumenFx;
import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.BlendFactor;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.util.function.Consumer;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

/**
 * Registers the 4 generic {@link RenderPipeline} variants used by {@link MaterialSlotOverlayRegistry}
 * to shade any Minecraft entity/item mesh (vanilla, GeckoLib, KBR Lite, or custom geometry) with
 * runtime {@code MaterialSlotParameters} overlays across both OpenGL and Vulkan backends.
 */
public final class MaterialSlotOverlayPipelines {
    public static final String UNIFORM_BLOCK_NAME = "LumenMaterialOverlay";

    private static final Identifier SHADER_ID = LumenFx.id("core/material_slot_fresnel_overlay");

    private static final BlendFunction ADDITIVE_RGB_PRESERVE_ALPHA = new BlendFunction(
            BlendFactor.ONE, BlendFactor.ONE, BlendFactor.ZERO, BlendFactor.ONE);

    private static final DepthStencilState REVERSE_Z_OVERLAY_DEPTH =
            new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false);

    private static final BindGroupLayout OVERLAY_UNIFORM_LAYOUT = BindGroupLayout.builder()
            .withUniform(UNIFORM_BLOCK_NAME, UniformType.UNIFORM_BUFFER)
            .build();

    private static final BindGroupLayout OVERLAY_SAMPLERS_LAYOUT = BindGroupLayout.builder()
            .withSampler("Sampler0")
            .withSampler("Sampler1")
            .withSampler("Sampler2")
            .withSampler("Sampler3")
            .build();

    public static final RenderPipeline ADDITIVE_DOUBLE_SIDED =
            build("pipeline/material_slot_overlay_additive_noside", ADDITIVE_RGB_PRESERVE_ALPHA, false);
    public static final RenderPipeline ADDITIVE_CULL =
            build("pipeline/material_slot_overlay_additive_cull", ADDITIVE_RGB_PRESERVE_ALPHA, true);
    public static final RenderPipeline TRANSLUCENT_DOUBLE_SIDED =
            build("pipeline/material_slot_overlay_translucent_noside", BlendFunction.TRANSLUCENT, false);
    public static final RenderPipeline TRANSLUCENT_CULL =
            build("pipeline/material_slot_overlay_translucent_cull", BlendFunction.TRANSLUCENT, true);

    private MaterialSlotOverlayPipelines() { }

    public static RenderPipeline select(boolean additive, boolean doubleSided) {
        if (additive) {
            return doubleSided ? ADDITIVE_DOUBLE_SIDED : ADDITIVE_CULL;
        }
        return doubleSided ? TRANSLUCENT_DOUBLE_SIDED : TRANSLUCENT_CULL;
    }

    public static void register(Consumer<RenderPipeline> registrar) {
        registrar.accept(ADDITIVE_DOUBLE_SIDED);
        registrar.accept(ADDITIVE_CULL);
        registrar.accept(TRANSLUCENT_DOUBLE_SIDED);
        registrar.accept(TRANSLUCENT_CULL);
    }

    private static RenderPipeline build(String locationPath, BlendFunction blend, boolean cull) {
        return RenderPipeline.builder()
                .withLocation(LumenFx.id(locationPath))
                .withVertexShader(SHADER_ID)
                .withFragmentShader(SHADER_ID)
                .withBindGroupLayout(BindGroupLayouts.MATRICES_PROJECTION)
                .withBindGroupLayout(OVERLAY_UNIFORM_LAYOUT)
                .withBindGroupLayout(OVERLAY_SAMPLERS_LAYOUT)
                .withVertexBinding(0, DefaultVertexFormat.ENTITY)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(new ColorTargetState(blend))
                .withDepthStencilState(REVERSE_Z_OVERLAY_DEPTH)
                .withCull(cull)
                .build();
    }
}
