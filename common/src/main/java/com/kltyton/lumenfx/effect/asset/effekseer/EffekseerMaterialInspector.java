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

    public static MaterialInfo inspect(byte[] bytes) {
        EffekseerBinaryReader file = new EffekseerBinaryReader(bytes);
        if (file.remaining() < 16 || !"EFKM".equals(file.readFourCc())) {
            throw new IllegalArgumentException("Invalid Effekseer .efkmat header");
        }
        int version = file.readInt32();
        // Production EFKM includes an opaque 64-bit material ID before DESC/PRM_.
        // The earlier standalone fixtures started immediately with a compact PRM_.
        boolean compact = "PRM_".equals(file.readFourCc()) && file.readInt32() == bytes.length - 16;
        file.position(compact ? 8 : 16);
        MaterialInfo result = null;
        while (file.remaining() > 0) {
            if (file.remaining() < 8) throw new IllegalArgumentException("Incomplete EFKM chunk");
            String id = file.readFourCc();
            int length = file.readInt32();
            if (length < 0 || length > file.remaining()) throw new IllegalArgumentException("Invalid EFKM " + id + " length");
            if ("PRM_".equals(id)) {
                if (result != null) throw new IllegalArgumentException("Duplicate EFKM parameters");
                result = parameters(new EffekseerBinaryReader(bytes, file.position(), length), version, compact);
            }
            file.skip(length);
        }
        if (result == null) throw new IllegalArgumentException("No EFKM parameters");
        return result;
    }

    private static MaterialInfo parameters(EffekseerBinaryReader block, int version, boolean compact) {
        int shading = count(block, 1, "shading");
        block.readInt32(); // normal input
        boolean refraction = block.readInt32() != 0;
        int data1 = count(block, 4, "customData1");
        int data2 = count(block, 4, "customData2");
        if (!compact && version >= 1703) {
            int functions = count(block, 64, "required functions");
            block.skip(functions * Integer.BYTES);
        }
        int textures = count(block, 32, "textures");
        List<String> names = new ArrayList<>(textures);
        for (int i = 0; i < textures; i++) {
            names.add(parameterName(block, compact, version));
            text(block); // default texture path, not a local file to load
            block.skip(compact ? 12 : 20);
        }
        int uniforms = count(block, 64, "uniforms");
        List<String> values = new ArrayList<>(uniforms);
        for (int i = 0; i < uniforms; i++) {
            values.add(parameterName(block, compact, version));
            block.skip(compact ? 24 : 28);
        }
        // Later versions append gradient records. The chunk boundary is authoritative.
        return new MaterialInfo(version, shading == 0, refraction, data1, data2, List.copyOf(names), List.copyOf(values));
    }

    private static String parameterName(EffekseerBinaryReader block, boolean compact, int version) {
        String name = text(block);
        if (compact || version < 3) return name;
        String binding = text(block);
        return name.isEmpty() ? binding : name;
    }

    private static int count(EffekseerBinaryReader block, int max, String field) {
        int value = block.readInt32();
        if (value < 0 || value > max) throw new IllegalArgumentException("Invalid EFKM " + field + ": " + value);
        return value;
    }

    private static String text(EffekseerBinaryReader block) {
        byte[] raw = block.readBytes(count(block, 4096, "string length"));
        int end = raw.length;
        if (end > 0 && raw[end - 1] == 0) end--;
        return new String(raw, 0, end, StandardCharsets.UTF_8);
    }
}
