package com.kltyton.lumenfx.host;

import java.util.Objects;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * Version-independent resource identifier ({@code namespace:path}) shared across MC 1.20.1–26.3.
 * Bridges cleanly to {@code net.minecraft.resources.Identifier} (26.x) and
 * {@code net.minecraft.resources.ResourceLocation} (1.20.1 / 1.21.1) at the host boundary.
 */
public record LumenId(String namespace, String path) implements Comparable<LumenId> {
    public static final String DEFAULT_NAMESPACE = "minecraft";

    public LumenId {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(path, "path");
        if (namespace.isEmpty()) {
            namespace = DEFAULT_NAMESPACE;
        }
    }

    public static LumenId fromNamespaceAndPath(String namespace, String path) {
        return new LumenId(namespace, path);
    }

    public static LumenId withDefaultNamespace(String path) {
        return new LumenId(DEFAULT_NAMESPACE, path);
    }

    public static LumenId parse(String raw) {
        Objects.requireNonNull(raw, "id");
        int colon = raw.indexOf(':');
        if (colon < 0) {
            return new LumenId(DEFAULT_NAMESPACE, raw);
        }
        String ns = colon == 0 ? DEFAULT_NAMESPACE : raw.substring(0, colon);
        return new LumenId(ns, raw.substring(colon + 1));
    }

    public static @Nullable LumenId tryParse(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return null;
        int colon = raw.indexOf(':');
        if (colon >= 0 && raw.indexOf(':', colon + 1) >= 0) return null;
        String ns = colon < 0 ? DEFAULT_NAMESPACE : (colon == 0 ? DEFAULT_NAMESPACE : raw.substring(0, colon));
        String p = colon < 0 ? raw : raw.substring(colon + 1);
        if (!isValidNamespace(ns) || !isValidPath(p)) return null;
        return new LumenId(ns, p);
    }

    public static @Nullable LumenId tryBuild(String namespace, String path) {
        if (namespace == null || path == null || !isValidNamespace(namespace) || !isValidPath(path)) {
            return null;
        }
        return new LumenId(namespace, path);
    }

    public static boolean isValidNamespace(String ns) {
        if (ns.isEmpty()) return false;
        for (int i = 0; i < ns.length(); i++) {
            char c = ns.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        return true;
    }

    public static boolean isValidPath(String p) {
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return true;
    }

    public String getNamespace() {
        return namespace;
    }

    public String getPath() {
        return path;
    }

    public LumenId withPath(String newPath) {
        return new LumenId(namespace, newPath);
    }

    public LumenId withPath(UnaryOperator<String> mapper) {
        return new LumenId(namespace, mapper.apply(path));
    }

    public LumenId withPrefix(String prefix) {
        return new LumenId(namespace, prefix + path);
    }

    public LumenId withSuffix(String suffix) {
        return new LumenId(namespace, path + suffix);
    }

    @Override
    public int compareTo(LumenId other) {
        int c = this.path.compareTo(other.path);
        return c != 0 ? c : this.namespace.compareTo(other.namespace);
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }
}
