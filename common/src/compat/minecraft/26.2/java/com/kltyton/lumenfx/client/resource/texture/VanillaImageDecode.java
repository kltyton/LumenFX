package com.kltyton.lumenfx.client.resource.texture;

import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.Deque;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.texture.TextureMetadataSection;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;

/** Decode ordinary PNGs on the original reload worker. Registration, custom lookups and uploads stay on the host. */
public final class VanillaImageDecode implements VanillaTextureWarmup {
    private static final ThreadLocal<Offer> CURRENT = new ThreadLocal<>();
    private final TextureDecodeWindow<Identifier, Image> window;
    private final BooleanSupplier current;

    public VanillaImageDecode(TextureManager manager, ResourceManager resources, Executor worker,
                              BooleanSupplier current) {
        this.current = current;
        Thread render = Thread.currentThread();
        window = new TextureDecodeWindow<>(worker, id -> current.getAsBoolean()
                && !manager.byPath.containsKey(id) && id.getPath().endsWith(".png"),
                id -> Thread.currentThread() != render && current.getAsBoolean() ? decode(resources, id) : null);
    }

    static @Nullable Image decode(ResourceManager resources, Identifier id) {
        long start = MaterialTrace.start(id);
        try {
            PackResources source;
            try {
                var resource = resources.getResource(id).orElse(null);
                // GeckoLib and other animated texture providers retain their ordinary cold path.
                if (resource == null || resource.metadata().getSection(AnimationMetadataSection.TYPE).isPresent()) return null;
                resource.metadata().getSection(TextureMetadataSection.TYPE);
                source = resource.source();
            } catch (IOException | RuntimeException failure) {
                LogUtils.getLogger().debug("Texture metadata preflight failed for {}, keeping host lookup", id, failure);
                return null;
            }
            try {
                return new Image(source, TextureContents.load(resources, id), null);
            } catch (IOException | RuntimeException failure) {
                // Replay through TextureManager's ordinary FileNotFoundException/warning/error handling.
                return new Image(source, null, failure);
            }
        } finally {
            MaterialTrace.finish("texture.vanilla_decode", id, start);
        }
    }

    @Override public boolean ready(Deque<Identifier> ids) { return window.ready(ids); }

    @Override public void load(Identifier id, Runnable getTexture) {
        try (var image = window.take(id)) {
            if (image == null || !current.getAsBoolean()) {
                getTexture.run();
                return;
            }
            ResourceManager manager = Minecraft.getInstance().getResourceManager();
            var offer = new Offer(manager, id, image, current);
            withOffer(offer, getTexture);
        }
    }

    static void withOffer(Offer offer, Runnable lookup) {
        Offer prior = CURRENT.get();
        CURRENT.set(offer);
        try { lookup.run(); }
        finally {
            if (prior == null) CURRENT.remove();
            else CURRENT.set(prior);
        }
    }

    /** Called solely at the stock SimpleTexture -> TextureContents.load invocation. */
    public static @Nullable TextureContents take(ResourceManager resources, Identifier id) throws IOException {
        Offer current = CURRENT.get();
        if (current == null || resources != current.manager || !id.equals(current.id)
                || !current.valid.getAsBoolean() || current.image.claimed) return null;
        // The host reads via ReloadableResourceManager, its listener sees the backing MultiPackResourceManager.
        // Check the exact winning pack instance as well as the active generation, not merely its string id.
        var source = resources.getResource(id).orElse(null);
        if (source == null || source.source() != current.image.source) return null;
        return current.image.claim();
    }

    @Override public void close() { window.close(); }

    record Offer(ResourceManager manager, Identifier id, Image image, BooleanSupplier valid) {}

    static final class Image implements TextureDecodeWindow.Image {
        private final PackResources source;
        private final @Nullable Exception failure;
        private @Nullable TextureContents contents;
        private boolean claimed;

        Image(PackResources source, @Nullable TextureContents contents, @Nullable Exception failure) {
            if ((contents == null) == (failure == null)) throw new IllegalArgumentException("Incomplete decode result");
            this.source = source;
            this.contents = contents;
            this.failure = failure;
        }

        @Override public long bytes() {
            if (contents == null) return 0L;
            return (long) contents.image().getWidth() * contents.image().getHeight() * 4L;
        }

        TextureContents claim() throws IOException {
            if (claimed) throw new IllegalStateException("Texture already consumed");
            claimed = true;
            if (failure instanceof IOException io) throw io;
            if (failure instanceof RuntimeException runtime) throw runtime;
            if (contents == null) throw new IllegalStateException("Missing prepared texture", failure);
            TextureContents result = contents;
            contents = null;
            return result;
        }

        @Override public void close() {
            if (contents != null) {
                TextureContents held = contents;
                contents = null;
                held.close();
            }
        }
    }
}
