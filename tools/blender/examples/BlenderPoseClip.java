// SPDX-License-Identifier: MIT
package example;

import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.gpu.skinning.GltfSkinAsset;
import com.kltyton.lumenfx.client.render.gpu.skinning.GpuSkinning;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** External host example for the Blender extension's sampled LFP1 companion. */
public final class BlenderPoseClip {
    private final GltfSkinAsset asset;
    private final float[][] poses;
    private final double step;
    private final double duration;
    private final byte[] skinDigest;

    private BlenderPoseClip(GltfSkinAsset asset, float[][] poses, double step, double duration, byte[] skinDigest) {
        this.asset = asset;
        this.poses = poses;
        this.step = step;
        this.duration = duration;
        this.skinDigest = skinDigest;
    }

    /** Prepare off the render thread. The caller owns the stream and bounds the two asset inputs. */
    public static BlenderPoseClip read(InputStream input, byte[] skin, byte[] mesh) throws IOException {
        var header = readBuffer(input, 92);
        if (header.getInt() != 0x3150464c) throw new IOException("Expected LFP1");
        int count = header.getInt(), joints = header.getInt();
        double step = header.getDouble(), duration = header.getDouble();
        if (count < 1 || count > 256 || joints < 1 || joints > 65536 || 64L * joints * count > (64L << 20)
                || !(Double.isFinite(step) && step > 0 && Double.isFinite(duration)
                && duration > step * (count - 1))) throw new IOException("Invalid pose budget or duration");
        byte[] skinDigest = new byte[32];
        header.duplicate().get(skinDigest);
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (byte[] data : new byte[][] {skin, mesh}) {
                byte[] expected = new byte[32];
                header.get(expected);
                if (!Arrays.equals(digest.digest(data), expected)) throw new IOException("Mismatched bind asset");
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        var asset = GltfSkinAsset.read(skin);
        if (asset.jointCount() != joints) throw new IOException("Mismatched joint count");
        float[][] poses = new float[count][joints * 16];
        for (float[] pose : poses) {
            readBuffer(input, joints * 64).asFloatBuffer().get(pose);
            for (int i = 0; i < pose.length; i++) {
                if (!(Math.abs(pose[i]) <= 1e15f)
                        || (i & 3) == 3 && Math.abs(pose[i] - ((i & 15) == 15 ? 1f : 0f)) >= 1e-5f)
                    throw new IOException("Invalid pose matrix");
            }
        }
        if (input.read() != -1 || !Arrays.equals(poses[0], asset.exampleWorldMatrices()))
            throw new IOException("Unexpected trailing data or initial pose");
        return new BlenderPoseClip(asset, poses, step, duration, skinDigest);
    }

    /** For a rigid glTF shape clip. The caller closes the stream and selects the visible copies. */
    public Placements readPlacements(InputStream input) throws IOException {
        var header = readBuffer(input, 40);
        if (header.getInt() != 0x3149464c || asset.jointCount() != 1) throw new IOException("Expected rigid LFI1");
        int count = header.getInt();
        byte[] expected = new byte[32];
        header.get(expected);
        if (count < 1 || count > 4096 || !Arrays.equals(expected, skinDigest))
            throw new IOException("Invalid instance count or binding");
        var rows = new float[count * 16];
        readBuffer(input, 64 * count).asFloatBuffer().get(rows);
        if (input.read() != -1) throw new IOException("Unexpected placement data");
        for (int i = 0; i < rows.length; i++) {
            if (!(Math.abs(rows[i]) <= 1e15f)
                    || (i & 3) == 3 && rows[i] != ((i & 15) == 15 ? 1f : 0f))
                throw new IOException("Invalid LFI1 transform");
        }
        return new Placements(rows);
    }

    public final class Placements {
        private final float[] local;

        private Placements(float[] local) { this.local = local; }

        public int count() { return local.length / 16; }

        /** Prepare and cache once per selected copy on a worker, never per render frame. */
        public BlenderPoseClip clip(int index) {
            if (index < 0 || index >= count()) throw new IndexOutOfBoundsException(index);
            float[][] composed = new float[poses.length][16];
            for (int frame = 0; frame < poses.length; frame++) {
                float[] world = poses[frame];
                for (int col = 0; col < 4; col++) {
                    int offset = index * 16 + 4 * col;
                    for (int row = 0; row < 4; row++) {
                        double value = 0;
                        for (int k = 0; k < 4; k++)
                            value += (double) world[k * 4 + row] * local[offset + k];
                        if (!(Math.abs(value) <= 1e15))
                            throw new IllegalArgumentException("Instance world transform out of range");
                        composed[frame][col * 4 + row] = (float) value;
                    }
                }
            }
            return new BlenderPoseClip(asset, composed, step, duration, skinDigest);
        }
    }

    private static ByteBuffer readBuffer(InputStream input, int bytes) throws IOException {
        byte[] data = input.readNBytes(bytes);
        if (data.length != bytes) throw new EOFException("Truncated pose clip");
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    public GltfSkinAsset asset() { return asset; }
    public double stepSeconds() { return step; }
    public double durationSeconds() { return duration; }
    public int sampleCount() { return poses.length; }

    /** Hold the preceding evaluated sample, clamping at both ends. Call on the owning render thread. */
    public GpuSkinning.Surface update(GpuSkinning.Instance target, double seconds) {
        return target.update(poses[sample(seconds)]);
    }

    private int sample(double seconds) {
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Invalid sample time");
        return Math.max(0, Math.min(poses.length - 1, (int) Math.nextUp(seconds / step)));
    }

    /** Upload once on the render thread. Share the read-only clip across instances of this asset. */
    public Resident upload() {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        int row = asset.jointCount() * 64;
        int stride;
        try (var limits = ComputeRuntime.create(device)) {
            long align = limits.storageBufferAlignment();
            long aligned = (row + align - 1) / align * align;
            if (aligned > Math.min(68L << 20, limits.maxStorageBufferBytes()) / poses.length)
                throw new IllegalArgumentException("Pose clip exceeds aligned SSBO budget. Use per-sample update");
            stride = Math.toIntExact(aligned);
        }
        var data = ByteBuffer.allocateDirect(stride * poses.length).order(ByteOrder.LITTLE_ENDIAN);
        var floats = data.asFloatBuffer();
        for (int i = 0; i < poses.length; i++) floats.put(i * stride / 4, poses[i]);
        var buffer = device.createBuffer(() -> "Blender poses",
                LumenGpuBuffer.USAGE_STORAGE | LumenGpuBuffer.USAGE_COPY_DST, data);
        return new Resident(device, buffer, stride, row);
    }

    public final class Resident implements AutoCloseable {
        private final LumenGpuDevice device;
        private final LumenGpuBuffer buffer;
        private final int stride, row;
        private boolean closed;

        private Resident(LumenGpuDevice device, LumenGpuBuffer buffer, int stride, int row) {
            this.device = device;
            this.buffer = buffer;
            this.stride = stride;
            this.row = row;
        }

        public GpuSkinning.Surface update(GpuSkinning.Instance target, double seconds) {
            LumenGpu.assertOnRenderThread();
            if (closed || device != LumenGpu.getDevice()) throw new IllegalStateException("Inactive pose buffer");
            return target.update(buffer.slice(sample(seconds) * stride, row));
        }

        @Override public void close() {
            LumenGpu.assertOnRenderThread();
            if (closed) return;
            if (device != LumenGpu.getDevice()) throw new IllegalStateException("Pose device replaced before close");
            LumenGpu.queueFencedTask(buffer::close);
            closed = true;
        }
    }
}
