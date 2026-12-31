package com.kltyton.lumenfx.effect.asset.unreal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Little-endian binary reader for Unreal Engine 4–5.9 {@code .uasset} / {@code .uexp} archives.
 * Handles Unreal {@code FString} (UTF-8 positive length and UTF-16LE negative length), {@code FGuid},
 * {@code FName}, and {@code FPackageIndex} with strict bounds validation.
 */
public final class UAssetBinaryReader {
    private final ByteBuffer buffer;

    public UAssetBinaryReader(byte[] data) {
        this(data, 0, data.length);
    }

    public UAssetBinaryReader(byte[] data, int offset, int length) {
        if (offset < 0 || length < 0 || length > data.length - offset) {
            throw new IllegalArgumentException("Invalid slice [" + offset + ", " + (offset + length) + ") for length " + data.length);
        }
        this.buffer = ByteBuffer.wrap(data, offset, length).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    public int position() { return buffer.position(); }
    public int limit() { return buffer.limit(); }
    public int remaining() { return buffer.remaining(); }

    public void seek(int pos) {
        if (pos < 0 || pos > buffer.limit()) {
            throw new IllegalArgumentException("Seek out of bounds: " + pos + " (limit=" + buffer.limit() + ")");
        }
        buffer.position(pos);
    }

    public void skip(int bytes) {
        if (bytes < 0 || bytes > buffer.remaining()) {
            throw new IllegalArgumentException("Skip out of bounds: " + bytes + " (remaining=" + buffer.remaining() + ")");
        }
        buffer.position(buffer.position() + bytes);
    }

    public byte readInt8() {
        require(1);
        return buffer.get();
    }

    public int readUInt8() {
        return readInt8() & 0xFF;
    }

    public boolean readBool32() {
        return readInt32() != 0;
    }

    public short readInt16() {
        require(2);
        return buffer.getShort();
    }

    public int readUInt16() {
        return readInt16() & 0xFFFF;
    }

    public int readInt32() {
        require(4);
        return buffer.getInt();
    }

    public long readUInt32() {
        return Integer.toUnsignedLong(readInt32());
    }

    public long readInt64() {
        require(8);
        return buffer.getLong();
    }

    public float readFloat() {
        require(4);
        return buffer.getFloat();
    }

    public double readDouble() {
        require(8);
        return buffer.getDouble();
    }

    public byte[] readBytes(int count) {
        if (count < 0 || count > buffer.remaining()) {
            throw new IllegalArgumentException("Byte read out of bounds: " + count + " (remaining=" + buffer.remaining() + ")");
        }
        byte[] out = new byte[count];
        buffer.get(out);
        return out;
    }

    /**
     * Reads an Unreal {@code FString}:
     * length &gt; 0 = null-terminated ANSI/UTF-8 bytes;
     * length &lt; 0 = null-terminated UTF-16LE chars ({@code -length} code units);
     * length == 0 = empty string.
     */
    public String readFString() {
        int rawLength = readInt32();
        if (rawLength == 0) return "";
        if (rawLength > 0) {
            if (rawLength > buffer.remaining() || rawLength > 16 * 1024 * 1024) {
                throw new IllegalArgumentException("Corrupt FString UTF-8 length: " + rawLength);
            }
            byte[] bytes = readBytes(rawLength);
            int strLen = bytes[rawLength - 1] == 0 ? rawLength - 1 : rawLength;
            return new String(bytes, 0, strLen, StandardCharsets.UTF_8);
        } else {
            if (rawLength < -8 * 1024 * 1024) {
                throw new IllegalArgumentException("Corrupt FString UTF-16 length: " + rawLength);
            }
            int charCount = -rawLength;
            int byteCount = Math.multiplyExact(charCount, 2);
            if (byteCount > buffer.remaining() || byteCount > 16 * 1024 * 1024) {
                throw new IllegalArgumentException("Corrupt FString UTF-16 length: " + charCount);
            }
            byte[] bytes = readBytes(byteCount);
            int trimmed = (byteCount >= 2 && bytes[byteCount - 2] == 0 && bytes[byteCount - 1] == 0)
                    ? byteCount - 2 : byteCount;
            return new String(bytes, 0, trimmed, StandardCharsets.UTF_16LE);
        }
    }

    public UUID readGuid() {
        int a = readInt32();
        int b = readInt32();
        int c = readInt32();
        int d = readInt32();
        long msb = (Integer.toUnsignedLong(a) << 32) | Integer.toUnsignedLong(b);
        long lsb = (Integer.toUnsignedLong(c) << 32) | Integer.toUnsignedLong(d);
        return new UUID(msb, lsb);
    }

    /** Reads an Unreal {@code FName} (index into package NameMap + optional instance number). */
    public String readFName(List<String> nameMap) {
        int index = readInt32();
        int number = readInt32();
        if (index < 0 || index >= nameMap.size()) {
            throw new IllegalArgumentException("FName index out of bounds: " + index + " (nameMap.size=" + nameMap.size() + ")");
        }
        String base = nameMap.get(index);
        return number > 0 ? base + "_" + (number - 1) : base;
    }

    private void require(int bytes) {
        if (buffer.remaining() < bytes) {
            throw new IllegalArgumentException("Unexpected EOF at offset " + buffer.position()
                    + " (needed " + bytes + ", remaining " + buffer.remaining() + ")");
        }
    }
}
