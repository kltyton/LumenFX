package com.kltyton.lumenfx.client.surface.capture;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.function.Consumer;
import net.minecraft.client.model.geom.ModelPart;

final class CubeFaces extends CubeQuads implements VertexConsumer {
    void read(ModelPart.Cube cube, Consumer<float[]> sink) {
        begin(sink);
        cube.compile(identity, this, 0, 0, -1);
        finish();
    }

    @Override public VertexConsumer addVertex(float x, float y, float z) { position(x, y, z); return this; }
    @Override public VertexConsumer setUv(float u, float v) { texture(u, v); return this; }
    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
    @Override public VertexConsumer setUv1(int u, int v) { return this; }
    @Override public VertexConsumer setUv2(int u, int v) { return this; }
    @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
}
