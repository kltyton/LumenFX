package com.kltyton.lumenfx.effect.asset.effekseer;

import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import java.util.List;

/**
 * Pure-Java parser for Effekseer {@code .efkmodel} binary meshes (versions 0–6) and procedural
 * generator for Effekseer {@code Ring} (Donut / Crescent) meshes, producing standard LumenFX
 * {@link StaticMeshGeometry} and {@link StaticMeshAsset} instances playable on both OpenGL and Vulkan.
 */
public final class EffekseerModelLoader {
    public static final int LATEST_MODEL_VERSION = 6;

    public record ParsedModel(int version, int frameCount, StaticMeshGeometry firstFrame, List<StaticMeshGeometry> frames) { }

    private EffekseerModelLoader() { }

    /** Parses a binary {@code .efkmodel} payload (versions 0..6) into render-ready {@link StaticMeshGeometry} frames. */
    public static ParsedModel parse(byte[] bytes) {
        EffekseerBinaryReader r = new EffekseerBinaryReader(bytes);
        int version = r.readInt32();
        if (version < 0 || version > LATEST_MODEL_VERSION) {
            throw new IllegalArgumentException("Unsupported Effekseer .efkmodel version: " + version);
        }
        if (version == 2 || version >= 5) {
            r.skip(4); // legacy scale int32/float
        }
        int modelCount = r.readInt32();
        if (modelCount < 0) {
            throw new IllegalArgumentException("Invalid Effekseer modelCount: " + modelCount);
        }
        int frameCount = version >= 5 ? r.readInt32() : 1;
        if (frameCount < 1 || frameCount > 65536) {
            throw new IllegalArgumentException("Invalid Effekseer model frameCount: " + frameCount);
        }

        StaticMeshGeometry[] frames = new StaticMeshGeometry[frameCount];
        for (int f = 0; f < frameCount; f++) {
            int vertexCount = r.readInt32();
            if (vertexCount < 0 || vertexCount > 1_000_000) {
                throw new IllegalArgumentException("Invalid Effekseer model vertexCount: " + vertexCount);
            }
            int[] ids = new int[vertexCount];
            float[] positions = new float[vertexCount * 3];
            float[] normals = new float[vertexCount * 3];
            float[] tangents = new float[vertexCount * 3];
            float[] binormalSigns = new float[vertexCount];
            float[] colors = new float[vertexCount * 4];
            float[] uv1 = new float[vertexCount * 2];
            float[] uv2 = new float[vertexCount * 2];

            for (int i = 0; i < vertexCount; i++) {
                ids[i] = i;
                float px = sanitize(r.readFloat()), py = sanitize(r.readFloat()), pz = sanitize(r.readFloat());
                float nx = sanitize(r.readFloat()), ny = sanitize(r.readFloat()), nz = sanitize(r.readFloat());
                float bx = sanitize(r.readFloat()), by = sanitize(r.readFloat()), bz = sanitize(r.readFloat());
                float tx = sanitize(r.readFloat()), ty = sanitize(r.readFloat()), tz = sanitize(r.readFloat());
                float u1 = sanitize(r.readFloat()), v1 = sanitize(r.readFloat());
                float u2 = u1, v2 = v1;
                if (version >= 6) {
                    u2 = sanitize(r.readFloat());
                    v2 = sanitize(r.readFloat());
                }
                float cr = 1f, cg = 1f, cb = 1f, ca = 1f;
                if (version >= 1) {
                    cr = r.readUint8() / 255.0f;
                    cg = r.readUint8() / 255.0f;
                    cb = r.readUint8() / 255.0f;
                    ca = r.readUint8() / 255.0f;
                }

                // Normalize normal/tangent safely for LumenFX StaticMeshGeometry
                float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (nLen > 1e-6f) { nx /= nLen; ny /= nLen; nz /= nLen; } else { nx = 0f; ny = 1f; nz = 0f; }
                float tLen = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
                if (tLen > 1e-6f) { tx /= tLen; ty /= tLen; tz /= tLen; } else { tx = 1f; ty = 0f; tz = 0f; }
                float cx = ny * tz - nz * ty;
                float cy = nz * tx - nx * tz;
                float cz = nx * ty - ny * tx;
                float sign = (cx * bx + cy * by + cz * bz) < 0f ? -1f : 1f;

                int o3 = i * 3;
                positions[o3] = px; positions[o3 + 1] = py; positions[o3 + 2] = pz;
                normals[o3] = nx; normals[o3 + 1] = ny; normals[o3 + 2] = nz;
                tangents[o3] = tx; tangents[o3 + 1] = ty; tangents[o3 + 2] = tz;
                binormalSigns[i] = sign;
                int o4 = i * 4;
                colors[o4] = cr; colors[o4 + 1] = cg; colors[o4 + 2] = cb; colors[o4 + 3] = ca;
                int o2 = i * 2;
                uv1[o2] = u1; uv1[o2 + 1] = v1;
                uv2[o2] = u2; uv2[o2 + 1] = v2;
            }

            int faceCount = r.readInt32();
            if (faceCount < 0 || faceCount > 2_000_000) {
                throw new IllegalArgumentException("Invalid Effekseer model faceCount: " + faceCount);
            }
            int[] indices = new int[faceCount * 3];
            for (int i = 0; i < faceCount; i++) {
                int a = r.readInt32();
                int b = r.readInt32();
                int c = r.readInt32();
                if (a < 0 || a >= vertexCount || b < 0 || b >= vertexCount || c < 0 || c >= vertexCount) {
                    throw new IllegalArgumentException("Effekseer model face index out of bounds at face " + i);
                }
                indices[i * 3] = a;
                indices[i * 3 + 1] = b;
                indices[i * 3 + 2] = c;
            }
            List<StaticMeshGeometry.Section> sections = indices.length > 0
                    ? List.of(new StaticMeshGeometry.Section(0, "default", 0, indices.length))
                    : List.of();
            frames[f] = new StaticMeshGeometry(
                    ids, positions, normals, tangents, binormalSigns, colors,
                    version >= 6 ? List.of(uv1, uv2) : List.of(uv1),
                    indices, sections);
        }
        return new ParsedModel(version, frameCount, frames[0], List.of(frames));
    }

    public static StaticMeshAsset loadAsset(byte[] bytes) {
        return StaticMeshAssetLoader.fromGeometry(parse(bytes).firstFrame());
    }

    /**
     * Generates a 3-ring (outer / center / inner) procedural mesh matching Effekseer's {@code EffectNodeRing}
     * (supporting both full 360-degree Donut rings and partial-angle Crescent arcs with vertex colors).
     */
    public static StaticMeshAsset buildRingAsset(
            int vertexCount,
            float outerRadius, float outerY,
            float innerRadius, float innerY,
            float centerRatio,
            float viewingAngleDeg,
            EffekseerBinaryReader.ColorRgba outerColor,
            EffekseerBinaryReader.ColorRgba centerColor,
            EffekseerBinaryReader.ColorRgba innerColor
    ) {
        int segs = Math.max(3, Math.min(vertexCount, 128));
        float arcRad = (float) Math.toRadians(Math.max(1.0f, Math.min(360.0f, viewingAngleDeg)));
        float ratio = Math.max(0.01f, Math.min(0.99f, centerRatio));
        float midRadius = innerRadius + (outerRadius - innerRadius) * ratio;
        float midY = innerY + (outerY - innerY) * ratio;

        int ringVerts = (segs + 1) * 3; // 3 concentric rings: inner (0), center (1), outer (2)
        int[] ids = new int[ringVerts];
        float[] positions = new float[ringVerts * 3];
        float[] normals = new float[ringVerts * 3];
        float[] tangents = new float[ringVerts * 3];
        float[] binormalSigns = new float[ringVerts];
        float[] colors = new float[ringVerts * 4];
        float[] uvs = new float[ringVerts * 2];

        float[] radii = {innerRadius, midRadius, outerRadius};
        float[] heights = {innerY, midY, outerY};
        float[] vCoords = {1.0f, 1.0f - ratio, 0.0f};
        EffekseerBinaryReader.ColorRgba[] ringCols = {innerColor, centerColor, outerColor};

        int vIdx = 0;
        for (int s = 0; s <= segs; s++) {
            float u = (float) s / (float) segs;
            float angle = u * arcRad;
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            for (int r = 0; r < 3; r++) {
                ids[vIdx] = vIdx;
                int o3 = vIdx * 3;
                positions[o3] = cos * radii[r];
                positions[o3 + 1] = sin * radii[r];
                positions[o3 + 2] = heights[r];
                normals[o3] = 0f; normals[o3 + 1] = 0f; normals[o3 + 2] = 1f;
                tangents[o3] = -sin; tangents[o3 + 1] = cos; tangents[o3 + 2] = 0f;
                binormalSigns[vIdx] = 1f;
                int o4 = vIdx * 4;
                EffekseerBinaryReader.ColorRgba c = ringCols[r];
                colors[o4] = c.rf(); colors[o4 + 1] = c.gf(); colors[o4 + 2] = c.bf(); colors[o4 + 3] = c.af();
                int o2 = vIdx * 2;
                uvs[o2] = u;
                uvs[o2 + 1] = vCoords[r];
                vIdx++;
            }
        }

        int quadCount = segs * 2;
        int[] indices = new int[quadCount * 6];
        int idx = 0;
        for (int s = 0; s < segs; s++) {
            int base0 = s * 3;
            int base1 = (s + 1) * 3;
            for (int band = 0; band < 2; band++) {
                int i0 = base0 + band;
                int i1 = base0 + band + 1;
                int i2 = base1 + band;
                int i3 = base1 + band + 1;
                indices[idx++] = i0; indices[idx++] = i2; indices[idx++] = i3;
                indices[idx++] = i0; indices[idx++] = i3; indices[idx++] = i1;
            }
        }
        StaticMeshGeometry geom = new StaticMeshGeometry(
                ids, positions, normals, tangents, binormalSigns, colors,
                List.of(uvs), indices,
                List.of(new StaticMeshGeometry.Section(0, "default", 0, indices.length)));
        return StaticMeshAssetLoader.fromGeometry(geom);
    }

    /** Fallback unit octahedron/diamond mesh when an external {@code .efkmodel} file is absent from the resource pack. */
    public static StaticMeshAsset buildFallbackMeshAsset() {
        float[] positions = {
                 0f,  0.5f,  0f,
                 0.5f, 0f,   0f,
                 0f,  0f,    0.5f,
                -0.5f, 0f,   0f,
                 0f,  0f,   -0.5f,
                 0f, -0.5f,  0f
        };
        float[] normals = {
                 0f,  1f,  0f,
                 1f,  0f,  0f,
                 0f,  0f,  1f,
                -1f,  0f,  0f,
                 0f,  0f, -1f,
                 0f, -1f,  0f
        };
        float[] tangents = {
                1f, 0f, 0f,  0f, 0f, 1f,  1f, 0f, 0f,
                0f, 0f, -1f, -1f, 0f, 0f, 1f, 0f, 0f
        };
        float[] binormals = {1f, 1f, 1f, 1f, 1f, 1f};
        float[] colors = new float[6 * 4];
        java.util.Arrays.fill(colors, 1f);
        float[] uvs = {0.5f, 0f, 1f, 0.5f, 0.5f, 0.5f, 0f, 0.5f, 0.5f, 0.5f, 0.5f, 1f};
        int[] ids = {0, 1, 2, 3, 4, 5};
        int[] indices = {
                0, 1, 2,  0, 2, 3,  0, 3, 4,  0, 4, 1,
                5, 2, 1,  5, 3, 2,  5, 4, 3,  5, 1, 4
        };
        StaticMeshGeometry geom = new StaticMeshGeometry(
                ids, positions, normals, tangents, binormals, colors,
                List.of(uvs), indices,
                List.of(new StaticMeshGeometry.Section(0, "default", 0, indices.length)));
        return StaticMeshAssetLoader.fromGeometry(geom);
    }

    private static float sanitize(float v) {
        return Float.isFinite(v) ? v : 0f;
    }
}
