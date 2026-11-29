package com.kltyton.lumenfx.client.render.light.shadow.geometry;

import com.kltyton.lumenfx.api.client.render.VfxRenderViews;
import com.kltyton.lumenfx.client.render.light.shadow.ShadowRasterViews;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowCaster;
import com.kltyton.lumenfx.client.render.texture.ShadowDepthTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.jspecify.annotations.Nullable;

/** Native entity and block-entity feature submissions append real opaque casters to loaded depth faces on MC 26.3. */
public final class DynamicPointShadowRenderer implements AutoCloseable {
    private final WorldShadowPipelines pipelines = new WorldShadowPipelines();
    private @Nullable StagedVertexBuffer staged;
    private @Nullable FeatureRenderDispatcher features;

    public void draw(DynamicShadowScene.Frame scene, ShadowDepthTarget target, ShadowRasterViews matrices, Set<com.kltyton.lumenfx.gpu.texture.LumenGpuTexture> worldDepths) {
        try (var view = VfxRenderViews.shadow()) { drawShadow(scene, target, matrices, worldDepths, 0, target.viewCount()); }
    }

    public void drawView(DynamicShadowScene.Frame scene, ShadowDepthTarget target, ShadowRasterViews matrices,
                         Set<com.kltyton.lumenfx.gpu.texture.LumenGpuTexture> worldDepths, int view) {
        try (var scope = VfxRenderViews.shadow()) { drawShadow(scene, target, matrices, worldDepths, view, view + 1); }
    }

    private void drawShadow(DynamicShadowScene.Frame scene, ShadowDepthTarget target, ShadowRasterViews matrices,
                            Set<com.kltyton.lumenfx.gpu.texture.LumenGpuTexture> worldDepths, int first, int end) {
        RenderSystem.assertOnRenderThread();
        if (scene.entities().isEmpty() && scene.blockEntities().isEmpty()) return;
        var minecraft = Minecraft.getInstance();
        initialize(minecraft);
        var dispatcher = Objects.requireNonNull(features);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var halEncoder = new com.kltyton.lumenfx.gpu.blaze3d.Blaze3dCommandEncoder(encoder);
        var spotCaster = SpotShadowCaster.uniform(halEncoder, matrices);
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        int stride = Math.multiplyExact(com.kltyton.lumenfx.compat.LumenMath.ceilDiv(64, alignment), alignment);
        GpuBufferSlice projections;
        try (var mapped = encoder.transientMemory().allocateGpuMapped((long) stride * (end - first), alignment, GpuBuffer.USAGE_UNIFORM)) {
            var bytes = mapped.data().order(ByteOrder.nativeOrder());
            for (int face = first; face < end; face++) matrices.hostProjection(face).get((face - first) * stride, bytes);
            projections = mapped.slice();
        }
        var originalProjection = Objects.requireNonNull(RenderSystem.getProjectionMatrixBuffer(), "Shadow features require a captured world projection");
        var originalType = RenderSystem.getProjectionType();
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        try {
            for (int face = first; face < end; face++) {
                CameraRenderState camera = com.kltyton.lumenfx.host.LumenCameraBridge.toNative(matrices.camera(face, scene.origin()));
                modelView.set(camera.viewRotationMatrix);
                var projection = projections.slice((long) (face - first) * stride, 64);
                RenderSystem.setProjectionMatrix(projection, com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(matrices.projectionType()));
                var submits = new SubmitNodeStorage();
                submit(minecraft, scene, camera, submits);
                try (var frame = dispatcher.prepareFrame(submits)) {
                    int index = face;
                    WorldShadowPassScope.draw(target, index, com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.fromNative(projection), spotCaster,
                            DirectionalShadowCaster.uniform(halEncoder, matrices, index), worldDepths, pipelines, () -> {
                                try (var pass = encoder.createRenderPass(com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(
                                        target.descriptor(index, () -> "LumenFX point shadow features")).toRenderPearl())) {
                                    frame.executeSolid(pass);
                                }
                            });
                }
            }
        } finally {
            modelView.popMatrix();
            RenderSystem.setProjectionMatrix(originalProjection, originalType);
        }
    }

    private void initialize(Minecraft minecraft) {
        if (features != null) return;
        var nextStaged = new StagedVertexBuffer(() -> "LumenFX point-shadow features", 4194304);
        try {
            var next = new FeatureRenderDispatcher(minecraft.gameRenderer.renderBuffers(), minecraft.getModelManager(),
                    minecraft.getAtlasManager(), minecraft.font, minecraft.gameRenderer.gameRenderState());
            next.stagedVertexBuffer = nextStaged;
            staged = nextStaged; features = next;
        } catch (RuntimeException | Error failure) { nextStaged.close(); throw failure; }
    }

    private static void submit(Minecraft minecraft, DynamicShadowScene.Frame scene, CameraRenderState camera, SubmitNodeStorage output) {
        var pose = new PoseStack(); var origin = scene.origin();
        for (var entity : scene.entities())
            minecraft.getEntityRenderDispatcher().submit(entity, camera, entity.x - origin.x, entity.y - origin.y, entity.z - origin.z, pose, output);
        for (var block : scene.blockEntities()) {
            var position = block.blockPos;
            pose.pushPose();
            try {
                pose.translate(position.getX() - origin.x, position.getY() - origin.y, position.getZ() - origin.z);
                minecraft.getBlockEntityRenderDispatcher().submit(block, pose, output, camera);
            } finally { pose.popPose(); }
        }
    }

    public void endFrame() { RenderSystem.assertOnRenderThread(); if (staged != null) staged.endFrame(); }

    @Override public void close() {
        RenderSystem.assertOnRenderThread(); pipelines.clear();
        if (features != null) { features.close(); features = null; }
        if (staged != null) { staged.close(); staged = null; }
    }
}
