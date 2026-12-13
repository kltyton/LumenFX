package com.kltyton.lumenfx.client.surface.merge;

import com.kltyton.lumenfx.client.surface.adapter.mixin.ModelPartSurfaceAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.ModelPart.Cube;

/** Extracts static cube geometry through Minecraft's public cube compiler on 1.20.1. */
final class NativeModelSurfaceGeometry {
    private static final int MAX_PARTS = 4_096;
    private NativeModelSurfaceGeometry() { }

    static void capture(ModelPart root, NativeModelSurfaceNormals.MeshBuilder sink) {
        capture(root, new PoseStack(), sink, new int[] {1}, 0,
                Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static void capture(ModelPart part, PoseStack pose, NativeModelSurfaceNormals.MeshBuilder sink,
            int[] nextComponent, int component, Set<ModelPart> visited) {
        if (sink.overflow() || !visited.add(part) || visited.size() > MAX_PARTS) return;
        ModelPart staticPose = new ModelPart(List.of(), Map.of());
        staticPose.loadPose(part.getInitialPose());
        pose.pushPose();
        staticPose.translateAndRotate(pose);
        ModelPartSurfaceAccess access = (ModelPartSurfaceAccess)(Object)part;
        for (Cube cube : access.lumenfx$getCubes()) {
            CaptureConsumer consumer = new CaptureConsumer(sink, component);
            cube.compile(pose.last(), consumer, 0, 0, 1.0F, 1.0F, 1.0F, 1.0F);
            consumer.finish();
            if (sink.overflow()) break;
        }
        for (ModelPart child : access.lumenfx$getChildren().values()) {
            capture(child, pose, sink, nextComponent, nextComponent[0]++, visited);
            if (sink.overflow()) break;
        }
        pose.popPose();
    }

    private static final class CaptureConsumer implements VertexConsumer {
        private final NativeModelSurfaceNormals.MeshBuilder sink;
        private final int component;
        private final float[] positions = new float[12];
        private final float[] uvs = new float[8];
        private int count;
        private float x, y, z, u, v;

        CaptureConsumer(NativeModelSurfaceNormals.MeshBuilder sink, int component) {
            this.sink = sink;
            this.component = component;
        }

        @Override public VertexConsumer vertex(double x, double y, double z) {
            this.x = (float)x; this.y = (float)y; this.z = (float)z; return this;
        }
        @Override public VertexConsumer color(int red, int green, int blue, int alpha) { return this; }
        @Override public VertexConsumer uv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
        @Override public void endVertex() {
            if (count >= 4) { count = 0; }
            positions[count * 3] = x;
            positions[count * 3 + 1] = y;
            positions[count * 3 + 2] = z;
            uvs[count * 2] = u; uvs[count * 2 + 1] = v;
            if (++count == 4) {
                sink.addQuad(positions, uvs, component);
                count = 0;
            }
        }
        @Override public void defaultColor(int red, int green, int blue, int alpha) { }
        @Override public void unsetDefaultColor() { }
        void finish() { count = 0; }
    }
}
