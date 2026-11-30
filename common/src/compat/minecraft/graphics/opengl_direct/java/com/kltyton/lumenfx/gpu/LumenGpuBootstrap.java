package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import com.kltyton.lumenfx.gpu.gl.DirectGlRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.host.LumenMcCompat;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import org.jspecify.annotations.Nullable;

/** Auto-registers Direct LWJGL OpenGL 3.3–4.6 as the active {@link LumenGpu} backend on MC 1.20.1/1.21.1/26.1.2. */
public final class LumenGpuBootstrap {
    private static volatile @Nullable DirectGlLumenGpuBackend instance;

    private LumenGpuBootstrap() { }

    public static void ensureInstalled() {
        if (LumenGpu.isInstalled()) return;
        DirectGlLumenGpuBackend created = new DirectGlLumenGpuBackend(new DirectGlLumenGpuBackend.HostHooks() {
            @Override
            public boolean isOnRenderThread() {
                return RenderSystem.isOnRenderThread();
            }

            @Override
            public @Nullable String loadTextResource(Identifier location) {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null || mc.getResourceManager() == null) return null;
                Resource res = mc.getResourceManager().getResource(location).orElse(null);
                if (res == null) return null;
                try (var in = res.open()) {
                    return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException ignored) {
                    return null;
                }
            }

            @Override
            public LumenRenderTarget wrapMainRenderTarget() {
                Minecraft mc = Minecraft.getInstance();
                Object main = mc.getMainRenderTarget();
                return wrapMcRenderTarget(main);
            }

            @Override
            public LumenRenderTarget wrapMcRenderTarget(Object mcRenderTarget) {
                return DirectGlRenderTarget.wrapExternal("minecraft_target",
                        LumenMcCompat.extractRenderTargetWidth(mcRenderTarget),
                        LumenMcCompat.extractRenderTargetHeight(mcRenderTarget),
                        LumenMcCompat.extractRenderTargetColorGlId(mcRenderTarget),
                        LumenMcCompat.extractRenderTargetDepthGlId(mcRenderTarget),
                        LumenMcCompat.extractRenderTargetFboGlId(mcRenderTarget));
            }

            @Override
            public int mcTextureGlId(Object mcTexture) {
                return LumenMcCompat.extractTextureGlId(mcTexture);
            }

            @Override
            public int mcTextureWidth(Object mcTexture) {
                return LumenMcCompat.extractTextureWidth(mcTexture);
            }

            @Override
            public int mcTextureHeight(Object mcTexture) {
                return LumenMcCompat.extractTextureHeight(mcTexture);
            }
        });
        instance = created;
        LumenGpu.install(created);
    }

    public static @Nullable DirectGlLumenGpuBackend directBackend() {
        ensureInstalled();
        return instance;
    }
}
