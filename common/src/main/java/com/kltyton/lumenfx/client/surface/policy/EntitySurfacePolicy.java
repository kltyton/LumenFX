package com.kltyton.lumenfx.client.surface.policy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/** Thread-safe, immutable-snapshot policy for generic entity surface effects. */
public final class EntitySurfacePolicy {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/EntitySurfacePolicy");
    private static final Path CONFIG_RELATIVE = Path.of("config", "lumenfx", "entity-surfaces.json");
    private static final String DEFAULT_CONFIG = """
            {
              "_comment": "DEFAULT uses authored profiles. ALL enables all types and supports exclusions. SELECTED enables listed types or UUIDs. OFF suppresses everything. Type keys accept identifiers, namespace:* or *; UUID keys are exact canonical UUIDs.",
              "mode": "DEFAULT",
              "types": {},
              "entities": {}
            }
            """;

    private static final EntitySurfacePolicy INSTANCE = new EntitySurfacePolicy();
    private final AtomicLong revisions = new AtomicLong();
    private volatile boolean environmentFallback;
    private volatile Snapshot snapshot = create(EntitySurfaceMode.DEFAULT, Map.of(), Map.of(), null, Map.of(), Map.of(), 0);

    EntitySurfacePolicy() { }

    public static EntitySurfacePolicy instance() { return INSTANCE; }

    /** True when policy does not impose the hard OFF mode. */
    public boolean mayApply() { return !snapshot.forcedOff; }

    /** True when the snapshot contains a possible non-authored opt-in; precomputed on publication. */
    public boolean mayGenerateFallback() {
        Snapshot s = snapshot;
        return s.mayGenerateFallback || (environmentFallback && s.mode == EntitySurfaceMode.DEFAULT
                && s.apiGlobal == null && !Boolean.FALSE.equals(s.userTypes.get("*"))
                && !Boolean.FALSE.equals(s.apiTypes.get("*")));
    }

    /** Lower priority than any player or API rule. Invalidate cached matches on driver changes. */
    public synchronized void setEnvironmentFallback(boolean value) {
        if (environmentFallback != value) {
            environmentFallback = value;
            publish(snapshot);
        }
    }

    /** True only for the user-selected hard stop that suppresses authored and generic effects. */
    public boolean isForcedOff() { return snapshot.forcedOff; }

    /** Resolves the target in precedence order: user UUID, user type, user mode, API UUID/type/global, authored. */
    public boolean allows(@Nullable Identifier typeId, @Nullable UUID uuid, boolean hasAuthoredProfile) {
        Snapshot s = snapshot;
        if (s.forcedOff) return false;
        if (uuid != null) {
            Boolean exactEntity = s.userEntities.get(uuid);
            if (exactEntity != null) return exactEntity;
        }
        Boolean configuredType = matching(s.userTypes, typeId);
        if (configuredType != null) return configuredType;
        if (s.mode == EntitySurfaceMode.ALL) return true;
        if (s.mode == EntitySurfaceMode.SELECTED) return false;
        if (uuid != null) {
            Boolean apiEntity = s.apiEntities.get(uuid);
            if (apiEntity != null) return apiEntity;
        }
        Boolean apiType = matching(s.apiTypes, typeId);
        if (apiType != null) return apiType;
        if (s.apiGlobal != null) return s.apiGlobal;
        return hasAuthoredProfile || environmentFallback;
    }

    /** Conservative prefilter; follows the same snapshot policy while retaining authored-profile matches. */
    public boolean mayMatchAny(@Nullable Identifier typeId, @Nullable UUID uuid) {
        return allows(typeId, uuid, true);
    }

    public long revision() { return snapshot.revision; }

    /** Loads settings atomically. Invalid files retain the previous valid snapshot. */
    public synchronized void reload(Path gameDirectory) {
        Path file = Objects.requireNonNull(gameDirectory, "gameDirectory").resolve(CONFIG_RELATIVE);
        try {
            Files.createDirectories(file.getParent());
            if (Files.notExists(file)) {
                Files.writeString(file, DEFAULT_CONFIG, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
                Snapshot old = snapshot;
                publish(create(EntitySurfaceMode.DEFAULT, Map.of(), Map.of(), old.apiGlobal,
                        old.apiTypes, old.apiEntities, 0));
                return;
            }
            JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) throw new IllegalArgumentException("root must be an object");
            Snapshot old = snapshot;
            publish(parse(root.getAsJsonObject(), old));
        } catch (Exception ex) {
            LOGGER.warn("Could not load {}; retaining last valid entity surface policy: {}", file, ex.getMessage());
        }
    }

    /** Set or clear the runtime API global choice. Null clears it. */
    public synchronized void setApiGlobal(@Nullable Boolean enabled) {
        Snapshot s = snapshot;
        publish(create(s.mode, s.userTypes, s.userEntities, enabled, s.apiTypes, s.apiEntities, 0));
    }

    /** Atomically sets or clears one API type rule. Patterns accept identifiers, namespace:* and *. */
    public synchronized void setApiTypeRule(String typePattern, @Nullable Boolean enabled) {
        Snapshot s = snapshot;
        Map<String, Boolean> rules = new LinkedHashMap<>(s.apiTypes);
        String key = normalizePattern(typePattern);
        if (enabled == null) rules.remove(key); else rules.put(key, enabled);
        publish(create(s.mode, s.userTypes, s.userEntities, s.apiGlobal, Map.copyOf(rules), s.apiEntities, 0));
    }

    /** Atomically replaces API type rules. Null values remove individual entries. */
    public synchronized void setApiTypeRules(Map<String, @Nullable Boolean> updates) {
        Snapshot s = snapshot;
        Map<String, Boolean> rules = new LinkedHashMap<>(s.apiTypes);
        for (Map.Entry<String, @Nullable Boolean> entry : updates.entrySet()) {
            String key = normalizePattern(entry.getKey());
            if (entry.getValue() == null) rules.remove(key); else rules.put(key, entry.getValue());
        }
        publish(create(s.mode, s.userTypes, s.userEntities, s.apiGlobal, Map.copyOf(rules), s.apiEntities, 0));
    }

    /** Atomically sets or clears one API rule for an exact entity UUID. */
    public synchronized void setApiEntityRule(UUID uuid, @Nullable Boolean enabled) {
        Snapshot s = snapshot;
        Map<UUID, Boolean> rules = new LinkedHashMap<>(s.apiEntities);
        if (enabled == null) rules.remove(Objects.requireNonNull(uuid, "uuid"));
        else rules.put(Objects.requireNonNull(uuid, "uuid"), enabled);
        publish(create(s.mode, s.userTypes, s.userEntities, s.apiGlobal, s.apiTypes, Map.copyOf(rules), 0));
    }

    /** Atomically replaces API UUID rules. Null values remove individual entries. */
    public synchronized void setApiEntityRules(Map<UUID, @Nullable Boolean> updates) {
        Snapshot s = snapshot;
        Map<UUID, Boolean> rules = new LinkedHashMap<>(s.apiEntities);
        for (Map.Entry<UUID, @Nullable Boolean> entry : updates.entrySet()) {
            UUID uuid = Objects.requireNonNull(entry.getKey(), "uuid");
            if (entry.getValue() == null) rules.remove(uuid); else rules.put(uuid, entry.getValue());
        }
        publish(create(s.mode, s.userTypes, s.userEntities, s.apiGlobal, s.apiTypes, Map.copyOf(rules), 0));
    }

    private void publish(Snapshot candidate) {
        snapshot = candidate.withRevision(revisions.incrementAndGet());
    }

    private static Snapshot parse(JsonObject root, Snapshot previous) {
        EntitySurfaceMode mode = EntitySurfaceMode.valueOf(string(root, "mode", "DEFAULT").toUpperCase(Locale.ROOT));
        Map<String, Boolean> types = parseTypeRules(root.get("types"));
        Map<UUID, Boolean> entities = parseUuidRules(root.get("entities"));
        return create(mode, types, entities, previous.apiGlobal, previous.apiTypes, previous.apiEntities, 0);
    }

    private static Map<String, Boolean> parseTypeRules(@Nullable JsonElement e) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (e == null) return Map.of();
        if (!e.isJsonObject()) throw new IllegalArgumentException("types must be an object");
        for (Map.Entry<String, JsonElement> entry : e.getAsJsonObject().entrySet()) {
            out.put(normalizePattern(entry.getKey()), requireBoolean(entry.getValue(), "types." + entry.getKey()));
        }
        return Map.copyOf(out);
    }

    private static Map<UUID, Boolean> parseUuidRules(@Nullable JsonElement e) {
        Map<UUID, Boolean> out = new LinkedHashMap<>();
        if (e == null) return Map.of();
        if (!e.isJsonObject()) throw new IllegalArgumentException("entities must be an object");
        for (Map.Entry<String, JsonElement> entry : e.getAsJsonObject().entrySet()) {
            String key = entry.getKey();
            if (!key.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
                throw new IllegalArgumentException("entities key must be a canonical UUID: " + key);
            }
            out.put(UUID.fromString(key), requireBoolean(entry.getValue(), "entities." + key));
        }
        return Map.copyOf(out);
    }

    private static String normalizePattern(String raw) {
        String value = Objects.requireNonNull(raw, "typePattern").trim().toLowerCase(Locale.ROOT);
        if (value.equals("*")) return value;
        if (value.endsWith(":*")) {
            String namespace = value.substring(0, value.length() - 2);
            if (!namespace.matches("[a-z0-9_.-]+")) throw new IllegalArgumentException("invalid namespace wildcard: " + raw);
            return value;
        }
        Identifier id = Identifier.tryParse(value);
        if (id == null) throw new IllegalArgumentException("invalid entity type identifier: " + raw);
        return id.toString();
    }

    private static @Nullable Boolean matching(Map<String, Boolean> rules, @Nullable Identifier typeId) {
        if (rules.isEmpty()) return null;
        Boolean exact = typeId == null ? null : rules.get(typeId.toString());
        if (exact != null) return exact;
        if (typeId != null) {
            Boolean namespace = rules.get(typeId.getNamespace() + ":*");
            if (namespace != null) return namespace;
        }
        return rules.get("*");
    }

    private static String string(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        return value.getAsString();
    }

    private static boolean requireBoolean(JsonElement e, String key) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(key + " must be true or false");
        }
        return e.getAsBoolean();
    }

    private static Snapshot create(EntitySurfaceMode mode, Map<String, Boolean> userTypes,
            Map<UUID, Boolean> userEntities, @Nullable Boolean apiGlobal, Map<String, Boolean> apiTypes,
            Map<UUID, Boolean> apiEntities, long revision) {
        boolean forcedOff = mode == EntitySurfaceMode.OFF;
        boolean fallback = !forcedOff && switch (mode) {
            case ALL -> !Boolean.FALSE.equals(userTypes.get("*")) || hasTrueException(userTypes, userEntities);
            case SELECTED -> hasTrue(userTypes) || hasTrue(userEntities);
            case DEFAULT -> hasTrue(userTypes) || hasTrue(userEntities)
                    || (!Boolean.FALSE.equals(userTypes.get("*"))
                    && (hasTrue(apiEntities) || hasTrue(apiTypes)
                    || Boolean.TRUE.equals(apiGlobal) && !Boolean.FALSE.equals(apiTypes.get("*"))));
            case OFF -> false;
        };
        return new Snapshot(mode, userTypes, userEntities, apiGlobal, apiTypes, apiEntities, forcedOff, fallback, revision);
    }

    private static boolean hasTrue(Map<?, Boolean> rules) {
        return rules.values().stream().anyMatch(Boolean.TRUE::equals);
    }

    private static boolean hasTrueException(Map<String, Boolean> types, Map<UUID, Boolean> entities) {
        for (Map.Entry<String, Boolean> entry : types.entrySet()) {
            if (!entry.getKey().equals("*") && Boolean.TRUE.equals(entry.getValue())) return true;
        }
        return hasTrue(entities);
    }

    private record Snapshot(EntitySurfaceMode mode, Map<String, Boolean> userTypes, Map<UUID, Boolean> userEntities,
            @Nullable Boolean apiGlobal, Map<String, Boolean> apiTypes, Map<UUID, Boolean> apiEntities,
            boolean forcedOff, boolean mayGenerateFallback, long revision) {
        Snapshot withRevision(long value) {
            return new Snapshot(mode, userTypes, userEntities, apiGlobal, apiTypes, apiEntities,
                    forcedOff, mayGenerateFallback, value);
        }
    }
}
