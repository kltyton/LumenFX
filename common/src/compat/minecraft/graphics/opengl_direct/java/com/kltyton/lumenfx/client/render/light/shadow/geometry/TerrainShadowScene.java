package com.kltyton.lumenfx.client.render.light.shadow.geometry;

import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import java.util.List;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** OpenGL-direct terrain shadow scene collector (MC 26.2 chunk GPU buffer borrowing is unavailable on <26.2). */
public final class TerrainShadowScene {
    public record Entry(LumenRenderPipeline pipeline, LumenGpuBuffer vertices, @Nullable LumenGpuBuffer indices,
                        @Nullable LumenIndexType indexType, int firstIndex, int indexCount, int baseVertex,
                        Vec3 sourceOffset, @Nullable Object geometryIdentity) {
        public boolean isConstantCoverage() { return false; }
        public Object layerKey() { return pipeline; }
    }

    public record Frame(List<Entry> entries, int maximumSequentialIndices) {
        public static final Frame EMPTY = new Frame(List.of(), 0);
    }

    private TerrainShadowScene() { }

    public static Frame collect(LevelRenderer renderer, ScenePointLight light) {
        return Frame.EMPTY;
    }

    public static Frame collectDirectional(LevelRenderer renderer, Vec3 camera, Frustum frustum) {
        return Frame.EMPTY;
    }

    public static Frame collect(LevelRenderer renderer, Vec3 source, Frustum frustum) {
        return Frame.EMPTY;
    }

    public static Frame collect(LevelRenderer renderer, Vec3 source, @Nullable AABB bounds, Frustum frustum) {
        return Frame.EMPTY;
    }
}
