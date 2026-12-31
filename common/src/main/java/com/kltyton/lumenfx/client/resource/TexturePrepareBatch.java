package com.kltyton.lumenfx.client.resource;

import java.util.function.BooleanSupplier;
import java.util.Iterator;
import java.util.Map;
import java.util.function.BiConsumer;

/** Consumes prepared texture entries once, dropping each CPU payload after its upload attempt. */
final class TexturePrepareBatch {
    private TexturePrepareBatch() { }

    static <K, V> void consume(Map<K, V> prepared, BiConsumer<K, V> upload) {
        var next = steps(prepared, upload);
        while (next.getAsBoolean()) { /* Drain for synchronous hosts. */ }
    }

    static <K, V> BooleanSupplier steps(Map<K, V> prepared, BiConsumer<K, V> upload) {
        Iterator<Map.Entry<K, V>> entries = prepared.entrySet().iterator();
        return () -> {
            if (!entries.hasNext()) return false;
            Map.Entry<K, V> entry = entries.next();
            try {
                upload.accept(entry.getKey(), entry.getValue());
            } finally {
                entries.remove();
            }
            return true;
        };
    }
}
