package com.kltyton.lumenfx.api.client.geometry.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

final class ModelPartCaptureTest {
    private static ModelPart.Cube plate() {
        return new ModelPart.Cube(4, 8, 0, 0, 0, 8, 16, 4, 0, 0, 0, false, 64, 64,
                Set.of(Direction.SOUTH));
    }

    private static float[] copy(ParticleSurface surface) {
        float[] data = new float[surface.storageFloats()];
        surface.copyTo(data, 0);
        return data;
    }

    @Test
    void livePoseWithFilteredAncestorsAndStableUvs() {
        ModelPart glove = new ModelPart(List.of(plate()), Map.of());
        ModelPart arm = new ModelPart(List.of(plate()), Map.of("glove", glove));
        ModelPart root = new ModelPart(List.of(), Map.of("arm", arm));
        root.y = 2;
        arm.x = 4;
        glove.visible = false;
        glove.xScale = 0;
        var capture = ModelPartCapture.bind(root, "/arm/glove"::equals);
        assertEquals(Set.of("/arm/glove"), capture.paths());
        assertTrue(capture.capture().isEmpty());
        glove.visible = true;
        assertTrue(capture.capture().isEmpty());
        glove.xScale = 1;
        ParticleSurface first = capture.capture().orElseThrow();
        assertEquals(2, first.triangleCount());
        float[] data = copy(first);
        assertArrayEquals(new float[]{-.75f, -.25f, .375f, 1.375f, .25f, .25f},
                bounds(data), 1e-6f);
        arm.skipDraw = true;
        arm.zRot = (float) (Math.PI / 2);
        arm.y = 8;
        float[] rotated = copy(capture.capture().orElseThrow());
        assertArrayEquals(new float[]{-.25f, .75f, .375f, .875f, .25f, .25f},
                bounds(rotated), 1e-5f);
        for (int t = 4; t < data.length; t += 28) {
            for (int k = 0; k < 3; k++) {
                int u = t + 7 + 8 * k;
                int v = t + 1 + k;
                assertTrue(data[u] == 20 / 64f || data[u] == 28 / 64f);
                assertTrue(data[v] == 12 / 64f || data[v] == 28 / 64f);
                assertEquals(data[u], rotated[u]);
                assertEquals(data[v], rotated[v]);
            }
        }
        assertArrayEquals(data, copy(first));
        assertEquals(8, arm.y);
        assertTrue(arm.skipDraw);
        arm.visible = false;
        assertTrue(capture.capture().isEmpty());
    }

    @Test
    void rootAndChildRespectSeparateVisibilityAndMaterialInputs() {
        ModelPart child = new ModelPart(List.of(plate()), Map.of());
        ModelPart root = new ModelPart(List.of(plate(), plate()), Map.of("arm", child));
        var all = ModelPartCapture.bind(root);
        assertEquals(Set.of("", "/arm"), all.paths());
        assertEquals(6, all.capture().orElseThrow().triangleCount());
        root.skipDraw = true;
        var matrix = new Matrix4f().translation(1, 2, 3);
        var builder = ParticleSurface.builder().texture(1, 1, new int[]{0xffcc8844});
        assertEquals(2, all.appendTo(builder, matrix, 0x80402010));
        assertEquals(2, all.appendTo(builder, matrix, -1));
        float[] data = copy(builder.build());
        assertEquals(4, data[0]);
        assertEquals(1, data[1]);
        assertEquals(1, data[2]);
        assertEquals(3.25f, data[10]);
        assertEquals(64 / 255f, data[12]);
        assertEquals(32 / 255f, data[13]);
        assertEquals(16 / 255f, data[14]);
        assertEquals(128 / 255f, data[15]);
        assertEquals(1, data[68]);
        assertEquals(new Matrix4f().translation(1, 2, 3), matrix);
        assertTrue(all.capture(matrix, 0).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> all.capture(matrix.perspective(1, 1, .1f, 100), -1));
        child.skipDraw = true;
        assertTrue(all.capture().isEmpty());
    }

    @Test
    void bindingBudgetsOnlyChargeSelectedGeometry() {
        ModelPart oversized = new ModelPart(Collections.nCopies(16_385, plate()), Map.of());
        ModelPart small = new ModelPart(List.of(plate()), Map.of());
        ModelPart root = new ModelPart(List.of(), Map.of("huge", oversized, "arm", small));
        assertThrows(IllegalArgumentException.class, () -> ModelPartCapture.bind(root));
        assertEquals(2, ModelPartCapture.bind(root, "/arm"::equals).capture().orElseThrow().triangleCount());
        Map<String, ModelPart> children = new HashMap<>();
        for (int i = 0; i < 4_096; i++) children.put("p" + i, small);
        ModelPart wide = new ModelPart(List.of(), children);
        assertThrows(IllegalArgumentException.class, () -> ModelPartCapture.bind(wide));
    }

    @Test
    void fullCubeAndEmptySelection() {
        var box = new ModelPart.Cube(0, 0, -4, -8, -4, 8, 8, 8, 0, 0, 0, true, 64, 64,
                Set.of(Direction.values()));
        ModelPart part = new ModelPart(List.of(box), Map.of());
        var capture = ModelPartCapture.bind(part);
        assertEquals(12, capture.capture().orElseThrow().triangleCount());
        assertTrue(ModelPartCapture.bind(part, p -> false).capture().isEmpty());
        part.visible = false;
        assertTrue(capture.capture().isEmpty());
    }

    private static float[] bounds(float[] data) {
        float[] result = {10, -10, 10, -10, 10, -10};
        for (int t = 4; t < data.length; t += 28) {
            for (int k = 0; k < 3; k++) {
                for (int a = 0; a < 3; a++) {
                    float x = data[t + 4 + k * 8 + a];
                    result[a * 2] = Math.min(result[a * 2], x);
                    result[a * 2 + 1] = Math.max(result[a * 2 + 1], x);
                }
            }
        }
        return result;
    }
}
