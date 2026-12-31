package com.kltyton.lumenfx.client;

import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.host.LumenMcCompat;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** CPU snapshot valid only for the current main world pass, including its live depth attachment. */
record DirectGlShaderpackFrame(Object level, @Nullable Object cameraEntity, Object target,
                               int width, int height, int color, int depth,
                               Matrix4fc projection, Matrix4fc modelView) {
    DirectGlShaderpackFrame {
        projection = new Matrix4f(projection);
        modelView = new Matrix4f(modelView);
    }

    static DirectGlShaderpackFrame capture(Minecraft mc, Matrix4fc projection, Matrix4fc modelView) {
        Object target = mc.getMainRenderTarget();
        return new DirectGlShaderpackFrame(mc.level, mc.getCameraEntity(), target,
                LumenMcCompat.extractRenderTargetWidth(target), LumenMcCompat.extractRenderTargetHeight(target),
                LumenMcCompat.extractRenderTargetColorGlId(target), LumenMcCompat.extractRenderTargetDepthGlId(target),
                projection, modelView);
    }

    boolean isCurrent(Minecraft mc) {
        if (!IrisBridge.isShaderPackInUse() || IrisBridge.isRenderingShadowPass()) return false;
        Object current = mc.getMainRenderTarget();
        return matches(mc.level, mc.getCameraEntity(), current,
                LumenMcCompat.extractRenderTargetWidth(current), LumenMcCompat.extractRenderTargetHeight(current),
                LumenMcCompat.extractRenderTargetColorGlId(current), LumenMcCompat.extractRenderTargetDepthGlId(current));
    }

    boolean matches(@Nullable Object level, @Nullable Object cameraEntity, Object target,
                    int width, int height, int color, int depth) {
        return this.level == level && this.cameraEntity == cameraEntity && this.target == target
                && this.width == width && this.height == height
                && color > 0 && depth > 0 && this.color == color && this.depth == depth;
    }
}
