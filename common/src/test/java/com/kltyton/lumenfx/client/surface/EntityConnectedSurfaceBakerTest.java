package com.kltyton.lumenfx.client.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.kltyton.lumenfx.client.surface.merge.SurfaceBlockMergeSpec;
import com.kltyton.lumenfx.client.surface.merge.SurfaceBlockMergeSpec.Scope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class EntityConnectedSurfaceBakerTest {

    @Test
    void angledStackedSleeveCubesWeldAndCancelSeamAngleJump() {
        // Two stacked cubes in one sleeve bone: upper vertical cube [y=8..16], lower cube [y=0..8] tilted +18 deg around X
        String geo = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.sleeve_test", "texture_width": 64, "texture_height": 64 },
                    "bones": [{
                      "name": "RightSleeve",
                      "pivot": [0, 8, 0],
                      "cubes": [
                        {
                          "origin": [-2, 8, -2], "size": [4, 8, 4],
                          "uv": {
                            "north": {"uv": [0, 0], "uv_size": [16, 16]},
                            "south": {"uv": [16, 0], "uv_size": [16, 16]},
                            "east":  {"uv": [32, 0], "uv_size": [16, 16]},
                            "west":  {"uv": [48, 0], "uv_size": [16, 16]}
                          }
                        },
                        {
                          "origin": [-2, 0, -2], "size": [4, 8, 4],
                          "pivot": [0, 8, -2], "rotation": [18, 0, 0],
                          "uv": {
                            "north": {"uv": [0, 20], "uv_size": [16, 16]},
                            "south": {"uv": [16, 20], "uv_size": [16, 16]},
                            "east":  {"uv": [32, 20], "uv_size": [16, 16]},
                            "west":  {"uv": [48, 20], "uv_size": [16, 16]}
                          }
                        }
                      ]
                    }]
                  }]
                }
                """;
        SurfaceBlockMergeSpec spec = new SurfaceBlockMergeSpec(
                Scope.SAME_BONE, 0.75f, 65.0f, 0.0f, false, Set.of(), Set.of(), List.of());

        BakedNormalMap baked = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, spec, 64);
        assertNotNull(baked);
        assertEquals(1, baked.componentCount(), "Touching cubes in same bone must merge into 1 component");
        assertEquals(2, baked.mergedCubeCount(), "Both cubes must participate in merged component");
        assertTrue(baked.weldedVertexCount() > 0, "Shared seam corners must be welded");

        // On north face (-Z), +V points down (-Y). Near the seam:
        // Upper cube bottom edge (y=15) tilts toward lower cube normal (ny != 0),
        // and lower cube top edge (y=20) tilts back opposite to cancel the 18-deg angle step!
        float upperSeamNy = baked.sampleNy(8, 15);
        float lowerSeamNy = baked.sampleNy(8, 20);
        assertTrue(Math.abs(upperSeamNy) > 0.04f, "Upper seam normal should tilt smoothly toward lower cube: " + upperSeamNy);
        assertTrue(Math.abs(lowerSeamNy) > 0.04f, "Lower seam normal should tilt smoothly toward upper cube: " + lowerSeamNy);
        assertTrue(upperSeamNy * lowerSeamNy < 0.0f,
                "Upper and lower seam tangent-Y deltas must have opposite signs to cancel the 18-deg bend: upper="
                        + upperSeamNy + " lower=" + lowerSeamNy);
    }

    @Test
    void overlappingSleevePanelsAgreeAcrossAnUnrelatedUvIslandEdge() {
        // Both north faces are parallel. At model X=0, panel A exposes an interior UV
        // and the slightly nearer panel B starts at the left boundary of its UV island.
        String geo = """
                {"minecraft:geometry":[{"description":{"texture_width":16,"texture_height":16},
                "bones":[{"name":"sleeve","cubes":[
                  {"origin":[-2,0,-1],"size":[3,9,2],"uv":{"north":{"uv":[1,1],"uv_size":[3,9]}}},
                  {"origin":[0,0,-1.004],"size":[2,9,2],"uv":{"north":{"uv":[8,1],"uv_size":[2,9]}}}
                ]}]}]}
                """;
        var spec = new SurfaceBlockMergeSpec(Scope.SAME_BONE, 0.85f, 68.0f, 0.707f,
                false, Set.of(), Set.of(), List.of());
        BakedNormalMap baked = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, spec, 64);
        assertNotNull(baked);
        for (int alpha = 3; alpha < baked.rgba().length; alpha += 4) {
            assertEquals(255, Byte.toUnsignedInt(baked.rgba()[alpha]), "Shape normals must not recess a UV island in a parallax shader");
        }
        assertEquals(1, baked.componentCount());
        int scale = baked.width() / 16;
        int row = 5 * scale;
        int a = 3 * scale;
        int b = 8 * scale;
        // A linear texture tap right on a texel boundary reads the two adjacent centers.
        float aX = (baked.sampleNx(a - 1, row) + baked.sampleNx(a, row)) * 0.5f;
        float bX = (baked.sampleNx(b - 1, row) + baked.sampleNx(b, row)) * 0.5f;
        assertEquals(aX, bX, 0.025f, "The authored UV cut must not displace the clearcoat normal");
    }

    @Test
    void boneChainScopeMergesLimbSubtreeWhileSameBoneIsolates() {
        // Mirrors real YSM leg rig: Leg (hub) -> RightLeg -> {yf_thigh, RightLowerLeg -> yf_calf}
        String geo = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.leg_chain", "texture_width": 64, "texture_height": 64 },
                    "bones": [
                      { "name": "Leg", "pivot": [0, 12, 0] },
                      { "name": "RightLeg", "parent": "Leg", "pivot": [2, 12, 0] },
                      {
                        "name": "yf_thigh", "parent": "RightLeg", "pivot": [2, 12, 0],
                        "cubes": [{ "origin": [0, 6, -2], "size": [4, 6, 4], "uv": [0, 0] }]
                      },
                      { "name": "RightLowerLeg", "parent": "RightLeg", "pivot": [2, 6, 0] },
                      {
                        "name": "yf_calf", "parent": "RightLowerLeg", "pivot": [2, 6, 0],
                        "cubes": [{ "origin": [0, 0, -2], "size": [4, 6, 4], "uv": [0, 20] }]
                      }
                    ]
                  }]
                }
                """;
        SurfaceBlockMergeSpec sameBone = new SurfaceBlockMergeSpec(
                Scope.SAME_BONE, 0.75f, 65.0f, 0.707f, false, Set.of(), Set.of(), List.of());
        BakedNormalMap sep = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, sameBone, 64);
        assertNotNull(sep);
        assertEquals(2, sep.componentCount(), "SAME_BONE must keep thigh and calf separate");
        assertEquals(0, sep.mergedCubeCount());

        SurfaceBlockMergeSpec boneChain = new SurfaceBlockMergeSpec(
                Scope.BONE_CHAIN, 0.75f, 65.0f, 0.707f, false, Set.of(), Set.of(), List.of());
        BakedNormalMap merged = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, boneChain, 64);
        assertNotNull(merged);
        assertEquals(1, merged.componentCount(), "BONE_CHAIN must unify thigh + calf under RightLeg");
        assertEquals(2, merged.mergedCubeCount());
    }

    @Test
    void materialZoneProtectionSeparatesSkinFromSleeve() {
        // Two touching cubes in same bone: top cube in UV y=[0..16] (Bare Skin MatID=36), bottom cube in UV y=[20..36] (PVC Sleeve MatID=182)
        String geo = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.mat_split", "texture_width": 64, "texture_height": 64 },
                    "bones": [{
                      "name": "RightArm",
                      "pivot": [0, 8, 0],
                      "cubes": [
                        { "origin": [-2, 8, -2], "size": [4, 8, 4], "uv": { "north": {"uv": [0, 0], "uv_size": [16, 16]} } },
                        { "origin": [-2, 0, -2], "size": [4, 8, 4], "uv": { "north": {"uv": [0, 20], "uv_size": [16, 16]} } }
                      ]
                    }]
                  }]
                }
                """;
        byte[] zones = new byte[64 * 64 * 4];
        for (int y = 0; y < 64; y++) {
            int matId = y < 18 ? 36 : 182;
            for (int x = 0; x < 64; x++) {
                int o = (y * 64 + x) * 4;
                zones[o] = (byte) 180;
                zones[o + 1] = (byte) 255;
                zones[o + 2] = (byte) 200;
                zones[o + 3] = (byte) matId;
            }
        }

        SurfaceBlockMergeSpec respect = new SurfaceBlockMergeSpec(
                Scope.SAME_BONE, 0.75f, 65.0f, 0.707f, true, Set.of(), Set.of(), List.of());
        BakedNormalMap split = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, respect, zones, 64, 64, 64);
        assertNotNull(split);
        assertEquals(2, split.componentCount(), "respectMaterialZones=true must keep skin and PVC sleeve separate");

        // Two separate panels can have the same clearcoat response (182 and 188).
        for (int i = 3; i < zones.length; i += 4) {
            if ((zones[i] & 255) == 36) zones[i] = (byte)188;
        }
        BakedNormalMap coated = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, respect, zones, 64, 64, 64);
        assertNotNull(coated);
        assertEquals(2, coated.componentCount(), "Distinct paint IDs within the same material family keep their boundary");

        var garment = new SurfaceBlockMergeSpec.SurfaceGroup(Set.of("RightArm"), Set.of(188, 182));
        var grouped = new SurfaceBlockMergeSpec(Scope.SAME_BONE, 0.75f, 65.0f, 0.707f, true,
                Set.of(), Set.of(), List.of(), List.of(garment));
        var sameGarment = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, grouped, zones, 64, 64, 64);
        assertNotNull(sameGarment);
        assertEquals(1, sameGarment.componentCount(), "The two painted panels of an authored garment must share their curvature");
        for (int y = 6; y < 10; y++) {
            for (int x = 6; x < 10; x++) zones[(y * 64 + x) * 4 + 3] = 36;
        }
        var mixed = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, grouped, zones, 64, 64, 64);
        assertNotNull(mixed);
        assertEquals(2, mixed.componentCount(), "An exposed skin island on the same quad must stay out of the garment");

        SurfaceBlockMergeSpec ignore = new SurfaceBlockMergeSpec(
                Scope.SAME_BONE, 0.75f, 65.0f, 0.707f, false, Set.of(), Set.of(), List.of());
        BakedNormalMap joined = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, ignore, zones, 64, 64, 64);
        assertNotNull(joined);
        assertEquals(1, joined.componentCount(), "respectMaterialZones=false merges touching same-bone cubes");
    }

    @Test
    void mirroredUvPreservesSymmetricOutwardCylindricalNormal() {
        // Two identical cubes: one normal UV (+16), one mirrored UV (-16). Both should curve outward symmetrically.
        String geo = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [{
                    "description": { "identifier": "geometry.mirror_sym", "texture_width": 64, "texture_height": 64 },
                    "bones": [{
                      "name": "Limb",
                      "pivot": [0, 0, 0],
                      "cubes": [
                        {
                          "origin": [-10, 0, -2], "size": [4, 12, 4],
                          "uv": { "north": {"uv": [4, 4], "uv_size": [16, 24]} }
                        },
                        {
                          "origin": [6, 0, -2], "size": [4, 12, 4],
                          "uv": { "north": {"uv": [44, 4], "uv_size": [-16, 24]} }
                        }
                      ]
                    }]
                  }]
                }
                """;
        SurfaceBlockMergeSpec spec = new SurfaceBlockMergeSpec(
                Scope.SAME_BONE, 0.5f, 65.0f, 0.707f, false, Set.of(), Set.of(), List.of());
        BakedNormalMap baked = EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geo, spec, 64);
        assertNotNull(baked);

        // Normal UV [4..20]: x=5 is left side of north face -> nx < 0; x=18 is right side -> nx > 0
        float normLeft = baked.sampleNx(5, 16);
        float normRight = baked.sampleNx(18, 16);
        assertTrue(normLeft < -0.15f && normRight > 0.15f,
                "Normal UV must curve outward left->right: left=" + normLeft + " right=" + normRight);

        assertTrue(baked.sampleNx(4, 16) < -0.65f && baked.sampleNx(19, 16) > 0.65f,
                "Silhouette samples must roll toward the adjacent face");
        assertEquals(0.0f, baked.sampleNx(12, 16), 0.10f);
        assertEquals(baked.sampleNx(18, 7), baked.sampleNx(18, 23), 0.035f);

        // Mirrored UV [44..28] (su=-16): T points opposite, so UV-left (x=29, world-right) has nx < 0 and UV-right (x=42, world-left) has nx > 0!
        float mirUvLeft = baked.sampleNx(29, 16);
        float mirUvRight = baked.sampleNx(42, 16);
        assertTrue(mirUvLeft < -0.15f && mirUvRight > 0.15f,
                "Mirrored UV Jacobian T automatically flips sign so reconstructed world normal stays convex: uvLeft="
                        + mirUvLeft + " uvRight=" + mirUvRight);
    }

    @Test
    void triangleMeshWeldsSmoothSeamAndPreservesHardCrease() {
        // Two triangles sharing edge x=0, meeting at 24 deg bend across split UV islands
        float rad = (float) Math.toRadians(24.0);
        float c = (float) Math.cos(rad);
        float s = (float) Math.sin(rad);
        float[] pos = {
                -1, 0, 0,   0, 0, 0,   0, 1, 0,
                 0, 0, 0,   c, 0, s,   0, 1, 0
        };
        float[] uvs = {
                0.05f, 0.90f,  0.40f, 0.90f,  0.40f, 0.10f,
                0.55f, 0.90f,  0.90f, 0.90f,  0.55f, 0.10f
        };
        int[] indices = {0, 1, 2, 3, 4, 5};
        SurfaceBlockMergeSpec spec = new SurfaceBlockMergeSpec(
                Scope.ALL_CONNECTED, 0.05f, 60.0f, 0.0f, false, Set.of(), Set.of(), List.of());

        BakedNormalMap baked = EntityConnectedSurfaceBaker.bakeTriangleMeshMergedNormals(
                pos, uvs, indices, null, spec, 64, 64);
        assertTrue(baked.weldedVertexCount() >= 4, "Shared seam vertices across split UVs must weld");
        // Near seam on tri 1 (u=0.39) vs tri 2 (u=0.56), nx must bend oppositely to cancel the 24-deg angle!
        float leftSeamNx = baked.sampleNx(24, 32);
        float rightSeamNx = baked.sampleNx(36, 32);
        assertTrue(leftSeamNx * rightSeamNx < 0.0f && Math.abs(leftSeamNx) > 0.08f,
                "Triangle seam tangent normals must oppose to smooth 24-deg bend: left=" + leftSeamNx + " right=" + rightSeamNx);
    }
}
