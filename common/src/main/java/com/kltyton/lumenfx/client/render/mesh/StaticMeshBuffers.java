package com.kltyton.lumenfx.client.render.mesh;

import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Material sections partitioned only at the device's actual texel-buffer limit. */
public final class StaticMeshBuffers implements AutoCloseable {
    public static final class Chunk implements MeshDrawChunk, AutoCloseable {
        private final StaticMeshGeometry.Section section;
        private final int firstSourceIndex;
        private final LumenGpuBuffer vertices, indices, info;
        private LumenGpuBuffer reversed;

        private Chunk(StaticMeshGeometry.Section section, int firstSourceIndex, LumenGpuBuffer vertices, LumenGpuBuffer indices, LumenGpuBuffer info) {
            this.section = section;
            this.firstSourceIndex = firstSourceIndex;
            this.vertices = vertices;
            this.indices = indices;
            this.info = info;
        }

        @Override public StaticMeshGeometry.Section section() { return section; }
        @Override public int indexCount() { return (int) (indices.size() / Integer.BYTES); }
        @Override public LumenGpuBuffer vertices() { return vertices; }
        @Override public LumenGpuBuffer indices() { return indices; }
        @Override public LumenGpuBuffer info() { return info; }

        public LumenGpuBuffer reversedIndices(LumenCommandEncoder encoder, StaticMeshGeometry geometry) {
            if (reversed == null) {
                var remap = new Int2IntOpenHashMap();
                remap.defaultReturnValue(-1);
                int[] triangleIndices = new int[indexCount()];
                for (int index = 0; index < triangleIndices.length; index++) {
                    int vertex = geometry.index(firstSourceIndex + index);
                    int next = remap.size();
                    int previous = remap.putIfAbsent(vertex, next);
                    triangleIndices[index] = previous < 0 ? next : previous;
                }
                reversed = uploadIndices(encoder, triangleIndices, true);
            }
            return reversed;
        }

        @Override public void close() {
            if (reversed != null) reversed.close();
            info.close();
            indices.close();
            vertices.close();
        }
    }

    private final List<Chunk> chunks;

    public StaticMeshBuffers(LumenCommandEncoder encoder, StaticMeshGeometry geometry, long maximumTexels) {
        LumenGpu.assertOnRenderThread();
        int maximumVertices = (int)Math.min(Integer.MAX_VALUE, maximumTexels / geometry.vertexTexels());
        long maximumIndices = Math.min(Integer.MAX_VALUE,
                LumenGpu.getDevice().getDeviceInfo().limits().maxMemoryAllocationSize() / Integer.BYTES);
        if (maximumVertices < 3) throw new IllegalArgumentException("Device cannot hold one static mesh triangle");
        List<Chunk> uploaded = new ArrayList<>();
        try {
            var remap = new Int2IntOpenHashMap();
            remap.defaultReturnValue(-1);
            var vertices = new IntArrayList();
            var indices = new IntArrayList();
            for (StaticMeshGeometry.Section section : geometry.sections()) {
                remap.clear();
                vertices.clear();
                indices.clear();
                int end = Math.addExact(section.firstIndex(), section.indexCount());
                int firstSourceIndex = section.firstIndex();
                for (int triangle = section.firstIndex(); triangle < end; triangle += 3) {
                    int additions = 0;
                    for (int corner = 0; corner < 3; corner++) {
                        int vertex = geometry.index(triangle + corner);
                        boolean first = true;
                        for (int previous = 0; previous < corner; previous++)
                            if (geometry.index(triangle + previous) == vertex) first = false;
                        if (first && !remap.containsKey(vertex)) additions++;
                    }
                    if ((long)vertices.size() + additions > maximumVertices || (long)indices.size() + 3 > maximumIndices) {
                        uploaded.add(upload(encoder, geometry, section, firstSourceIndex, vertices, indices));
                        firstSourceIndex = triangle;
                        remap.clear(); vertices.clear(); indices.clear();
                    }
                    for (int corner = 0; corner < 3; corner++) {
                        int vertex = geometry.index(triangle + corner);
                        int mapped = remap.get(vertex);
                        if (mapped < 0) {
                            mapped = vertices.size();
                            remap.put(vertex, mapped);
                            vertices.add(vertex);
                        }
                        indices.add(mapped);
                    }
                }
                if (!indices.isEmpty()) uploaded.add(upload(encoder, geometry, section, firstSourceIndex, vertices, indices));
            }
            chunks = List.copyOf(uploaded);
        } catch (RuntimeException | Error error) {
            uploaded.forEach(Chunk::close);
            throw error;
        }
    }

    private static Chunk upload(LumenCommandEncoder encoder, StaticMeshGeometry geometry, StaticMeshGeometry.Section section,
                                int firstSourceIndex, IntArrayList sourceVertices, IntArrayList sourceIndices) {
        LumenGpuBuffer vertices = null, indices = null, info = null;
        try {
            long vertexBytes = Math.multiplyExact(Math.multiplyExact((long)sourceVertices.size(), geometry.vertexTexels()), 16);
            vertices = LumenGpu.getDevice().createBuffer(() -> "Niagara static mesh vertices",
                    LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | LumenGpuBuffer.USAGE_COPY_DST, vertexBytes);
            LumenGpuBufferSlice vertexUpload;
            try (var memory = encoder.transientMemory().allocateGpuMapped(vertexBytes, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                var data = memory.data().order(ByteOrder.nativeOrder());
                for (int i = 0, n = sourceVertices.size(); i < n; i++) geometry.writeVertex(data, sourceVertices.getInt(i));
                vertexUpload = memory.slice();
            }
            encoder.copyToBuffer(vertexUpload, vertices.slice());
            indices = uploadIndices(encoder, sourceIndices.toIntArray(), false);
            info = LumenGpu.getDevice().createBuffer(() -> "Niagara static mesh layout",
                    LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST, 16);
            LumenGpuBufferSlice infoUpload;
            try (var memory = encoder.transientMemory().allocateGpuMapped(16, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                memory.data().order(ByteOrder.nativeOrder()).putInt(geometry.vertexTexels())
                        .putInt(geometry.textureCoordinateCount()).putInt(geometry.wideTextureCoordinates() ? 1 : 0).putInt(0);
                infoUpload = memory.slice();
            }
            encoder.copyToBuffer(infoUpload, info.slice());
            return new Chunk(section, firstSourceIndex, vertices, indices, info);
        } catch (RuntimeException | Error error) {
            if (info != null) info.close();
            if (indices != null) indices.close();
            if (vertices != null) vertices.close();
            throw error;
        }
    }

    private static LumenGpuBuffer uploadIndices(LumenCommandEncoder encoder, int[] indices, boolean reverse) {
        long bytes = (long) indices.length * Integer.BYTES;
        var result = LumenGpu.getDevice().createBuffer(() -> reverse ? "Reversed particle mesh indices" : "Niagara static mesh indices",
                LumenGpuBuffer.USAGE_INDEX | LumenGpuBuffer.USAGE_COPY_DST, bytes);
        try {
            LumenGpuBufferSlice upload;
            try (var memory = encoder.transientMemory().allocateGpuMapped(bytes, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                var data = memory.data().order(ByteOrder.nativeOrder());
                for (int triangle = 0; triangle < indices.length; triangle += 3) {
                    data.putInt(indices[triangle]);
                    data.putInt(indices[triangle + (reverse ? 2 : 1)]);
                    data.putInt(indices[triangle + (reverse ? 1 : 2)]);
                }
                upload = memory.slice();
            }
            encoder.copyToBuffer(upload, result.slice());
            return result;
        } catch (RuntimeException | Error failure) {
            result.close();
            throw failure;
        }
    }

    public List<Chunk> chunks() { return chunks; }

    @Override public void close() { chunks.forEach(Chunk::close); }
}
