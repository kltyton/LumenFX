package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.curve.ColorFunction;
import com.kltyton.lumenfx.effect.curve.ScalarFunction;
import com.kltyton.lumenfx.effect.noise.FieldSampling;
import com.kltyton.lumenfx.effect.noise.VectorFieldVolume;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;
import org.lwjgl.system.MemoryUtil;

/**
 * Immutable-per-definition GPU catalog baking {@link EmitterDefinition} parameters, 64-sample min/max
 * curve LUTs, and 3D {@link VectorFieldVolume} payloads into contiguous SSBOs uploaded only on demand.
 */
final class JsonGpuEffectCatalog implements AutoCloseable {
    static final int DEF_FLOATS = 64; // 16 vec4 = 256 bytes per EmitterDefinition
    static final int LUT_SAMPLES = 64;
    static final int LUT_STRIDE_VEC2 = LUT_SAMPLES; // 64 vec2 = 128 floats per ScalarFunction

    static final int FLAG_LOCAL_SPACE = 1 << 0;
    static final int FLAG_IS_RIBBON = 1 << 1;
    static final int FLAG_ATTACH_HEAD = 1 << 2;
    static final int FLAG_UV_DISTANCE = 1 << 3;
    static final int FLAG_SCALE_SIZE_WITH_OWNER = 1 << 4;
    static final int FLAG_HAS_VECTOR_FIELD = 1 << 5;
    static final int FLAG_VF_SOURCE_COORDS = 1 << 6;
    static final int FLAG_VF_TILE_X = 1 << 7;
    static final int FLAG_VF_TILE_Y = 1 << 8;
    static final int FLAG_VF_TILE_Z = 1 << 9;
    static final int FLAG_VF_OWNER_SCALE = 1 << 10;
    static final int FLAG_HAS_DISPLACEMENT_NOISE = 1 << 11;
    static final int FLAG_SHAPE_SURFACE = 1 << 12;
    static final int FLAG_COLOR_RANDOM_TIME = 1 << 13;
    static final int FLAG_START_COLOR_RANDOM_TIME = 1 << 14;

    private final Map<EmitterDefinition, Integer> defIndices = new IdentityHashMap<>();
    private final Map<VectorFieldVolume, Integer> vfOffsets = new IdentityHashMap<>();

    private float[] defsData = new float[DEF_FLOATS * 32];
    private int defCount;

    private float[] lutData = new float[LUT_SAMPLES * 2 * 256];
    private int lutVec2Count;

    private float[] vfData = new float[4 * 64]; // vec4 entries
    private int vfVec4Count = 1; // index 0 reserved as zero vector

    private LumenGpuBuffer defsBuffer;
    private LumenGpuBuffer lutBuffer;
    private LumenGpuBuffer vfBuffer;
    private boolean dirty = true;

    int register(EmitterDefinition def) {
        Integer existing = defIndices.get(def);
        if (existing != null) return existing;
        int idx = defCount++;
        defIndices.put(def, idx);
        ensureDefsCapacity(defCount * DEF_FLOATS);

        int lutLifetime = bakeScalar(def.lifetime());
        int lutWidth = bakeScalar(def.width());
        int lutHeight = bakeScalar(def.height());
        int lutRotation = bakeScalar(def.rotation());
        int lutAngularVel = bakeScalar(def.angularVelocity());
        int lutStartSpeed = bakeScalar(def.startSpeed());
        int lutDrag = bakeScalar(def.drag());
        int lutSizeOverLife = bakeScalar(def.sizeOverLife());
        int lutVelX = bakeScalar(def.velocityOverLife().get(0));
        int lutVelY = bakeScalar(def.velocityOverLife().get(1));
        int lutVelZ = bakeScalar(def.velocityOverLife().get(2));
        int lutAtlasFrame = bakeScalar(def.atlasFrame());
        int lutForceX = bakeScalar(def.forceOverLife().get(0));
        int lutForceY = bakeScalar(def.forceOverLife().get(1));
        int lutForceZ = bakeScalar(def.forceOverLife().get(2));

        // 12 consecutive LUT blocks: startColor RGBA (0..3), colorOverLife RGBA (4..7), customData (8..11)
        int lutColorCustomBase = bakeColor(def.startColor());
        bakeColor(def.colorOverLife());
        for (int c = 0; c < 4; c++) {
            bakeScalar(def.customData().get(c));
        }

        int flags = 0;
        if (def.localSpace()) flags |= FLAG_LOCAL_SPACE;
        if (def.renderer() == EmitterDefinition.Renderer.RIBBON) flags |= FLAG_IS_RIBBON;
        if (def.attachHead()) flags |= FLAG_ATTACH_HEAD;
        if (def.uvMode() == EmitterDefinition.UvMode.DISTANCE) flags |= FLAG_UV_DISTANCE;
        if (def.scaleSizeWithOwner()) flags |= FLAG_SCALE_SIZE_WITH_OWNER;
        if (def.shape().surface()) flags |= FLAG_SHAPE_SURFACE;
        if (def.colorOverLife().randomTime()) flags |= FLAG_COLOR_RANDOM_TIME;
        if (def.startColor().randomTime()) flags |= FLAG_START_COLOR_RANDOM_TIME;

        var noise = def.noise();
        boolean hasStrength = noise.strength().x != 0 || noise.strength().y != 0 || noise.strength().z != 0;
        FieldSampling field = noise.field();
        int vfOffset = 0;
        int vfSizeX = 1, vfSizeY = 1, vfSizeZ = 1;
        float vfMinX = 0, vfMinY = 0, vfMinZ = 0, vfMaxX = 1, vfMaxY = 1, vfMaxZ = 1;
        float vfOffX = 0, vfOffY = 0, vfOffZ = 0;
        float vfSeedX = 0, vfSeedY = 0, vfSeedZ = 0;
        if (hasStrength && noise.mode() == EmitterDefinition.NoiseMode.VECTOR_FIELD && field != null) {
            flags |= FLAG_HAS_VECTOR_FIELD;
            VectorFieldVolume vol = field.volume();
            if (vol.sourceCoordinates()) flags |= FLAG_VF_SOURCE_COORDS;
            if (field.tileX()) flags |= FLAG_VF_TILE_X;
            if (field.tileY()) flags |= FLAG_VF_TILE_Y;
            if (field.tileZ()) flags |= FLAG_VF_TILE_Z;
            if (field.ownerScale()) flags |= FLAG_VF_OWNER_SCALE;
            vfOffset = registerVectorField(vol);
            vfSizeX = vol.sizeX();
            vfSizeY = vol.sizeY();
            vfSizeZ = vol.sizeZ();
            vfMinX = (float) vol.minX();
            vfMinY = (float) vol.minY();
            vfMinZ = (float) vol.minZ();
            vfMaxX = (float) vol.maxX();
            vfMaxY = (float) vol.maxY();
            vfMaxZ = (float) vol.maxZ();
            vfOffX = (float) field.offsetScale().x;
            vfOffY = (float) field.offsetScale().y;
            vfOffZ = (float) field.offsetScale().z;
            vfSeedX = field.seedX();
            vfSeedY = field.seedY();
            vfSeedZ = field.seedZ();
        } else if (hasStrength && noise.mode() == EmitterDefinition.NoiseMode.DISPLACEMENT) {
            flags |= FLAG_HAS_DISPLACEMENT_NOISE;
        }

        int base = idx * DEF_FLOATS;
        float[] d = defsData;
        // 0: startDir.xyz, 0
        d[base + 0] = (float) def.startDirection().x;
        d[base + 1] = (float) def.startDirection().y;
        d[base + 2] = (float) def.startDirection().z;
        d[base + 3] = 0f;
        // 1: velMin.xyz, flags
        d[base + 4] = (float) def.velocityMinimum().x;
        d[base + 5] = (float) def.velocityMinimum().y;
        d[base + 6] = (float) def.velocityMinimum().z;
        d[base + 7] = Float.intBitsToFloat(flags);
        // 2: velMax.xyz, uvDistance
        d[base + 8] = (float) def.velocityMaximum().x;
        d[base + 9] = (float) def.velocityMaximum().y;
        d[base + 10] = (float) def.velocityMaximum().z;
        d[base + 11] = (float) def.uvDistance();
        // 3: accel.xyz, noiseFreq
        d[base + 12] = (float) def.acceleration().x;
        d[base + 13] = (float) def.acceleration().y;
        d[base + 14] = (float) def.acceleration().z;
        d[base + 15] = (float) noise.frequency();
        // 4: noiseStrength.xyz, shapeAngle
        d[base + 16] = (float) noise.strength().x;
        d[base + 17] = (float) noise.strength().y;
        d[base + 18] = (float) noise.strength().z;
        d[base + 19] = (float) def.shape().angle();
        // 5: noiseScroll.xyz, shapeType
        d[base + 20] = (float) noise.scroll().x;
        d[base + 21] = (float) noise.scroll().y;
        d[base + 22] = (float) noise.scroll().z;
        d[base + 23] = Float.intBitsToFloat(shapeTypeCode(def.shape().type()));
        // 6: shapeSize.xyz, atlasRow
        d[base + 24] = (float) def.shape().size().x;
        d[base + 25] = (float) def.shape().size().y;
        d[base + 26] = (float) def.shape().size().z;
        d[base + 27] = Float.intBitsToFloat(def.atlasRow());
        // 7: vfMin.xyz, vfOffX
        d[base + 28] = vfMinX;
        d[base + 29] = vfMinY;
        d[base + 30] = vfMinZ;
        d[base + 31] = vfOffX;
        // 8: vfMax.xyz, vfOffY
        d[base + 32] = vfMaxX;
        d[base + 33] = vfMaxY;
        d[base + 34] = vfMaxZ;
        d[base + 35] = vfOffY;
        // 9: vfSeed.xyz, vfOffZ
        d[base + 36] = vfSeedX;
        d[base + 37] = vfSeedY;
        d[base + 38] = vfSeedZ;
        d[base + 39] = vfOffZ;
        // 10: vfDims.xyz, vfVec4Offset
        d[base + 40] = Float.intBitsToFloat(vfSizeX);
        d[base + 41] = Float.intBitsToFloat(vfSizeY);
        d[base + 42] = Float.intBitsToFloat(vfSizeZ);
        d[base + 43] = Float.intBitsToFloat(vfOffset);
        // 11: maxParticles, subdivisions, widthSegments, (atlasColumns << 16 | atlasRows)
        d[base + 44] = Float.intBitsToFloat(def.maximumParticles());
        d[base + 45] = Float.intBitsToFloat(def.subdivisions());
        d[base + 46] = Float.intBitsToFloat(def.widthSegments());
        d[base + 47] = Float.intBitsToFloat((def.atlasColumns() << 16) | (def.atlasRows() & 0xffff));
        // 12: lutBase0
        d[base + 48] = Float.intBitsToFloat(lutLifetime);
        d[base + 49] = Float.intBitsToFloat(lutWidth);
        d[base + 50] = Float.intBitsToFloat(lutHeight);
        d[base + 51] = Float.intBitsToFloat(lutRotation);
        // 13: lutBase1
        d[base + 52] = Float.intBitsToFloat(lutAngularVel);
        d[base + 53] = Float.intBitsToFloat(lutStartSpeed);
        d[base + 54] = Float.intBitsToFloat(lutDrag);
        d[base + 55] = Float.intBitsToFloat(lutSizeOverLife);
        // 14: lutBase2
        d[base + 56] = Float.intBitsToFloat(lutVelX);
        d[base + 57] = Float.intBitsToFloat(lutVelY);
        d[base + 58] = Float.intBitsToFloat(lutVelZ);
        d[base + 59] = Float.intBitsToFloat(lutAtlasFrame);
        // 15: lutBase3
        d[base + 60] = Float.intBitsToFloat(lutForceX);
        d[base + 61] = Float.intBitsToFloat(lutForceY);
        d[base + 62] = Float.intBitsToFloat(lutForceZ);
        d[base + 63] = Float.intBitsToFloat(lutColorCustomBase);

        dirty = true;
        return idx;
    }

    private int bakeScalar(ScalarFunction fn) {
        int baseVec2 = lutVec2Count;
        lutVec2Count += LUT_STRIDE_VEC2;
        ensureLutCapacity(lutVec2Count * 2);
        int f = baseVec2 * 2;
        for (int i = 0; i < LUT_SAMPLES; i++) {
            double t = i / (double) (LUT_SAMPLES - 1);
            lutData[f++] = (float) fn.sample(t, 0.0);
            lutData[f++] = (float) fn.sample(t, 1.0);
        }
        return baseVec2;
    }

    private int bakeColor(ColorFunction fn) {
        int baseVec2 = lutVec2Count;
        lutVec2Count += LUT_STRIDE_VEC2 * 4;
        ensureLutCapacity(lutVec2Count * 2);
        int f = baseVec2 * 2;
        for (int ch = 0; ch < 4; ch++) {
            for (int i = 0; i < LUT_SAMPLES; i++) {
                double t = i / (double) (LUT_SAMPLES - 1);
                lutData[f++] = (float) fn.sampleChannel(ch, t, 0.0, t);
                lutData[f++] = (float) fn.sampleChannel(ch, t, 1.0, t);
            }
        }
        return baseVec2;
    }

    private int registerVectorField(VectorFieldVolume vol) {
        Integer existing = vfOffsets.get(vol);
        if (existing != null) return existing;
        int sx = vol.sizeX(), sy = vol.sizeY(), sz = vol.sizeZ();
        int cells = Math.multiplyExact(Math.multiplyExact(sx, sy), sz);
        int baseVec4 = vfVec4Count;
        vfVec4Count += cells;
        ensureVfCapacity(vfVec4Count * 4);
        double[] sample = new double[3];
        int out = baseVec4 * 4;
        // Store in raw texel order (x + sx * (y + sy * z)) matching VectorFieldVolume.sampleTexels
        for (int z = 0; z < sz; z++) {
            for (int y = 0; y < sy; y++) {
                for (int x = 0; x < sx; x++) {
                    vol.loadSource(x, vol.sourceCoordinates() ? y : z, vol.sourceCoordinates() ? z : y, sample, 0);
                    // Re-order back into the volume's native axis order so GLSL sampleTexels matches 1:1
                    if (vol.sourceCoordinates()) {
                        vfData[out++] = (float) sample[0];
                        vfData[out++] = (float) sample[1];
                        vfData[out++] = (float) sample[2];
                        vfData[out++] = 0f;
                    } else {
                        vfData[out++] = (float) sample[0];
                        vfData[out++] = (float) sample[2];
                        vfData[out++] = (float) sample[1];
                        vfData[out++] = 0f;
                    }
                }
            }
        }
        vfOffsets.put(vol, baseVec4);
        return baseVec4;
    }

    static int shapeTypeCode(EmitterDefinition.ShapeType type) {
        return switch (type) {
            case POINT -> 0;
            case BOX -> 1;
            case SPHERE -> 2;
            case CYLINDER -> 3;
            case CONE -> 4;
            case CIRCLE -> 5;
            case HEMISPHERE -> 6;
            case EDGE -> 7;
            case BOX_EDGE -> 8;
            default -> 0;
        };
    }

    void syncGpu(LumenCommandEncoder encoder) {
        if (!dirty || defCount == 0) return;
        defsBuffer = uploadFloatBuffer(encoder, defsBuffer, "LumenFX JSON GPU Defs", defsData, defCount * DEF_FLOATS);
        lutBuffer = uploadFloatBuffer(encoder, lutBuffer, "LumenFX JSON GPU CurveLUT", lutData, lutVec2Count * 2);
        vfBuffer = uploadFloatBuffer(encoder, vfBuffer, "LumenFX JSON GPU VectorFields", vfData, vfVec4Count * 4);
        dirty = false;
    }

    LumenGpuBuffer defsBuffer() { return defsBuffer; }
    LumenGpuBuffer lutBuffer() { return lutBuffer; }
    LumenGpuBuffer vfBuffer() { return vfBuffer; }
    int defCount() { return defCount; }
    int lutVec2Count() { return lutVec2Count; }
    int vfVec4Count() { return vfVec4Count; }
    float[] rawDefsForTest() { return defsData; }
    float[] rawLutForTest() { return lutData; }

    private static LumenGpuBuffer uploadFloatBuffer(LumenCommandEncoder encoder, LumenGpuBuffer current, String label,
                                               float[] src, int floatCount) {
        long bytes = Math.max(16L, (long) floatCount * Float.BYTES);
        LumenGpuBuffer target = current;
        if (target == null || target.size() < bytes) {
            if (target != null) target.close();
            long alloc = Math.max(bytes, current == null ? bytes : current.size() * 2L);
            target = LumenGpu.getDevice().createBuffer(() -> label,
                    ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), alloc);
        }
        ByteBuffer tmp = MemoryUtil.memAlloc((int) bytes);
        try {
            tmp.order(ByteOrder.nativeOrder()).asFloatBuffer().put(src, 0, floatCount);
            tmp.limit((int) bytes);
            encoder.writeToBuffer(target.slice(0, bytes), tmp);
        } finally {
            MemoryUtil.memFree(tmp);
        }
        return target;
    }

    private void ensureDefsCapacity(int needed) {
        if (needed <= defsData.length) return;
        defsData = Arrays.copyOf(defsData, Math.max(needed, defsData.length * 2));
    }

    private void ensureLutCapacity(int needed) {
        if (needed <= lutData.length) return;
        lutData = Arrays.copyOf(lutData, Math.max(needed, lutData.length * 2));
    }

    private void ensureVfCapacity(int needed) {
        if (needed <= vfData.length) return;
        vfData = Arrays.copyOf(vfData, Math.max(needed, vfData.length * 2));
    }

    @Override
    public void close() {
        if (defsBuffer != null) { defsBuffer.close(); defsBuffer = null; }
        if (lutBuffer != null) { lutBuffer.close(); lutBuffer = null; }
        if (vfBuffer != null) { vfBuffer.close(); vfBuffer = null; }
        defIndices.clear();
        vfOffsets.clear();
        defCount = 0;
        lutVec2Count = 0;
        vfVec4Count = 1;
        dirty = true;
    }
}
