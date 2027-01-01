package com.kltyton.lumenfx.client.surface.capture;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.function.Consumer;

/** Old versions keep face arrays private. Collect the public cube compiler's quads in local blocks. */
abstract class CubeQuads {
    final PoseStack.Pose identity = new PoseStack().last();
    private Consumer<float[]> sink;
    private float[] face;
    private int offset;
    private boolean pending;

    void begin(Consumer<float[]> sink) {
        this.sink = sink;
    }

    void position(float x, float y, float z) {
        if (pending) end();
        if (offset == 0) face = new float[20];
        face[offset] = x;
        face[offset + 1] = y;
        face[offset + 2] = z;
        pending = true;
    }

    void texture(float u, float v) {
        face[offset + 3] = u;
        face[offset + 4] = v;
    }

    void end() {
        if (!pending) return;
        pending = false;
        offset += 5;
        if (offset == 20) {
            sink.accept(face);
            offset = 0;
        }
    }

    void finish() {
        end();
        if (offset != 0) throw new IllegalArgumentException("Incomplete ModelPart cube quad");
    }
}
