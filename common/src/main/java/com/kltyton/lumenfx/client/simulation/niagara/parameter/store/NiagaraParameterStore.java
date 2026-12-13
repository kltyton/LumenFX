package com.kltyton.lumenfx.client.simulation.niagara.parameter.store;

import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout.Key;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout.Storage;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import com.kltyton.lumenfx.effect.niagara.parameter.store.ScriptParameterStoreDefinition.BoundOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;

/** Bound stores copy immediately once, then propagate only the source's dirty categories at Tick. */
public final class NiagaraParameterStore implements AutoCloseable {
    public record ObjectBinding(boolean valid, @Nullable Object value) { }
    private static final int NUMERIC = 1, INTERFACE = 2, OBJECT = 4, ALL = NUMERIC | INTERFACE | OBJECT;
    private record Slot(NiagaraParameterLayout.Variable variable, int offset, int index) { }
    private record ExactKey(String canonicalName, String canonicalStoreType) { }
    private record Binding(NiagaraParameterStore destination, List<BoundOffset> pairs) { }

    /** Immutable compiled layout shared across stores built from the same {@link NiagaraParameterLayout}. */
    static final class PreparedLayout {
        final NiagaraParameterLayout layout;
        final List<Slot> sorted;
        final Map<ExactKey, Slot> byExactKey;
        final Map<String, Slot> byCanonicalName;
        final Map<String, Slot> byRawName;
        final java.util.concurrent.ConcurrentHashMap<String, Integer> dataSetNumericOffsets =
                new java.util.concurrent.ConcurrentHashMap<>();
        final Map<Key, Key> userRedirects;
        final Map<String, Key> userRedirectsByCanonicalName;
        final int numericBytes;
        final int interfaceCount;
        final int objectCount;
        final java.util.concurrent.ConcurrentMap<PreparedLayout, List<BoundOffset>> bindingPairs =
                new com.google.common.collect.MapMaker().weakKeys().makeMap();
        final java.util.concurrent.ConcurrentMap<List<com.kltyton.lumenfx.effect.niagara.NiagaraDefinition.Variable>, List<NiagaraDataSetStoreBinding.Component>> dataSetBindings =
                new com.google.common.collect.MapMaker().weakKeys().makeMap();

        private PreparedLayout(NiagaraParameterLayout sourceLayout, boolean redirectUsers) {
            var sortedSlots = new ArrayList<Slot>(sourceLayout.variables().size());
            var declaredSlots = new ArrayList<NiagaraParameterLayout.Variable>(sourceLayout.variables().size());
            int bytes = 0, interfaces = 0, objects = 0;
            for (var variable : sourceLayout.variables()) {
                int insertion = binarySearch(sortedSlots, variable.key(), false);
                if (insertion >= 0) continue;
                int offset = variable.key().storage() == Storage.NUMERIC ? variable.offset() >= 0 ? variable.offset() : bytes : -1;
                int index = -1;
                if (variable.key().storage() == Storage.INTERFACE) {
                    index = variable.objectIndex() >= 0 ? variable.objectIndex() : interfaces;
                    interfaces = Math.max(interfaces, Math.addExact(index, 1));
                } else if (variable.key().storage() == Storage.OBJECT) {
                    index = variable.objectIndex() >= 0 ? variable.objectIndex() : objects;
                    objects = Math.max(objects, Math.addExact(index, 1));
                }
                Slot slot = new Slot(variable, offset, index);
                declaredSlots.add(variable);
                sortedSlots.add(~insertion, slot);
                if (offset >= 0) bytes = Math.max(bytes, Math.addExact(offset, variable.bytes()));
            }
            if (sourceLayout.numericBytes() >= 0) {
                if (bytes > sourceLayout.numericBytes()) throw new IllegalArgumentException("Parameter declaration exceeds its data array");
                bytes = sourceLayout.numericBytes();
            }
            if (sourceLayout.interfaceCount() >= 0) {
                if (interfaces > sourceLayout.interfaceCount()) throw new IllegalArgumentException("DI declaration exceeds its source array");
                interfaces = sourceLayout.interfaceCount();
            }
            if (sourceLayout.objectCount() >= 0) {
                if (objects > sourceLayout.objectCount()) throw new IllegalArgumentException("UObject declaration exceeds its source array");
                objects = sourceLayout.objectCount();
            }
            // Fresh NiagaraParameterLayout instance so WeakHashMap value never strongly retains the key object identity.
            this.layout = new NiagaraParameterLayout(declaredSlots, sourceLayout.numericBytes(),
                    sourceLayout.interfaceCount(), sourceLayout.objectCount());
            this.sorted = List.copyOf(sortedSlots);
            this.numericBytes = bytes;
            this.interfaceCount = interfaces;
            this.objectCount = objects;

            var exact = new HashMap<ExactKey, Slot>(Math.max(4, sortedSlots.size() * 2));
            var byName = new HashMap<String, Slot>(Math.max(4, sortedSlots.size() * 2));
            List<String> duplicateNames = null;
            for (Slot slot : sortedSlots) {
                Key key = slot.variable().key();
                String canonName = SourceNames.canonical(key.name());
                String canonType = SourceNames.canonical(key.storeTypeName());
                exact.put(new ExactKey(canonName, canonType), slot);
                if (byName.putIfAbsent(canonName, slot) != null) {
                    if (duplicateNames == null) duplicateNames = new ArrayList<>();
                    duplicateNames.add(canonName);
                }
            }
            if (duplicateNames != null) {
                // Match exact binary-search resolution when multiple slots share a canonical name with different types.
                for (String canonName : duplicateNames) {
                    int idx = binarySearch(sortedSlots, new Key(canonName, "", 2, 0, Storage.NUMERIC), true);
                    if (idx >= 0) byName.put(canonName, sortedSlots.get(idx));
                }
            }
            this.byExactKey = Collections.unmodifiableMap(exact);
            this.byCanonicalName = Collections.unmodifiableMap(byName);

            if (redirectUsers) {
                var redirects = new LinkedHashMap<Key, Key>();
                var redirectsByName = new HashMap<String, Key>();
                for (Slot slot : sortedSlots) {
                    Key key = slot.variable().key();
                    if (key.name().length() > 5 && SourceNames.equal(key.name().substring(0, 5), "User.")) {
                        String stripped = key.name().substring(5);
                        Key alias = new Key(stripped, key.sourceType(), key.underlyingType(), key.flags(), key.storage());
                        redirects.put(alias, key);
                        redirectsByName.putIfAbsent(SourceNames.canonical(stripped), key);
                    }
                }
                this.userRedirects = redirects.isEmpty() ? Map.of() : Collections.unmodifiableMap(redirects);
                this.userRedirectsByCanonicalName = redirectsByName.isEmpty() ? Map.of() : Collections.unmodifiableMap(redirectsByName);
            } else {
                this.userRedirects = Map.of();
                this.userRedirectsByCanonicalName = Map.of();
            }
            var rawNames = new HashMap<String, Slot>(Math.max(4, sortedSlots.size() * 2));
            for (Slot slot : sortedSlots) {
                String raw = slot.variable().key().name();
                String canon = SourceNames.canonical(raw);
                Slot resolved = null;
                if (!this.userRedirectsByCanonicalName.isEmpty()) {
                    Key redirect = this.userRedirectsByCanonicalName.get(canon);
                    if (redirect != null) {
                        resolved = this.byExactKey.get(new ExactKey(
                                SourceNames.canonical(redirect.name()),
                                SourceNames.canonical(redirect.storeTypeName())));
                    }
                }
                if (resolved == null) resolved = this.byCanonicalName.get(canon);
                if (resolved != null) rawNames.putIfAbsent(raw, resolved);
            }
            this.byRawName = Collections.unmodifiableMap(rawNames);
        }

        @Nullable Slot find(Key key, boolean ignoreType) {
            if (ignoreType) {
                return findIgnoreType(key.name());
            }
            if (!userRedirects.isEmpty()) {
                Key redirect = userRedirects.get(key);
                if (redirect != null) key = redirect;
            }
            return byExactKey.get(new ExactKey(
                    SourceNames.canonical(key.name()),
                    SourceNames.canonical(key.storeTypeName())));
        }

        private @Nullable Slot findIgnoreType(String name) {
            Slot direct = byRawName.get(name);
            if (direct != null) return direct;
            String canonName = SourceNames.canonical(name);
            if (!userRedirectsByCanonicalName.isEmpty()) {
                Key redirect = userRedirectsByCanonicalName.get(canonName);
                if (redirect != null) {
                    return byExactKey.get(new ExactKey(
                            SourceNames.canonical(redirect.name()),
                            SourceNames.canonical(redirect.storeTypeName())));
                }
            }
            return byCanonicalName.get(canonName);
        }

        int dataSetNumericOffset(String name) {
            Integer cached = dataSetNumericOffsets.get(name);
            if (cached != null) return cached;
            Slot slot = findIgnoreType(name);
            if (slot == null) {
                dataSetNumericOffsets.putIfAbsent(name, -1);
                return -1;
            }
            requireStorage(slot, Storage.NUMERIC);
            int offset = slot.variable().bytes() == 0 ? -1 : slot.offset();
            dataSetNumericOffsets.putIfAbsent(name, offset);
            return offset;
        }

        List<BoundOffset> resolveBindingPairs(PreparedLayout destination) {
            long profStart = NiagaraRuntimeProfiler.begin();
            List<BoundOffset> cached = bindingPairs.get(destination);
            if (cached != null) {
                NiagaraRuntimeProfiler.record("NiagaraParameterStore.bindTo", "layout", "pairs", profStart, true);
                return cached;
            }
            var pairs = new ArrayList<BoundOffset>();
            if (NativeParameterStoreMath.useMerge(sorted.size(), destination.sorted.size())) {
                int sourceIndex = 0, targetIndex = 0;
                while (sourceIndex < sorted.size() && targetIndex < destination.sorted.size()) {
                    Slot source = sorted.get(sourceIndex), target = destination.sorted.get(targetIndex);
                    int comparison = SourceNames.lexicalCompare(source.variable().key().name(), target.variable().key().name());
                    if (comparison == 0) {
                        int types = compareTypes(source.variable().key(), target.variable().key());
                        if (types != 0 && !lwcMatch(source, target)) comparison = types;
                    }
                    if (comparison < 0) sourceIndex++;
                    else if (comparison > 0) targetIndex++;
                    else { pair(pairs, source, target); sourceIndex++; targetIndex++; }
                }
            } else if (destination.sorted.size() <= sorted.size()) {
                for (var target : destination.sorted) {
                    Slot source = find(target.variable().key(), true);
                    if (source != null) pair(pairs, source, target);
                }
            } else {
                for (var source : sorted) {
                    Slot target = destination.find(source.variable().key(), true);
                    if (target != null) pair(pairs, source, target);
                }
            }
            List<BoundOffset> immutable = pairs.isEmpty() ? List.of() : List.copyOf(pairs);
            List<BoundOffset> existing = bindingPairs.putIfAbsent(destination, immutable);
            List<BoundOffset> result = existing != null ? existing : immutable;
            NiagaraRuntimeProfiler.record("NiagaraParameterStore.bindTo", "layout", "pairs", profStart, false);
            return result;
        }
    }

    private static final class PreparedPair {
        volatile @Nullable PreparedLayout normal;
        volatile @Nullable PreparedLayout redirected;
    }

    // Identity-keyed weak ConcurrentMap: avoids structural NiagaraParameterLayout record hashCode() on every spawn.
    private static final java.util.concurrent.ConcurrentMap<NiagaraParameterLayout, PreparedPair> PREPARED_LAYOUTS =
            new com.google.common.collect.MapMaker().weakKeys().makeMap();

    /** Pre-compiles and caches the immutable store layout ahead of first spawn. */
    public static boolean prewarm(@Nullable NiagaraParameterLayout layout, boolean redirectUsers) {
        if (layout == null) return false;
        PreparedPair pair = PREPARED_LAYOUTS.get(layout);
        if (pair != null && (redirectUsers ? pair.redirected : pair.normal) != null) {
            return false;
        }
        prepareLayout(layout, redirectUsers);
        return true;
    }

    /** Pre-computes and caches the immutable binding-pair plan between two parameter-store layouts. */
    public static boolean prewarmBinding(@Nullable NiagaraParameterLayout sourceLayout, boolean sourceRedirect,
                                         @Nullable NiagaraParameterLayout destinationLayout, boolean destinationRedirect) {
        if (sourceLayout == null || destinationLayout == null) return false;
        PreparedLayout source = prepareLayout(sourceLayout, sourceRedirect);
        PreparedLayout destination = prepareLayout(destinationLayout, destinationRedirect);
        if (source.bindingPairs.containsKey(destination)) return false;
        source.resolveBindingPairs(destination);
        return true;
    }

    static PreparedLayout preparedLayoutOf(NiagaraParameterLayout layout, boolean redirectUsers) {
        return prepareLayout(layout, redirectUsers);
    }

    private static PreparedLayout prepareLayout(NiagaraParameterLayout layout, boolean redirectUsers) {
        long profStart = NiagaraRuntimeProfiler.begin();
        PreparedPair pair = PREPARED_LAYOUTS.get(layout);
        if (pair != null) {
            PreparedLayout existing = redirectUsers ? pair.redirected : pair.normal;
            if (existing != null) {
                NiagaraRuntimeProfiler.record("NiagaraParameterStore.prepareLayout", "layout",
                        redirectUsers ? "redirect" : "normal", profStart, true);
                return existing;
            }
        }
        PreparedLayout built = new PreparedLayout(layout, redirectUsers);
        pair = PREPARED_LAYOUTS.computeIfAbsent(layout, ignored -> new PreparedPair());
        synchronized (pair) {
            if (redirectUsers) {
                if (pair.redirected == null) pair.redirected = built;
                else built = pair.redirected;
            } else {
                if (pair.normal == null) pair.normal = built;
                else built = pair.normal;
            }
        }
        NiagaraRuntimeProfiler.record("NiagaraParameterStore.prepareLayout", "layout",
                redirectUsers ? "redirect" : "normal", profStart, false);
        return built;
    }

    private final PreparedLayout prepared;
    private final NiagaraParameterLayout layout;
    private final byte[] numeric;
    private final ByteBuffer numericWords;
    private final List<Slot> sorted;
    private final @Nullable Object[] interfaces, objects;
    private final List<Binding> bindings = new ArrayList<>();
    private final List<NiagaraParameterStore> sources = new ArrayList<>();
    private int dirty;
    private long interfacesRevision;
    private boolean closed;

    public NiagaraParameterStore(NiagaraParameterLayout layout) {
        this(layout, false);
    }
    public NiagaraParameterStore(NiagaraParameterLayout layout, boolean redirectUsers) {
        this.prepared = prepareLayout(layout, redirectUsers);
        this.layout = prepared.layout;
        this.sorted = prepared.sorted;
        numeric = new byte[prepared.numericBytes];
        numericWords = ByteBuffer.wrap(numeric).order(ByteOrder.LITTLE_ENDIAN);
        interfaces = new Object[prepared.interfaceCount];
        objects = new Object[prepared.objectCount];
        dirty = ALL;
    }

    public NiagaraParameterLayout layout() { return layout; }
    PreparedLayout preparedLayout() { requireOpen(); return prepared; }
    public boolean contains(Key key) { requireOpen(); return find(key, false) != null; }
    public boolean numericDirty() { requireOpen(); return (dirty & NUMERIC) != 0; }
    public boolean interfacesDirty() { requireOpen(); return (dirty & INTERFACE) != 0; }
    public long interfacesRevision() { requireOpen(); return interfacesRevision; }
    public void forEachDataInterface(BiConsumer<Key, @Nullable Object> action) {
        requireOpen();
        for (Slot slot : sorted) if (slot.variable().key().storage() == Storage.INTERFACE)
            action.accept(slot.variable().key(), interfaces[slot.index()]);
    }
    public void snapshotValues(BiConsumer<Key, byte[]> numbers, BiConsumer<Key, @Nullable Object> references) {
        requireOpen();
        for (var slot : sorted) {
            var variable = slot.variable();
            var key = variable.key();
            switch (key.storage()) {
                case NUMERIC -> {
                    if (variable.bytes() > 0)
                        numbers.accept(key, Arrays.copyOfRange(numeric, slot.offset(), slot.offset() + variable.bytes()));
                }
                case INTERFACE -> references.accept(key, interfaces[slot.index()]);
                case OBJECT -> references.accept(key, objects[slot.index()]);
            }
        }
    }
    public boolean objectsDirty() { requireOpen(); return (dirty & OBJECT) != 0; }
    public void markNumericDirty() { requireOpen(); dirty |= NUMERIC; }
    public void markInterfacesDirty() {
        requireOpen();
        interfacesRevision++;
        dirty |= INTERFACE;
    }

    /** Dataset bindings use the source's IgnoreType binary lookup before resolving the numeric byte offset. */
    public int dataSetNumericOffset(String name) {
        requireOpen();
        return prepared.dataSetNumericOffset(name);
    }
    private @Nullable Slot find(Key key, boolean ignoreType) {
        return prepared.find(key, ignoreType);
    }
    private static int binarySearch(List<Slot> sorted, Key key, boolean ignoreType) {
        int start = 0, count = sorted.size();
        while (count != 0) {
            int leftover = count % 2;
            count /= 2;
            int check = start + count;
            Slot slot = sorted.get(check);
            int comparison = SourceNames.lexicalCompare(slot.variable().key().name(), key.name());
            if (comparison == 0 && !ignoreType) comparison = compareTypes(slot.variable().key(), key);
            if (comparison < 0) { start = check + 1; count += leftover - 1; }
            else if (comparison == 0) return check;
        }
        return ~start;
    }
    public int numericWord(int offset) { requireOpen(); return numericWords.getInt(offset); }
    public void numericWord(int offset, int bits) { requireOpen(); numericWords.putInt(offset, bits); dirty |= NUMERIC; }
    public void copyNumericRange(int sourceOffset, int destinationOffset, int bytes) {
        requireOpen();
        System.arraycopy(numeric, sourceOffset, numeric, destinationOffset, bytes);
    }
    public int numericBytes(Key key) {
        requireOpen();
        Slot slot = find(key, false);
        if (slot == null) return -1;
        requireStorage(slot, Storage.NUMERIC);
        return slot.variable().bytes();
    }
    public int numericOffset(Key key) { return requireSlot(key, Storage.NUMERIC).offset(); }
    public void setNumericData(byte[] data) {
        requireOpen();
        if (data.length != numeric.length) throw new IllegalArgumentException("Parameter data length differs from its store");
        System.arraycopy(data, 0, numeric, 0, data.length);
        dirty |= NUMERIC;
    }
    public byte[] numericData() { requireOpen(); return numeric.clone(); }
    public void copyNumericData(int sourceOffset, byte[] destination, int destinationOffset, int bytes) {
        requireOpen();
        System.arraycopy(numeric, sourceOffset, destination, destinationOffset, bytes);
    }
    public void copyValuesFrom(NiagaraParameterStore source) {
        requireOpen(); source.requireOpen();
        if (!layout.equals(source.layout)) throw new IllegalArgumentException("Parameter clone requires the same source declarations");
        System.arraycopy(source.numeric, 0, numeric, 0, numeric.length);
        System.arraycopy(source.interfaces, 0, interfaces, 0, interfaces.length);
        System.arraycopy(source.objects, 0, objects, 0, objects.length);
        interfacesRevision++;
        dirty = ALL;
    }

    public @Nullable Integer readRendererInteger(String name, boolean bool) {
        requireOpen();
        Slot slot = find(new Key(name, "", 2, 0, Storage.NUMERIC), true);
        if (slot == null) return null;
        requireStorage(slot, Storage.NUMERIC);
        String sourceType = slot.variable().key().sourceType();
        if (slot.variable().bytes() != Integer.BYTES || !sourceType.endsWith(bool ? ".NiagaraBool" : ".NiagaraInt32"))
            throw new IllegalArgumentException("Incompatible Niagara renderer binding type " + name);
        return numericWord(slot.offset());
    }

    public boolean readRendererFloating(String name, float[] output) {
        requireOpen();
        Slot slot = find(new Key(name, "", 2, 0, Storage.NUMERIC), true);
        if (slot == null) return false;
        requireStorage(slot, Storage.NUMERIC);
        int bytes = Math.multiplyExact(output.length, Float.BYTES);
        if (slot.variable().bytes() != bytes)
            throw new IllegalArgumentException("Incompatible Niagara renderer binding " + name);
        String sourceType = slot.variable().key().sourceType();
        if (sourceType.endsWith(".NiagaraBool") || sourceType.endsWith(".NiagaraInt32"))
            throw new IllegalArgumentException("Incompatible Niagara renderer binding type " + name);
        for (int index = 0; index < output.length; index++)
            output[index] = Float.intBitsToFloat(numericWord(slot.offset() + index * Float.BYTES));
        return true;
    }

    public boolean copyNumeric(Key key, byte[] destination, int offset) {
        requireOpen();
        Slot slot = find(key, false);
        if (slot == null) return false;
        requireStorage(slot, Storage.NUMERIC);
        int bytes = slot.variable().bytes();
        if (bytes == 0) return false;
        System.arraycopy(numeric, slot.offset(), destination, offset, bytes);
        return true;
    }

    public void setNumeric(Key key, byte[] source, int offset, int bytes) {
        Slot slot = requireSlot(key, Storage.NUMERIC);
        if (bytes != slot.variable().bytes()) throw new IllegalArgumentException("Niagara parameter width mismatch: " + key.name());
        System.arraycopy(source, offset, numeric, slot.offset(), bytes);
        dirty |= NUMERIC;
    }

    Key canonicalInterfaceKey(Key key) {
        return requireSlot(key, Storage.INTERFACE).variable().key();
    }

    public @Nullable Object dataInterface(Key key) {
        Slot slot = requireSlot(key, Storage.INTERFACE);
        return interfaces[slot.index()];
    }
    public @Nullable Object resolveInterface(Key key, @Nullable NiagaraParameterStore instance, @Nullable Key instanceKey) {
        return instance != null && instanceKey != null && instance.contains(instanceKey)
                ? instance.dataInterface(instanceKey) : dataInterface(key);
    }
    public int dataInterfaceCount() {
        requireOpen();
        return interfaces.length;
    }
    public @Nullable Object dataInterface(int index) {
        requireOpen();
        return interfaces[index];
    }
    public @Nullable Key findVariableFromDataInterface(Object value) {
        requireOpen();
        for (int index = 0; index < interfaces.length; index++) if (interfaces[index] == value) {
            for (Slot slot : sorted) if (slot.variable().key().storage() == Storage.INTERFACE && slot.index() == index)
                return value instanceof NiagaraDataInterfaceObject object && object.matchesSourceType(slot.variable().key())
                        ? slot.variable().key() : null;
            return null;
        }
        return null;
    }
    public @Nullable Object object(Key key) {
        Slot slot = requireSlot(key, Storage.OBJECT);
        return objects[slot.index()];
    }
    public ObjectBinding objectBinding(String name) {
        requireOpen();
        Slot slot = find(new Key(name, "", 2, 0, Storage.NUMERIC), true);
        return slot != null && slot.variable().key().storage() == Storage.OBJECT
                ? new ObjectBinding(true, objects[slot.index()]) : new ObjectBinding(false, null);
    }
    public void setDataInterface(Key key, @Nullable Object value) {
        Slot slot = requireSlot(key, Storage.INTERFACE);
        setDataInterface(slot.index(), value);
    }
    public void setDataInterface(int index, @Nullable Object value) {
        requireOpen();
        interfaces[index] = value;
        interfacesRevision++;
        dirty |= INTERFACE;
    }
    public void setObject(Key key, @Nullable Object value) {
        Slot slot = requireSlot(key, Storage.OBJECT);
        setObject(slot.index(), value);
    }
    public void setObject(int index, @Nullable Object value) {
        requireOpen();
        objects[index] = value;
        dirty |= OBJECT;
    }

    public void bindTo(NiagaraParameterStore destination) {
        requireOpen(); destination.requireOpen();
        for (var binding : bindings) if (binding.destination() == destination) return;
        if (sorted.isEmpty() || destination.sorted.isEmpty()) return;
        List<BoundOffset> pairs = prepared.resolveBindingPairs(destination.prepared);
        bind(destination, pairs);
    }

    void bindTo(NiagaraParameterStore destination, List<BoundOffset> offsets) {
        requireOpen(); destination.requireOpen();
        for (var binding : bindings) if (binding.destination() == destination) return;
        for (BoundOffset offset : offsets) {
            if (offset.source() >= capacity(offset) || offset.target() >= destination.capacity(offset))
                throw new IllegalArgumentException("Cooked Niagara bound parameter exceeds its " + offset.storage() + " store");
        }
        bind(destination, offsets);
    }

    private int capacity(BoundOffset offset) {
        return switch (offset.storage()) {
            case NUMERIC -> numeric.length - offset.bytes() + 1;
            case INTERFACE -> interfaces.length;
            case OBJECT -> objects.length;
        };
    }

    private void bind(NiagaraParameterStore destination, List<BoundOffset> offsets) {
        if (offsets.isEmpty()) return;
        Binding binding = new Binding(destination, List.copyOf(offsets));
        copy(binding, ALL);
        bindings.add(binding);
        destination.sources.add(this);
    }

    private static int compareTypes(Key left, Key right) {
        return SourceNames.lexicalCompare(left.storeTypeName(), right.storeTypeName());
    }
    private static boolean lwcMatch(Slot source, Slot destination) {
        Boolean a = source.variable().lwc(), b = destination.variable().lwc();
        if (Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b)) return true;
        if (a == null || b == null)
            throw new IllegalArgumentException("Niagara cross-type store binding needs source LWC field metadata: "
                    + source.variable().key().name() + " (" + source.variable().key().sourceType() + ", "
                    + destination.variable().key().sourceType() + ")");
        return false;
    }
    private static void pair(List<BoundOffset> result, Slot source, Slot destination) {
        Storage storage = destination.variable().key().storage();
        requireStorage(source, storage);
        if (storage == Storage.NUMERIC) {
            if (source.variable().bytes() == 0 || destination.variable().bytes() == 0) return;
            result.add(new BoundOffset(storage, source.offset(), destination.offset(), destination.variable().bytes()));
        } else {
            result.add(new BoundOffset(storage, source.index(), destination.index(), 0));
        }
    }

    public void unbind(NiagaraParameterStore destination) {
        requireOpen();
        if (bindings.removeIf(binding -> binding.destination() == destination)) destination.sources.remove(this);
    }

    public void tick() {
        requireOpen();
        if (dirty != 0) for (var binding : bindings) copy(binding, dirty);
        dirty = 0;
    }

    public void resetValues() {
        requireOpen();
        Arrays.fill(numeric, (byte)0); Arrays.fill(interfaces, null); Arrays.fill(objects, null);
        interfacesRevision++;
        dirty = ALL;
    }

    private void copy(Binding binding, int categories) {
        NiagaraParameterStore target = binding.destination();
        target.requireOpen();
        for (BoundOffset pair : binding.pairs()) {
            switch (pair.storage()) {
                case NUMERIC -> {
                    if ((categories & NUMERIC) == 0) continue;
                    System.arraycopy(numeric, pair.source(), target.numeric, pair.target(), pair.bytes());
                    target.dirty |= NUMERIC;
                }
                case INTERFACE -> {
                    if ((categories & INTERFACE) == 0) continue;
                    target.interfaces[pair.target()] = interfaces[pair.source()];
                    target.interfacesRevision++;
                    target.dirty |= INTERFACE;
                }
                case OBJECT -> {
                    if ((categories & OBJECT) == 0) continue;
                    target.objects[pair.target()] = objects[pair.source()];
                    target.dirty |= OBJECT;
                }
            }
        }
    }

    private Slot requireSlot(Key key, Storage storage) {
        requireOpen();
        Slot slot = find(key, false);
        if (slot == null) throw new IllegalArgumentException("Missing Niagara parameter slot: " + key.name());
        requireStorage(slot, storage);
        return slot;
    }
    private static void requireStorage(Slot slot, Storage storage) {
        if (slot.variable().key().storage() != storage) throw new IllegalArgumentException("Wrong Niagara parameter storage: " + slot.variable().key().name());
    }
    private void requireOpen() {
        if (closed) throw new IllegalStateException("Niagara parameter store is closed");
    }

    @Override public void close() {
        if (closed) return;
        for (var source : List.copyOf(sources)) source.unbind(this);
        for (var binding : bindings) binding.destination().sources.remove(this);
        bindings.clear(); sources.clear();
        Arrays.fill(interfaces, null); Arrays.fill(objects, null);
        closed = true;
    }
}
