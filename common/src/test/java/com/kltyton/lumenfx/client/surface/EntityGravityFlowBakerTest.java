package com.kltyton.lumenfx.client.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.surface.flow.EntityGravityFlowBaker;
import com.kltyton.lumenfx.client.surface.flow.EntityGravityFlowBaker.FlowMapImage;
import org.junit.jupiter.api.Test;

final class EntityGravityFlowBakerTest {

    @Test
    void bakesUprightBedrockBoxUvFacesWithCorrectGravityAndUpwardExposure() {
        String geo = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [
                    {
                      "description": {
                        "identifier": "geometry.test_cube",
                        "texture_width": 64,
                        "texture_height": 64
                      },
                      "bones": [
                        {
                          "name": "body",
                          "pivot": [0, 0, 0],
                          "cubes": [
                            { "origin": [-4, 0, -4], "size": [8, 12, 8], "uv": [0, 0] }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """;
        FlowMapImage img = EntityGravityFlowBaker.bakeBedrockGeometry(geo, 64);
        assertNotNull(img);
        assertEquals(64, img.width());
        assertEquals(64, img.height());

        // North vertical face sits at box-UV [dz..dz+dx, dz..dz+dy] = [8..16, 8..20] -> sample center (12, 14)
        assertEquals(0.0f, img.sampleFlowU(12, 14), 0.08f, "Vertical north face should not drift sideways");
        assertTrue(img.sampleFlowV(12, 14) > 0.90f, "Vertical north face should flow downward (+V)");
        assertEquals(0.5f, img.sampleUpwardExposure(12, 14), 0.08f, "Vertical face should have neutral upward exposure");

        // Top (+Y) face sits at [dz..dz+dx, 0..dz] = [8..16, 0..8] -> sample center (12, 4)
        assertTrue(img.sampleUpwardExposure(12, 4) > 0.95f, "Top face should have full upward exposure");
        assertEquals(0.0f, img.sampleFlowU(12, 4), 0.08f);
        assertEquals(0.0f, img.sampleFlowV(12, 4), 0.08f);

        // Bottom (-Y) face sits at [dz+dx..dz+2*dx, 0..dz] = [16..24, 0..8] -> sample center (20, 4)
        assertTrue(img.sampleUpwardExposure(20, 4) < 0.05f, "Underside face should have zero upward exposure");
    }

    @Test
    void projectsWorldGravityAcrossRotatedBedrockBoneAndPerFaceUvRotation() {
        // Horizontal bone rotated 90 deg around Z (arm stretched sideways) + per-face UV rotated 180 deg
        String geo = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [
                    {
                      "description": {
                        "identifier": "geometry.rotated_test",
                        "texture_width": 64,
                        "texture_height": 64
                      },
                      "bones": [
                        {
                          "name": "arm",
                          "pivot": [0, 12, 0],
                          "rotation": [0, 0, 90],
                          "cubes": [
                            {
                              "origin": [-2, 0, -2],
                              "size": [4, 12, 4],
                              "uv": {
                                "north": { "uv": [0, 0], "uv_size": [16, 32], "uv_rotation": 0 },
                                "south": { "uv": [20, 0], "uv_size": [16, 32], "uv_rotation": 180 }
                              }
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
                """;
        FlowMapImage img = EntityGravityFlowBaker.bakeBedrockGeometry(geo, 64);
        assertNotNull(img);

        // When rotated 90 deg around Z, the cube's local +Y lies along world X, so gravity (-Y) runs along U (|flowU| ~ 1, |flowV| ~ 0)
        float northU = img.sampleFlowU(8, 16);
        float northV = img.sampleFlowV(8, 16);
        assertTrue(Math.abs(northU) > 0.90f, "90-deg Z-rotated cube must project world gravity onto U axis, got u=" + northU);
        assertEquals(0.0f, northV, 0.08f, "90-deg Z-rotated cube should have near-zero V flow");

        // South face has uv_rotation=180 and faces opposite Z -> still flows purely along U axis
        float southU = img.sampleFlowU(28, 16);
        float southV = img.sampleFlowV(28, 16);
        assertTrue(Math.abs(southU) > 0.90f, "Rotated south face must also project gravity onto U axis, got u=" + southU);
        assertEquals(0.0f, southV, 0.08f);
    }

    @Test
    void projectsTriangleMeshGravityOnUpsideDownAndRotatedUvIslands() {
        // Quad 1 (left half of UV [0..0.45]): upright wall in world (+Y up), UPSIDE-DOWN UV (top edge at v=0.9, bottom at v=0.1)
        // Quad 2 (right half of UV [0.55..0.95]): upright wall in world (+Y up), 90-DEG ROTATED UV (gravity runs toward +U)
        float[] positions = {
                // Quad 1: vertical quad facing +Z (top y=2, bottom y=0)
                0, 2, 0,  1, 2, 0,  1, 0, 0,  0, 0, 0,
                // Quad 2: vertical quad facing +Z (top y=2, bottom y=0)
                2, 2, 0,  3, 2, 0,  3, 0, 0,  2, 0, 0
        };
        float[] uvs = {
                // Quad 1 upside-down UVs: top (y=2) -> v=0.9, bottom (y=0) -> v=0.1
                0.05f, 0.90f,  0.45f, 0.90f,  0.45f, 0.10f,  0.05f, 0.10f,
                // Quad 2 90-deg rotated UVs: top (y=2) -> u=0.55, bottom (y=0) -> u=0.95
                0.55f, 0.10f,  0.55f, 0.90f,  0.95f, 0.90f,  0.95f, 0.10f
        };
        int[] indices = {
                0, 2, 1,  0, 3, 2,
                4, 6, 5,  4, 7, 6
        };

        FlowMapImage img = EntityGravityFlowBaker.bakeTriangleMesh(positions, uvs, indices, 64, 64);

        // Quad 1 center pixel ~(16, 32): moving downward in world (-Y) goes from v=0.9 -> v=0.1 => flowV ~ -1.0!
        assertEquals(0.0f, img.sampleFlowU(16, 32), 0.08f);
        assertTrue(img.sampleFlowV(16, 32) < -0.90f, "Upside-down UV island must flow in -V direction, got " + img.sampleFlowV(16, 32));

        // Quad 2 center pixel ~(48, 32): moving downward in world (-Y) goes from u=0.55 -> u=0.95 => flowU ~ +1.0!
        assertTrue(img.sampleFlowU(48, 32) > 0.90f, "90-deg rotated UV island must flow in +U direction, got " + img.sampleFlowU(48, 32));
        assertEquals(0.0f, img.sampleFlowV(48, 32), 0.08f);
    }

    @Test
    void returnsNullSafelyForEmptyOrUnsupportedBedrockJson() {
        assertNull(EntityGravityFlowBaker.bakeBedrockGeometry("", 64));
        assertNull(EntityGravityFlowBaker.bakeBedrockGeometry("{}", 64));
    }
}
