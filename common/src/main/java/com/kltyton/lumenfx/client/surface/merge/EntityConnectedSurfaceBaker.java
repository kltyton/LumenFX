package com.kltyton.lumenfx.client.surface.merge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Pure-Java topological connected-block surface merger &amp; continuous LabPBR 1.3 tangent-space
 * normal baker for multi-cube Bedrock models ({@code .geo.json}) and arbitrary triangle meshes.
 *
 * <p>When a resource pack or mod developer enables {@code block_merge}, visually adjacent cubes
 * belonging to the same bone or limb bone chain (such as multi-cube sleeves, stockings, pleated
 * skirts, or stacked hair locks) are clustered via Union-Find spatial connectivity while respecting
 * material-zone boundaries (e.g. skin vs sleeve, stocking vs shoe). Within each merged component:
 * <ol>
 *   <li>Shared corners and T-junction contacts across touching/overlapping cubes are welded via
 *       area-weighted normal averaging within {@code maxAngleDegrees}.</li>
 *   <li>A single unified principal axis &amp; radial centerline is fitted across the entire merged
 *       component so stacked limb/sleeve cubes share one continuous cylindrical normal field.</li>
 *   <li>The unified smooth world normal is encoded into each face's exact UV tangent frame
 *       ({@code T, B, N} via the UV Jacobian, automatically supporting mirrored &amp; rotated UVs),
 *       mathematically cancelling inter-block geometric angle steps across adjacent cubes.</li>
 *   <li>A 4-pass UV-island edge dilation prevents {@code GL_LINEAR} bleeding at atlas borders.</li>
 * </ol></p>
 */
public final class EntityConnectedSurfaceBaker {
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final int DEFAULT_MAX_DIMENSION = 512;

    private static final Set<String> HUB_BONE_NAMES = Set.of(
            "root", "all", "allbody", "mallbody", "body", "upbody", "upperbody", "mupperbody",
            "downbody", "lowerbody", "arm", "arms", "leg", "legs", "waist", "hips", "pelvis", "torso"
    );

    private EntityConnectedSurfaceBaker() { }

    /** Row-major top-down RGBA8 LabPBR 1.3 tangent-space normal map + topology diagnostics. */
    public record BakedNormalMap(
            int width,
            int height,
            byte[] rgba,
            int componentCount,
            int mergedCubeCount,
            int weldedVertexCount) {
        public BakedNormalMap {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Invalid baked normal dimensions: " + width + "x" + height);
            }
            if (rgba == null || rgba.length != width * height * 4) {
                throw new IllegalArgumentException("RGBA byte buffer length mismatch");
            }
        }

        public float sampleNx(int x, int y) {
            int idx = (clampIdx(y, height) * width + clampIdx(x, width)) * 4;
            return ((rgba[idx] & 0xFF) / 255.0f) * 2.0f - 1.0f;
        }

        public float sampleNy(int x, int y) {
            int idx = (clampIdx(y, height) * width + clampIdx(x, width)) * 4;
            return ((rgba[idx + 1] & 0xFF) / 255.0f) * 2.0f - 1.0f;
        }

        private static int clampIdx(int v, int max) {
            return Math.max(0, Math.min(max - 1, v));
        }
    }

    /** Convenience overload without a material-zone image. */
    public static @Nullable BakedNormalMap bakeBedrockMergedNormals(
            String geoJson,
            SurfaceBlockMergeSpec spec,
            int maxDimension) {
        return bakeBedrockMergedNormals(geoJson, spec, null, 0, 0, maxDimension);
    }

    /**
     * Parses a Bedrock {@code .geo.json} string, clusters spatially connected cubes under the
     * configured bone scope and optional material-zone map, welds cross-cube smooth normals, and
     * bakes a LabPBR 1.3 tangent-space normal map.
     */
    public static @Nullable BakedNormalMap bakeBedrockMergedNormals(
            String geoJson,
            SurfaceBlockMergeSpec spec,
            @Nullable byte[] zoneRgba,
            int zoneW,
            int zoneH,
            int maxDimension) {
        if (geoJson == null || geoJson.isBlank()) {
            return null;
        }
        JsonElement el = JsonParser.parseString(geoJson);
        if (!el.isJsonObject()) {
            return null;
        }
        return bakeBedrockMergedNormals(el.getAsJsonObject(), spec, zoneRgba, zoneW, zoneH, maxDimension);
    }

    public static @Nullable BakedNormalMap bakeBedrockMergedNormals(
            JsonObject root,
            SurfaceBlockMergeSpec spec,
            @Nullable byte[] zoneRgba,
            int zoneW,
            int zoneH,
            int maxDimension) {
        SurfaceBlockMergeSpec effectiveSpec = spec != null ? spec : SurfaceBlockMergeSpec.DEFAULT;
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
        // The upper limit applies to the normal atlas. Preserve the authored UV aspect
        // ratio and give narrow UV islands more than one sample across their curved face.
        float rasterScale = Math.min(4.0f, (float)limit / Math.max(texW, texH));
        int outW = Math.max(1, Math.round(texW * rasterScale));
        int outH = Math.max(1, Math.round(texH * rasterScale));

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
            bonesByName.put(name, new BoneDef(
                    name,
                    strOr(b, "parent", null),
                    vec3Or(b, "pivot", 0, 0, 0),
                    vec3Or(b, "rotation", 0, 0, 0),
                    boolOr(b, "mirror", false),
                    arrOrNull(b, "cubes")));
        }

        Map<String, Mat4> worldMatrices = new HashMap<>(bonesByName.size() * 2);
        for (BoneDef bone : bonesByName.values()) {
            resolveBoneMatrix(bone, bonesByName, worldMatrices, 0);
        }

        float invTexW = 1.0f / texW;
        float invTexH = 1.0f / texH;
        boolean useZones = effectiveSpec.respectMaterialZones()
                && zoneRgba != null && zoneW > 0 && zoneH > 0
                && zoneRgba.length >= (long)zoneW * zoneH * 4;

        List<CubeInstance> cubes = new ArrayList<>();
        for (BoneDef bone : bonesByName.values()) {
            if (bone.cubes == null || bone.cubes.isEmpty()) continue;
            Mat4 boneMat = worldMatrices.get(bone.name);
            if (boneMat == null) continue;
            boolean eligible = effectiveSpec.isBoneEligible(bone.name);
            SurfaceMaterialZones materials = useZones ? new SurfaceMaterialZones(zoneRgba, zoneW, zoneH,
                    effectiveSpec.surfaceIdsForBone(bone.name)) : null;
            for (JsonElement cubeEl : bone.cubes) {
                if (!cubeEl.isJsonObject()) continue;
                CubeInstance inst = extractBedrockCube(
                        cubeEl.getAsJsonObject(), bone, boneMat, invTexW, invTexH,
                        eligible);
                if (inst == null) continue;
                if (materials == null) {
                    cubes.add(inst);
                } else {
                    inst.addSurfaceParts(cubes, materials);
                }
            }
        }
        if (cubes.isEmpty()) {
            return null;
        }

        // 1. Cluster eligible spatially connected cubes via Union-Find
        int nCubes = cubes.size();
        UnionFind uf = new UnionFind(nCubes);
        float tol = effectiveSpec.mergeTolerance();
        for (int i = 0; i < nCubes; i++) {
            CubeInstance a = cubes.get(i);
            if (!a.eligible) continue;
            for (int j = i + 1; j < nCubes; j++) {
                CubeInstance b = cubes.get(j);
                if (!b.eligible) continue;
                if (useZones && a.materialClass >= 0 && b.materialClass >= 0 && a.materialClass != b.materialClass) {
                    continue;
                }
                if (!a.boundsTouch(b, tol)) {
                    continue;
                }
                boolean authoredSurface = a.materialClass >= 256 && a.materialClass == b.materialClass;
                if (!authoredSurface && !bonesCanMerge(a.boneName, b.boneName, bonesByName, effectiveSpec)) {
                    continue;
                }
                if (cubesSpatiallyTouch(a, b, tol)) {
                    uf.union(i, j);
                }
            }
        }

        Map<Integer, List<CubeInstance>> components = new LinkedHashMap<>();
        for (int i = 0; i < nCubes; i++) {
            components.computeIfAbsent(uf.find(i), k -> new ArrayList<>()).add(cubes.get(i));
        }

        // 2. Per connected component: weld cross-cube corner/T-junction normals + fit unified limb curvature axis
        float cosMaxAngle = (float) Math.cos(effectiveSpec.maxAngleDegrees() * DEG_TO_RAD);
        float curvature = effectiveSpec.surfaceCurvature();
        NormalAccumBuffer accum = new NormalAccumBuffer(outW, outH);
        Set<float[][]> mergedCubes = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        int weldedVertexCount = 0;

        for (List<CubeInstance> comp : components.values()) {
            if (comp.size() > 1) {
                for (CubeInstance cube : comp) mergedCubes.add(cube.corners);
            }
            List<FaceQuad> compFaces = new ArrayList<>(comp.size() * 6);
            float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (CubeInstance c : comp) {
                minX = Math.min(minX, c.minX);
                minY = Math.min(minY, c.minY);
                minZ = Math.min(minZ, c.minZ);
                maxX = Math.max(maxX, c.maxX);
                maxY = Math.max(maxY, c.maxY);
                maxZ = Math.max(maxZ, c.maxZ);
                compFaces.addAll(c.faces);
            }

            // Principal axis of the merged component (for stacked limbs, sleeves, stockings, hair locks)
            float extX = maxX - minX;
            float extY = maxY - minY;
            float extZ = maxZ - minZ;
            int axisIdx = (extY >= extX && extY >= extZ) ? 1 : (extX >= extZ ? 0 : 2);
            float longest = Math.max(extX, Math.max(extY, extZ));
            float second = extX + extY + extZ - longest - Math.min(extX, Math.min(extY, extZ));
            // Compact shells (shoe toes, buckles, facial panels) have no distinct limb axis.
            // They keep corner welding while elongated garments acquire the fitted radial field.
            float limbWeight = clamp01((longest / Math.max(second, 0.01f) - 1.04f) / 0.48f);
            boolean shape = limbWeight * curvature > 1e-3f && comp.get(0).eligible
                    && (extX >= 1.5f || extY >= 1.8f || extZ >= 1.5f);
            ConnectedLimbSection section = shape ? new ConnectedLimbSection(
                    comp.stream().map(c -> c.corners).toList(), axisIdx, curvature * limbWeight) : null;

            float weldTolSq = tol * tol;
            for (FaceQuad f : compFaces) {
                float[][] smoothCornerN = new float[4][3];
                boolean rounded = section != null && section.isSide(f.normal)
                        && (!useZones || f.materialClass == comp.get(0).materialClass);

                for (int vi = 0; vi < 4; vi++) {
                    float[] p = f.pos[vi];
                    float wx = f.normal[0] * f.area;
                    float wy = f.normal[1] * f.area;
                    float wz = f.normal[2] * f.area;
                    int contributors = 1;

                    if (comp.size() > 1 || f.eligible) {
                        for (FaceQuad other : compFaces) {
                            if (other == f) continue;
                            if (useZones && f.materialClass >= 0 && other.materialClass >= 0 && f.materialClass != other.materialClass) {
                                continue;
                            }
                            float cosA = dot3(f.normal, other.normal);
                            if (cosA < cosMaxAngle) {
                                continue;
                            }
                            float dSq = pointToQuadApproxDistSq(p, other);
                            if (dSq <= weldTolSq) {
                                float proximityW = 1.0f / (1.0f + dSq * 4.0f);
                                float weight = other.area * proximityW;
                                wx += other.normal[0] * weight;
                                wy += other.normal[1] * weight;
                                wz += other.normal[2] * weight;
                                contributors++;
                            }
                        }
                    }

                    if (contributors > 1) {
                        weldedVertexCount++;
                    }
                    smoothCornerN[vi] = normalize3(wx, wy, wz, f.normal);
                }

                rasterizeQuadMergedNormal(f, smoothCornerN, rounded ? section : null, accum);
            }
        }

        byte[] rgba = accum.finishWithDilation(4);
        return new BakedNormalMap(outW, outH, rgba, components.size(), mergedCubes.size(), weldedVertexCount);
    }

    /**
     * Phase 3 arbitrary triangle-mesh connected-surface normal welder &amp; LabPBR tangent-space baker.
     * Welds normals across vertices within {@code spec.mergeTolerance()} sharing a bone ID (when
     * {@code boneIds != null} and {@code scope == SAME_BONE}) and within {@code maxAngleDegrees}.
     */
    public static BakedNormalMap bakeTriangleMeshMergedNormals(
            float[] positions,
            float[] uvs,
            int[] indices,
            @Nullable int[] boneIds,
            SurfaceBlockMergeSpec spec,
            int width,
            int height) {
        if (positions == null || uvs == null || indices == null) {
            throw new IllegalArgumentException("Mesh arrays must not be null");
        }
        if (indices.length % 3 != 0) {
            throw new IllegalArgumentException("Triangle index count must be divisible by 3");
        }
        SurfaceBlockMergeSpec effectiveSpec = spec != null ? spec : SurfaceBlockMergeSpec.DEFAULT;
        int vertCount = Math.min(positions.length / 3, uvs.length / 2);
        int triCount = indices.length / 3;

        float[][] triN = new float[triCount][3];
        float[] triArea = new float[triCount];
        boolean[] triValid = new boolean[triCount];
        for (int t = 0; t < triCount; t++) {
            int i0 = indices[t * 3], i1 = indices[t * 3 + 1], i2 = indices[t * 3 + 2];
            if (i0 < 0 || i1 < 0 || i2 < 0 || i0 >= vertCount || i1 >= vertCount || i2 >= vertCount) {
                continue;
            }
            float e1x = positions[i1 * 3] - positions[i0 * 3];
            float e1y = positions[i1 * 3 + 1] - positions[i0 * 3 + 1];
            float e1z = positions[i1 * 3 + 2] - positions[i0 * 3 + 2];
            float e2x = positions[i2 * 3] - positions[i0 * 3];
            float e2y = positions[i2 * 3 + 1] - positions[i0 * 3 + 1];
            float e2z = positions[i2 * 3 + 2] - positions[i0 * 3 + 2];
            float cx = e1y * e2z - e1z * e2y;
            float cy = e1z * e2x - e1x * e2z;
            float cz = e1x * e2y - e1y * e2x;
            float len = (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
            if (len < 1e-6f) continue;
            triN[t][0] = cx / len;
            triN[t][1] = cy / len;
            triN[t][2] = cz / len;
            triArea[t] = 0.5f * len;
            triValid[t] = true;
        }

        // Spatial grid for O(N) proximity welding across seam-split UV vertices
        float tol = effectiveSpec.mergeTolerance();
        float tolSq = tol * tol;
        float invCell = 1.0f / Math.max(tol, 0.05f);
        float cosMax = (float) Math.cos(effectiveSpec.maxAngleDegrees() * DEG_TO_RAD);
        boolean checkBone = boneIds != null && boneIds.length >= vertCount
                && effectiveSpec.scope() == SurfaceBlockMergeSpec.Scope.SAME_BONE;

        Map<Long, List<Integer>> grid = new HashMap<>(triCount * 3);
        for (int t = 0; t < triCount; t++) {
            if (!triValid[t]) continue;
            for (int k = 0; k < 3; k++) {
                int vi = indices[t * 3 + k];
                long key = cellKey(
                        (int) Math.floor(positions[vi * 3] * invCell),
                        (int) Math.floor(positions[vi * 3 + 1] * invCell),
                        (int) Math.floor(positions[vi * 3 + 2] * invCell));
                grid.computeIfAbsent(key, unused -> new ArrayList<>(4)).add(t * 3 + k);
            }
        }

        NormalAccumBuffer accum = new NormalAccumBuffer(width, height);
        int welded = 0;
        for (int t = 0; t < triCount; t++) {
            if (!triValid[t]) continue;
            int i0 = indices[t * 3], i1 = indices[t * 3 + 1], i2 = indices[t * 3 + 2];
            float[][] cornerSmooth = new float[3][3];
            for (int k = 0; k < 3; k++) {
                int vi = indices[t * 3 + k];
                float px = positions[vi * 3], py = positions[vi * 3 + 1], pz = positions[vi * 3 + 2];
                int cx = (int) Math.floor(px * invCell);
                int cy = (int) Math.floor(py * invCell);
                int cz = (int) Math.floor(pz * invCell);
                float sx = triN[t][0] * triArea[t];
                float sy = triN[t][1] * triArea[t];
                float sz = triN[t][2] * triArea[t];
                int hits = 1;
                int myBone = checkBone ? boneIds[vi] : 0;

                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            List<Integer> bucket = grid.get(cellKey(cx + dx, cy + dy, cz + dz));
                            if (bucket == null) continue;
                            for (int ref : bucket) {
                                int ot = ref / 3;
                                if (ot == t || !triValid[ot]) continue;
                                int ovi = indices[ref];
                                if (checkBone && boneIds[ovi] != myBone) continue;
                                float ddx = positions[ovi * 3] - px;
                                float ddy = positions[ovi * 3 + 1] - py;
                                float ddz = positions[ovi * 3 + 2] - pz;
                                if (ddx * ddx + ddy * ddy + ddz * ddz > tolSq) continue;
                                if (dot3(triN[t], triN[ot]) < cosMax) continue;
                                sx += triN[ot][0] * triArea[ot];
                                sy += triN[ot][1] * triArea[ot];
                                sz += triN[ot][2] * triArea[ot];
                                hits++;
                            }
                        }
                    }
                }
                if (hits > 1) welded++;
                cornerSmooth[k] = normalize3(sx, sy, sz, triN[t]);
            }

            rasterizeTriangleMergedNormal(
                    positions[i0 * 3], positions[i0 * 3 + 1], positions[i0 * 3 + 2],
                    positions[i1 * 3], positions[i1 * 3 + 1], positions[i1 * 3 + 2],
                    positions[i2 * 3], positions[i2 * 3 + 1], positions[i2 * 3 + 2],
                    uvs[i0 * 2], uvs[i0 * 2 + 1],
                    uvs[i1 * 2], uvs[i1 * 2 + 1],
                    uvs[i2 * 2], uvs[i2 * 2 + 1],
                    triN[t], cornerSmooth[0], cornerSmooth[1], cornerSmooth[2], null, -1, null, accum);
        }

        byte[] rgba = accum.finishWithDilation(4);
        return new BakedNormalMap(width, height, rgba, 1, triCount, welded);
    }

    private static boolean bonesCanMerge(
            String boneA,
            String boneB,
            Map<String, BoneDef> bones,
            SurfaceBlockMergeSpec spec) {
        if (spec.areExplicitlyGrouped(boneA, boneB)) {
            return true;
        }
        return switch (spec.scope()) {
            case SAME_BONE -> boneA.equals(boneB);
            case ALL_CONNECTED -> true;
            case BONE_CHAIN -> boneA.equals(boneB) || shareLimbBoneChain(boneA, boneB, bones);
        };
    }

    /**
     * Checks whether two bones belong to the same local limb/garment subtree (direct parent-child
     * chain OR cousins under a non-hub limb bone within 2 hops, matching YSM/GeckoLib limb rigs
     * such as RightArm -> {yf_Right_3, RightForeArm -> yf_Right_4}).
     */
    private static boolean shareLimbBoneChain(String boneA, String boneB, Map<String, BoneDef> bones) {
        Map<String, Integer> ancA = collectNonHubAncestors(boneA, bones, 3);
        String cur = boneB;
        for (int depthB = 0; depthB <= 3 && cur != null; depthB++) {
            Integer depthA = ancA.get(cur);
            if (depthA != null) {
                // Direct lineage (depthA == 0 or depthB == 0) or close limb subtree (both <= 2 hops to shared non-hub bone)
                if (depthA == 0 || depthB == 0 || (depthA <= 2 && depthB <= 2)) {
                    return true;
                }
            }
            if (isHubBone(cur)) {
                break;
            }
            BoneDef def = bones.get(cur);
            cur = def != null ? def.parent : null;
        }
        return false;
    }

    private static Map<String, Integer> collectNonHubAncestors(String boneName, Map<String, BoneDef> bones, int maxDepth) {
        Map<String, Integer> map = new HashMap<>(6);
        String cur = boneName;
        for (int d = 0; d <= maxDepth && cur != null; d++) {
            if (isHubBone(cur)) break;
            map.put(cur, d);
            BoneDef def = bones.get(cur);
            cur = def != null ? def.parent : null;
        }
        return map;
    }

    private static boolean isHubBone(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return HUB_BONE_NAMES.contains(lower);
    }

    private static boolean cubesSpatiallyTouch(CubeInstance a, CubeInstance b, float tol) {
        float tolSq = tol * tol;
        // Exact corner-to-face / corner-to-corner proximity check catches both shared corners and T-junctions
        for (float[] pa : a.corners) {
            if (pointInsideExpandedAabb(pa, b, tol)) {
                for (FaceQuad fb : b.faces) {
                    if (pointToQuadApproxDistSq(pa, fb) <= tolSq) {
                        return true;
                    }
                }
            }
        }
        for (float[] pb : b.corners) {
            if (pointInsideExpandedAabb(pb, a, tol)) {
                for (FaceQuad fa : a.faces) {
                    if (pointToQuadApproxDistSq(pb, fa) <= tolSq) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean pointInsideExpandedAabb(float[] p, CubeInstance c, float tol) {
        return p[0] >= c.minX - tol && p[0] <= c.maxX + tol
                && p[1] >= c.minY - tol && p[1] <= c.maxY + tol
                && p[2] >= c.minZ - tol && p[2] <= c.maxZ + tol;
    }

    /**
     * Squared distance from 3D point {@code p} to the quad plane clamped to its local rectangle bounds
     * (handles both coincident corners and T-junctions where a narrower cube touches a wider cube face).
     */
    private static float pointToQuadApproxDistSq(float[] p, FaceQuad q) {
        float dx = p[0] - q.center[0];
        float dy = p[1] - q.center[1];
        float dz = p[2] - q.center[2];
        float distPlane = dx * q.normal[0] + dy * q.normal[1] + dz * q.normal[2];
        float projU = dx * q.uAxis[0] + dy * q.uAxis[1] + dz * q.uAxis[2];
        float projV = dx * q.vAxis[0] + dy * q.vAxis[1] + dz * q.vAxis[2];
        float clampU = Math.max(-q.halfU, Math.min(q.halfU, projU));
        float clampV = Math.max(-q.halfV, Math.min(q.halfV, projV));
        float du = projU - clampU;
        float dv = projV - clampV;
        return distPlane * distPlane + du * du + dv * dv;
    }

    private static @Nullable CubeInstance extractBedrockCube(
            JsonObject cube,
            BoneDef bone,
            Mat4 boneMat,
            float invTexW,
            float invTexH,
            boolean eligible) {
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

        float ox = -(origin[0] + size[0]);
        float oy = origin[1];
        float oz = origin[2];
        float x0 = ox - inflate, x1 = ox + size[0] + inflate;
        float y0 = oy - inflate, y1 = oy + size[1] + inflate;
        float z0 = oz - inflate, z1 = oz + size[2] + inflate;

        float[][] c = new float[8][3];
        mat.transformPoint(x0, y0, z0, c[0]);
        mat.transformPoint(x1, y0, z0, c[1]);
        mat.transformPoint(x1, y1, z0, c[2]);
        mat.transformPoint(x0, y1, z0, c[3]);
        mat.transformPoint(x0, y0, z1, c[4]);
        mat.transformPoint(x1, y0, z1, c[5]);
        mat.transformPoint(x1, y1, z1, c[6]);
        mat.transformPoint(x0, y1, z1, c[7]);

        JsonElement uvEl = cube.get("uv");
        if (uvEl == null || uvEl.isJsonNull()) {
            return null;
        }

        List<FaceQuad> faces = new ArrayList<>(6);
        if (uvEl.isJsonArray()) {
            JsonArray arr = uvEl.getAsJsonArray();
            if (arr.size() < 2) return null;
            float u = arr.get(0).getAsFloat();
            float v = arr.get(1).getAsFloat();
            float dx = (float) Math.floor(size[0]);
            float dy = (float) Math.floor(size[1]);
            float dz = (float) Math.floor(size[2]);

            addBoxFace(faces, c[3], c[2], c[1], c[0], u + dz, v + dz, dx, dy, mirror, invTexW, invTexH, eligible);
            addBoxFace(faces, c[6], c[7], c[4], c[5], u + dz + dx + dz, v + dz, dx, dy, mirror, invTexW, invTexH, eligible);
            addBoxFace(faces, mirror ? c[7] : c[2], mirror ? c[3] : c[6], mirror ? c[0] : c[5], mirror ? c[4] : c[1],
                    u, v + dz, dz, dy, mirror, invTexW, invTexH, eligible);
            addBoxFace(faces, mirror ? c[2] : c[7], mirror ? c[6] : c[3], mirror ? c[5] : c[0], mirror ? c[1] : c[4],
                    u + dz + dx, v + dz, dz, dy, mirror, invTexW, invTexH, eligible);
            addBoxFace(faces, c[7], c[6], c[2], c[3], u + dz, v, dx, dz, mirror, invTexW, invTexH, eligible);
            addBoxFace(faces, c[0], c[1], c[5], c[4], u + dz + dx, v, dx, dz, mirror, invTexW, invTexH, eligible);
        } else if (uvEl.isJsonObject()) {
            JsonObject fObj = uvEl.getAsJsonObject();
            addPerFace(faces, fObj, "north", c[3], c[2], c[1], c[0], invTexW, invTexH, eligible);
            addPerFace(faces, fObj, "south", c[6], c[7], c[4], c[5], invTexW, invTexH, eligible);
            addPerFace(faces, fObj, "west",  c[2], c[6], c[5], c[1], invTexW, invTexH, eligible);
            addPerFace(faces, fObj, "east",  c[7], c[3], c[0], c[4], invTexW, invTexH, eligible);
            addPerFace(faces, fObj, "up",    c[7], c[6], c[2], c[3], invTexW, invTexH, eligible);
            addPerFace(faces, fObj, "down",  c[0], c[1], c[5], c[4], invTexW, invTexH, eligible);
        }

        if (faces.isEmpty()) {
            return null;
        }
        return new CubeInstance(bone.name, c, faces, eligible, -1);
    }

    private static void addBoxFace(
            List<FaceQuad> out,
            float[] tl, float[] tr, float[] br, float[] bl,
            float u, float v, float uw, float vh,
            boolean mirror, float invTexW, float invTexH,
            boolean eligible) {
        if (Math.abs(uw) < 1e-4f || Math.abs(vh) < 1e-4f) return;
        float u0 = (mirror ? u + uw : u) * invTexW;
        float u1 = (mirror ? u : u + uw) * invTexW;
        float v0 = v * invTexH;
        float v1 = (v + vh) * invTexH;
        FaceQuad fq = buildFaceQuad(tl, tr, br, bl, u0, v0, u1, v0, u1, v1, u0, v1, eligible);
        if (fq != null) out.add(fq);
    }

    private static void addPerFace(
            List<FaceQuad> out,
            JsonObject faces, String name,
            float[] tl, float[] tr, float[] br, float[] bl,
            float invTexW, float invTexH,
            boolean eligible) {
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
        float[][] cornerUvs = {{u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}};
        int rot = ((intOr(f, "uv_rotation", 0) % 360) + 360) % 360;
        int shift = (rot / 90) & 3;
        float[] c0 = cornerUvs[(4 - shift) & 3];
        float[] c1 = cornerUvs[(5 - shift) & 3];
        float[] c2 = cornerUvs[(6 - shift) & 3];
        float[] c3 = cornerUvs[(7 - shift) & 3];
        FaceQuad fq = buildFaceQuad(tl, tr, br, bl, c1[0], c1[1], c0[0], c0[1], c3[0], c3[1], c2[0], c2[1],
                eligible);
        if (fq != null) out.add(fq);
    }

    private static @Nullable FaceQuad buildFaceQuad(
            float[] p0, float[] p1, float[] p2, float[] p3,
            float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3,
            boolean eligible) {
        float e1x = p1[0] - p0[0], e1y = p1[1] - p0[1], e1z = p1[2] - p0[2];
        float e2x = p3[0] - p0[0], e2y = p3[1] - p0[1], e2z = p3[2] - p0[2];
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float area = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (area < 1e-5f) {
            return null;
        }
        float[] normal = {nx / area, ny / area, nz / area};
        float e1Len = (float) Math.sqrt(e1x * e1x + e1y * e1y + e1z * e1z);
        float e2Len = (float) Math.sqrt(e2x * e2x + e2y * e2y + e2z * e2z);
        if (e1Len < 1e-5f || e2Len < 1e-5f) {
            return null;
        }
        float[] uAxis = {e1x / e1Len, e1y / e1Len, e1z / e1Len};
        float[] vAxis = {e2x / e2Len, e2y / e2Len, e2z / e2Len};
        float[] center = {
                0.25f * (p0[0] + p1[0] + p2[0] + p3[0]),
                0.25f * (p0[1] + p1[1] + p2[1] + p3[1]),
                0.25f * (p0[2] + p1[2] + p2[2] + p3[2])
        };

        return new FaceQuad(
                new float[][]{p0, p1, p2, p3},
                new float[][]{{u0, v0}, {u1, v1}, {u2, v2}, {u3, v3}},
                normal, center, uAxis, vAxis, 0.5f * e1Len, 0.5f * e2Len, area, eligible, -1, null);
    }

    /** Rasterizes the physical surface on the original quad UVs, retaining painted material edges. */
    private static void rasterizeQuadMergedNormal(FaceQuad f, float[][] smoothN, @Nullable ConnectedLimbSection section, NormalAccumBuffer accum) {
        rasterizeTriangleMergedNormal(
                f.pos[0][0], f.pos[0][1], f.pos[0][2],
                f.pos[1][0], f.pos[1][1], f.pos[1][2],
                f.pos[2][0], f.pos[2][1], f.pos[2][2],
                f.uv[0][0], f.uv[0][1], f.uv[1][0], f.uv[1][1], f.uv[2][0], f.uv[2][1],
                f.normal, smoothN[0], smoothN[1], smoothN[2], section, f.materialClass, f.zones, accum);
        rasterizeTriangleMergedNormal(
                f.pos[0][0], f.pos[0][1], f.pos[0][2],
                f.pos[2][0], f.pos[2][1], f.pos[2][2],
                f.pos[3][0], f.pos[3][1], f.pos[3][2],
                f.uv[0][0], f.uv[0][1], f.uv[2][0], f.uv[2][1], f.uv[3][0], f.uv[3][1],
                f.normal, smoothN[0], smoothN[2], smoothN[3], section, f.materialClass, f.zones, accum);
    }

    /**
     * Computes exact UV-aligned tangent frame {@code (T, B, N)} via the UV Jacobian (automatically
     * handling mirrored/rotated UVs) and rasterizes the barycentrically interpolated merged world
     * normal encoded into LabPBR 1.3 tangent space.
     */
    private static void rasterizeTriangleMergedNormal(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float u0, float v0, float u1, float v1, float u2, float v2,
            float[] faceN,
            float[] sN0, float[] sN1, float[] sN2,
            @Nullable ConnectedLimbSection section, int faceMaterial, @Nullable SurfaceMaterialZones zones, NormalAccumBuffer accum) {
        float e1x = x1 - x0, e1y = y1 - y0, e1z = z1 - z0;
        float e2x = x2 - x0, e2y = y2 - y0, e2z = z2 - z0;
        float du1 = u1 - u0, dv1 = v1 - v0;
        float du2 = u2 - u0, dv2 = v2 - v0;
        float detUv = du1 * dv2 - du2 * dv1;
        if (Math.abs(detUv) < 1e-10f) {
            return;
        }
        float invDet = 1.0f / detUv;
        float rawTx = (e1x * dv2 - e2x * dv1) * invDet;
        float rawTy = (e1y * dv2 - e2y * dv1) * invDet;
        float rawTz = (e1z * dv2 - e2z * dv1) * invDet;
        float rawBx = (e2x * du1 - e1x * du2) * invDet;
        float rawBy = (e2y * du1 - e1y * du2) * invDet;
        float rawBz = (e2z * du1 - e1z * du2) * invDet;

        // Orthonormalize T (+U) and B (+V) against geometric outward face normal N
        float tDotN = rawTx * faceN[0] + rawTy * faceN[1] + rawTz * faceN[2];
        float[] T = normalize3(rawTx - tDotN * faceN[0], rawTy - tDotN * faceN[1], rawTz - tDotN * faceN[2], new float[]{1, 0, 0});
        float bDotN = rawBx * faceN[0] + rawBy * faceN[1] + rawBz * faceN[2];
        float[] B = normalize3(rawBx - bDotN * faceN[0], rawBy - bDotN * faceN[1], rawBz - bDotN * faceN[2], new float[]{0, -1, 0});

        float px0 = u0 * accum.width, py0 = v0 * accum.height;
        float px1 = u1 * accum.width, py1 = v1 * accum.height;
        float px2 = u2 * accum.width, py2 = v2 * accum.height;

        int minX = Math.max(0, (int) Math.floor(Math.min(px0, Math.min(px1, px2))));
        int maxX = Math.min(accum.width - 1, (int) Math.ceil(Math.max(px0, Math.max(px1, px2))) - 1);
        int minY = Math.max(0, (int) Math.floor(Math.min(py0, Math.min(py1, py2))));
        int maxY = Math.min(accum.height - 1, (int) Math.ceil(Math.max(py0, Math.max(py1, py2))) - 1);
        if (maxX < minX || maxY < minY) {
            return;
        }

        float area2 = edgeFn(px0, py0, px1, py1, px2, py2);
        if (Math.abs(area2) < 1e-6f) {
            return;
        }
        float sign = area2 > 0.0f ? 1.0f : -1.0f;
        float invArea2 = 1.0f / area2;

        for (int y = minY; y <= maxY; y++) {
            float cy = y + 0.5f;
            for (int x = minX; x <= maxX; x++) {
                float cx = x + 0.5f;
                float e0 = edgeFn(px1, py1, px2, py2, cx, cy);
                float e1 = edgeFn(px2, py2, px0, py0, cx, cy);
                float e2 = edgeFn(px0, py0, px1, py1, cx, cy);
                if (e0 * sign < -1e-4f || e1 * sign < -1e-4f || e2 * sign < -1e-4f) {
                    continue;
                }
                if (zones != null && zones.at(cx / accum.width, cy / accum.height) != faceMaterial) continue;
                float w0 = clamp01(e0 * invArea2);
                float w1 = clamp01(e1 * invArea2);
                float w2 = clamp01(e2 * invArea2);
                float sx = w0 * sN0[0] + w1 * sN1[0] + w2 * sN2[0];
                float sy = w0 * sN0[1] + w1 * sN1[1] + w2 * sN2[1];
                float sz = w0 * sN0[2] + w1 * sN1[2] + w2 * sN2[2];
                float[] S = normalize3(sx, sy, sz, faceN);
                if (section != null) {
                    section.shape(w0*x0 + w1*x1 + w2*x2, w0*y0 + w1*y1 + w2*y2,
                            w0*z0 + w1*z1 + w2*z2, faceN, S);
                }

                float tx = S[0] * T[0] + S[1] * T[1] + S[2] * T[2];
                float ty = S[0] * B[0] + S[1] * B[1] + S[2] * B[2];
                float tz = Math.max(0.22f, S[0] * faceN[0] + S[1] * faceN[1] + S[2] * faceN[2]);
                float len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
                accum.add(x, y, tx / len, ty / len, tz / len);
            }
        }
    }

    private static float edgeFn(float ax, float ay, float bx, float by, float px, float py) {
        return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
    }

    private static long cellKey(int x, int y, int z) {
        return (((long) x & 0x1FFFFFL) << 42) | (((long) y & 0x1FFFFFL) << 21) | ((long) z & 0x1FFFFFL);
    }

    private static float dot3(float[] a, float[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static float[] normalize3(float x, float y, float z, float[] fallback) {
        float len = (float) Math.sqrt(x * x + y * y + z * z);
        if (len < 1e-6f) {
            return new float[]{fallback[0], fallback[1], fallback[2]};
        }
        return new float[]{x / len, y / len, z / len};
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private static Mat4 resolveBoneMatrix(BoneDef bone, Map<String, BoneDef> bones, Map<String, Mat4> cache, int depth) {
        Mat4 existing = cache.get(bone.name);
        if (existing != null) return existing;
        Mat4 parentMat = Mat4.identity();
        if (bone.parent != null && depth < 64) {
            BoneDef parent = bones.get(bone.parent);
            if (parent != null) {
                parentMat = resolveBoneMatrix(parent, bones, cache, depth + 1);
            }
        }
        Mat4 local = bedrockPivotRotation(bone.pivot, bone.rotation);
        Mat4 world = parentMat.mul(local);
        cache.put(bone.name, world);
        return world;
    }

    private static Mat4 bedrockPivotRotation(float[] pivot, float[] rotDeg) {
        float rx = -rotDeg[0] * DEG_TO_RAD;
        float ry = -rotDeg[1] * DEG_TO_RAD;
        float rz = rotDeg[2] * DEG_TO_RAD;
        float cx = (float) Math.cos(rx), sx = (float) Math.sin(rx);
        float cy = (float) Math.cos(ry), sy = (float) Math.sin(ry);
        float cz = (float) Math.cos(rz), sz = (float) Math.sin(rz);

        float r00 = cz * cy;
        float r01 = cz * sy * sx - sz * cx;
        float r02 = cz * sy * cx + sz * sx;
        float r10 = sz * cy;
        float r11 = sz * sy * sx + cz * cx;
        float r12 = sz * sy * cx - cz * sx;
        float r20 = -sy;
        float r21 = cy * sx;
        float r22 = cy * cx;

        float px = -pivot[0], py = pivot[1], pz = pivot[2];
        float tx = px - (r00 * px + r01 * py + r02 * pz);
        float ty = py - (r10 * px + r11 * py + r12 * pz);
        float tz = pz - (r20 * px + r21 * py + r22 * pz);
        return new Mat4(r00, r01, r02, tx, r10, r11, r12, ty, r20, r21, r22, tz);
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
        return root.has("bones") ? root : null;
    }

    private static @Nullable JsonObject objOrNull(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static @Nullable JsonArray arrOrNull(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    private static String strOr(JsonObject o, String key, @Nullable String def) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : def;
    }

    private static int intOr(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsInt() : def;
    }

    private static float floatOr(JsonObject o, String key, float def) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsFloat() : def;
    }

    private static boolean boolOr(JsonObject o, String key, boolean def) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : def;
    }

    private static float[] vec3Or(JsonObject o, String key, float dx, float dy, float dz) {
        JsonArray a = arrOrNull(o, key);
        if (a != null && a.size() >= 3) {
            return new float[]{a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat()};
        }
        return new float[]{dx, dy, dz};
    }

    private record BoneDef(
            String name,
            @Nullable String parent,
            float[] pivot,
            float[] rotation,
            boolean mirror,
            @Nullable JsonArray cubes) { }

    private record FaceQuad(
            float[][] pos,
            float[][] uv,
            float[] normal,
            float[] center,
            float[] uAxis,
            float[] vAxis,
            float halfU,
            float halfV,
            float area,
            boolean eligible,
            int materialClass,
            @Nullable SurfaceMaterialZones zones) {
        FaceQuad onSurface(int material, SurfaceMaterialZones zones) {
            return new FaceQuad(pos, uv, normal, center, uAxis, vAxis, halfU, halfV, area, eligible, material, zones);
        }
    }

    private static final class CubeInstance {
        final String boneName;
        final float[][] corners;
        final List<FaceQuad> faces;
        final boolean eligible;
        final int materialClass;
        final float minX, minY, minZ, maxX, maxY, maxZ;

        CubeInstance(String boneName, float[][] corners, List<FaceQuad> faces, boolean eligible, int materialClass) {
            this.boneName = boneName;
            this.corners = corners;
            this.faces = faces;
            this.eligible = eligible;
            this.materialClass = materialClass;
            float x0 = Float.POSITIVE_INFINITY, y0 = Float.POSITIVE_INFINITY, z0 = Float.POSITIVE_INFINITY;
            float x1 = Float.NEGATIVE_INFINITY, y1 = Float.NEGATIVE_INFINITY, z1 = Float.NEGATIVE_INFINITY;
            for (float[] p : corners) {
                if (p[0] < x0) x0 = p[0];
                if (p[1] < y0) y0 = p[1];
                if (p[2] < z0) z0 = p[2];
                if (p[0] > x1) x1 = p[0];
                if (p[1] > y1) y1 = p[1];
                if (p[2] > z1) z1 = p[2];
            }
            this.minX = x0; this.minY = y0; this.minZ = z0;
            this.maxX = x1; this.maxY = y1; this.maxZ = z1;
        }

        void addSurfaceParts(List<CubeInstance> output, SurfaceMaterialZones zones) {
            Map<Integer, List<FaceQuad>> bySurface = new LinkedHashMap<>();
            for (FaceQuad face : faces) {
                for (int material : zones.onFace(face.uv)) {
                    bySurface.computeIfAbsent(material, key -> new ArrayList<>()).add(face.onSurface(material, zones));
                }
            }
            bySurface.forEach((material, subset) ->
                    output.add(new CubeInstance(boneName, corners, subset, eligible, material)));
        }

        boolean boundsTouch(CubeInstance o, float tol) {
            return this.maxX + tol >= o.minX && o.maxX + tol >= this.minX
                    && this.maxY + tol >= o.minY && o.maxY + tol >= this.minY
                    && this.maxZ + tol >= o.minZ && o.maxZ + tol >= this.minZ;
        }
    }

    private static final class UnionFind {
        private final int[] parent;

        UnionFind(int n) {
            this.parent = new int[n];
            for (int i = 0; i < n; i++) parent[i] = i;
        }

        int find(int x) {
            while (parent[x] != x) {
                parent[x] = parent[parent[x]];
                x = parent[x];
            }
            return x;
        }

        void union(int a, int b) {
            int ra = find(a), rb = find(b);
            if (ra != rb) parent[rb] = ra;
        }
    }

    private static final class Mat4 {
        final float m00, m01, m02, m03;
        final float m10, m11, m12, m13;
        final float m20, m21, m22, m23;

        Mat4(float m00, float m01, float m02, float m03,
             float m10, float m11, float m12, float m13,
             float m20, float m21, float m22, float m23) {
            this.m00 = m00; this.m01 = m01; this.m02 = m02; this.m03 = m03;
            this.m10 = m10; this.m11 = m11; this.m12 = m12; this.m13 = m13;
            this.m20 = m20; this.m21 = m21; this.m22 = m22; this.m23 = m23;
        }

        static Mat4 identity() {
            return new Mat4(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0);
        }

        Mat4 mul(Mat4 b) {
            return new Mat4(
                    m00 * b.m00 + m01 * b.m10 + m02 * b.m20,
                    m00 * b.m01 + m01 * b.m11 + m02 * b.m21,
                    m00 * b.m02 + m01 * b.m12 + m02 * b.m22,
                    m00 * b.m03 + m01 * b.m13 + m02 * b.m23 + m03,
                    m10 * b.m00 + m11 * b.m10 + m12 * b.m20,
                    m10 * b.m01 + m11 * b.m11 + m12 * b.m21,
                    m10 * b.m02 + m11 * b.m12 + m12 * b.m22,
                    m10 * b.m03 + m11 * b.m13 + m12 * b.m23 + m13,
                    m20 * b.m00 + m21 * b.m10 + m22 * b.m20,
                    m20 * b.m01 + m21 * b.m11 + m22 * b.m21,
                    m20 * b.m02 + m21 * b.m12 + m22 * b.m22,
                    m20 * b.m03 + m21 * b.m13 + m22 * b.m23 + m23);
        }

        void transformPoint(float x, float y, float z, float[] out) {
            out[0] = m00 * x + m01 * y + m02 * z + m03;
            out[1] = m10 * x + m11 * y + m12 * z + m13;
            out[2] = m20 * x + m21 * y + m22 * z + m23;
        }
    }

    private static final class NormalAccumBuffer {
        final int width;
        final int height;
        final float[] nx;
        final float[] ny;
        final float[] nz;
        final int[] count;

        NormalAccumBuffer(int width, int height) {
            this.width = width;
            this.height = height;
            int n = width * height;
            this.nx = new float[n];
            this.ny = new float[n];
            this.nz = new float[n];
            this.count = new int[n];
        }

        void add(int x, int y, float xComp, float yComp, float zComp) {
            int i = y * width + x;
            nx[i] += xComp;
            ny[i] += yComp;
            nz[i] += zComp;
            count[i]++;
        }

        private static int extendNormalSlope(int edge, int inside) {
            // Limit a single extrapolation at sharp features and at packed, touching islands.
            return Math.max(0, Math.min(255, edge + Math.max(-32, Math.min(32, edge - inside))));
        }

        byte[] finishWithDilation(int passes) {
            int n = width * height;
            byte[] rgba = new byte[n * 4];
            boolean[] valid = new boolean[n];
            for (int i = 0; i < n; i++) {
                int o = i * 4;
                if (count[i] > 0) {
                    float len = (float) Math.sqrt(nx[i] * nx[i] + ny[i] * ny[i] + nz[i] * nz[i]);
                    float vx = len > 1e-5f ? nx[i] / len : 0.0f;
                    float vy = len > 1e-5f ? ny[i] / len : 0.0f;
                    rgba[o] = (byte) Math.round(clamp01(vx * 0.5f + 0.5f) * 255.0f);
                    rgba[o + 1] = (byte) Math.round(clamp01(vy * 0.5f + 0.5f) * 255.0f);
                    rgba[o + 2] = (byte) 255; // LabPBR AO = 1.0
                    rgba[o + 3] = (byte) 255; // LabPBR zero displacement at the model surface
                    valid[i] = true;
                } else {
                    rgba[o] = (byte) 128;
                    rgba[o + 1] = (byte) 128;
                    rgba[o + 2] = (byte) 255;
                    rgba[o + 3] = (byte) 255;
                }
            }

            // At the first empty texel continue the island slope. A constant border shifts the
            // normal by half a texel exactly where an overlapping panel changes UV islands.
            byte[] nextRgba = new byte[rgba.length];
            boolean[] nextValid = new boolean[n];
            for (int p = 0; p < passes; p++) {
                System.arraycopy(rgba, 0, nextRgba, 0, rgba.length);
                System.arraycopy(valid, 0, nextValid, 0, n);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int i = y * width + x;
                        if (valid[i]) continue;
                        int sr = 0, sg = 0, hits = 0;
                        for (int dy = -1; dy <= 1; dy++) {
                            int nyIdx = y + dy;
                            if (nyIdx < 0 || nyIdx >= height) continue;
                            for (int dx = -1; dx <= 1; dx++) {
                                int nxIdx = x + dx;
                                if (nxIdx < 0 || nxIdx >= width) continue;
                                int ni = nyIdx * width + nxIdx;
                                if (valid[ni]) {
                                    int red = rgba[ni * 4] & 255, green = rgba[ni * 4 + 1] & 255;
                                    int insideX = nxIdx + dx, insideY = nyIdx + dy;
                                    if (p == 0 && insideX >= 0 && insideX < width && insideY >= 0 && insideY < height) {
                                        int inside = insideY * width + insideX;
                                        if (valid[inside]) {
                                            red = extendNormalSlope(red, rgba[inside * 4] & 255);
                                            green = extendNormalSlope(green, rgba[inside * 4 + 1] & 255);
                                        }
                                    }
                                    sr += red;
                                    sg += green;
                                    hits++;
                                }
                            }
                        }
                        if (hits > 0) {
                            nextRgba[i * 4] = (byte) (sr / hits);
                            nextRgba[i * 4 + 1] = (byte) (sg / hits);
                            nextValid[i] = true;
                        }
                    }
                }
                byte[] tmpB = rgba; rgba = nextRgba; nextRgba = tmpB;
                boolean[] tmpV = valid; valid = nextValid; nextValid = tmpV;
            }
            return rgba;
        }
    }
}
