package com.kltyton.lumenfx.client.surface.capture;

import java.util.function.Consumer;
import net.minecraft.client.model.geom.ModelPart;

/** Modern Minecraft exposes its polygon vertices in both model pixels and world blocks. */
final class CubeFaces {
    void read(ModelPart.Cube cube, Consumer<float[]> sink) {
        for (var polygon : cube.polygons) {
            var vertices = polygon.vertices();
            if (vertices.length < 3) continue;
            float[] face = new float[vertices.length * 5];
            int i = 0;
            for (var vertex : vertices) {
                face[i++] = vertex.worldX();
                face[i++] = vertex.worldY();
                face[i++] = vertex.worldZ();
                face[i++] = vertex.u();
                face[i++] = vertex.v();
            }
            sink.accept(face);
        }
    }
}
