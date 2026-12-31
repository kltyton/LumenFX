package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Identical dry draws can borrow one output. Dynamic layers always use the coordinator's own path. */
public final class NativePbrCrowd<K> {
    private record Material(Identifier profile, Identifier base, @Nullable Identifier normal, int style, int generation) {}

    private final DynamicSurfaceSlot[] pool;
    private final Map<K, DynamicSurfaceSlot> bindings;
    private final Map<Material, DynamicSurfaceSlot> prepared = new HashMap<>();

    public NativePbrCrowd(DynamicSurfaceSlot[] pool, Map<K, DynamicSurfaceSlot> bindings) {
        this.pool = pool;
        this.bindings = bindings;
    }

    public void beginFrame() {
        prepared.clear();
    }

    /** Installs the draw binding for every borrower. Only the first one prepares the GPU views. */
    public @Nullable DynamicSurfaceSlot prepare(K entity, Identifier profile, Identifier base,
            @Nullable Identifier normal, int style, int generation, long frame, Supplier<DynamicSurfaceSlot> allocate) {
        Material material = new Material(profile, base, normal, style, generation);
        DynamicSurfaceSlot slot = prepared.get(material);
        if (slot != null) {
            bindings.put(entity, slot);
            return null;
        }
        // The pool owns the lifetime. Reuse last frame's slot even if camera motion reordered the entities.
        for (DynamicSurfaceSlot candidate : pool) {
            if (candidate != null && material.equals(candidate.ownerKey())) {
                slot = candidate;
                break;
            }
        }
        if (slot == null) slot = allocate.get();
        if (slot == null) {
            bindings.remove(entity);
            return null;
        }
        slot.bindOwner(-3, material, profile, base, generation, frame);
        prepared.put(material, slot);
        bindings.put(entity, slot);
        return slot;
    }

    public static boolean shared(DynamicSurfaceSlot slot) {
        return slot.ownerKey() instanceof Material;
    }

    public void describe(List<String> lines) {
        for (DynamicSurfaceSlot slot : prepared.values()) {
            long draws = bindings.values().stream().filter(value -> value == slot).count();
            lines.add("slot_" + slot.index() + " -> static (" + slot.boundBaseTexture()
                    + ", bindings=" + draws + ", rendered=" + slot.hasRenderedContent() + ")");
        }
    }
}
