package com.kltyton.lumenfx.effect.asset.effekseer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java inspector for Effekseer {@code .efkmat} ({@code EFKM}) custom material binaries,
 * extracting shading model (Lit/Unlit), refraction flag, and custom texture/uniform slots.
 */
public final class EffekseerMaterialInspector {
    public record MaterialInfo(
            int version,
            boolean lit,
            boolean hasRefraction,
            int customData1Count,
            int customData2Count,
            List<String> textureNames,
            List<String> uniformNames
    ) { }

    private EffekseerMaterialInspector() { }

    public static MaterialInfo inspect(byte[] bytes) {
        EffekseerBinaryReader r = new EffekseerBinaryReader(bytes);
        if (r.remaining() < 12) {
            throw new IllegalArgumentException("Truncated Effekseer .efkmat header");
        }
        String magic = r.readFourCc();
        if (!"EFKM".equals(magic)) {
            throw new IllegalArgumentException("Invalid Effekseer .efkmat magic: " + magic);
        }
        int version = r.readInt32();
        boolean lit = false;
        boolean hasRefraction = false;
        int customData1 = 0;
        int customData2 = 0;
        List<String> textures = new ArrayList<>();
        List<String> uniforms = new ArrayList<>();

        // Chunk loop: PRM_ (parameters), GENE (generated GLSL/HLSL code), etc.
        while (r.remaining() >= 8) {
            String chunkId = r.readFourCc();
            int chunkSize = r.readInt32();
            if (chunkSize < 0 || chunkSize > r.remaining()) break;
            int nextPos = r.position() + chunkSize;
            if ("PRM_".equals(chunkId) && chunkSize >= 20) {
                int shadingModel = r.readInt32(); // 0 = Lit, 1 = Unlit
                lit = (shadingModel == 0);
                int hasNormal = r.readInt32();
                int hasRefract = r.readInt32();
                hasRefraction = (hasRefract != 0);
                customData1 = r.readInt32();
                customData2 = r.readInt32();
                if (r.position() + 4 <= nextPos) {
                    int texCount = r.readInt32();
                    if (texCount >= 0 && texCount <= 32) {
                        for (int i = 0; i < texCount && r.position() + 4 <= nextPos; i++) {
                            String name = readAsciiOrSkip(r, nextPos);
                            if (name != null) textures.add(name);
                            // Skip default path + index + sampler + priority if present
                            if (r.position() + 4 <= nextPos) {
                                String defPath = readAsciiOrSkip(r, nextPos);
                                if (defPath != null && r.position() + 12 <= nextPos) {
                                    r.skip(12);
                                }
                            }
                        }
                    }
                }
                if (r.position() + 4 <= nextPos) {
                    int uniCount = r.readInt32();
                    if (uniCount >= 0 && uniCount <= 64) {
                        for (int i = 0; i < uniCount && r.position() + 4 <= nextPos; i++) {
                            String name = readAsciiOrSkip(r, nextPos);
                            if (name != null) uniforms.add(name);
                            if (r.position() + 24 <= nextPos) {
                                r.skip(24); // offset + type + default float[4]
                            }
                        }
                    }
                }
                // keep hasNormal referenced cleanly
                if (hasNormal < 0) lit = false;
            }
            r.position(nextPos);
        }
        return new MaterialInfo(version, lit, hasRefraction, customData1, customData2,
                List.copyOf(textures), List.copyOf(uniforms));
    }

    private static String readAsciiOrSkip(EffekseerBinaryReader r, int limit) {
        if (r.position() + 4 > limit) return null;
        int len = r.readInt32();
        if (len < 0 || len > 1024 || r.position() + len > limit) return null;
        byte[] b = r.readBytes(len);
        String s = new String(b, StandardCharsets.UTF_8);
        int nul = s.indexOf('\0');
        return nul >= 0 ? s.substring(0, nul) : s;
    }
}
