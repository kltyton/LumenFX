package com.kltyton.lumenfx.client.surface.adapter;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.merge.NativeModelSurfaceNormals;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/** Collects each model's independently rendered ModelPart roots before baking static normals. */
public final class LegacyModelSurfaceContext {
    private static final Object UNTRACKED_MODEL = new Object();
    private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<>();

    private LegacyModelSurfaceContext() { }

    public static void beginEntity(Entity entity) {
        CURRENT.set(new Frame(entity, CURRENT.get()));
    }

    public static void finishEntity(Entity entity) {
        Frame frame = CURRENT.get();
        if (frame == null || frame.entity != entity) return;
        ResourceLocation selectedBase = frame.baseTexture;
        if (selectedBase != null) {
            EntitySurfaceCoordinator.resolveTextureForEntity(entity, selectedBase);
            for (RootGroup group : frame.groups.values()) {
                if (selectedBase.equals(group.baseTexture) && !group.roots.isEmpty()) {
                    NativeModelSurfaceNormals.observeRoots(entity.getId(), selectedBase,
                            new ArrayList<>(group.roots));
                }
            }
        }
        if (frame.previous == null) CURRENT.remove();
        else CURRENT.set(frame.previous);
    }

    public static void selectModel(Object model, Entity entity, ResourceLocation drawTexture) {
        Frame frame = frameFor(entity);
        if (frame == null || drawTexture == null || !EntitySurfaceCoordinator.isEnabled()) return;
        ResourceLocation universal = EntitySurfaceCoordinator.universalModelBase(entity, drawTexture);
        if (universal == null) return;
        frame.currentModel = model;
        if (frame.baseTexture == null) frame.baseTexture = universal;
        ModelTextureKey key = new ModelTextureKey(model, universal);
        RootGroup group = frame.groups.computeIfAbsent(key, unused -> new RootGroup(universal));
        frame.currentGroup = group;
    }

    public static void selectTexture(Entity entity, ResourceLocation drawTexture) {
        Frame frame = frameFor(entity);
        if (frame == null) return;
        Object model = frame.currentModel != null ? frame.currentModel : UNTRACKED_MODEL;
        selectModel(model, entity, drawTexture);
    }

    public static void enterPart(ModelPart part) {
        Frame frame = CURRENT.get();
        if (frame == null) return;
        ModelDrawScope draw = frame.activeDraw;
        if (draw != null) {
            if (draw.partDepth == 0 && draw.group != null) draw.group.roots.add(part);
            draw.partDepth++;
            return;
        }
        if (frame.partDepth == 0 && frame.currentGroup != null) frame.currentGroup.roots.add(part);
        frame.partDepth++;
    }

    public static void exitPart() {
        Frame frame = CURRENT.get();
        if (frame == null) return;
        ModelDrawScope draw = frame.activeDraw;
        if (draw != null && draw.partDepth > 0) draw.partDepth--;
        else if (frame.partDepth > 0) frame.partDepth--;
    }

    /** Bounds ModelPart root collection to the EntityModel invocation that selected the texture. */
    public static @Nullable ModelDrawScope beginModelDraw(Object model) {
        Frame frame = CURRENT.get();
        if (frame == null) return null;
        RootGroup group = frame.currentModel == model ? frame.currentGroup : null;
        ModelDrawScope scope = new ModelDrawScope(frame.activeDraw, group);
        frame.activeDraw = scope;
        return scope;
    }

    public static void endModelDraw(@Nullable ModelDrawScope scope) {
        if (scope == null) return;
        Frame frame = CURRENT.get();
        if (frame != null && frame.activeDraw == scope) frame.activeDraw = scope.previous;
    }

    private static @Nullable Frame frameFor(Entity entity) {
        Frame frame = CURRENT.get();
        return frame != null && frame.entity == entity ? frame : null;
    }

    private static final class Frame {
        final Entity entity;
        final @Nullable Frame previous;
        final Map<ModelTextureKey, RootGroup> groups = new java.util.HashMap<>();
        @Nullable ResourceLocation baseTexture;
        @Nullable Object currentModel;
        @Nullable RootGroup currentGroup;
        @Nullable ModelDrawScope activeDraw;
        int partDepth;
        Frame(Entity entity, @Nullable Frame previous) { this.entity = entity; this.previous = previous; }
    }

    public static final class ModelDrawScope {
        private final @Nullable ModelDrawScope previous;
        private final @Nullable RootGroup group;
        private int partDepth;
        private ModelDrawScope(@Nullable ModelDrawScope previous, @Nullable RootGroup group) {
            this.previous = previous;
            this.group = group;
        }
    }

    private static final class RootGroup {
        @Nullable ResourceLocation baseTexture;
        final Set<ModelPart> roots = Collections.newSetFromMap(new IdentityHashMap<>());
        RootGroup(ResourceLocation baseTexture) { this.baseTexture = baseTexture; }
    }

    private static final class ModelTextureKey {
        final Object model;
        final ResourceLocation texture;
        ModelTextureKey(Object model, ResourceLocation texture) { this.model = model; this.texture = texture; }
        @Override public int hashCode() { return 31 * System.identityHashCode(model) + texture.hashCode(); }
        @Override public boolean equals(Object other) {
            return other instanceof ModelTextureKey key && key.model == model && key.texture.equals(texture);
        }
    }
}
