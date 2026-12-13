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
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.ModelPart.Cube;
import net.minecraft.client.model.geom.ModelPart.Polygon;
import net.minecraft.client.model.geom.ModelPart.Vertex;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.vertex.PoseStack;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import org.joml.Vector3f;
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
    public static void observe(int entityId, Identifier baseTexture, Model<?> model) {
        if (entityId < 0 || baseTexture == null || model == null || model.root() == null) {
            return;
        }
        ModelPart root = model.root();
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
        ModelSnapshot snapshot = bake.snapshot;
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

    private static @Nullable BakedNormalMap bake(ModelSnapshot root) {
        MeshBuilder mesh = new MeshBuilder();
        PoseStack pose = new PoseStack();
        collect(root, pose, 0, true, mesh);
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

    private static void collect(ModelSnapshot part, PoseStack pose, int component, boolean root, MeshBuilder mesh) {
        if (mesh.overflow) {
            return;
        }
        ModelPart staticPose = new ModelPart(List.of(), Map.of());
        staticPose.loadPose(part.initialPose());
        pose.pushPose();
        staticPose.translateAndRotate(pose);

        for (List<Vertex> polygon : part.polygons()) {
            mesh.addPolygon(polygon, pose.last().pose(), component);
            if (mesh.overflow) {
                break;
            }
        }

        int nextComponent = component;
        for (ModelSnapshot child : part.children()) {
            if (root) {
                nextComponent = mesh.nextComponent++;
            }
            collect(child, pose, nextComponent, false, mesh);
            if (mesh.overflow) {
                break;
            }
        }
        pose.popPose();
    }

    private static @Nullable ModelSnapshot snapshot(ModelPart root) {
        SnapshotBudget budget = new SnapshotBudget();
        ModelSnapshot snapshot = snapshot(root, budget, Collections.newSetFromMap(new IdentityHashMap<>()));
        return budget.overflow ? null : snapshot;
    }

    private static @Nullable ModelSnapshot snapshot(ModelPart part, SnapshotBudget budget, Set<ModelPart> visited) {
        if (!visited.add(part)) {
            budget.overflow = true;
            return null;
        }
        ModelPartSurfaceAccess access = (ModelPartSurfaceAccess)(Object)part;
        List<List<Vertex>> polygons = new ArrayList<>();
        for (Cube cube : access.lumenfx$getCubes()) {
            for (Polygon polygon : cube.polygons) {
                Vertex[] vertices = polygon.vertices();
                if (vertices == null || vertices.length < 3) {
                    continue;
                }
                budget.triangles += vertices.length - 2;
                if (budget.triangles > MAX_TRIANGLES) {
                    budget.overflow = true;
                    return null;
                }
                polygons.add(List.of(vertices.clone()));
            }
        }
        List<ModelSnapshot> children = new ArrayList<>();
        for (ModelPart child : access.lumenfx$getChildren().values()) {
            ModelSnapshot childSnapshot = snapshot(child, budget, visited);
            if (childSnapshot == null) {
                return null;
            }
            children.add(childSnapshot);
        }
        return new ModelSnapshot(part.getInitialPose(), List.copyOf(polygons), List.copyOf(children));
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

    private record ModelSnapshot(PartPose initialPose, List<List<Vertex>> polygons, List<ModelSnapshot> children) { }

    private static final class SnapshotBudget {
        int triangles;
        boolean overflow;
    }

    private static final class ModelBake {
        final long generation;
        CompletableFuture<EntityConnectedSurfaceBaker.BakedNormalMap> future;
        @Nullable ModelSnapshot snapshot;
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

    private static final class MeshBuilder {
        private float[] positions = new float[1_024];
        private float[] uvs = new float[1_024];
        private int[] indices = new int[1_024];
        private int[] boneIds = new int[1_024];
        private int vertexCount;
        private int indexCount;
        private int triangleCount;
        private int nextComponent = 1;
        private boolean overflow;

        void addPolygon(List<Vertex> vertices, org.joml.Matrix4fc transform, int component) {
            if (vertices == null || vertices.size() < 3) {
                return;
            }
            if (this.triangleCount + vertices.size() - 2 > MAX_TRIANGLES) {
                this.overflow = true;
                return;
            }
            this.ensureVertices(this.vertexCount + vertices.size());
            this.ensureIndices(this.indexCount + (vertices.size() - 2) * 3);
            int base = this.vertexCount;
            Vector3f position = new Vector3f();
            for (Vertex vertex : vertices) {
                transform.transformPosition(vertex.x(), vertex.y(), vertex.z(), position);
                int p = this.vertexCount * 3;
                this.positions[p] = position.x;
                this.positions[p + 1] = position.y;
                this.positions[p + 2] = position.z;
                int uv = this.vertexCount * 2;
                this.uvs[uv] = vertex.u();
                this.uvs[uv + 1] = vertex.v();
                this.boneIds[this.vertexCount] = component;
                this.vertexCount++;
            }
            for (int i = 1; i < vertices.size() - 1; i++) {
                this.indices[this.indexCount++] = base;
                this.indices[this.indexCount++] = base + i;
                this.indices[this.indexCount++] = base + i + 1;
                this.triangleCount++;
            }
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
