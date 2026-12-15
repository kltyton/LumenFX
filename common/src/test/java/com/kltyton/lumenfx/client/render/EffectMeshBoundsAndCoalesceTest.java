package com.kltyton.lumenfx.client.render;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import net.minecraft.resources.Identifier;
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

    @Test
    void prewarmMaterialCollectionIncludesOverridesMeshEntriesAndVertexMaterialsWithoutDuplicates() {
        var effect = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": {
                    "base_mat": { "blend": "alpha" },
                    "override_vertex_mat": { "blend": "additive", "vertex_material": "lumenfx:core/test_vertex_mod" },
                    "entry_mat": { "blend": "alpha" },
                    "entry_default_mat": { "blend": "alpha" },
                    "array_entry_mat": { "blend": "additive" },
                    "dynamic_mat": { "blend": "alpha" },
                    "remapped_mat": { "blend": "additive" },
                    "decal_mat": { "blend": "alpha", "decal": { "outputs": 1, "blend": "translucent" } },
                    "light_fn_mat": { "blend": "opaque", "light_function": true }
                  },
                  "emitters": [
                    {
                      "name": "mesh_emitter",
                      "renderer": "mesh",
                      "integrator": "niagara",
                      "material": "base_mat",
                      "rate": 0,
                      "lifetime": 1,
                      "mesh": {
                        "override_materials": [
                          { "material": "override_vertex_mat" },
                          { "material": "base_mat" },
                          { "material": "decal_mat" },
                          { "material": "light_fn_mat" }
                        ],
                        "entries": [
                          {
                            "materials": [
                              { "material": "entry_mat", "default_material": "entry_default_mat" },
                              { "material": "override_vertex_mat" }
                            ]
                          }
                        ],
                        "mesh_array": {
                          "slot": {
                            "name": "User.MeshArray",
                            "source_type": "/Script/Niagara.NiagaraStaticMeshArray",
                            "underlying": 1,
                            "flags": 0,
                            "storage": "object"
                          },
                          "values": {
                            "default": [
                              {
                                "materials": [
                                  { "material": "array_entry_mat" },
                                  { "material": "entry_mat" }
                                ]
                              }
                            ]
                          }
                        },
                        "dynamic_materials": {
                          "/Game/Dyn/M_Dyn": "dynamic_mat"
                        },
                        "material_remap": {
                          "/Game/Src/M_Base": "remapped_mat"
                        }
                      }
                    }
                  ]
                }
                """).getAsJsonObject());

        var meshEmitter = effect.emitters().get(0);
        Set<MaterialDefinition> collected = EffectGpuRenderer.collectEmitterMaterials(effect, meshEmitter);

        assertEquals(7, collected.size(), "Must collect all unique geometry materials without duplicates");
        assertTrue(collected.contains(effect.materials().get("base_mat")));
        MaterialDefinition overrideVertex = effect.materials().get("override_vertex_mat");
        assertNotNull(overrideVertex.vertexMaterial(), "Override material must preserve vertex_material settings");
        assertTrue(collected.contains(overrideVertex));
        assertTrue(collected.contains(effect.materials().get("entry_mat")));
        assertTrue(collected.contains(effect.materials().get("entry_default_mat")));
        assertTrue(collected.contains(effect.materials().get("array_entry_mat")));
        assertTrue(collected.contains(effect.materials().get("dynamic_mat")));
        assertTrue(collected.contains(effect.materials().get("remapped_mat")));
        assertFalse(collected.contains(effect.materials().get("decal_mat")), "Decal materials must not enter geometry prewarm");
        assertFalse(collected.contains(effect.materials().get("light_fn_mat")), "Light function materials must not enter geometry prewarm");
    }

    @Test
    void publicVfxEffectsPrewarmApiSignaturesAndHeadlessEdgeCases() throws Exception {
        Method prewarmAll = VfxEffects.class.getMethod("prewarmRenderPipelines");
        assertTrue(Modifier.isPublic(prewarmAll.getModifiers()) && Modifier.isStatic(prewarmAll.getModifiers()));
        assertEquals(boolean.class, prewarmAll.getReturnType());

        Method registerHook = VfxEffects.class.getMethod("registerPrewarmHook", Runnable.class);
        assertTrue(Modifier.isPublic(registerHook.getModifiers()) && Modifier.isStatic(registerHook.getModifiers()));
        assertEquals(void.class, registerHook.getReturnType());

        Method prewarmEffect = VfxEffects.class.getMethod("prewarmEffect", Identifier.class);
        assertTrue(Modifier.isPublic(prewarmEffect.getModifiers()) && Modifier.isStatic(prewarmEffect.getModifiers()));
        assertEquals(int.class, prewarmEffect.getReturnType());

        Method prewarmEffects = VfxEffects.class.getMethod("prewarmEffects", Collection.class);
        assertTrue(Modifier.isPublic(prewarmEffects.getModifiers()) && Modifier.isStatic(prewarmEffects.getModifiers()));
        assertEquals(int.class, prewarmEffects.getReturnType());

        Method prewarmMaterial = VfxEffects.class.getMethod("prewarmMaterial", Identifier.class, String.class);
        assertTrue(Modifier.isPublic(prewarmMaterial.getModifiers()) && Modifier.isStatic(prewarmMaterial.getModifiers()));
        assertEquals(boolean.class, prewarmMaterial.getReturnType());

        Identifier unknownId = Identifier.fromNamespaceAndPath("lumenfx", "nonexistent_prewarm_probe");
        assertFalse(assertDoesNotThrow(VfxEffects::prewarmRenderPipelines));
        assertEquals(0, assertDoesNotThrow(() -> VfxEffects.prewarmEffect(unknownId)));
        assertEquals(0, assertDoesNotThrow(() -> VfxEffects.prewarmEffect(null)));
        assertEquals(0, assertDoesNotThrow(() -> VfxEffects.prewarmEffects(Collections.<Identifier>emptyList())));
        assertEquals(0, assertDoesNotThrow(() -> VfxEffects.prewarmEffects(List.of(unknownId))));
        assertEquals(0, assertDoesNotThrow(() -> VfxEffects.prewarmEffects(null)));
        assertFalse(assertDoesNotThrow(() -> VfxEffects.prewarmMaterial(unknownId, "base")));
        assertFalse(assertDoesNotThrow(() -> VfxEffects.prewarmMaterial(null, "base")));
        assertFalse(assertDoesNotThrow(() -> VfxEffects.prewarmMaterial(unknownId, null)));
        assertThrows(NullPointerException.class, () -> VfxEffects.registerPrewarmHook(null));
        assertDoesNotThrow(() -> VfxEffects.registerPrewarmHook(() -> { }));
    }
}
