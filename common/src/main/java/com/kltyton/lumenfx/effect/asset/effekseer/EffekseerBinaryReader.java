package com.kltyton.lumenfx.effect.asset.effekseer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Little-endian binary reader matching {@code Effekseer::BinaryReader<true>} layout rules,
 * including UTF-16LE length-prefixed strings and primitive random/vector/color structs.
 */
public final class EffekseerBinaryReader {
    public record RandomInt(int max, int min) {
        public double mid() { return 0.5 * ((double) min + (double) max); }
    }

    public record RandomFloat(float max, float min) {
        public float mid() { return 0.5f * (min + max); }
    }

    public record Vec2(float x, float y) { }

    public record Vec3(float x, float y, float z) {
        public static final Vec3 ZERO = new Vec3(0f, 0f, 0f);
        public static final Vec3 ONE = new Vec3(1f, 1f, 1f);
        public Vec3 scale(float s) { return new Vec3(x * s, y * s, z * s); }
        public Vec3 add(Vec3 o) { return new Vec3(x + o.x, y + o.y, z + o.z); }
    }

    public record RandomVec2(Vec2 max, Vec2 min) {
        public Vec2 mid() { return new Vec2(0.5f * (min.x + max.x), 0.5f * (min.y + max.y)); }
    }

    public record RandomVec3(Vec3 max, Vec3 min) {
        public Vec3 mid() {
            return new Vec3(0.5f * (min.x + max.x), 0.5f * (min.y + max.y), 0.5f * (min.z + max.z));
        }
    }

    public record RectF(float x, float y, float width, float height) { }

    public record ColorRgba(int r, int g, int b, int a) {
        public static final ColorRgba WHITE = new ColorRgba(255, 255, 255, 255);
        public float rf() { return (r & 0xFF) / 255.0f; }
        public float gf() { return (g & 0xFF) / 255.0f; }
        public float bf() { return (b & 0xFF) / 255.0f; }
        public float af() { return (a & 0xFF) / 255.0f; }
    }

    private final byte[] data;
    private final ByteBuffer buffer;

    public EffekseerBinaryReader(byte[] data) {
        this(data, 0, data.length);
    }

    public EffekseerBinaryReader(byte[] data, int offset, int length) {
        this.data = data;
        this.buffer = ByteBuffer.wrap(data, offset, length).order(ByteOrder.LITTLE_ENDIAN);
    }

    public int position() { return buffer.position(); }
    public int limit() { return buffer.limit(); }
    public int remaining() { return buffer.remaining(); }
    public void position(int pos) { buffer.position(pos); }

    public void skip(int bytes) {
        if (bytes < 0 || bytes > remaining()) {
            throw new IllegalArgumentException("Effekseer binary skip out of bounds: " + bytes + " (remaining=" + remaining() + ")");
        }
        buffer.position(buffer.position() + bytes);
    }

    public byte readByte() {
        ensureRemaining(1);
        return buffer.get();
    }

    public int readUint8() {
        return readByte() & 0xFF;
    }

    public short readInt16() {
        ensureRemaining(2);
        return buffer.getShort();
    }

    public int readUint16() {
        return readInt16() & 0xFFFF;
    }

    public int readInt32() {
        ensureRemaining(4);
        return buffer.getInt();
    }

    public int peekInt32() {
        ensureRemaining(4);
        return buffer.getInt(buffer.position());
    }

    public float readFloat() {
        ensureRemaining(4);
        return buffer.getFloat();
    }

    public double readDouble() {
        ensureRemaining(8);
        return buffer.getDouble();
    }

    public byte[] readBytes(int count) {
        if (count < 0 || count > remaining()) {
            throw new IllegalArgumentException("Effekseer binary readBytes out of bounds: " + count);
        }
        byte[] out = new byte[count];
        buffer.get(out);
        return out;
    }

    public String readFourCc() {
        byte[] b = readBytes(4);
        return new String(b, StandardCharsets.US_ASCII);
    }

    /** Reads Effekseer's UTF-16LE string: {@code int32 charCount} followed by {@code char16_t[charCount]}. */
    public String readUtf16String() {
        int charCount = readInt32();
        if (charCount < 0 || charCount > 65536) {
            throw new IllegalArgumentException("Invalid Effekseer UTF-16 string length: " + charCount);
        }
        if (charCount == 0) return "";
        byte[] raw = readBytes(Math.multiplyExact(charCount, 2));
        String decoded = new String(raw, StandardCharsets.UTF_16LE);
        int nul = decoded.indexOf('\0');
        return nul >= 0 ? decoded.substring(0, nul) : decoded;
    }

    public List<String> readUtf16StringList(int maxCount) {
        int count = readInt32();
        if (count < 0 || count > maxCount) {
            throw new IllegalArgumentException("Invalid Effekseer resource list count: " + count);
        }
        List<String> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(readUtf16String());
        }
        return List.copyOf(list);
    }

    public RandomInt readRandomInt() {
        int max = readInt32();
        int min = readInt32();
        return new RandomInt(max, min);
    }

    public RandomFloat readRandomFloat() {
        float max = readFloat();
        float min = readFloat();
        return new RandomFloat(max, min);
    }

    public Vec2 readVec2() {
        return new Vec2(readFloat(), readFloat());
    }

    public Vec3 readVec3() {
        return new Vec3(readFloat(), readFloat(), readFloat());
    }

    public RandomVec2 readRandomVec2() {
        Vec2 max = readVec2();
        Vec2 min = readVec2();
        return new RandomVec2(max, min);
    }

    public RandomVec3 readRandomVec3() {
        Vec3 max = readVec3();
        Vec3 min = readVec3();
        return new RandomVec3(max, min);
    }

    public RectF readRectF() {
        return new RectF(readFloat(), readFloat(), readFloat(), readFloat());
    }

    public ColorRgba readColorRgba() {
        int r = readUint8();
        int g = readUint8();
        int b = readUint8();
        int a = readUint8();
        return new ColorRgba(r, g, b, a);
    }

    public void skipRefMinMax() {
        skip(8); // int32 Max, int32 Min
    }

    public byte[] sliceBacking() {
        return data;
    }

    private void ensureRemaining(int needed) {
        if (remaining() < needed) {
            throw new IllegalArgumentException("Unexpected EOF in Effekseer binary: needed " + needed
                    + " bytes, remaining " + remaining() + " at offset " + position());
        }
    }

    /**
     * Normalizes a relative asset path stored inside an {@code .efkefc}/{@code .efk} file
     * (converting Windows backslashes, collapsing {@code .} and {@code ..} segments, and
     * stripping leading slashes).
     */
    public static String normalizeRelativePath(String baseDir, String relativePath) {
        String raw = (relativePath == null ? "" : relativePath.trim()).replace('\\', '/');
        if (raw.isEmpty()) return "";
        String combined = (baseDir == null || baseDir.isEmpty() || raw.startsWith("/"))
                ? raw
                : baseDir.replace('\\', '/') + "/" + raw;
        Deque<String> parts = new ArrayDeque<>();
        for (String seg : combined.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!parts.isEmpty()) parts.removeLast();
            } else {
                parts.addLast(seg);
            }
        }
        return String.join("/", parts);
    }

    /** Produces a Minecraft-safe lowercase resource path while preserving directory separators. */
    public static String toMinecraftSafePath(String path) {
        String lower = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '/' || c == '.' || c == '_' || c == '-') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        return out.toString();
    }
}
