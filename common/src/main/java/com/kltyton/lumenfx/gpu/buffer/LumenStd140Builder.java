package com.kltyton.lumenfx.gpu.buffer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.joml.Matrix4fc;
import org.joml.Vector2fc;
import org.joml.Vector2ic;
import org.joml.Vector3fc;
import org.joml.Vector3ic;
import org.joml.Vector4fc;
import org.joml.Vector4ic;
import org.lwjgl.system.MemoryStack;

/** Pure Java 17 std140 uniform buffer packer matching GLSL/Vulkan std140 layout rules. */
public final class LumenStd140Builder {
    private final ByteBuffer buffer;
    private final int startPosition;

    private LumenStd140Builder(ByteBuffer buffer) {
        this.buffer = buffer.order(ByteOrder.LITTLE_ENDIAN);
        this.startPosition = buffer.position();
    }

    public static LumenStd140Builder intoBuffer(ByteBuffer buffer) {
        return new LumenStd140Builder(buffer);
    }

    public static LumenStd140Builder onStack(MemoryStack stack, int size) {
        return new LumenStd140Builder(stack.malloc(size));
    }

    public ByteBuffer get() {
        int end = buffer.position();
        ByteBuffer view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        view.position(startPosition);
        view.limit(end);
        return view.slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    public LumenStd140Builder align(int alignment) {
        int rel = buffer.position() - startPosition;
        int rem = rel % alignment;
        if (rem != 0) {
            int pad = alignment - rem;
            for (int i = 0; i < pad; i++) buffer.put((byte) 0);
        }
        return this;
    }

    public LumenStd140Builder putFloat(float v) {
        align(4);
        buffer.putFloat(v);
        return this;
    }

    public LumenStd140Builder putInt(int v) {
        align(4);
        buffer.putInt(v);
        return this;
    }

    public LumenStd140Builder putVec2(float x, float y) {
        align(8);
        buffer.putFloat(x).putFloat(y);
        return this;
    }

    public LumenStd140Builder putVec2(Vector2fc v) {
        return putVec2(v.x(), v.y());
    }

    public LumenStd140Builder putIVec2(int x, int y) {
        align(8);
        buffer.putInt(x).putInt(y);
        return this;
    }

    public LumenStd140Builder putIVec2(Vector2ic v) {
        return putIVec2(v.x(), v.y());
    }

    public LumenStd140Builder putVec3(float x, float y, float z) {
        align(16);
        buffer.putFloat(x).putFloat(y).putFloat(z);
        return this;
    }

    public LumenStd140Builder putVec3(Vector3fc v) {
        return putVec3(v.x(), v.y(), v.z());
    }

    public LumenStd140Builder putIVec3(int x, int y, int z) {
        align(16);
        buffer.putInt(x).putInt(y).putInt(z);
        return this;
    }

    public LumenStd140Builder putIVec3(Vector3ic v) {
        return putIVec3(v.x(), v.y(), v.z());
    }

    public LumenStd140Builder putVec4(float x, float y, float z, float w) {
        align(16);
        buffer.putFloat(x).putFloat(y).putFloat(z).putFloat(w);
        return this;
    }

    public LumenStd140Builder putVec4(Vector4fc v) {
        return putVec4(v.x(), v.y(), v.z(), v.w());
    }

    public LumenStd140Builder putIVec4(int x, int y, int z, int w) {
        align(16);
        buffer.putInt(x).putInt(y).putInt(z).putInt(w);
        return this;
    }

    public LumenStd140Builder putIVec4(Vector4ic v) {
        return putIVec4(v.x(), v.y(), v.z(), v.w());
    }

    public LumenStd140Builder putMat4f(Matrix4fc m) {
        align(16);
        if (buffer.isDirect()) {
            int pos = buffer.position();
            m.get(pos, buffer);
            buffer.position(pos + 64);
        } else {
            buffer.putFloat(m.m00()).putFloat(m.m01()).putFloat(m.m02()).putFloat(m.m03())
                    .putFloat(m.m10()).putFloat(m.m11()).putFloat(m.m12()).putFloat(m.m13())
                    .putFloat(m.m20()).putFloat(m.m21()).putFloat(m.m22()).putFloat(m.m23())
                    .putFloat(m.m30()).putFloat(m.m31()).putFloat(m.m32()).putFloat(m.m33());
        }
        return this;
    }
}
