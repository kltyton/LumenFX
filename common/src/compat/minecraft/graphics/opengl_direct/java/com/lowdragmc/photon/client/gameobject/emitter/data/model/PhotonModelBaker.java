/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.gameobject.emitter.data.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lowdragmc.photon.Photon;
import java.io.InputStream;
import java.io.Reader;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Cross-version MC JSON / OBJ model baker for MC 1.20.1 / 1.21.1 / 26.1.2 without BakedQuad version coupling.
 * Supports {@code neoforge:obj} / {@code forge:obj} models via {@link ObjMeshParser} and standard Minecraft
 * JSON cuboid {@code elements} with {@code parent} inheritance and element rotations.
 */
final class PhotonModelBaker {
    private static final FileToIdConverter MODEL_LISTER = FileToIdConverter.json("models");
    private static final int MAX_PARENT_DEPTH = 64;

    private PhotonModelBaker() { }

    @Nullable
    static PhotonMesh bakeMesh(Identifier modelId) {
        var mc = Minecraft.getInstance();
        if (mc == null || mc.getResourceManager() == null) {
            return null;
        }
        try {
            return bakeInternal(modelId, new HashSet<>(), 0);
        } catch (Exception e) {
            Photon.LOGGER.warn("Failed to bake json model {}", modelId, e);
            return PhotonMesh.EMPTY;
        }
    }

    private static PhotonMesh bakeInternal(Identifier modelId, Set<Identifier> visited, int depth) {
        if (depth > MAX_PARENT_DEPTH || !visited.add(modelId)) {
            return PhotonMesh.EMPTY;
        }
        JsonObject root = readJson(modelId);
        if (root == null) {
            return PhotonMesh.EMPTY;
        }
        // Custom OBJ model loader (neoforge:obj / forge:obj)
        if (root.has("model") && root.has("loader")) {
            String loader = root.get("loader").getAsString();
            if (loader.endsWith(":obj") || "obj".equals(loader)) {
                Identifier objId = Identifier.tryParse(root.get("model").getAsString());
                if (objId != null) {
                    boolean flipV = !root.has("flip_v") || root.get("flip_v").getAsBoolean();
                    return readObj(objId, flipV);
                }
            }
        }
        if (root.has("elements") && root.get("elements").isJsonArray()) {
            return bakeElements(root.getAsJsonArray("elements"));
        }
        if (root.has("parent") && root.get("parent").isJsonPrimitive()) {
            Identifier parentId = Identifier.tryParse(root.get("parent").getAsString());
            if (parentId != null) {
                return bakeInternal(parentId, visited, depth + 1);
            }
        }
        return PhotonMesh.EMPTY;
    }

    private static @Nullable JsonObject readJson(Identifier modelId) {
        var manager = Minecraft.getInstance().getResourceManager();
        var resource = manager.getResource(MODEL_LISTER.idToFile(modelId)).orElse(null);
        if (resource == null) {
            return null;
        }
        try (Reader reader = resource.openAsReader()) {
            JsonElement parsed = JsonParser.parseReader(reader);
            return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception e) {
            Photon.LOGGER.warn("Failed to parse json model {}", modelId, e);
            return null;
        }
    }

    private static PhotonMesh readObj(Identifier objId, boolean flipV) {
        var manager = Minecraft.getInstance().getResourceManager();
        var resource = manager.getResource(objId).orElse(null);
        if (resource == null) {
            return PhotonMesh.EMPTY;
        }
        try (InputStream in = resource.open()) {
            return ObjMeshParser.parse(in, flipV);
        } catch (Exception e) {
            Photon.LOGGER.warn("Failed to parse OBJ model {}", objId, e);
            return PhotonMesh.EMPTY;
        }
    }

    private static PhotonMesh bakeElements(JsonArray elements) {
        var builder = new PhotonMesh.Builder();
        for (JsonElement elem : elements) {
            if (!elem.isJsonObject()) continue;
            JsonObject obj = elem.getAsJsonObject();
            if (!obj.has("from") || !obj.has("to") || !obj.has("faces")) continue;
            JsonArray fromArr = obj.getAsJsonArray("from");
            JsonArray toArr = obj.getAsJsonArray("to");
            float x0 = fromArr.get(0).getAsFloat() / 16f - 0.5f;
            float y0 = fromArr.get(1).getAsFloat() / 16f - 0.5f;
            float z0 = fromArr.get(2).getAsFloat() / 16f - 0.5f;
            float x1 = toArr.get(0).getAsFloat() / 16f - 0.5f;
            float y1 = toArr.get(1).getAsFloat() / 16f - 0.5f;
            float z1 = toArr.get(2).getAsFloat() / 16f - 0.5f;

            @Nullable Matrix3f rotMat = null;
            @Nullable Vector3f origin = null;
            if (obj.has("rotation") && obj.get("rotation").isJsonObject()) {
                JsonObject rot = obj.getAsJsonObject("rotation");
                if (rot.has("origin") && rot.has("axis") && rot.has("angle")) {
                    JsonArray o = rot.getAsJsonArray("origin");
                    origin = new Vector3f(o.get(0).getAsFloat() / 16f - 0.5f,
                            o.get(1).getAsFloat() / 16f - 0.5f,
                            o.get(2).getAsFloat() / 16f - 0.5f);
                    float radians = (float) Math.toRadians(rot.get("angle").getAsFloat());
                    rotMat = new Matrix3f();
                    switch (rot.get("axis").getAsString()) {
                        case "x" -> rotMat.rotateX(radians);
                        case "y" -> rotMat.rotateY(radians);
                        case "z" -> rotMat.rotateZ(radians);
                        default -> rotMat = null;
                    }
                }
            }

            JsonObject faces = obj.getAsJsonObject("faces");
            for (Map.Entry<String, JsonElement> entry : faces.entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                emitFace(builder, entry.getKey(), entry.getValue().getAsJsonObject(),
                        x0, y0, z0, x1, y1, z1, origin, rotMat);
            }
        }
        return builder.build();
    }

    private static void emitFace(PhotonMesh.Builder builder, String dir, JsonObject faceObj,
                                 float x0, float y0, float z0, float x1, float y1, float z1,
                                 @Nullable Vector3f origin, @Nullable Matrix3f rotMat) {
        float[][] p;
        float nx, ny, nz, shade;
        switch (dir) {
            case "down" -> {
                p = new float[][]{{x0, y0, z1}, {x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}};
                nx = 0; ny = -1; nz = 0; shade = 0.9f;
            }
            case "up" -> {
                p = new float[][]{{x0, y1, z0}, {x0, y1, z1}, {x1, y1, z1}, {x1, y1, z0}};
                nx = 0; ny = 1; nz = 0; shade = 0.9f;
            }
            case "north" -> {
                p = new float[][]{{x1, y1, z0}, {x1, y0, z0}, {x0, y0, z0}, {x0, y1, z0}};
                nx = 0; ny = 0; nz = -1; shade = 0.8f;
            }
            case "south" -> {
                p = new float[][]{{x0, y1, z1}, {x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}};
                nx = 0; ny = 0; nz = 1; shade = 0.8f;
            }
            case "west" -> {
                p = new float[][]{{x0, y1, z0}, {x0, y0, z0}, {x0, y0, z1}, {x0, y1, z1}};
                nx = -1; ny = 0; nz = 0; shade = 0.6f;
            }
            case "east" -> {
                p = new float[][]{{x1, y1, z1}, {x1, y0, z1}, {x1, y0, z0}, {x1, y1, z0}};
                nx = 1; ny = 0; nz = 0; shade = 0.6f;
            }
            default -> {
                return;
            }
        }
        float u0 = 0f, v0 = 0f, u1 = 1f, v1 = 1f;
        if (faceObj.has("uv") && faceObj.get("uv").isJsonArray()) {
            JsonArray uv = faceObj.getAsJsonArray("uv");
            u0 = uv.get(0).getAsFloat() / 16f;
            v0 = uv.get(1).getAsFloat() / 16f;
            u1 = uv.get(2).getAsFloat() / 16f;
            v1 = uv.get(3).getAsFloat() / 16f;
        }
        float[][] uvs = {{u0, v0}, {u0, v1}, {u1, v1}, {u1, v0}};
        int rotSteps = faceObj.has("rotation") ? ((faceObj.get("rotation").getAsInt() / 90) & 3) : 0;

        Vector3f tmp = new Vector3f();
        Vector3f nrm = new Vector3f(nx, ny, nz);
        if (rotMat != null) {
            rotMat.transform(nrm).normalize();
        }
        float[][] corners = new float[4][8];
        for (int i = 0; i < 4; i++) {
            tmp.set(p[i][0], p[i][1], p[i][2]);
            if (rotMat != null && origin != null) {
                tmp.sub(origin);
                rotMat.transform(tmp);
                tmp.add(origin);
            }
            float[] uv = uvs[(i + rotSteps) & 3];
            corners[i][0] = tmp.x;
            corners[i][1] = tmp.y;
            corners[i][2] = tmp.z;
            corners[i][3] = uv[0];
            corners[i][4] = uv[1];
            corners[i][5] = nrm.x;
            corners[i][6] = nrm.y;
            corners[i][7] = nrm.z;
        }
        builder.quad(corners[0], corners[1], corners[2], corners[3], shade);
    }
}
