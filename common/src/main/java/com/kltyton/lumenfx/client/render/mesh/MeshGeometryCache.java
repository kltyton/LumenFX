package com.kltyton.lumenfx.client.render.mesh;

import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;

/** Retains static assets while their definitions live and releases replaced dynamic geometry. */
public final class MeshGeometryCache implements AutoCloseable {
    private static final class Entry extends WeakReference<StaticMeshGeometry> {
        final StaticMeshBuffers buffers;
        Entry(StaticMeshGeometry geometry, StaticMeshBuffers buffers, ReferenceQueue<StaticMeshGeometry> queue) {
            super(geometry, queue); this.buffers = buffers;
        }
    }
    private final WeakHashMap<StaticMeshGeometry, Entry> entries = new WeakHashMap<>();
    private final Set<Entry> retained = new HashSet<>();
    private final ReferenceQueue<StaticMeshGeometry> released = new ReferenceQueue<>();

    public StaticMeshBuffers get(LumenCommandEncoder encoder, StaticMeshGeometry geometry, long maximumTexels) {
        LumenGpu.assertOnRenderThread();
        reap();
        Entry entry = entries.get(geometry);
        if (entry == null) {
            long profStart = NiagaraRuntimeProfiler.begin();
            entry = new Entry(geometry, new StaticMeshBuffers(encoder, geometry, maximumTexels), released);
            entries.put(geometry, entry); retained.add(entry);
            if (NiagaraRuntimeProfiler.ENABLED) {
                NiagaraRuntimeProfiler.recordEvent("StaticMeshBuffers.<init>", "mesh",
                        "sections=" + geometry.sections().size() + ",texels=" + geometry.vertexTexels(),
                        System.nanoTime() - profStart, false);
            }
        } else if (NiagaraRuntimeProfiler.ENABLED) {
            NiagaraRuntimeProfiler.record("MeshGeometryCache.get", "mesh", "hit", System.nanoTime(), true);
        }
        return entry.buffers;
    }

    public void reap() {
        LumenGpu.assertOnRenderThread();
        for (Entry entry; (entry = (Entry)released.poll()) != null;)
            if (retained.remove(entry)) entry.buffers.close();
    }

    public int prepare(LumenCommandEncoder encoder, Collection<StaticMeshGeometry> lods, long maximumTexels) {
        LumenGpu.assertOnRenderThread();
        reap();
        long profStart = NiagaraRuntimeProfiler.begin();
        var created = new ArrayList<StaticMeshGeometry>();
        try {
            for (var geometry : lods) {
                if (entries.containsKey(geometry)) continue;
                get(encoder, geometry, maximumTexels);
                created.add(geometry);
            }
        } catch (RuntimeException | Error failure) {
            for (var geometry : created) {
                var entry = entries.remove(geometry);
                retained.remove(entry);
                entry.buffers.close();
            }
            throw failure;
        }
        if (NiagaraRuntimeProfiler.ENABLED && !created.isEmpty()) {
            NiagaraRuntimeProfiler.recordEvent("MeshGeometryCache.prepare", "mesh",
                    "created=" + created.size() + "/" + lods.size(),
                    System.nanoTime() - profStart, false);
        }
        return created.size();
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        retained.forEach(entry -> entry.buffers.close());
        retained.clear(); entries.clear();
        while (released.poll() != null) { }
    }
}
