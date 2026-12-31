package com.kltyton.lumenfx.client.resource.texture;

import com.kltyton.lumenfx.client.resource.TexturePrepareTrace;
import java.io.IOException;
import java.io.InputStream;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/** One ordinary-texture preparation. Retains only source digests, at most one entry per job. */
public final class TextureSourceBatch {
    private final ResourceManager manager;
    private final Map<PackResources, Map<Object, Check>> checks = new IdentityHashMap<>();
    private int remaining;

    public TextureSourceBatch(ResourceManager manager, int jobs) {
        this.manager = manager;
        remaining = Math.max(0, jobs);
    }

    public PreparedTexture prepare(Identifier id, TexturePrepareTrace trace) {
        return EffectTextureLoader.prepare(id, manager, trace, this);
    }

    Check find(Resource resource, InputStream input) {
        if (!(input instanceof SharedTextureInput shared) || !shared.pristine()) return null;
        var pack = resource.source();
        if (pack.location().source() != PackSource.BUILT_IN) return null;
        synchronized (checks) {
            var sources = checks.get(pack);
            if (sources != null) {
                Check present = sources.get(shared.token());
                if (present != null) return present;
            }
            if (remaining == 0) return null;
            var check = new Check();
            checks.computeIfAbsent(pack, ignored -> new IdentityHashMap<>()).put(shared.token(), check);
            remaining--;
            return check;
        }
    }

    static final class Check {
        private String sha;

        // Other sources continue independently. A failed open, read or close cannot publish a digest.
        synchronized String digest(InputStream input, TexturePrepareTrace trace) throws IOException {
            if (sha == null) {
                String verified;
                try (input) {
                    verified = EffectTextureLoader.sourceDigest(input, trace);
                }
                sha = verified;
            }
            return sha;
        }
    }
}
