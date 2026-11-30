package com.kltyton.lumenfx.client.compat.vibrant;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Bridges Vibrant Visuals {@link VibrantTextureSet} PBR MER/MERS layers into LumenFX's unified
 * material JSON schema so Vibrant PBR particle assets render consistently across OpenGL, Vulkan,
 * and Iris/Shaderpack pipelines.
 */
public final class VibrantMaterialBridge {
    private VibrantMaterialBridge() { }

    /**
     * Enriches a LumenFX material JSON object from a parsed {@link VibrantTextureSet} without
     * clobbering explicit author overrides.
     */
    public static JsonObject applyToMaterialJson(
            JsonObject sourceMaterial,
            VibrantTextureSet textureSet,
            @Nullable Identifier textureSetId
    ) {
        JsonObject merged = sourceMaterial.deepCopy();
        JsonObject textures = merged.has("textures") && merged.get("textures").isJsonObject()
                ? merged.getAsJsonObject("textures")
                : new JsonObject();

        if (textureSetId != null) {
            if (textureSet.color() != null && textureSet.color().isTexture() && !textures.has("Sampler0")) {
                Identifier colorId = VibrantTextureSetLoader.resolveLayerTexture(textureSetId, textureSet.color().textureName());
                textures.addProperty("Sampler0", colorId.toString());
            }
            VibrantTextureSet.Channel mer = textureSet.effectiveMerChannel();
            if (mer != null && mer.isTexture() && !textures.has("LfxVibrantMer")) {
                Identifier merId = VibrantTextureSetLoader.resolveLayerTexture(textureSetId, mer.textureName());
                textures.addProperty("LfxVibrantMer", merId.toString());
            }
            if (textureSet.normalTexture() != null && !textureSet.normalTexture().isBlank() && !textures.has("LfxVibrantNormal")) {
                Identifier normalId = VibrantTextureSetLoader.resolveLayerTexture(textureSetId, textureSet.normalTexture());
                textures.addProperty("LfxVibrantNormal", normalId.toString());
            } else if (textureSet.heightmapTexture() != null && !textureSet.heightmapTexture().isBlank() && !textures.has("LfxVibrantHeight")) {
                Identifier heightId = VibrantTextureSetLoader.resolveLayerTexture(textureSetId, textureSet.heightmapTexture());
                textures.addProperty("LfxVibrantHeight", heightId.toString());
            }
        }
        if (textures.size() > 0) {
            merged.add("textures", textures);
            if (!merged.has("fragment_shader") && !merged.has("custom_glsl")) {
                merged.addProperty("fragment_shader", "lumenfx:core/effect");
            }
        }

        // Map MER/MERS scalar defaults into MaterialParameters:
        // [0]=softFade (preserve), [1]=emissiveScale, [2]=roughness, [3]=metalness
        if (!merged.has("parameters")) {
            float softFade = merged.has("soft_fade_distance") ? merged.get("soft_fade_distance").getAsFloat() : 0.0f;
            float emissiveScale = merged.has("emissive_scale")
                    ? merged.get("emissive_scale").getAsFloat()
                    : (textureSet.emissive() > 0.01f ? 1.0f + textureSet.emissive() * 3.0f : 1.0f);
            JsonArray params = new JsonArray();
            params.add(softFade);
            params.add(emissiveScale);
            params.add(textureSet.roughness());
            params.add(textureSet.metalness());
            merged.add("parameters", params);
        }

        if (textureSet.emissive() > 0.05f && !merged.has("hdr")) {
            merged.addProperty("hdr", true);
        }
        return merged;
    }
}
