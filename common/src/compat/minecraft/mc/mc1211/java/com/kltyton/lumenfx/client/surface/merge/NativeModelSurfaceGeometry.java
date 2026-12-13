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

/** Extracts static cube geometry through Minecraft's public cube compiler on 1.21.1. */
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
            cube.compile(pose.last(), consumer, 0, 0, -1);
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

        private boolean hasVertex;

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            finishVertex();
            this.x = x;
            this.y = y;
            this.z = z;
            hasVertex = true;
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.v = v;
            return this;
        }
        @Override public VertexConsumer setColor(int red, int green, int blue, int alpha) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }

        private void finishVertex() {
            if (!hasVertex) return;
            positions[count * 3] = x;
            positions[count * 3 + 1] = y;
            positions[count * 3 + 2] = z;
            uvs[count * 2] = u;
            uvs[count * 2 + 1] = v;
            hasVertex = false;
            if (++count == 4) {
                sink.addQuad(positions, uvs, component);
                count = 0;
            }
        }

        void finish() { finishVertex(); }
    }
}
