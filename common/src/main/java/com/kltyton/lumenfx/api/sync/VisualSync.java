package com.kltyton.lumenfx.api.sync;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Versioned server-to-client visual events for a reliable, ordered host transport. JDK only. */
public final class VisualSync {
    public static final int MAX_BYTES = 2048;
    public static final int MAX_TICKS = 72_000;
    private static final int VERSION = 1;
    private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{N}_.:/-]+");

    private VisualSync() {}

    public sealed interface Message permits Start, Update, Stop {
        long id();
    }

    /** Anchor position for tracking and static placement. Entity -1 denotes a world anchor. */
    public record Anchor(double x, double y, double z, int entity, String bone) {
        public Anchor {
            if (!(Math.abs(x) <= 30_000_000 && Math.abs(y) <= 30_000_000 && Math.abs(z) <= 30_000_000)
                    || entity < -1 || entity == -1 && !bone.isEmpty())
                throw new IllegalArgumentException("Invalid visual anchor");
            if (!bone.isEmpty()) key(bone);
        }
        public static Anchor at(double x, double y, double z) {
            return new Anchor(x, y, z, -1, "");
        }
    }

    /** Persistent controls re-entry and late joins. All instances have a finite server-tick lifetime. */
    public record Start(long id, String effect, String dimension, Anchor anchor, long startTick,
                        int duration, long seed, boolean persistent, Map<String, Float> parameters) implements Message {
        public Start {
            checkId(id);
            resource(effect);
            resource(dimension);
            if (anchor == null || startTick < 0 || startTick > Long.MAX_VALUE - MAX_TICKS
                    || duration < 1 || duration > MAX_TICKS) throw new IllegalArgumentException("Invalid visual lifetime");
            parameters = checked(parameters);
        }

        public long endTick() { return startTick + duration; }
    }

    /** Full replacement of user scalar parameters. An omitted key returns to its authored default. */
    public record Update(long id, Map<String, Float> parameters) implements Message {
        public Update {
            checkId(id);
            parameters = checked(parameters);
        }
    }

    public record Stop(long id) implements Message {
        public Stop { checkId(id); }
    }

    private static void checkId(long id) {
        if (id <= 0) throw new IllegalArgumentException("Expected a positive instance ID");
    }

    private static void resource(String id) {
        if (id.length() > 128 || !RESOURCE.matcher(id).matches() || id.contains("..")
                || id.contains(":/") || id.endsWith("/") || id.contains("//"))
            throw new IllegalArgumentException("Invalid resource ID");
    }

    private static void key(String text) {
        if (text.length() > 64 || !KEY.matcher(text).matches() || text.getBytes(StandardCharsets.UTF_8).length > 64)
            throw new IllegalArgumentException("Invalid visual key");
    }

    private static Map<String, Float> checked(Map<String, Float> values) {
        if (values.size() > 16) throw new IllegalArgumentException("Too many visual parameters");
        var snapshot = Map.copyOf(values);
        snapshot.forEach((name, value) -> {
            key(name);
            if (!(Math.abs(value) <= 1_000_000)) throw new IllegalArgumentException("Invalid visual parameter");
        });
        return snapshot;
    }

    public static byte[] encode(Message event) {
        ByteBuffer out = ByteBuffer.allocate(MAX_BYTES);
        out.put((byte) VERSION).put((byte) (event instanceof Start ? 1 : event instanceof Update ? 2 : 3));
        out.putLong(event.id());
        if (event instanceof Start start) {
            put(out, start.effect);
            put(out, start.dimension);
            Anchor a = start.anchor;
            out.putDouble(a.x).putDouble(a.y).putDouble(a.z).putInt(a.entity);
            put(out, a.bone);
            out.putLong(start.startTick).putInt(start.duration).putLong(start.seed).put((byte) (start.persistent ? 1 : 0));
            write(out, start.parameters);
        } else if (event instanceof Update update) write(out, update.parameters);
        return Arrays.copyOf(out.array(), out.position());
    }

    public static Message decode(byte[] packet) {
        if (packet.length > MAX_BYTES) throw new IllegalArgumentException("Oversized visual packet");
        ByteBuffer in = ByteBuffer.wrap(packet);
        try {
            if (in.get() != VERSION) throw new IllegalArgumentException("Unknown visual protocol version");
            int op = in.get();
            long id = in.getLong();
            Message result = switch (op) {
                case 1 -> {
                    String effect = get(in, 128), dimension = get(in, 128);
                    Anchor anchor = new Anchor(in.getDouble(), in.getDouble(), in.getDouble(), in.getInt(), get(in, 64));
                    long start = in.getLong();
                    int duration = in.getInt();
                    long seed = in.getLong();
                    int persistent = in.get();
                    if (persistent != 0 && persistent != 1) throw new IllegalArgumentException("Invalid persistence flag");
                    yield new Start(id, effect, dimension, anchor, start, duration, seed, persistent == 1, read(in));
                }
                case 2 -> new Update(id, read(in));
                case 3 -> new Stop(id);
                default -> throw new IllegalArgumentException("Unknown visual message");
            };
            if (in.hasRemaining()) throw new IllegalArgumentException("Trailing visual packet data");
            return result;
        } catch (BufferUnderflowException ex) {
            throw new IllegalArgumentException("Truncated visual packet", ex);
        }
    }

    private static void put(ByteBuffer out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.put((byte) bytes.length).put(bytes);
    }

    private static String get(ByteBuffer in, int limit) {
        int length = Byte.toUnsignedInt(in.get());
        if (length > limit) throw new IllegalArgumentException("Visual string too long");
        byte[] bytes = new byte[length];
        in.get(bytes);
        // Invalid UTF-8 decodes to U+FFFD, which both resource and key validation reject.
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void write(ByteBuffer out, Map<String, Float> parameters) {
        out.put((byte) parameters.size());
        parameters.forEach((name, value) -> {
            put(out, name);
            out.putFloat(value);
        });
    }

    private static Map<String, Float> read(ByteBuffer in) {
        int count = Byte.toUnsignedInt(in.get());
        if (count > 16) throw new IllegalArgumentException("Too many visual parameters");
        Map<String, Float> values = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            if (values.put(get(in, 64), in.getFloat()) != null)
                throw new IllegalArgumentException("Duplicate visual parameter");
        }
        return values;
    }
}
