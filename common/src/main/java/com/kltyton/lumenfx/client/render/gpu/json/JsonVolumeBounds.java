package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.EffectHandle;
import java.nio.ByteBuffer;
import net.minecraft.world.phys.Vec3;

/** The ray grid is virtual. Only eight corners per source are transformed on the host. */
final class JsonVolumeBounds {
    static final int BYTES = 320;
    private final double[] point = new double[3];
    private double x0, y0, z0, x1, y1, z1;
    private final float[] layouts = new float[16];
    float x, y, z, spacing;
    int width, height, depth;

    static boolean needsTransform(boolean multiple, boolean oriented, EffectHandle.Pose pose) {
        return multiple || oriented && (pose.x() != 0 || pose.y() != 0 || pose.z() != 0
                || pose.scaleX() != 1 || pose.scaleY() != 1 || pose.scaleZ() != 1);
    }

    void reset() {
        x0 = y0 = z0 = spacing = Float.POSITIVE_INFINITY;
        x1 = y1 = z1 = Double.NEGATIVE_INFINITY;
    }

    void include(int index, EffectHandle.Pose pose, int side, int layers, float cell, boolean oriented) {
        int j = 4 * index;
        layouts[j] = side;
        layouts[j + 1] = layers;
        layouts[j + 2] = cell;
        layouts[j + 3] = oriented ? 1 : 0;
        float scale = oriented ? Math.min(Math.abs(pose.scaleX()),
                Math.min(Math.abs(pose.scaleY()), Math.abs(pose.scaleZ()))) : 1;
        spacing = Math.min(spacing, cell * Math.max(1e-4f, scale));
        for (int k = 0; k < 8; k++) {
            point[0] = ((k & 1) == 0 ? -.5 : .5) * side * cell;
            point[1] = ((k & 2) == 0 ? -.5 : layers - .5) * cell;
            point[2] = ((k & 4) == 0 ? -.5 : .5) * side * cell;
            if (oriented) pose.transformPosition(point, 0);
            else {
                point[0] += pose.position().x;
                point[1] += pose.position().y;
                point[2] += pose.position().z;
            }
            x0 = Math.min(x0, point[0]); x1 = Math.max(x1, point[0]);
            y0 = Math.min(y0, point[1]); y1 = Math.max(y1, point[1]);
            z0 = Math.min(z0, point[2]); z1 = Math.max(z1, point[2]);
        }
    }

    void finish(Vec3 camera) {
        x = (float) ((x0 + x1) * .5 - camera.x);
        y = (float) ((y0 + y1) * .5 - camera.y);
        z = (float) ((z0 + z1) * .5 - camera.z);
        // Limit the virtual coordinate range for extremely disparate scales.
        spacing = (float) Math.max(spacing, Math.max(x1-x0, Math.max(y1-y0, z1-z0)) / 4096);
        width = extent(x1 - x0);
        height = extent(y1 - y0);
        depth = extent(z1 - z0);
    }

    private int extent(double size) { return Math.max(1, (int) Math.ceil(size / spacing - 1e-6)); }

    void write(ByteBuffer out, int count) {
        out.position(224);
        out.putFloat(x).putFloat(y).putFloat(z).putFloat(0);
        out.putInt(width).putInt(height).putInt(depth).putInt(0);
        for (int i = 0; i < 16; i++) out.putFloat(i < count * 4 ? layouts[i] : 0);
    }
}
