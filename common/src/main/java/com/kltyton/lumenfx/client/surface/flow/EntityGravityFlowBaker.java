package com.kltyton.lumenfx.client.surface.flow;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Pure-Java bind-pose gravity flow & upward-exposure UV map baker for both:
 * <ul>
 *   <li><b>Phase 2 — Bedrock Cube Models</b> ({@code .geo.json} formats 1.8.0 / 1.10.0 / 1.12.0+,
 *       supporting hierarchical bone pivots, exact Bedrock X-mirror + {@code Rz(+z)·Ry(-y)·Rx(-x)}
 *       Euler rotations, box-UV with mirror, and per-face UV with {@code uv_rotation}).</li>
 *   <li><b>Phase 3 — Arbitrary Triangle Meshes</b> (OBJ / KBR-Lite / SimpleBedrockModel / custom
 *       entity meshes with arbitrarily rotated or mirrored UV islands).</li>
 * </ul>
 *
 * <p>Output encoding matches {@code entity_endfield_fragment.glsl} and {@code entity_pbr_composite.fsh}:
 * <ul>
 *   <li>{@code R}: {@code 0.5 + 0.5 * flowU} (UV +U component of tangent-projected world gravity {@code -Y})</li>
 *   <li>{@code G}: {@code 0.5 + 0.5 * flowV} (UV +V component of tangent-projected world gravity {@code -Y})</li>
 *   <li>{@code B}: upward exposure {@code clamp(dot(worldNormal, +Y) * 0.5 + 0.5, 0, 1)}</li>
 *   <li>{@code A}: {@code 255}</li>
 * </ul></p>
 */
public final class EntityGravityFlowBaker {
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final int DEFAULT_MAX_DIMENSION = 512;

    private EntityGravityFlowBaker() { }

    /** Row-major top-down RGBA8 baked gravity flow & upward exposure map. */
    public record FlowMapImage(int width, int height, byte[] rgba) {
        public FlowMapImage {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Invalid flow map dimensions: " + width + "x" + height);
            }
            if (rgba == null || rgba.length != width * height * 4) {
                throw new IllegalArgumentException("RGBA byte buffer length mismatch");
            }
        }

        public float sampleFlowU(int x, int y) {
            int idx = (clampIdx(y, height) * width + clampIdx(x, width)) * 4;
            return ((rgba[idx] & 0xFF) / 255.0f) * 2.0f - 1.0f;
        }

        public float sampleFlowV(int x, int y) {
            int idx = (clampIdx(y, height) * width + clampIdx(x, width)) * 4;
            return ((rgba[idx + 1] & 0xFF) / 255.0f) * 2.0f - 1.0f;
        }

        public float sampleUpwardExposure(int x, int y) {
            int idx = (clampIdx(y, height) * width + clampIdx(x, width)) * 4;
            return (rgba[idx + 2] & 0xFF) / 255.0f;
        }

        private static int clampIdx(int v, int max) {
            return Math.max(0, Math.min(max - 1, v));
        }
    }

    /**
     * Parses a Bedrock {@code .geo.json} string and bakes its bind-pose gravity flow & upward-exposure map.
     */
    public static @Nullable FlowMapImage bakeBedrockGeometry(String geoJson, int maxDimension) {
        if (geoJson == null || geoJson.isBlank()) {
            return null;
        }
        JsonElement el = JsonParser.parseString(geoJson);
        if (!el.isJsonObject()) {
            return null;
        }
        return bakeBedrockGeometry(el.getAsJsonObject(), maxDimension);
    }

    public static @Nullable FlowMapImage bakeBedrockGeometry(JsonObject root, int maxDimension) {
        JsonObject geom = findPrimaryBedrockGeometry(root);
        if (geom == null) {
            return null;
        }

        int texW = 64;
        int texH = 64;
        JsonObject desc = objOrNull(geom, "description");
        if (desc != null) {
            texW = intOr(desc, "texture_width", texW);
            texH = intOr(desc, "texture_height", texH);
        } else {
            texW = intOr(geom, "texturewidth", texW);
            texH = intOr(geom, "textureheight", texH);
        }
        if (texW <= 0 || texH <= 0) {
            return null;
        }

        int limit = maxDimension > 0 ? maxDimension : DEFAULT_MAX_DIMENSION;
        int outW = Math.min(texW, limit);
        int outH = Math.min(texH, limit);

        JsonArray bonesArr = arrOrNull(geom, "bones");
        if (bonesArr == null || bonesArr.isEmpty()) {
            return null;
        }

        Map<String, BoneDef> bonesByName = new LinkedHashMap<>();
        for (JsonElement boneEl : bonesArr) {
            if (!boneEl.isJsonObject()) continue;
            JsonObject b = boneEl.getAsJsonObject();
            String name = strOr(b, "name", "");
            if (name.isEmpty()) continue;
            BoneDef def = new BoneDef(
                    name,
                    strOr(b, "parent", null),
                    vec3Or(b, "pivot", 0, 0, 0),
                    vec3Or(b, "rotation", 0, 0, 0),
                    boolOr(b, "mirror", false),
                    arrOrNull(b, "cubes")
            );
            bonesByName.put(name, def);
        }

        Map<String, Mat4> worldMatrices = new HashMap<>(bonesByName.size() * 2);
        for (BoneDef bone : bonesByName.values()) {
            resolveBoneMatrix(bone, bonesByName, worldMatrices, 0);
        }

        AccumBuffer accum = new AccumBuffer(outW, outH);
        float invTexW = 1.0f / texW;
        float invTexH = 1.0f / texH;

        for (BoneDef bone : bonesByName.values()) {
            if (bone.cubes == null || bone.cubes.isEmpty()) continue;
            Mat4 boneMat = worldMatrices.get(bone.name);
            if (boneMat == null) continue;
            for (JsonElement cubeEl : bone.cubes) {
                if (!cubeEl.isJsonObject()) continue;
                rasterizeBedrockCube(cubeEl.getAsJsonObject(), bone, boneMat, invTexW, invTexH, accum);
            }
        }

        return accum.finishWithDilation(2);
    }

    /**
     * Bakes a bind-pose gravity flow & upward-exposure map for an arbitrary triangle mesh.
     *
     * @param positions flat vertex positions {@code [x0,y0,z0, x1,y1,z1, ...]} in world/model space (+Y up)
     * @param uvs       flat normalized UVs {@code [u0,v0, u1,v1, ...]} in {@code [0,1]} (top-left origin, +V down)
     * @param indices   triangle indices (length must be a multiple of 3)
     * @param width     target map width in pixels
     * @param height    target map height in pixels
     */
    public static FlowMapImage bakeTriangleMesh(
            float[] positions,
            float[] uvs,
            int[] indices,
            int width,
            int height) {
        if (positions == null || uvs == null || indices == null) {
            throw new IllegalArgumentException("Mesh arrays must not be null");
        }
        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException("Triangle index count must be divisible by 3");
        }
        AccumBuffer accum = new AccumBuffer(width, height);
        int vertCount = Math.min(positions.length / 3, uvs.length / 2);

        for (int i = 0; i < indices.length; i += 3) {
            int i0 = indices[i];
            int i1 = indices[i + 1];
            int i2 = indices[i + 2];
            if (i0 < 0 || i1 < 0 || i2 < 0 || i0 >= vertCount || i1 >= vertCount || i2 >= vertCount) {
                continue;
            }
            rasterizeTriangle(
                    positions[i0 * 3], positions[i0 * 3 + 1], positions[i0 * 3 + 2],
                    positions[i1 * 3], positions[i1 * 3 + 1], positions[i1 * 3 + 2],
                    positions[i2 * 3], positions[i2 * 3 + 1], positions[i2 * 3 + 2],
                    uvs[i0 * 2], uvs[i0 * 2 + 1],
                    uvs[i1 * 2], uvs[i1 * 2 + 1],
                    uvs[i2 * 2], uvs[i2 * 2 + 1],
                    accum
            );
        }
        return accum.finishWithDilation(2);
    }

    private static void rasterizeBedrockCube(
            JsonObject cube,
            BoneDef bone,
            Mat4 boneMat,
            float invTexW,
            float invTexH,
            AccumBuffer accum) {
        float[] origin = vec3Or(cube, "origin", 0, 0, 0);
        float[] size = vec3Or(cube, "size", 0, 0, 0);
        float inflate = floatOr(cube, "inflate", 0.0f);
        boolean mirror = cube.has("mirror") ? boolOr(cube, "mirror", bone.mirror) : bone.mirror;

        Mat4 mat = boneMat;
        if (cube.has("rotation")) {
            float[] cRot = vec3Or(cube, "rotation", 0, 0, 0);
            float[] cPivot = cube.has("pivot") ? vec3Or(cube, "pivot", 0, 0, 0) : bone.pivot;
            mat = mat.mul(bedrockPivotRotation(cPivot, cRot));
        }

        // Convert Bedrock space -> Minecraft/GeckoLib model space (mirror X around origin)
        float ox = -(origin[0] + size[0]);
        float oy = origin[1];
        float oz = origin[2];
        float sx = size[0];
        float sy = size[1];
        float sz = size[2];

        float x0 = ox - inflate;
        float x1 = ox + sx + inflate;
        float y0 = oy - inflate;
        float y1 = oy + sy + inflate;
        float z0 = oz - inflate;
        float z1 = oz + sz + inflate;

        // 8 transformed corners in model-world (+Y up)
        float[][] c = new float[8][3];
        mat.transformPoint(x0, y0, z0, c[0]); // 0: minX, minY, minZ
        mat.transformPoint(x1, y0, z0, c[1]); // 1: maxX, minY, minZ
        mat.transformPoint(x1, y1, z0, c[2]); // 2: maxX, maxY, minZ
        mat.transformPoint(x0, y1, z0, c[3]); // 3: minX, maxY, minZ
        mat.transformPoint(x0, y0, z1, c[4]); // 4: minX, minY, maxZ
        mat.transformPoint(x1, y0, z1, c[5]); // 5: maxX, minY, maxZ
        mat.transformPoint(x1, y1, z1, c[6]); // 6: maxX, maxY, maxZ
        mat.transformPoint(x0, y1, z1, c[7]); // 7: minX, maxY, maxZ

        JsonElement uvEl = cube.get("uv");
        if (uvEl == null || uvEl.isJsonNull()) {
            return;
        }

        if (uvEl.isJsonArray()) {
            JsonArray arr = uvEl.getAsJsonArray();
            if (arr.size() < 2) return;
            float u = arr.get(0).getAsFloat();
            float v = arr.get(1).getAsFloat();
            float dx = (float) Math.floor(sx);
            float dy = (float) Math.floor(sy);
            float dz = (float) Math.floor(sz);

            // Standard Bedrock box-UV layout matching GeckoLib / Blockbench
            emitBoxFace(c[3], c[2], c[1], c[0], u + dz, v + dz, dx, dy, mirror, invTexW, invTexH, accum);                   // north (-Z)
            emitBoxFace(c[6], c[7], c[4], c[5], u + dz + dx + dz, v + dz, dx, dy, mirror, invTexW, invTexH, accum);         // south (+Z)
            emitBoxFace(mirror ? c[7] : c[2], mirror ? c[3] : c[6], mirror ? c[0] : c[5], mirror ? c[4] : c[1],
                    u, v + dz, dz, dy, mirror, invTexW, invTexH, accum);                                                    // east/west side 1
            emitBoxFace(mirror ? c[2] : c[7], mirror ? c[6] : c[3], mirror ? c[5] : c[0], mirror ? c[1] : c[4],
                    u + dz + dx, v + dz, dz, dy, mirror, invTexW, invTexH, accum);                                          // east/west side 2
            emitBoxFace(c[7], c[6], c[2], c[3], u + dz, v, dx, dz, mirror, invTexW, invTexH, accum);                        // up (+Y)
            emitBoxFace(c[0], c[1], c[5], c[4], u + dz + dx, v, dx, dz, mirror, invTexW, invTexH, accum);                   // down (-Y)
        } else if (uvEl.isJsonObject()) {
            JsonObject faces = uvEl.getAsJsonObject();
            emitPerFace(faces, "north", c[3], c[2], c[1], c[0], invTexW, invTexH, accum);
            emitPerFace(faces, "south", c[6], c[7], c[4], c[5], invTexW, invTexH, accum);
            emitPerFace(faces, "east",  c[2], c[6], c[5], c[1], invTexW, invTexH, accum);
            emitPerFace(faces, "west",  c[7], c[3], c[0], c[4], invTexW, invTexH, accum);
            emitPerFace(faces, "up",    c[7], c[6], c[2], c[3], invTexW, invTexH, accum);
            emitPerFace(faces, "down",  c[0], c[1], c[5], c[4], invTexW, invTexH, accum);
        }
    }

    private static void emitBoxFace(
            float[] tl, float[] tr, float[] br, float[] bl,
            float u, float v, float uw, float vh,
            boolean mirror, float invTexW, float invTexH, AccumBuffer accum) {
        if (Math.abs(uw) < 1e-4f || Math.abs(vh) < 1e-4f) return;
        float u0 = (mirror ? u + uw : u) * invTexW;
        float u1 = (mirror ? u : u + uw) * invTexW;
        float v0 = v * invTexH;
        float v1 = (v + vh) * invTexH;
        rasterizeQuad(tl, tr, br, bl, u0, v0, u1, v0, u1, v1, u0, v1, accum);
    }

    private static void emitPerFace(
            JsonObject faces, String name,
            float[] tl, float[] tr, float[] br, float[] bl,
            float invTexW, float invTexH, AccumBuffer accum) {
        JsonObject f = objOrNull(faces, name);
        if (f == null) return;
        JsonArray uv = arrOrNull(f, "uv");
        JsonArray uvSize = arrOrNull(f, "uv_size");
        if (uv == null || uv.size() < 2 || uvSize == null || uvSize.size() < 2) return;
        float u = uv.get(0).getAsFloat();
        float v = uv.get(1).getAsFloat();
        float uw = uvSize.get(0).getAsFloat();
        float vh = uvSize.get(1).getAsFloat();
        if (Math.abs(uw) < 1e-4f || Math.abs(vh) < 1e-4f) return;

        float u0 = u * invTexW;
        float u1 = (u + uw) * invTexW;
        float v0 = v * invTexH;
        float v1 = (v + vh) * invTexH;

        float[][] cornerUvs = {
                {u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}
        };
        int rot = ((intOr(f, "uv_rotation", 0) % 360) + 360) % 360;
        int shift = (rot / 90) & 3;
        float[] c0 = cornerUvs[(4 - shift) & 3];
        float[] c1 = cornerUvs[(5 - shift) & 3];
        float[] c2 = cornerUvs[(6 - shift) & 3];
        float[] c3 = cornerUvs[(7 - shift) & 3];
        rasterizeQuad(tl, tr, br, bl, c0[0], c0[1], c1[0], c1[1], c2[0], c2[1], c3[0], c3[1], accum);
    }

    private static void rasterizeQuad(
            float[] p0, float[] p1, float[] p2, float[] p3,
            float u0, float v0, float u1, float v1,
            float u2, float v2, float u3, float v3,
            AccumBuffer accum) {
        rasterizeTriangle(
                p0[0], p0[1], p0[2], p1[0], p1[1], p1[2], p2[0], p2[1], p2[2],
                u0, v0, u1, v1, u2, v2, accum);
        rasterizeTriangle(
                p0[0], p0[1], p0[2], p2[0], p2[1], p2[2], p3[0], p3[1], p3[2],
                u0, v0, u2, v2, u3, v3, accum);
    }

    /**
     * Exact invariant projection of world gravity {@code (0, -1, 0)} into UV flow {@code (flowU, flowV)}
     * and upward exposure {@code clamp(N.y * 0.5 + 0.5, 0, 1)} via the 2x2 edge Gram system.
     */
    private static void rasterizeTriangle(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float u0, float v0, float u1, float v1, float u2, float v2,
            AccumBuffer accum) {
        // World edges e1 = p1 - p0, e2 = p2 - p0
        float e1x = x1 - x0, e1y = y1 - y0, e1z = z1 - z0;
        float e2x = x2 - x0, e2y = y2 - y0, e2z = z2 - z0;

        // World geometric normal N = normalize(e1 x e2)
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nLen < 1e-6f) {
            return;
        }
        nx /= nLen;
        ny /= nLen;
        nz /= nLen;

        // Upward exposure: +Y => 1.0, vertical => 0.5, -Y => 0.0
        float upward = clamp01(ny * 0.5f + 0.5f);

        // Project world gravity g = (0, -1, 0) onto the triangle plane: g_tan = g - (g·N)N
        float gDotN = -ny;
        float gtx = -gDotN * nx;
        float gty = -1.0f - gDotN * ny;
        float gtz = -gDotN * nz;
        float gtLen = (float) Math.sqrt(gtx * gtx + gty * gty + gtz * gtz);

        float flowU = 0.0f;
        float flowV = 0.0f;
        if (gtLen > 1e-4f) {
            // Solve [e1·e1  e1·e2; e1·e2  e2·e2] * [alpha; beta] = [g_tan·e1; g_tan·e2]
            float g11 = e1x * e1x + e1y * e1y + e1z * e1z;
            float g12 = e1x * e2x + e1y * e2y + e1z * e2z;
            float g22 = e2x * e2x + e2y * e2y + e2z * e2z;
            float det = g11 * g22 - g12 * g12;
            if (Math.abs(det) > 1e-10f) {
                float r1 = gtx * e1x + gty * e1y + gtz * e1z;
                float r2 = gtx * e2x + gty * e2y + gtz * e2z;
                float alpha = (r1 * g22 - r2 * g12) / det;
                float beta = (g11 * r2 - g12 * r1) / det;

                float du = alpha * (u1 - u0) + beta * (u2 - u0);
                float dv = alpha * (v1 - v0) + beta * (v2 - v0);
                float uvLen = (float) Math.sqrt(du * du + dv * dv);
                if (uvLen > 1e-7f) {
                    // Preserve slope magnitude (gtLen = sin(tilt)) so flat tops gracefully taper to zero flow
                    float scale = Math.min(1.0f, gtLen) / uvLen;
                    flowU = du * scale;
                    flowV = dv * scale;
                }
            }
        }

        // Rasterize triangle in pixel space
        float px0 = u0 * accum.width;
        float py0 = v0 * accum.height;
        float px1 = u1 * accum.width;
        float py1 = v1 * accum.height;
        float px2 = u2 * accum.width;
        float py2 = v2 * accum.height;

        float area = edgeFn(px0, py0, px1, py1, px2, py2);
        if (Math.abs(area) < 1e-4f) {
            return;
        }
        float sign = area >= 0.0f ? 1.0f : -1.0f;

        int minX = Math.max(0, (int) Math.floor(Math.min(px0, Math.min(px1, px2))));
        int maxX = Math.min(accum.width - 1, (int) Math.ceil(Math.max(px0, Math.max(px1, px2))));
        int minY = Math.max(0, (int) Math.floor(Math.min(py0, Math.min(py1, py2))));
        int maxY = Math.min(accum.height - 1, (int) Math.ceil(Math.max(py0, Math.max(py1, py2))));

        for (int py = minY; py <= maxY; py++) {
            float cy = py + 0.5f;
            for (int px = minX; px <= maxX; px++) {
                float cx = px + 0.5f;
                float w0 = edgeFn(px1, py1, px2, py2, cx, cy) * sign;
                float w1 = edgeFn(px2, py2, px0, py0, cx, cy) * sign;
                float w2 = edgeFn(px0, py0, px1, py1, cx, cy) * sign;
                if (w0 >= -1e-4f && w1 >= -1e-4f && w2 >= -1e-4f) {
                    accum.add(px, py, flowU, flowV, upward);
                }
            }
        }
    }

    private static float edgeFn(float ax, float ay, float bx, float by, float cx, float cy) {
        return (cx - ax) * (by - ay) - (cy - ay) * (bx - ax);
    }

    private static Mat4 resolveBoneMatrix(
            BoneDef bone,
            Map<String, BoneDef> all,
            Map<String, Mat4> cache,
            int depth) {
        Mat4 existing = cache.get(bone.name);
        if (existing != null) {
            return existing;
        }
        Mat4 parentMat = Mat4.IDENTITY;
        if (bone.parent != null && depth < 64) {
            BoneDef parent = all.get(bone.parent);
            if (parent != null) {
                parentMat = resolveBoneMatrix(parent, all, cache, depth + 1);
            }
        }
        Mat4 local = bedrockPivotRotation(bone.pivot, bone.rotation);
        Mat4 world = parentMat.mul(local);
        cache.put(bone.name, world);
        return world;
    }

    /**
     * Exact Bedrock / GeckoLib 5.5 bone rotation around mirrored pivot:
     * {@code T(+pivot') · Rz(+rz) · Ry(-ry) · Rx(-rx) · T(-pivot')}, where {@code pivot' = (-px, py, pz)}.
     */
    private static Mat4 bedrockPivotRotation(float[] pivot, float[] rotDeg) {
        float px = -pivot[0];
        float py = pivot[1];
        float pz = pivot[2];
        float rx = -rotDeg[0] * DEG_TO_RAD;
        float ry = -rotDeg[1] * DEG_TO_RAD;
        float rz = rotDeg[2] * DEG_TO_RAD;
        if (Math.abs(rx) < 1e-6f && Math.abs(ry) < 1e-6f && Math.abs(rz) < 1e-6f) {
            return Mat4.IDENTITY;
        }
        Mat4 rot = Mat4.rotZ(rz).mul(Mat4.rotY(ry)).mul(Mat4.rotX(rx));
        return Mat4.translate(px, py, pz).mul(rot).mul(Mat4.translate(-px, -py, -pz));
    }

    private static @Nullable JsonObject findPrimaryBedrockGeometry(JsonObject root) {
        JsonArray arr = arrOrNull(root, "minecraft:geometry");
        if (arr != null && !arr.isEmpty() && arr.get(0).isJsonObject()) {
            return arr.get(0).getAsJsonObject();
        }
        for (var entry : root.entrySet()) {
            if (entry.getKey().startsWith("geometry.") && entry.getValue().isJsonObject()) {
                return entry.getValue().getAsJsonObject();
            }
        }
        return null;
    }

    private static @Nullable JsonObject objOrNull(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static @Nullable JsonArray arrOrNull(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonArray() ? el.getAsJsonArray() : null;
    }

    private static @Nullable String strOr(JsonObject obj, String key, @Nullable String fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : fallback;
    }

    private static int intOr(JsonObject obj, String key, int fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsInt() : fallback;
    }

    private static float floatOr(JsonObject obj, String key, float fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsFloat() : fallback;
    }

    private static boolean boolOr(JsonObject obj, String key, boolean fallback) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsBoolean() : fallback;
    }

    private static float[] vec3Or(JsonObject obj, String key, float dx, float dy, float dz) {
        JsonArray a = arrOrNull(obj, key);
        if (a == null || a.size() < 3) {
            return new float[] {dx, dy, dz};
        }
        return new float[] {a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()};
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private record BoneDef(
            String name,
            @Nullable String parent,
            float[] pivot,
            float[] rotation,
            boolean mirror,
            @Nullable JsonArray cubes) { }

    private static final class AccumBuffer {
        final int width;
        final int height;
        final float[] sumU;
        final float[] sumV;
        final float[] sumUp;
        final int[] count;

        AccumBuffer(int width, int height) {
            this.width = width;
            this.height = height;
            int n = width * height;
            this.sumU = new float[n];
            this.sumV = new float[n];
            this.sumUp = new float[n];
            this.count = new int[n];
        }

        void add(int x, int y, float u, float v, float up) {
            int idx = y * width + x;
            sumU[idx] += u;
            sumV[idx] += v;
            sumUp[idx] += up;
            count[idx]++;
        }

        FlowMapImage finishWithDilation(int passes) {
            int n = width * height;
            float[] fu = new float[n];
            float[] fv = new float[n];
            float[] up = new float[n];
            boolean[] valid = new boolean[n];
            for (int i = 0; i < n; i++) {
                if (count[i] > 0) {
                    float inv = 1.0f / count[i];
                    fu[i] = sumU[i] * inv;
                    fv[i] = sumV[i] * inv;
                    up[i] = sumUp[i] * inv;
                    valid[i] = true;
                } else {
                    fu[i] = 0.0f;
                    fv[i] = 1.0f; // default downward +V fallback
                    up[i] = 0.5f;
                }
            }

            // Dilate UV seam margins so linear sampling never bleeds fallback pixels across borders
            boolean[] nextValid = new boolean[n];
            float[] nextU = new float[n];
            float[] nextV = new float[n];
            float[] nextUp = new float[n];
            for (int p = 0; p < passes; p++) {
                System.arraycopy(valid, 0, nextValid, 0, n);
                System.arraycopy(fu, 0, nextU, 0, n);
                System.arraycopy(fv, 0, nextV, 0, n);
                System.arraycopy(up, 0, nextUp, 0, n);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int idx = y * width + x;
                        if (valid[idx]) continue;
                        float au = 0, av = 0, aup = 0;
                        int hits = 0;
                        for (int dy = -1; dy <= 1; dy++) {
                            int ny = y + dy;
                            if (ny < 0 || ny >= height) continue;
                            for (int dx = -1; dx <= 1; dx++) {
                                int nx = x + dx;
                                if (nx < 0 || nx >= width) continue;
                                int nIdx = ny * width + nx;
                                if (valid[nIdx]) {
                                    au += fu[nIdx];
                                    av += fv[nIdx];
                                    aup += up[nIdx];
                                    hits++;
                                }
                            }
                        }
                        if (hits > 0) {
                            float inv = 1.0f / hits;
                            nextU[idx] = au * inv;
                            nextV[idx] = av * inv;
                            nextUp[idx] = aup * inv;
                            nextValid[idx] = true;
                        }
                    }
                }
                boolean[] tv = valid; valid = nextValid; nextValid = tv;
                float[] tu = fu; fu = nextU; nextU = tu;
                float[] tv2 = fv; fv = nextV; nextV = tv2;
                float[] tup = up; up = nextUp; nextUp = tup;
            }

            byte[] rgba = new byte[n * 4];
            for (int i = 0; i < n; i++) {
                int r = Math.round(clamp01(fu[i] * 0.5f + 0.5f) * 255.0f);
                int g = Math.round(clamp01(fv[i] * 0.5f + 0.5f) * 255.0f);
                int b = Math.round(clamp01(up[i]) * 255.0f);
                int o = i * 4;
                rgba[o] = (byte) r;
                rgba[o + 1] = (byte) g;
                rgba[o + 2] = (byte) b;
                rgba[o + 3] = (byte) 255;
            }
            return new FlowMapImage(width, height, rgba);
        }
    }

    /** Minimal immutable 4x4 row-major transform matrix. */
    private static final class Mat4 {
        static final Mat4 IDENTITY = new Mat4(new float[] {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        });
        final float[] m;

        Mat4(float[] m) {
            this.m = m;
        }

        static Mat4 translate(float tx, float ty, float tz) {
            return new Mat4(new float[] {
                    1, 0, 0, tx,
                    0, 1, 0, ty,
                    0, 0, 1, tz,
                    0, 0, 0, 1
            });
        }

        static Mat4 rotX(float rad) {
            float c = (float) Math.cos(rad), s = (float) Math.sin(rad);
            return new Mat4(new float[] {
                    1, 0, 0, 0,
                    0, c, -s, 0,
                    0, s, c, 0,
                    0, 0, 0, 1
            });
        }

        static Mat4 rotY(float rad) {
            float c = (float) Math.cos(rad), s = (float) Math.sin(rad);
            return new Mat4(new float[] {
                    c, 0, s, 0,
                    0, 1, 0, 0,
                    -s, 0, c, 0,
                    0, 0, 0, 1
            });
        }

        static Mat4 rotZ(float rad) {
            float c = (float) Math.cos(rad), s = (float) Math.sin(rad);
            return new Mat4(new float[] {
                    c, -s, 0, 0,
                    s, c, 0, 0,
                    0, 0, 1, 0,
                    0, 0, 0, 1
            });
        }

        Mat4 mul(Mat4 o) {
            float[] r = new float[16];
            for (int row = 0; row < 4; row++) {
                int r4 = row * 4;
                for (int col = 0; col < 4; col++) {
                    r[r4 + col] = m[r4] * o.m[col]
                            + m[r4 + 1] * o.m[4 + col]
                            + m[r4 + 2] * o.m[8 + col]
                            + m[r4 + 3] * o.m[12 + col];
                }
            }
            return new Mat4(r);
        }

        void transformPoint(float x, float y, float z, float[] out) {
            out[0] = m[0] * x + m[1] * y + m[2] * z + m[3];
            out[1] = m[4] * x + m[5] * y + m[6] * z + m[7];
            out[2] = m[8] * x + m[9] * y + m[10] * z + m[11];
        }
    }
}
