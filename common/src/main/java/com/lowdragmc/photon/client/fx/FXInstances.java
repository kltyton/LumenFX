/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.fx;

import com.lowdragmc.photon.Photon;
import com.lowdragmc.photon.client.fx.instance.InstanceBaker;
import com.lowdragmc.photon.client.fx.instance.InstanceTemplates;
import com.lowdragmc.photon.client.gameobject.IFXObject;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The sources FX instances are placed from, shared by every effect loaded through {@link FXHelper}. A source is read through the resource manager like any effect (so a pack can
 * override it), baked once with its own instances placed, and forgotten together with everything that places
 * it when {@link FXHelper#invalidate} or a resource reload runs.
 * <p>
 * Baking reads objects, which may compile shaders: render thread only, as {@link FXHelper#getFX} is.
 */
public final class FXInstances {
    private record Prefetched(@Nullable CompoundTag fxData, int generation) {
    }

    /** Sources read ahead on a worker thread by a preload, so baking on the render thread reads no file. */
    private static final Map<Identifier, Prefetched> PREFETCHED = new ConcurrentHashMap<>();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    private static final InstanceTemplates TEMPLATES =
            new InstanceTemplates(FXInstances::read, FXInstances::canonical, FXInstances::report);

    private FXInstances() {
    }

    public static InstanceTemplates templates() {
        return TEMPLATES;
    }

    /**
     * Place the instances of {@code fxData} (an FX's {@code {fxObjects, timeline}}); {@code as} are the ids the FX
     * is known by, so an instance leading back to one of them is a cycle rather than a recursion.
     */
    public static InstanceBaker.Result bake(Collection<Identifier> as, CompoundTag fxData) {
        var result = TEMPLATES.bake(as, fxData);
        var named = as.isEmpty() ? "" : as.iterator().next() + ": ";
        result.problems().forEach(problem -> report(named + problem));
        return result;
    }

    /** Read the sources {@code fxRoot} (a {@code .fx} file's root tag) places, at any depth, ahead of baking it. Any thread. */
    public static void prefetchSources(CompoundTag fxRoot) {
        prefetchSources(fxRoot, FXHelper.generation());
    }

    static void prefetchSources(CompoundTag fxRoot, int generation) {
        var queue = new ArrayDeque<>(InstanceBaker.directSources(com.kltyton.lumenfx.host.LumenMcCompat.getCompoundOrEmpty(fxRoot, "fxData")));
        var seen = new HashSet<Identifier>();
        while (!queue.isEmpty()) {
            if (generation != FXHelper.generation()) return;
            var id = queue.poll();
            if (!seen.add(id) || TEMPLATES.cached(id) != null) continue;
            var prefetched = PREFETCHED.get(id);
            if (prefetched == null || prefetched.generation() != generation) {
                var tag = FXHelper.readTag(id);
                var read = new Prefetched(tag == null ? null : com.kltyton.lumenfx.host.LumenMcCompat.getCompoundOptional(tag, "fxData").orElse(null), generation);
                prefetched = PREFETCHED.compute(id, (key, current) -> generation == FXHelper.generation()
                        ? current != null && current.generation() == generation ? current : read : current);
            }
            // Another preload can publish a direct source before it has read that source's children.
            if (prefetched != null && prefetched.generation() == generation && prefetched.fxData() != null) {
                queue.addAll(InstanceBaker.directSources(prefetched.fxData()));
            }
        }
    }

    static Set<Identifier> invalidate(Collection<Identifier> ids) {
        ids.forEach(PREFETCHED::remove);
        return TEMPLATES.invalidate(ids);
    }

    static void clear() {
        TEMPLATES.clear();
        PREFETCHED.clear();
        REPORTED.clear();
    }

    @Nullable
    private static CompoundTag read(Identifier id) {
        var prefetched = PREFETCHED.get(id);
        if (prefetched != null && prefetched.generation() == FXHelper.generation()) {
            // A shared cycle may be baked again from another root. Keep its worker-read input for the generation.
            return prefetched.fxData();
        }
        var tag = FXHelper.readTag(id);
        return tag == null || !com.kltyton.lumenfx.host.LumenMcCompat.getCompoundOptional(tag, "fxData").isPresent() ? null : com.kltyton.lumenfx.host.LumenMcCompat.getCompoundOrEmpty(tag, "fxData");
    }

    /** As the current code saves it, or the tag itself when it cannot be read back. */
    private static CompoundTag canonical(CompoundTag object) {
        try {
            var read = IFXObject.deserializeWrapper(object);
            var written = read == null ? null : read.serializeWrapper();
            return written == null ? object : written;
        } catch (Exception e) {
            report("an object of type '" + com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(object, "type", "") + "' could not be read back: " + e);
            return object;
        }
    }

    private static void report(String problem) {
        if (REPORTED.add(problem)) {
            Photon.LOGGER.warn("[fx instance] {}", problem);
        }
    }
}
