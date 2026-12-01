package com.kltyton.lumenfx.gpu.pipeline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Content-addressed shader translation and compiled bytecode (SPIR-V / GLSL) cache with an
 * in-memory LRU tier and optional persistent disk backing.
 *
 * <p>Eliminates redundant Shaderc SPIR-V compilation and RenderPearl shader adaptation across
 * resource reloads and cold launches while remaining strictly deterministic via SHA-256 keying.</p>
 */
public final class LumenShaderPipelineCache {
    public static final int FORMAT_VERSION = 1;
    public static final int DEFAULT_MAX_MEMORY_ENTRIES = 512;
    private static final Logger LOGGER = LoggerFactory.getLogger(LumenShaderPipelineCache.class);
    private static final boolean DISK_DISABLED = Boolean.getBoolean("lumenfx.disableShaderDiskCache");

    public record Stats(long memoryHits, long diskHits, long misses, long diskWrites, int memoryEntries) {
        public long totalHits() { return memoryHits + diskHits; }
    }

    public static final LumenShaderPipelineCache INSTANCE = new LumenShaderPipelineCache(
            resolveDefaultDiskRoot(), DEFAULT_MAX_MEMORY_ENTRIES);

    private final @Nullable Path diskRoot;
    private final int maxMemoryEntries;
    private final Map<String, byte[]> memoryBytes;
    private final Map<String, String> memoryText;
    private final AtomicLong memoryHits = new AtomicLong();
    private final AtomicLong diskHits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong diskWrites = new AtomicLong();

    public LumenShaderPipelineCache(@Nullable Path diskRoot, int maxMemoryEntries) {
        this.diskRoot = diskRoot;
        this.maxMemoryEntries = Math.max(16, maxMemoryEntries);
        this.memoryBytes = createLruMap(this.maxMemoryEntries);
        this.memoryText = createLruMap(this.maxMemoryEntries);
    }

    private static <V> Map<String, V> createLruMap(int maxEntries) {
        return new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > maxEntries;
            }
        };
    }

    private static @Nullable Path resolveDefaultDiskRoot() {
        if (DISK_DISABLED) return null;
        String override = System.getProperty("lumenfx.shaderCacheDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim());
        }
        String userDir = System.getProperty("user.dir");
        if (userDir == null || userDir.isBlank()) return null;
        return Path.of(userDir, ".cache", "lumenfx", "shaders", "v" + FORMAT_VERSION);
    }

    public static String fingerprint(String namespace, String key, String source) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(source, "source");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(Integer.toString(FORMAT_VERSION).getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(namespace.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(key.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(source.getBytes(StandardCharsets.UTF_8));
            byte[] digest = md.digest();
            char[] hex = new char[digest.length * 2];
            final char[] digits = "0123456789abcdef".toCharArray();
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xff;
                hex[i * 2] = digits[v >>> 4];
                hex[i * 2 + 1] = digits[v & 0x0f];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Retrieves or compiles a binary shader artifact (e.g. SPIR-V), persisting across restarts when enabled. */
    public byte[] getOrCompileBytes(String namespace, String key, String source, Supplier<byte[]> compiler) {
        String hash = fingerprint(namespace, key, source);
        synchronized (memoryBytes) {
            byte[] hit = memoryBytes.get(hash);
            if (hit != null) {
                memoryHits.incrementAndGet();
                return hit.clone();
            }
        }
        byte[] disk = readDiskBytes(namespace, hash);
        if (disk != null) {
            diskHits.incrementAndGet();
            synchronized (memoryBytes) {
                memoryBytes.put(hash, disk);
            }
            return disk.clone();
        }
        misses.incrementAndGet();
        byte[] compiled = Objects.requireNonNull(compiler.get(), "Shader compiler returned null");
        byte[] stored = compiled.clone();
        synchronized (memoryBytes) {
            memoryBytes.put(hash, stored);
        }
        writeDiskBytes(namespace, hash, stored);
        return compiled;
    }

    /** Retrieves or transforms a textual shader artifact (e.g. adapted GLSL), cached in memory and optionally on disk. */
    public String getOrTransformText(String namespace, String key, String source, Supplier<String> transformer) {
        String hash = fingerprint(namespace, key, source);
        synchronized (memoryText) {
            String hit = memoryText.get(hash);
            if (hit != null) {
                memoryHits.incrementAndGet();
                return hit;
            }
        }
        byte[] disk = readDiskBytes(namespace, hash);
        if (disk != null) {
            String text = new String(disk, StandardCharsets.UTF_8);
            diskHits.incrementAndGet();
            synchronized (memoryText) {
                memoryText.put(hash, text);
            }
            return text;
        }
        misses.incrementAndGet();
        String transformed = Objects.requireNonNull(transformer.get(), "Shader transformer returned null");
        synchronized (memoryText) {
            memoryText.put(hash, transformed);
        }
        writeDiskBytes(namespace, hash, transformed.getBytes(StandardCharsets.UTF_8));
        return transformed;
    }

    private @Nullable byte[] readDiskBytes(String namespace, String hash) {
        if (diskRoot == null) return null;
        Path file = cacheFile(namespace, hash);
        if (!Files.isRegularFile(file)) return null;
        try {
            byte[] bytes = Files.readAllBytes(file);
            return bytes.length > 0 ? bytes : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private void writeDiskBytes(String namespace, String hash, byte[] data) {
        if (diskRoot == null || data.length == 0) return;
        Path file = cacheFile(namespace, hash);
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ignored) {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            diskWrites.incrementAndGet();
        } catch (IOException ex) {
            LOGGER.debug("Skipping shader cache disk write for {}: {}", file, ex.getMessage());
        }
    }

    private Path cacheFile(String namespace, String hash) {
        String safeNs = namespace.replaceAll("[^a-zA-Z0-9._-]", "_");
        return diskRoot.resolve(safeNs).resolve(hash.substring(0, 2)).resolve(hash + ".bin");
    }

    public Stats stats() {
        int entries;
        synchronized (memoryBytes) {
            entries = memoryBytes.size();
        }
        synchronized (memoryText) {
            entries += memoryText.size();
        }
        return new Stats(memoryHits.get(), diskHits.get(), misses.get(), diskWrites.get(), entries);
    }

    public void clearMemory() {
        synchronized (memoryBytes) { memoryBytes.clear(); }
        synchronized (memoryText) { memoryText.clear(); }
    }
}
