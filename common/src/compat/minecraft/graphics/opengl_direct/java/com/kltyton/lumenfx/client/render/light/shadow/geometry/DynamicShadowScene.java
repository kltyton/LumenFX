package com.kltyton.lumenfx.client.render.light.shadow.geometry;

import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.Vec3;

/** OpenGL-direct counterpart: dynamic entity feature shadows require MC 26.2+ FeatureRenderDispatcher. */
public final class DynamicShadowScene {
    public record Frame(Vec3 origin, List<Object> entities, List<Object> blockEntities) {
        public static final Frame EMPTY = new Frame(Vec3.ZERO, List.of(), List.of());
    }

    private DynamicShadowScene() { }

    public static Frame collect(Minecraft minecraft, LevelRenderer renderer, ScenePointLight light) {
        return Frame.EMPTY;
    }

    public static Frame collect(Minecraft minecraft, LevelRenderer renderer, Vec3 origin, Frustum frustum) {
        return Frame.EMPTY;
    }
}
