package com.kltyton.lumenfx.client.simulation.niagara.parameter.store;

import com.kltyton.lumenfx.client.simulation.niagara.VectorDataSet;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Reflected component byte offsets preserve struct padding and the source's half-to-float store conversion. */
public final class NiagaraDataSetStoreBinding {
    record Component(int type, int component, int offset) { }
    private final NiagaraParameterStore store;
    private final List<Component> components;

    public NiagaraDataSetStoreBinding(NiagaraParameterStore store, List<NiagaraDefinition.Variable> layout) {
        this.store = store;
        this.components = resolveComponents(store.preparedLayout(), layout);
    }

    /** Pre-computes and caches the immutable dataset-to-store component plan ahead of first spawn. */
    public static boolean prewarm(@Nullable NiagaraParameterLayout storeLayout, boolean redirectUsers,
                                  @Nullable List<NiagaraDefinition.Variable> dataSetLayout) {
        if (storeLayout == null || dataSetLayout == null) return false;
        NiagaraParameterStore.PreparedLayout prepared = NiagaraParameterStore.preparedLayoutOf(storeLayout, redirectUsers);
        if (prepared.dataSetBindings.containsKey(dataSetLayout)) return false;
        resolveComponents(prepared, dataSetLayout);
        return true;
    }

    private static List<Component> resolveComponents(NiagaraParameterStore.PreparedLayout prepared,
                                                     List<NiagaraDefinition.Variable> layout) {
        List<Component> cached = prepared.dataSetBindings.get(layout);
        if (cached != null) return cached;
        var built = new ArrayList<Component>();
        for (var variable : layout) {
            var offsets = variable.offsets();
            if (offsets == null) continue;
            int offset = prepared.dataSetNumericOffset(variable.name());
            if (offset < 0) continue;
            add(built, offsets.floats(), 0, variable.floatStart(), offset, 1);
            add(built, offsets.integers(), 1, variable.intStart(), offset, 1);
            add(built, offsets.halves(), 2, variable.halfStart(), offset, 2);
        }
        List<Component> immutable = built.isEmpty() ? List.of() : List.copyOf(built);
        List<Component> existing = prepared.dataSetBindings.putIfAbsent(layout, immutable);
        return existing != null ? existing : immutable;
    }

    private static void add(List<Component> result, List<Integer> offsets, int type, int start, int base, int scale) {
        for (int index = 0; index < offsets.size(); index++)
            result.add(new Component(type, Math.addExact(start, index), Math.addExact(base, Math.multiplyExact(offsets.get(index), scale))));
    }

    public void toStore(VectorDataSet data, int row) {
        for (var component : components) {
            int bits = data.component(component.type(), component.component())[row];
            if (component.type() == 2) bits = Float.floatToRawIntBits(com.kltyton.lumenfx.math.HalfFloat.toFloat((short)bits));
            store.numericWord(component.offset(), bits);
        }
        store.markNumericDirty();
    }

    public void toDataSet(VectorDataSet data, int row) {
        for (var component : components) {
            int bits = store.numericWord(component.offset());
            if (component.type() == 2) {
                float value = Float.intBitsToFloat(bits);
                bits = Float.isNaN(value) ? (bits >>> 16 & 0x8000) | 0x7e00 : Short.toUnsignedInt(com.kltyton.lumenfx.math.HalfFloat.fromFloat(value));
            }
            data.component(component.type(), component.component())[row] = bits;
        }
    }
}
