package com.kltyton.lumenfx.client.surface.merge;

import com.kltyton.lumenfx.client.surface.adapter.mixin.ModelPartSurfaceAccess;
import com.kltyton.lumenfx.client.surface.flow.RuntimeFlowMapRegistry;
import com.kltyton.lumenfx.LumenFx;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.ModelPart.Cube;
import net.minecraft.client.model.geom.ModelPart.Cube;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.vertex.PoseStack;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds a static, texture-space normal map for ordinary Minecraft {@link Model} geometry.
 * ModelPart's stored initial poses are used so the cached mesh does not capture animation poses.
 */
public final class NativeModelSurfaceNormals {
    private static final int MAP_SIZE = 256;
    private static final int MAX_TRIANGLES = 32_768;
    private static final int MAX_ENTITY_TEXTURES = 2_048;
    private static final int MAX_MODEL_CACHES = 256;
    private static final int MAX_LIVE_TEXTURES = 64;
    private static final int MAX_PENDING_BAKES = 32;
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/ModelSurface");
    private static final Object LOCK = new Object();
    private static long generation;
    private static long currentFrame;
    private static long nextTextureId;

    private static final Map<ModelPart, ModelBake> MODEL_MAPS =
            new WeakHashMap<>();
    private static final LinkedHashMap<RootSetKey, ModelPart> ROOT_GROUPS =
            new LinkedHashMap<>(64, 0.75F, true);
    private static final LinkedHashMap<EntityTextureKey, ModelAssociation> ENTITY_MODELS =
            new LinkedHashMap<>(256, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<EntityTextureKey, ModelAssociation> eldest) {
                    return false;
                }
            };
    private static final LinkedHashMap<ModelBake, Identifier> LIVE_TEXTURES =
            new LinkedHashMap<>(32, 0.75F, true);
    private static final Set<Identifier> PENDING_RELEASES = new java.util.LinkedHashSet<>();
    private static final ThreadPoolExecutor BAKER = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(MAX_PENDING_BAKES),
            new DaemonThreadFactory(), new ThreadPoolExecutor.AbortPolicy());

    private NativeModelSurfaceNormals() { }

    /**
     * Associates one submitted model root with an entity's selected universal base texture.
     * The mesh bake is queued once per model root and never runs on the render thread.
     */
    public static void observeRoots(int entityId, Identifier baseTexture, List<ModelPart> submittedRoots) {
        if (entityId < 0 || baseTexture == null || submittedRoots == null || submittedRoots.isEmpty()) {
            return;
        }
        List<ModelPart> roots = submittedRoots.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (roots.isEmpty()) return;
        RootSetKey rootSet = new RootSetKey(roots);
        ModelPart root;
        synchronized (LOCK) {
            root = ROOT_GROUPS.get(rootSet);
            if (root == null) {
                if (ROOT_GROUPS.size() >= MAX_MODEL_CACHES) {
                    RootSetKey eldest = ROOT_GROUPS.keySet().iterator().next();
                    ModelPart retired = ROOT_GROUPS.remove(eldest);
                    MODEL_MAPS.remove(retired);
                }
                Map<String, ModelPart> children = new LinkedHashMap<>();
                for (int i = 0; i < roots.size(); i++) children.put("lumenfx_root_" + i, roots.get(i));
                root = new ModelPart(List.of(), children);
                ROOT_GROUPS.put(rootSet, root);
            }
        }
        observeRoot(entityId, baseTexture, root);
    }

    private static void observeRoot(int entityId, Identifier baseTexture, ModelPart root) {
        synchronized (LOCK) {
            ModelBake bake = MODEL_MAPS.get(root);
            if (bake == null) {
                if (MODEL_MAPS.size() >= MAX_MODEL_CACHES) {
                    return;
                }
                bake = new ModelBake(generation);
                MODEL_MAPS.put(root, bake);
            }
            scheduleIfNeeded(root, bake);
            EntityTextureKey key = new EntityTextureKey(entityId, baseTexture);
            ModelAssociation association = ENTITY_MODELS.computeIfAbsent(key, unused -> new ModelAssociation());
            List<ModelPart> staleRoots = association.rootsBeforeFrame(currentFrame, root);
            association.beginFrame(currentFrame, root);
            association.add(root, bake);
            releaseUnusedRoots(staleRoots);
            trimEntityAssociations();
        }
    }

    /** Starts a new observation window; the previous window remains queryable until its first draw. */
    public static void beginFrame(long frame) {
        List<Identifier> retired;
        synchronized (LOCK) {
            currentFrame = frame;
            retired = new ArrayList<>(PENDING_RELEASES);
            PENDING_RELEASES.clear();
        }
        for (Identifier textureId : retired) {
            RuntimeFlowMapRegistry.unregisterApiBaked(textureId);
        }
    }

    /** Returns an uploaded map only when exactly one model root used this entity/texture last frame. */
    public static @Nullable Identifier normalFor(
            int entityId, Identifier baseTexture) {
        synchronized (LOCK) {
            ModelAssociation association = ENTITY_MODELS.get(new EntityTextureKey(entityId, baseTexture));
            if (association == null) {
                return null;
            }
            ModelBake bake = association.onlyModel();
            if (bake == null || bake.permanentFailure || bake.future == null
                    || !bake.future.isDone() || bake.future.isCompletedExceptionally() || bake.future.isCancelled()) {
                return null;
            }
            if (bake.textureId != null) {
                LIVE_TEXTURES.get(bake);
                return bake.textureId;
            }
            if (!RenderSystem.isOnRenderThread() || LIVE_TEXTURES.size() >= MAX_LIVE_TEXTURES) {
                return null;
            }
            EntityConnectedSurfaceBaker.BakedNormalMap normal = bake.future.getNow(null);
            if (normal == null) {
                return null;
            }
            Identifier textureId = LumenFx.id("runtime_model_normal/" + generation + "/" + nextTextureId++);
            RuntimeFlowMapRegistry.registerApiBakedNormal(textureId, normal);
            bake.textureId = textureId;
            LIVE_TEXTURES.put(bake, textureId);
            return textureId;
        }
    }

    /** Clears model and entity associations on resource reload or client world teardown. */
    public static void clear() {
        List<Identifier> obsolete;
        synchronized (LOCK) {
            generation++;
            MODEL_MAPS.clear();
            ROOT_GROUPS.clear();
            ENTITY_MODELS.clear();
            obsolete = new ArrayList<>(LIVE_TEXTURES.values());
            obsolete.addAll(PENDING_RELEASES);
            PENDING_RELEASES.clear();
            LIVE_TEXTURES.clear();
        }
        for (Identifier textureId : obsolete) {
            RuntimeFlowMapRegistry.unregisterApiBaked(textureId);
        }
    }

    /** Removes one entity/texture association when its observed draw is retired. */
    public static void releaseEntityTexture(int entityId, Identifier baseTexture) {
        List<Identifier> obsolete = new ArrayList<>();
        synchronized (LOCK) {
            ModelAssociation removed = ENTITY_MODELS.remove(new EntityTextureKey(entityId, baseTexture));
            if (removed == null) {
                return;
            }
            for (ModelPart root : removed.roots()) {
                if (isAssociated(root)) {
                    continue;
                }
                ModelBake bake = MODEL_MAPS.remove(root);
                if (bake != null && bake.textureId != null) {
                    LIVE_TEXTURES.remove(bake);
                    obsolete.add(bake.textureId);
                    bake.textureId = null;
                }
            }
        }
        for (Identifier textureId : obsolete) {
            RuntimeFlowMapRegistry.unregisterApiBaked(textureId);
        }
    }

    private static void scheduleIfNeeded(ModelPart root, ModelBake bake) {
        if (bake.future != null || bake.permanentFailure || bake.generation != generation) {
            return;
        }
        if (bake.snapshot == null) {
            try {
                bake.snapshot = snapshot(root);
            } catch (RuntimeException | LinkageError failure) {
                bake.permanentFailure = true;
                LOGGER.warn("Could not snapshot static geometry for Minecraft model root {}", root, failure);
                return;
            }
            if (bake.snapshot == null) {
                bake.permanentFailure = true;
                return;
            }
        }
        ModelPart snapshot = bake.snapshot;
            CompletableFuture<BakedNormalMap> result = new CompletableFuture<>();
        bake.future = result;
        long bakeGeneration = bake.generation;
        try {
            BAKER.execute(() -> {
                if (isStale(bakeGeneration)) {
                    synchronized (LOCK) {
                        bake.snapshot = null;
                    }
                    result.complete(null);
                    return;
                }
                try {
                    result.complete(bake(snapshot));
                } catch (RuntimeException | LinkageError failure) {
                    synchronized (LOCK) {
                        bake.permanentFailure = true;
                    }
                    LOGGER.warn("Could not bake static normals for Minecraft model root {}", root, failure);
                    result.complete(null);
                } finally {
                    synchronized (LOCK) {
                        bake.snapshot = null;
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // A full queue skips this model rather than performing a potentially expensive bake
            // synchronously on the rendering thread.
            bake.future = null;
        }
    }

    private static boolean isStale(long bakeGeneration) {
        synchronized (LOCK) {
            return generation != bakeGeneration;
        }
    }

    private static boolean isAssociated(ModelPart root) {
        for (ModelAssociation association : ENTITY_MODELS.values()) {
            if (association.contains(root)) {
                return true;
            }
        }
        return false;
    }

    private static void trimEntityAssociations() {
        while (ENTITY_MODELS.size() > MAX_ENTITY_TEXTURES) {
            var iterator = ENTITY_MODELS.entrySet().iterator();
            if (!iterator.hasNext()) {
                return;
            }
            var eldest = iterator.next();
            List<ModelPart> roots = eldest.getValue().roots();
            iterator.remove();
            for (ModelPart root : roots) {
                if (isAssociated(root)) {
                    continue;
                }
                ModelBake bake = MODEL_MAPS.remove(root);
                if (bake != null && bake.textureId != null) {
                    PENDING_RELEASES.add(bake.textureId);
                    LIVE_TEXTURES.remove(bake);
                    bake.textureId = null;
                }
            }
        }
    }

    private static @Nullable BakedNormalMap bake(ModelPart root) {
        MeshBuilder mesh = new MeshBuilder();
        NativeModelSurfaceGeometry.capture(root, mesh);
        if (mesh.triangleCount == 0 || mesh.overflow) {
            return null;
        }
        return EntityConnectedSurfaceBaker.bakeTriangleMeshMergedNormals(
                mesh.positions(), mesh.uvs(), mesh.indices(), mesh.boneIds(),
                new SurfaceBlockMergeSpec(
                        SurfaceBlockMergeSpec.Scope.SAME_BONE,
                        0.05F,
                        55.0F,
                        0.0F,
                        true,
                        Set.of(),
                        Set.of(),
                        List.of()),
                MAP_SIZE,
                MAP_SIZE);
    }

    private static @Nullable ModelPart snapshot(ModelPart root) {
        SnapshotBudget budget = new SnapshotBudget();
        return snapshot(root, budget, Collections.newSetFromMap(new IdentityHashMap<>())) ? root : null;
    }

    private static boolean snapshot(ModelPart part, SnapshotBudget budget, Set<ModelPart> visited) {
        if (!visited.add(part) || ++budget.parts > 4_096) return false;
        ModelPartSurfaceAccess access = (ModelPartSurfaceAccess)(Object)part;
        for (Cube ignored : access.lumenfx$getCubes()) {
            budget.triangles += 12;
            if (budget.triangles > MAX_TRIANGLES) return false;
        }
        for (ModelPart child : access.lumenfx$getChildren().values()) {
            if (!snapshot(child, budget, visited)) return false;
        }
        return true;
    }

    private static void releaseUnusedRoots(List<ModelPart> roots) {
        for (ModelPart root : roots) {
            if (isAssociated(root)) {
                continue;
            }
            ModelBake bake = MODEL_MAPS.remove(root);
            if (bake != null && bake.textureId != null) {
                PENDING_RELEASES.add(bake.textureId);
                LIVE_TEXTURES.remove(bake);
                bake.textureId = null;
            }
        }
    }

    private record EntityTextureKey(int entityId, Identifier texture) { }

    private static final class SnapshotBudget {
        int triangles;
        int parts;
    }

    private static final class RootSetKey {
        final List<ModelPart> roots;
        final int hash;
        RootSetKey(List<ModelPart> roots) {
            this.roots = List.copyOf(roots);
            int value = 1;
            for (ModelPart root : this.roots) value = 31 * value + System.identityHashCode(root);
            this.hash = value;
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            if (!(other instanceof RootSetKey key) || roots.size() != key.roots.size()) return false;
            for (int i = 0; i < roots.size(); i++) if (roots.get(i) != key.roots.get(i)) return false;
            return true;
        }
    }

    private static final class ModelBake {
        final long generation;
        CompletableFuture<EntityConnectedSurfaceBaker.BakedNormalMap> future;
        @Nullable ModelPart snapshot;
        @Nullable Identifier textureId;
        boolean permanentFailure;

        ModelBake(long generation) {
            this.generation = generation;
        }
    }

    private static final class ModelAssociation {
        private final Map<ModelPart, ModelBake> models = new WeakHashMap<>();
        private long frame = Long.MIN_VALUE;

        void beginFrame(long currentFrame, ModelPart submittedRoot) {
            if (this.frame == currentFrame) {
                return;
            }
            ModelBake current = this.models.get(submittedRoot);
            this.models.clear();
            if (current != null) {
                this.models.put(submittedRoot, current);
            }
            this.frame = currentFrame;
        }

        List<ModelPart> rootsBeforeFrame(long currentFrame, ModelPart submittedRoot) {
            if (this.frame == currentFrame) {
                return List.of();
            }
            List<ModelPart> retired = new ArrayList<>();
            for (ModelPart root : this.models.keySet()) {
                if (root != submittedRoot) {
                    retired.add(root);
                }
            }
            return retired;
        }

        void add(ModelPart root, ModelBake bake) {
            this.models.put(root, bake);
        }

        boolean contains(ModelPart root) {
            return this.models.containsKey(root);
        }

        List<ModelPart> roots() {
            return new ArrayList<>(this.models.keySet());
        }

        @Nullable ModelBake onlyModel() {
            if (this.models.size() != 1) {
                return null;
            }
            return this.models.values().iterator().next();
        }
    }

    static final class MeshBuilder {
        private float[] positions = new float[1_024];
        private float[] uvs = new float[1_024];
        private int[] indices = new int[1_024];
        private int[] boneIds = new int[1_024];
        private int vertexCount;
        private int indexCount;
        private int triangleCount;
        private int nextComponent = 1;
        private boolean overflow;

        boolean overflow() { return this.overflow; }

        void addQuad(float[] positions, float[] uvs, int component) {
            if (this.triangleCount + 2 > MAX_TRIANGLES) {
                this.overflow = true;
                return;
            }
            this.ensureVertices(this.vertexCount + 4);
            this.ensureIndices(this.indexCount + 6);
            int base = this.vertexCount;
            for (int i = 0; i < 4; i++) {
                System.arraycopy(positions, i * 3, this.positions, this.vertexCount * 3, 3);
                System.arraycopy(uvs, i * 2, this.uvs, this.vertexCount * 2, 2);
                this.boneIds[this.vertexCount] = component;
                this.vertexCount++;
            }
            this.indices[this.indexCount++] = base;
            this.indices[this.indexCount++] = base + 1;
            this.indices[this.indexCount++] = base + 2;
            this.indices[this.indexCount++] = base;
            this.indices[this.indexCount++] = base + 2;
            this.indices[this.indexCount++] = base + 3;
            this.triangleCount += 2;
        }

        float[] positions() { return java.util.Arrays.copyOf(this.positions, this.vertexCount * 3); }
        float[] uvs() { return java.util.Arrays.copyOf(this.uvs, this.vertexCount * 2); }
        int[] indices() { return java.util.Arrays.copyOf(this.indices, this.indexCount); }
        int[] boneIds() { return java.util.Arrays.copyOf(this.boneIds, this.vertexCount); }

        private void ensureVertices(int required) {
            if (this.positions.length < required * 3) {
                this.positions = java.util.Arrays.copyOf(this.positions, grow(this.positions.length, required * 3));
            }
            if (this.uvs.length < required * 2) {
                this.uvs = java.util.Arrays.copyOf(this.uvs, grow(this.uvs.length, required * 2));
            }
            if (this.boneIds.length < required) {
                this.boneIds = java.util.Arrays.copyOf(this.boneIds, grow(this.boneIds.length, required));
            }
        }

        private void ensureIndices(int required) {
            if (this.indices.length < required) {
                this.indices = java.util.Arrays.copyOf(this.indices, grow(this.indices.length, required));
            }
        }

        private static int grow(int capacity, int required) {
            int grown = Math.max(1, capacity);
            while (grown < required) {
                grown = Math.min(Integer.MAX_VALUE - 8, grown + Math.max(grown >> 1, 1));
            }
            return grown;
        }
    }

    private static final class DaemonThreadFactory implements ThreadFactory {
        private static final AtomicInteger NEXT_ID = new AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "LumenFX model surface bake " + NEXT_ID.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
