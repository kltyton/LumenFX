package com.kltyton.lumenfx.client;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionPrewarmOrderTest {
    private static EffectDefinition effect(boolean extra) {
        var json = JsonParser.parseString("""
                {
                  "materials": {
                    "mat": {
                      "fragment_shader": "ordering:lumenfx/spark",
                      "blend": "alpha", "depth_test": false, "depth_write": false
                    }
                  },
                  "emitters": [
                    {"name": "spark", "renderer": "sprite", "material": "mat", "lifetime": 1.0, "rate": 1.0}
                  ]
                }
                """).getAsJsonObject();
        if (extra) {
            var emitters = json.getAsJsonArray("emitters");
            var second = emitters.get(0).deepCopy().getAsJsonObject();
            second.addProperty("name", "ash");
            emitters.add(second);
        }
        return EffectJson.read(json);
    }

    @SuppressWarnings("unchecked")
    private static List<EffectDefinition> select(Map<Identifier, EffectDefinition> loaded)
            throws ReflectiveOperationException {
        var select = VfxEngine.class.getDeclaredMethod("selectWarmupDefinitions", Map.class);
        select.setAccessible(true);
        return (List<EffectDefinition>) select.invoke(null, loaded);
    }

    @Test
    void tiedEffectsDoNotChangeAtTheBudgetBoundaryWhenInputsArriveInReverseOrder() throws Exception {
        Map<Identifier, EffectDefinition> entries = new LinkedHashMap<>();
        for (int i = 0; i < ExecutionPrewarmQueue.LIMIT + 11; i++) {
            entries.put(Identifier.fromNamespaceAndPath("ordering", "spark_" + (1000 + i)), effect(false));
        }
        var first = entries.values().iterator().next();
        entries.put(Identifier.fromNamespaceAndPath("ordering", "spark_1000_alias"), first);
        var costly = effect(true);
        entries.put(Identifier.fromNamespaceAndPath("ordering", "zzz"), costly);
        var forward = select(entries);
        var keys = new ArrayList<>(entries.keySet());
        Collections.reverse(keys);
        var reversed = new LinkedHashMap<Identifier, EffectDefinition>();
        for (var key : keys) reversed.put(key, entries.get(key));
        var reverse = select(reversed);
        var frozen = select(Map.copyOf(entries));
        assertEquals(ExecutionPrewarmQueue.LIMIT, forward.size());
        assertEquals(forward.size(), reverse.size());
        assertEquals(forward.size(), frozen.size());
        assertSame(costly, forward.get(0));
        var unique = Collections.newSetFromMap(new IdentityHashMap<EffectDefinition, Boolean>());
        for (int i = 0; i < forward.size(); i++) {
            assertTrue(unique.add(forward.get(i)), "alias selected twice");
            assertSame(forward.get(i), reverse.get(i), "reverse changed the selection at " + i);
            assertSame(forward.get(i), frozen.get(i), "immutable copy changed the selection at " + i);
        }
        assertTrue(unique.contains(first));
    }

    @Test
    void emptyInputsDoNotScheduleAJob() throws Exception {
        assertTrue(select(Map.of()).isEmpty());
    }
}
