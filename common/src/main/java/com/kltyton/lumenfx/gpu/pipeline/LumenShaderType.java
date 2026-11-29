package com.kltyton.lumenfx.gpu.pipeline;

import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

public enum LumenShaderType {
    VERTEX("vertex", ".vsh"),
    FRAGMENT("fragment", ".fsh");

    private final String name;
    private final String extension;

    LumenShaderType(String name, String extension) {
        this.name = name;
        this.extension = extension;
    }

    public String getName() { return name; }
    public String extension() { return extension; }

    public FileToIdConverter idConverter() {
        return new FileToIdConverter("shaders", extension);
    }

    public static @Nullable LumenShaderType byLocation(Identifier id) {
        String path = id.getPath();
        if (path.endsWith(".vsh")) return VERTEX;
        if (path.endsWith(".fsh")) return FRAGMENT;
        return null;
    }
}
