package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.mesh.StaticMeshBuffers;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;

/**
 * LFQ1 is a stepped timeline of independent LFMesh snapshots. There is deliberately no vertex,
 * triangle or material-slot correspondence across samples. Prepare on a resource worker.
 */
public final class GltfMeshSequence {
    private static final int MAX_BYTES = 256 << 20;
    private static final int MAX_STEPS = 256;
    private static final int RECORD_BYTES = 52;
    private final double[] ends;
    private final int[] samples;
    private final List<StaticMeshGeometry> geometry;
    private final long residentBytes;
    private final long maxTexels;
    private final int maxIndexBytes;

    private GltfMeshSequence(double[] ends, int[] samples, List<StaticMeshGeometry> geometry,
                             long residentBytes, long maxTexels, int maxIndexBytes) {
        this.ends = ends;
        this.samples = samples;
        this.geometry = List.copyOf(geometry);
        this.residentBytes = residentBytes;
        this.maxTexels = maxTexels;
        this.maxIndexBytes = maxIndexBytes;
    }

    @FunctionalInterface
    public interface MeshSource {
        /** The reader closes each returned stream. The identifier is a complete LFMesh resource path. */
        InputStream open(Identifier path) throws IOException;
    }

    public static GltfMeshSequence load(ResourceProvider resources, Identifier id) throws IOException {
        var index = Identifier.fromNamespaceAndPath(id.getNamespace(), "lumenfx/meshes/" + id.getPath() + ".lfsequence");
        try (var input = resources.getResourceOrThrow(index).open()) {
            return read(input, id, path -> resources.getResourceOrThrow(path).open());
        }
    }

    private static void require(boolean condition, String reason) throws IOException {
        if (!condition) throw new IOException("Invalid LFQ1 " + reason);
    }

    /** The caller owns the index input. Validate the full schedule and memory limits before resolving meshes. */
    public static GltfMeshSequence read(InputStream input, Identifier id, MeshSource source) throws IOException {
        var data = ByteBuffer.wrap(input.readNBytes(13 + MAX_STEPS * (RECORD_BYTES + 12))).order(ByteOrder.LITTLE_ENDIAN);
        require(data.remaining() >= 12 && data.getInt() == 0x3151464c, "header");
        int frames = data.getInt(), count = data.getInt();
        require(frames >= 1 && frames <= MAX_STEPS && count > 0 && count <= frames
                && data.remaining() == count * RECORD_BYTES + frames * 12, "size");
        var rows = new ArrayList<Record>(count);
        var seen = new HashSet<ByteBuffer>();
        long meshBytes = 0, gpu = 0;
        for (int i = 0; i < count; i++) {
            var row = new Record(data.getInt(), data.getInt(), data.getInt(), data.getInt(), data.getInt(), new byte[32]);
            data.get(row.digest);
            require(row.bytes >= 28 && row.bytes <= 64 << 20 && row.vertices > 0 && row.vertices <= 500_000
                    && row.indices >= 3 && row.indices <= 3_000_000 && row.indices % 3 == 0
                    && row.stride >= 64 && row.stride <= 2112 && row.stride % 16 == 0
                    && row.resident >= row.indices * 4 + 16 + row.stride
                    && seen.add(ByteBuffer.wrap(row.digest)), "sample " + i);
            meshBytes += row.bytes;
            gpu += row.resident;
            require(meshBytes <= MAX_BYTES && gpu <= MAX_BYTES, "cache budget");
            rows.add(row);
        }
        double[] ends = new double[frames];
        int[] samples = new int[frames];
        var visited = new BitSet(count);
        double end = 0;
        for (int i = 0; i < frames; i++) {
            ends[i] = data.getDouble();
            samples[i] = data.getInt();
            require(ends[i] > end && ends[i] <= 86400 && samples[i] >= -1 && samples[i] < count, "clock " + i);
            if (samples[i] >= 0) visited.set(samples[i]);
            end = ends[i];
        }
        require(visited.cardinality() == count, "unused mesh");
        var meshes = new ArrayList<StaticMeshGeometry>(count);
        long maxTexels = 0;
        int maxIndexBytes = 0, sections = 0;
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 unavailable", error);
        }
        for (int i = 0; i < count; i++) {
            var row = rows.get(i);
            var path = Identifier.fromNamespaceAndPath(id.getNamespace(),
                    "lumenfx/meshes/" + id.getPath() + String.format(Locale.ROOT, "/frame_%03d.lfmesh", i));
            byte[] payload;
            try (var stream = source.open(path)) {
                payload = stream.readNBytes(row.bytes);
                require(payload.length == row.bytes && stream.read() == -1, "mesh size " + path);
            }
            require(Arrays.equals(row.digest, hash.digest(payload)), "digest " + path);
            var header = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
            int groups = header.getInt(24);
            require(header.getInt(4) == 3 && header.getInt(12) == row.vertices && header.getInt(16) == row.indices
                    && groups > 0 && groups <= 4096, "mesh header " + path);
            sections += groups;
            require(sections <= 8192, "section budget");
            StaticMeshGeometry mesh;
            try {
                mesh = StaticMeshGeometryLoader.load(payload, path);
            } catch (UncheckedIOException | IllegalArgumentException | ArithmeticException error) {
                throw new IOException("Invalid LFQ1 mesh " + path, error);
            }
            require(mesh.vertexTexels() * 16 == row.stride, "vertex stride " + path);
            for (int uv = 0; uv < mesh.textureCoordinateCount(); uv++)
                for (int v = 0; v < row.vertices; v++)
                    for (int a = 0; a < mesh.textureCoordinateWidth(uv); a++)
                        require(Float.isFinite(mesh.textureCoordinate(uv, v, a)), "UV coordinate");
            // StaticMeshBuffers remaps vertices independently in each section.
            int[] marked = new int[row.vertices];
            int generation = 0;
            long bytes = 4L * row.indices + 16L * groups;
            for (var section : mesh.sections()) {
                require(section.indexCount() > 0 && !section.materialSlot().isEmpty()
                        && section.materialSlot().getBytes(StandardCharsets.UTF_8).length <= 4096,
                        "material section " + path);
                generation++;
                int vertices = 0;
                for (int k = 0; k < section.indexCount(); k++) {
                    int v = mesh.index(section.firstIndex() + k);
                    if (marked[v] != generation) {
                        marked[v] = generation;
                        vertices++;
                    }
                }
                bytes += (long) vertices * row.stride;
                maxTexels = Math.max(maxTexels, (long) Math.max(3, vertices) * mesh.vertexTexels());
                maxIndexBytes = Math.max(maxIndexBytes, 4 * section.indexCount());
            }
            require(bytes == row.resident, "resident budget " + path);
            meshes.add(mesh);
        }
        return new GltfMeshSequence(ends, samples, meshes, gpu, maxTexels, maxIndexBytes);
    }

    private record Record(int bytes, int vertices, int indices, int stride, int resident, byte[] digest) {}

    public int frameCount() { return samples.length; }
    public int meshCount() { return geometry.size(); }
    public double duration() { return ends[ends.length - 1]; }
    public double endTime(int frame) { return ends[frame]; }
    public int meshIndex(int frame) { return samples[frame]; }
    public StaticMeshGeometry mesh(int index) { return geometry.get(index); }
    /** Logical GPU storage without transient copies, material textures, reversed winding or driver overhead. */
    public long residentBytes() { return residentBytes; }

    /** Half-open intervals. Looping supports negative time. Non-looping clamps to the first and last frame. */
    public int frameAt(double seconds, boolean loop) {
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Expected finite LFQ1 time");
        if (loop) {
            seconds %= duration();
            if (seconds < 0) seconds = Math.min(seconds + duration(), Math.nextDown(duration()));
        }
        int key = Arrays.binarySearch(ends, seconds);
        return Math.min(key < 0 ? ~key : key + 1, frameCount() - 1);
    }

    /** Prepare once per distinct mesh on a worker. Each pose owns its sampling distribution. */
    public ParticleSurface particleSurface(int meshIndex, Predicate<String> material) {
        return ParticleSurface.builder().mesh(mesh(meshIndex), 1, Objects.requireNonNull(material)).build();
    }

    /**
     * Prepare all unique snapshots on the render thread, outside a render pass. Submit the encoder before
     * first use. A device requiring additional chunk splits is rejected rather than exceeding the caller's cap.
     */
    public Resident upload(LumenCommandEncoder encoder, long budgetBytes) {
        LumenGpu.assertOnRenderThread();
        if (residentBytes > budgetBytes) throw new IllegalArgumentException("LFQ1 GPU budget exceeded");
        var device = LumenGpu.getDevice();
        long allocation = device.getDeviceInfo().limits().maxMemoryAllocationSize();
        long limit;
        try (var runtime = ComputeRuntime.create(device)) {
            limit = Math.min(runtime.maxTexelBufferElements(), allocation / 16);
        }
        if (limit < maxTexels || allocation < maxIndexBytes)
            throw new IllegalArgumentException("Split LFQ1 sections for this device before uploading");
        var buffers = new ArrayList<StaticMeshBuffers>(meshCount());
        try {
            for (var mesh : geometry) buffers.add(new StaticMeshBuffers(encoder, mesh, limit));
            return new Resident(device, buffers);
        } catch (RuntimeException | Error failure) {
            retire(buffers);
            throw failure;
        }
    }

    private static void retire(List<StaticMeshBuffers> buffers) {
        if (!buffers.isEmpty()) LumenGpu.queueFencedTask(() -> buffers.forEach(StaticMeshBuffers::close));
    }

    /** Borrowed existing mesh draw chunks. Empty keys produce no draws. No upload or readback when seeking. */
    public final class Resident implements AutoCloseable {
        private final LumenGpuDevice device;
        private final List<StaticMeshBuffers> buffers;
        private boolean closed;

        private Resident(LumenGpuDevice device, List<StaticMeshBuffers> buffers) {
            this.device = device;
            this.buffers = buffers;
        }

        public List<StaticMeshBuffers.Chunk> chunks(double seconds, boolean loop) {
            LumenGpu.assertOnRenderThread();
            if (closed || device != LumenGpu.getDevice()) throw new IllegalStateException("Inactive LFQ1 player");
            int index = meshIndex(frameAt(seconds, loop));
            return index < 0 ? List.of() : buffers.get(index).chunks();
        }

        @Override public void close() {
            LumenGpu.assertOnRenderThread();
            if (closed) return;
            if (device != LumenGpu.getDevice()) throw new IllegalStateException("Close LFQ1 before replacing device");
            retire(buffers);
            closed = true;
        }
    }
}
