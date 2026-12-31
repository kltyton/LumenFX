package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile.NativeLabPbrMaps;
import com.kltyton.lumenfx.api.client.surface.NativePbr.Options;
import com.kltyton.lumenfx.host.LumenMcCompat;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

/** Snapshot the actual stitch once. Workers only touch immutable rectangles and disjoint image memory. */
final class NativePbrAtlas {
    private static final List<NativePbrAtlas> ATLASES = new ArrayList<>();
    private static boolean started;
    private final TextureAtlas base;
    private final CompletableFuture<Images> pending;
    private DynamicTexture normal;
    private DynamicTexture specular;
    private boolean uploaded;

    private volatile boolean discarded;
    private record Tile(int x, int y, int w, int h, int padding, boolean item, NativeLabPbrMaps maps) {}
    private record Images(NativeImage normal, NativeImage specular) implements AutoCloseable {
        @Override public void close() { normal.close(); specular.close(); }
    }

    static void update(Map<Identifier, NativeLabPbrMaps> index, Options options) {
        if (!started) {
            if (Minecraft.getInstance().level == null) return;
            started = true;
            plan(TextureAtlas.LOCATION_BLOCKS, index, options);
            if (options.items() && NativePbrBindings.separateItems()) {
                plan(Identifier.parse("minecraft:textures/atlas/items.png"), index, options);
            }
        }
        for (NativePbrAtlas atlas : ATLASES) atlas.publish();
    }

    private static void plan(Identifier id, Map<Identifier, NativeLabPbrMaps> index, Options options) {
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.getTextureManager().getTexture(id) instanceof TextureAtlas atlas)) return;
        List<Tile> tiles = new ArrayList<>();
        int width = 0, height = 0;
        for (var entry : index.entrySet()) {
            Identifier file = entry.getKey();
            String path = file.getPath();
            if (!path.startsWith("textures/") || !path.endsWith(".png")) continue;
            String name = path.substring(9, path.length() - 4);
            boolean item = name.startsWith("item/");
            if (item ? !options.items() : !options.blocks()) continue;
            Identifier spriteId = Identifier.fromNamespaceAndPath(file.getNamespace(), name);
            var sprite = atlas.getSprite(spriteId);
            if (sprite == null || !sprite.contents().name().equals(spriteId)) continue;
            int w = sprite.contents().width(), h = sprite.contents().height();
            if (tiles.isEmpty()) {
                width = Math.round(w / (sprite.getU1() - sprite.getU0()));
                height = Math.round(h / (sprite.getV1() - sprite.getV0()));
            }
            // Modern atlases include a gutter before the first texel, unlike the 1.x layout.
            int x = Math.round(sprite.getU0() * width), y = Math.round(sprite.getV0() * height);
            if (x < 0 || y < 0 || x + w > width || y + h > height) continue;
            int padding = gutter(x - sprite.getX(), y - sprite.getY(), width - x - w, height - y - h);
            tiles.add(new Tile(x, y, w, h, padding, item, entry.getValue()));
        }
        if (!tiles.isEmpty()) ATLASES.add(new NativePbrAtlas(atlas, width, height, tiles, mc.getResourceManager()));
    }

    private NativePbrAtlas(TextureAtlas atlas, int width, int height, List<Tile> tiles, ResourceManager resources) {
        base = atlas;
        Executor workers = LumenMcCompat.backgroundExecutor("LumenFX PBR atlas");
        boolean hasNormal = tiles.stream().anyMatch(tile -> tile.maps.normal() != null);
        boolean hasSpecular = tiles.stream().anyMatch(tile -> tile.maps.specular() != null);
        int lanes = Math.min(tiles.size(), Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 1)));
        pending = CompletableFuture.supplyAsync(() -> {
            NativeImage normals = image(width, height, hasNormal && !discarded);
            try {
                return new Images(normals, image(width, height, hasSpecular && !discarded));
            } catch (Throwable failure) {
                normals.close();
                throw failure;
            }
        }, workers).thenCompose(images -> {
            var jobs = new CompletableFuture<?>[lanes];
            for (int i = 0; i < lanes; i++) {
                int start = i;
                jobs[i] = CompletableFuture.runAsync(() -> {
                    for (int j = start; j < tiles.size() && !discarded; j += lanes) {
                        Tile tile = tiles.get(j);
                        copy(resources, tile.maps.normal(), images.normal, tile, tile.padding);
                        copy(resources, tile.maps.specular(), images.specular, tile, tile.padding);
                    }
                }, workers);
            }
            return CompletableFuture.allOf(jobs).whenComplete((ignored, error) -> {
                if (error != null) images.close();
            }).thenApply(ignored -> images);
        });
        NativePbrRuntime.LOG.info("Native PBR atlas {}x{}, {} matched sprites, {} workers",
                width, height, tiles.size(), lanes);
    }

    // The stitcher's origin and UV origin delimit the reserved margin. Gaps between
    // mapped sprites can belong to unmapped neighbors and must never be painted.
    static int gutter(int left, int top, int right, int bottom) {
        return Math.max(0, Math.min(2, Math.min(Math.min(left, top), Math.min(right, bottom))));
    }

    private static NativeImage image(int width, int height, boolean needed) {
        return needed ? new NativeImage(width, height, true) : new NativeImage(1, 1, true);
    }

    private static void copy(ResourceManager manager, Identifier id, NativeImage dst, Tile tile, int pad) {
        if (id == null) return;
        try (var stream = manager.open(id); NativeImage src = NativeImage.read(stream)) {
            int w = src.getWidth(), h = src.getHeight();
            // A vertical strip contains animation frames. Never squeeze the strip into a single frame.
            int frame = Math.max(1, w * tile.h / tile.w);
            if (h > frame && h % frame == 0) h = frame;
            for (int y = -pad; y < tile.h + pad; y++) {
                int wy = tile.item ? Math.max(0, Math.min(tile.h - 1, y)) : Math.floorMod(y, tile.h);
                int sy = (int) ((wy + 0.5) * h / tile.h);
                for (int x = -pad; x < tile.w + pad; x++) {
                    int wx = tile.item ? Math.max(0, Math.min(tile.w - 1, x)) : Math.floorMod(x, tile.w);
                    int sx = (int) ((wx + 0.5) * w / tile.w);
                    LumenMcCompat.setNativePixelAbgr(dst, tile.x + x, tile.y + y,
                            LumenMcCompat.nativePixelAbgr(src, sx, sy));
                }
            }
        } catch (IOException | RuntimeException ex) {
            NativePbrRuntime.LOG.warn("Skipping unreadable PBR map {}", id, ex);
        }
    }

    private void publish() {
        if (!uploaded && pending.isDone()) {
            uploaded = true;
            Images images = null;
            try {
                images = pending.join();
                normal = LumenMcCompat.newDynamicTexture("LumenFX PBR normal", images.normal);
                specular = LumenMcCompat.newDynamicTexture("LumenFX PBR specular", images.specular);
            } catch (RuntimeException failure) {
                if (images != null) {
                    if (normal == null) images.normal.close();
                    else normal.close();
                    normal = null;
                    images.specular.close();
                }
                NativePbrRuntime.LOG.error("Failed to upload PBR atlas", failure);
            }
        }
        if (specular != null) NativePbrBindings.register(base, normal, specular);
    }

    static void clear() {
        for (NativePbrAtlas atlas : ATLASES) {
            atlas.discarded = true;
            if (!atlas.uploaded) atlas.pending.thenAccept(Images::close);
            if (atlas.normal != null) atlas.normal.close();
            if (atlas.specular != null) atlas.specular.close();
        }
        ATLASES.clear();
        started = false;
    }
}
