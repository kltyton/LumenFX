package com.kltyton.lumenfx.client.surface.nativepbr;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile.NativeLabPbrMaps;
import com.kltyton.lumenfx.api.client.surface.NativePbr;
import com.kltyton.lumenfx.api.client.surface.NativePbr.Mode;
import com.kltyton.lumenfx.api.client.surface.NativePbr.Options;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Settings are published atomically. All graphics state changes take place between frames. */
public final class NativePbrRuntime {
    static final Logger LOG = LoggerFactory.getLogger("LumenFX/NativePbr");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile Options options = Options.DEFAULT;
    private static volatile boolean active;
    private static volatile Map<Identifier, NativeLabPbrMaps> maps = Map.of();
    private static Path config;
    private static boolean readable;
    private static Options previous;
    private static Map<Identifier, NativeLabPbrMaps> previousMaps;
    private static volatile long generation;
    private static long appliedGeneration;

    private NativePbrRuntime() {}

    public static Options options() { return options; }
    public static boolean active() { return active; }
    public static boolean entities() { return active && options.entities(); }

    public static synchronized void reload(Path directory, Map<Identifier, NativeLabPbrMaps> index) {
        maps = index;
        generation++;
        config = directory.resolve("config/lumenfx/native-pbr.json");
        readable = false;
        try {
            if (!Files.exists(config)) save(Options.DEFAULT, new JsonObject());
            options = parse(JSON.fromJson(Files.readString(config), JsonObject.class));
            readable = true;
        } catch (IOException | RuntimeException ex) {
            options = new Options(Mode.OFF, true, true, true);
            LOG.error("Cannot load {}, leaving native PBR off", config, ex);
        }
    }

    static Options parse(JsonObject json) {
        Mode mode = json.has("mode") ? Mode.valueOf(json.get("mode").getAsString().trim().toUpperCase(Locale.ROOT)) : Mode.AUTO;
        return new Options(mode, flag(json, "entities"), flag(json, "blocks"), flag(json, "items"));
    }

    private static boolean flag(JsonObject json, String name) {
        if (!json.has(name)) return true;
        if (!json.getAsJsonPrimitive(name).isBoolean()) throw new IllegalArgumentException(name);
        return json.get(name).getAsBoolean();
    }

    /** Read-modify-write keeps unrelated keys and other settings changed outside the game. */
    public static synchronized boolean cycle() {
        if (!readable) return false;
        try {
            JsonObject raw = JSON.fromJson(Files.readString(config), JsonObject.class);
            Options before = parse(raw);
            Mode next = switch (before.mode()) {
                case AUTO -> Mode.ON;
                case ON -> Mode.OFF;
                case OFF -> Mode.AUTO;
            };
            save(new Options(next, before.entities(), before.blocks(), before.items()), raw);
            return true;
        } catch (IOException | RuntimeException ex) {
            LOG.error("Cannot change native PBR in {}", config, ex);
            return false;
        }
    }

    private static void save(Options value, JsonObject raw) throws IOException {
        JSON.toJsonTree(value).getAsJsonObject().entrySet().forEach(e -> raw.add(e.getKey(), e.getValue()));
        Files.createDirectories(config.getParent());
        Path temp = Files.createTempFile(config.getParent(), "native-pbr-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(raw));
            Files.move(temp, config, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            options = value;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static void beginFrame() {
        Options current = options;
        boolean enabled = current.enabled(NativePbr.requested()) && !IrisSurfaceCompat.isShaderPackInUse();
        long revision = generation;
        if (active != enabled || current != previous || previousMaps != maps || appliedGeneration != revision) {
            // The host retains compiled pipelines. Reuse them across user toggles,
            // but never across shader/resource reloads (even when disabled during reload).
            NativePbrBindings.reset(appliedGeneration != revision);
            if (active || enabled) {
                NativePbrAtlas.clear();
                LOG.info("Native PBR {} (mode={}, entities={}, blocks={}, items={}, indexed={})",
                        enabled ? "active" : "inactive", current.mode(), current.entities(), current.blocks(),
                        current.items(), maps.size());
            }
            active = enabled;
            previous = current;
            previousMaps = maps;
            appliedGeneration = revision;
        }
        if (enabled) {
            NativePbrBindings.beginFrame();
            if (!maps.isEmpty() && (current.blocks() || current.items())) NativePbrAtlas.update(maps, current);
        }
    }

    public static void close() {
        if (active) {
            active = false;
            NativePbrBindings.reset(true);
            NativePbrAtlas.clear();
        }
    }
}
