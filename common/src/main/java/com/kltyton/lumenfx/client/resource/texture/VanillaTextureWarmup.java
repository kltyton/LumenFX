package com.kltyton.lumenfx.client.resource.texture;

import java.util.Deque;
import java.util.concurrent.Executor;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;

/** Optional host bridge for native Minecraft PNG decoding. Unmodified hosts use getTexture directly. */
public interface VanillaTextureWarmup extends AutoCloseable {
    interface Host {
        @Nullable VanillaTextureWarmup lumenfx$beginImageDecode(ResourceManager generation, Executor background);
    }

    boolean ready(Deque<Identifier> ids);
    void load(Identifier id, Runnable getTexture);
    @Override void close();
}
