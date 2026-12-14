package com.kltyton.lumenfx.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
final class EffectMeshBoundsAndCoalesceTest {

    private static MaterialDefinition material(String blend) {
        var effect = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": {
                    "m": { "blend": "%s" }
                  },
                  "emitters": [
                    { "name": "e", "renderer": "ribbon", "material": "m", "rate": 0, "lifetime": 1 }
                  ]
                }
                """.formatted(blend)).getAsJsonObject());
        return effect.materials().get("m");
    }

    private static EffectMesh ribbonMesh(MaterialDefinition mat, long prim, double depth, float cx, float cy, float cz) {
        var key = new EffectMesh.Key(mat, EffectMesh.Kind.RIBBON, 1, 0, prim);
        var mesh = new EffectMesh(key);
        mesh.depth(depth);
        mesh.niagaraRenderer(true);
        float[] inst = new float[EffectMesh.Kind.RIBBON.floatsPerInstance()];
        inst[0] = cx - 0.5f; inst[1] = cy - 0.5f; inst[2] = cz;
        inst[3] = cx + 0.5f; inst[4] = cy - 0.5f; inst[5] = cz;
        inst[6] = cx - 0.5f; inst[7] = cy + 0.5f; inst[8] = cz;
        inst[9] = cx + 0.5f; inst[10] = cy + 0.5f; inst[11] = cz;
        inst[44] = EffectMesh.RIBBON_EXPLICIT_CORNERS;
        mesh.appendInstance(inst, 0, new float[0], 0);
        return mesh;
    }

    @Test
    void meshReusePreservesBackingArrayAndTracksExplicitRibbonBounds() {
        var matA = material("alpha");
        var matB = material("additive");
        var mesh = ribbonMesh(matA, 1L, 10.0, 2.0f, 3.0f, -10.0f);
        assertTrue(mesh.hasBounds());
        assertEquals(1.5f, mesh.minX(), 1e-5f);
        assertEquals(2.5f, mesh.maxX(), 1e-5f);
        assertEquals(2.5f, mesh.minY(), 1e-5f);
        assertEquals(3.5f, mesh.maxY(), 1e-5f);
        float[] backing = mesh.values();

        mesh.reuse(new EffectMesh.Key(matB, EffectMesh.Kind.RIBBON, 1, 0, 2L));
        assertEquals(0, mesh.instanceCount());
        assertSame(backing, mesh.values(), "Reusing pooled EffectMesh must retain its backing float[]");
    }

    @Test
    void nonOverlappingAlphaBatchesCoalesceWhileOverlappingAlphaPreservesExactOrder() {
        var matA = material("alpha");
        var matB = material("alpha");
        // Perspective camera looking down -Z
        Matrix4f vp = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.1f, 200.0f);

        // Two hooves separated horizontally at X = -8 and X = +8 (disjoint on screen), each with matA & matB.
        var leftA = ribbonMesh(matA, 1L, 20.0, -8.0f, 0.0f, -20.0f);
        var leftB = ribbonMesh(matB, 2L, 20.0, -8.0f, 0.0f, -20.0f);
        var rightA = ribbonMesh(matA, 3L, 15.0, 8.0f, 0.0f, -15.0f);
        var rightB = ribbonMesh(matB, 4L, 15.0, 8.0f, 0.0f, -15.0f);

        var disjointResult = EffectGpuRenderer.coalesceForTest(List.of(leftA, leftB, rightA, rightB), vp);
        assertEquals(2, disjointResult.size(), "Non-overlapping hooves must coalesce into 2 draw calls (1 per material)");
        assertEquals(2, disjointResult.get(0).size());
        assertEquals(2, disjointResult.get(1).size());

        // Now place three alpha batches directly overlapping at X = 0, Y = 0: Far(matA) -> Mid(matB) -> Near(matA).
        var farA = ribbonMesh(matA, 10L, 30.0, 0.0f, 0.0f, -30.0f);
        var midB = ribbonMesh(matB, 11L, 20.0, 0.0f, 0.0f, -20.0f);
        var nearA = ribbonMesh(matA, 12L, 10.0, 0.0f, 0.0f, -10.0f);

        var overlapResult = EffectGpuRenderer.coalesceForTest(List.of(farA, midB, nearA), vp);
        assertEquals(3, overlapResult.size(), "Overlapping alpha batches must NEVER reorder across an intervening alpha batch");
        assertSame(farA, overlapResult.get(0).getFirst());
        assertSame(midB, overlapResult.get(1).getFirst());
        assertSame(nearA, overlapResult.get(2).getFirst());
    }

    @Test
    void overlappingAdditiveBatchesStillCoalesceCommutatively() {
        var addA = material("additive");
        var addB = material("additive");
        Matrix4f vp = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.1f, 200.0f);

        var farA = ribbonMesh(addA, 20L, 30.0, 0.0f, 0.0f, -30.0f);
        var midB = ribbonMesh(addB, 21L, 20.0, 0.0f, 0.0f, -20.0f);
        var nearA = ribbonMesh(addA, 22L, 10.0, 0.0f, 0.0f, -10.0f);

        var result = EffectGpuRenderer.coalesceForTest(List.of(farA, midB, nearA), vp);
        assertEquals(2, result.size(), "Overlapping pure additive batches must coalesce commutatively");
    }

    @Test
    void distinctNonUnityEffectInstancesCoalesceDespiteUniqueUnityInstanceIds() {
        var addA = material("additive");
        var addB = material("additive");
        Matrix4f vp = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.1f, 200.0f);

        // Simulate 40 separate EffectInstances (each assigned a unique monotonic unityInstanceId by EffectInstance),
        // alternating between two additive materials at overlapping screen positions.
        var meshes = new ArrayList<EffectMesh>(80);
        for (int i = 0; i < 40; i++) {
            var meshA = ribbonMesh(addA, i * 2L + 1L, 10.0 + i * 0.5, 0.0f, 0.0f, -10.0f - i * 0.5f);
            meshA.niagaraRenderer(false);
            meshA.unityInstanceId(1000L + i);
            meshes.add(meshA);

            var meshB = ribbonMesh(addB, i * 2L + 2L, 10.25 + i * 0.5, 0.0f, 0.0f, -10.25f - i * 0.5f);
            meshB.niagaraRenderer(false);
            meshB.unityInstanceId(2000L + i);
            meshes.add(meshB);
        }

        var result = EffectGpuRenderer.coalesceForTest(meshes, vp);
        assertEquals(2, result.size(),
                "80 interleaved additive meshes across 40 non-Unity EffectInstances must coalesce into 2 draw calls");
        assertEquals(40, result.get(0).size());
        assertEquals(40, result.get(1).size());
    }

    @Test
    void additiveBatchesDoNotBypassInterveningOverlappingAlphaBlocker() {
        var addA = material("additive");
        var alphaMid = material("alpha");
        Matrix4f vp = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.1f, 200.0f);

        var farAdd = ribbonMesh(addA, 30L, 30.0, 0.0f, 0.0f, -30.0f);
        farAdd.unityInstanceId(1L);
        var midAlpha = ribbonMesh(alphaMid, 31L, 20.0, 0.0f, 0.0f, -20.0f);
        midAlpha.unityInstanceId(2L);
        var nearAdd = ribbonMesh(addA, 32L, 10.0, 0.0f, 0.0f, -10.0f);
        nearAdd.unityInstanceId(3L);

        var result = EffectGpuRenderer.coalesceForTest(List.of(farAdd, midAlpha, nearAdd), vp);
        assertEquals(3, result.size(), "Additive batch must NOT cross an overlapping alpha batch in the same pass");
    }
}
