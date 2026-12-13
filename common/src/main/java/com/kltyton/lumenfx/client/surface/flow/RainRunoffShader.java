package com.kltyton.lumenfx.client.surface.flow;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Resolves shared surface includes for programs compiled outside Minecraft's shader loader. */
public final class RainRunoffShader {
    private RainRunoffShader() {
    }

    public static String expand(String source) throws IOException {
        String materials = expand(source, "material_regions.glsl");
        return expand(expand(materials, "rain_runoff.glsl"), "rain_water_lens.glsl");
    }

    private static String expand(String source, String filename) throws IOException {
        String directive = "#moj_import <lumenfx:surface/" + filename + ">";
        if (!source.contains(directive)) {
            return source;
        }
        String resource = "/assets/lumenfx/shaders/include/surface/" + filename;
        try (InputStream stream = RainRunoffShader.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IOException("Missing shader include " + resource);
            }
            return source.replace(directive, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
