package com.kltyton.lumenfx.client.surface.capture;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.function.Consumer;
import net.minecraft.client.model.geom.ModelPart;

final class CubeFaces extends CubeQuads implements VertexConsumer {
    void read(ModelPart.Cube cube, Consumer<float[]> sink) {
        begin(sink);
        cube.compile(identity, this, 0, 0, 1, 1, 1, 1);
        finish();
    }

    @Override public VertexConsumer vertex(double x, double y, double z) {
        position((float) x, (float) y, (float) z);
        return this;
    }
    @Override public VertexConsumer uv(float u, float v) { texture(u, v); return this; }
    @Override public void endVertex() { end(); }
    @Override public VertexConsumer color(int r, int g, int b, int a) { return this; }
    @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
    @Override public VertexConsumer uv2(int u, int v) { return this; }
    @Override public VertexConsumer normal(float x, float y, float z) { return this; }
    @Override public void defaultColor(int r, int g, int b, int a) { }
    @Override public void unsetDefaultColor() { }
}
