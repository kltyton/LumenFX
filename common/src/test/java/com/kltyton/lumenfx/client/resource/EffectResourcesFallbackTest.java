package com.kltyton.lumenfx.client.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.VfxEngine;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;

import java.io.FileNotFoundException;
import java.lang.reflect.Modifier;
import java.util.stream.Collectors;
import net.minecraft.world.phys.Vec3;
final class EffectResourcesFallbackTest {

    private static Resource utf8Resource(String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return new Resource(null, () -> new ByteArrayInputStream(bytes));
    }

    private static Optional<Resource> classpathAsset(Identifier id) {
        String path = "/assets/" + id.getNamespace() + "/" + id.getPath();
        if (EffectResourcesFallbackTest.class.getResource(path) == null) return Optional.empty();
        return Optional.of(new Resource(null, () -> {
            InputStream stream = EffectResourcesFallbackTest.class.getResourceAsStream(path);
            if (stream == null) throw new FileNotFoundException(path);
            return stream;
        }));
    }

    @SuppressWarnings("unchecked")
    private static ResourceManager fakeResourceManager(Map<Identifier, Resource> overlay) {
        return (ResourceManager) Proxy.newProxyInstance(
                EffectResourcesFallbackTest.class.getClassLoader(),
                new Class<?>[] { ResourceManager.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getResource" -> {
                        Identifier id = (Identifier) args[0];
                        Resource direct = overlay.get(id);
                        yield direct != null ? Optional.of(direct) : classpathAsset(id);
                    }
                    case "getResourceOrThrow" -> {
                        Identifier id = (Identifier) args[0];
                        Resource direct = overlay.get(id);
                        Optional<Resource> resolved = direct != null ? Optional.of(direct) : classpathAsset(id);
                        yield resolved.orElseThrow(() -> new FileNotFoundException(id.toString()));
                    }
                    case "listResources" -> {
                        String directory = (String) args[0];
                        Object filter = args[1];
                        String prefix = directory.endsWith("/") ? directory : directory + "/";
                        Map<Identifier, Resource> matched = new LinkedHashMap<>();
                        for (var entry : overlay.entrySet()) {
                            Identifier id = entry.getKey();
                            if (id.getPath().startsWith(prefix) && matchesResourceFilter(filter, id)) {
                                matched.put(id, entry.getValue());
                            }
                        }
                        yield matched;
                    }
                    case "listResourceStacks" -> Map.of();
                    case "getNamespaces" -> overlay.keySet().stream().map(Identifier::getNamespace).collect(Collectors.toSet());
                    case "getResourceStack" -> List.of();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeResourceManager";
                    default -> throw new UnsupportedOperationException("Unexpected ResourceManager call: " + method.getName());
                });
    }

    @SuppressWarnings("unchecked")
    private static boolean matchesResourceFilter(Object filter, Identifier id) throws Exception {
        if (filter instanceof Predicate<?> predicate) {
            return ((Predicate<Identifier>) predicate).test(id);
        }
        for (Class<?> iface : filter.getClass().getInterfaces()) {
            for (var m : iface.getMethods()) {
                if (m.getParameterCount() == 1 && (m.getReturnType() == boolean.class || m.getReturnType() == Boolean.class)
                        && !Modifier.isStatic(m.getModifiers())) {
                    return Boolean.TRUE.equals(m.invoke(filter, id));
                }
            }
        }
        throw new IllegalStateException("Unsupported ResourceManager.listResources filter type: " + filter.getClass());
    }

    @Test
    void prepareRejectsInvalidEffectsWithoutAbortingValidEffects() {
        Map<Identifier, Resource> files = new LinkedHashMap<>();
        files.put(Identifier.parse("test:lumenfx/effects/valid_spark.json"), utf8Resource("""
                {
                  "format_version": 1,
                  "materials": {
                    "spark": {
                      "fragment_shader": "lumenfx:core/color",
                      "blend": "additive"
                    }
                  },
                  "emitters": [
                    {
                      "name": "sparks",
                      "renderer": "sprite",
                      "material": "spark",
                      "rate": 10,
                      "lifetime": 1.0
                    }
                  ]
                }
                """));
        // Regression for invalid color schema (wrong component count) that must not abort sibling valid effects.
        files.put(Identifier.parse("test:lumenfx/effects/broken_color_stops.json"), utf8Resource("""
                {
                  "format_version": 1,
                  "materials": {
                    "spark": {
                      "fragment_shader": "lumenfx:core/color",
                      "blend": "additive"
                    }
                  },
                  "emitters": [
                    {
                      "name": "bad_color",
                      "renderer": "sprite",
                      "material": "spark",
                      "rate": 10,
                      "lifetime": 1.0,
                      "color": [1, 1]
                    }
                  ]
                }
                """));
        files.put(Identifier.parse("test:lumenfx/effects/missing_shader.json"), utf8Resource("""
                {
                  "format_version": 1,
                  "materials": {
                    "ghost": {
                      "fragment_shader": "test:vfx/does_not_exist",
                      "blend": "additive"
                    }
                  },
                  "emitters": [
                    {
                      "name": "bad_shader",
                      "renderer": "sprite",
                      "material": "ghost",
                      "rate": 10,
                      "lifetime": 1.0
                    }
                  ]
                }
                """));
        files.put(Identifier.parse("test:lumenfx/effects/malformed_syntax.json"), utf8Resource("{ invalid json"));

        EffectResources loader = new EffectResources();
        EffectResources.Prepared prepared = loader.prepare(fakeResourceManager(files), null);

        assertTrue(prepared.definitions().containsKey(Identifier.parse("test:valid_spark")),
                "Valid effects must still load when sibling effects fail");
        assertEquals(1, prepared.definitions().size(), "Only the valid effect should be accepted");
        assertEquals(3, prepared.failures().size(), "All 3 broken effects must be recorded in failures");

        var failedIds = prepared.failures().stream().map(EffectLoadFailureNotifier.Failure::effectId).toList();
        assertTrue(failedIds.contains(Identifier.parse("test:broken_color_stops")));
        assertTrue(failedIds.contains(Identifier.parse("test:missing_shader")));
        assertTrue(failedIds.contains(Identifier.parse("test:malformed_syntax")));

        var colorFailure = prepared.failures().stream()
                .filter(f -> f.effectId().equals(Identifier.parse("test:broken_color_stops")))
                .findFirst().orElseThrow();
        assertTrue(colorFailure.reason().contains("four color components"),
                "Failure summary should expose root cause message: " + colorFailure.reason());
    }

    @Test
    void summarizeExtractsLeafMessageAndVfxEngineTracksRejectedIds() {
        var root = new IllegalArgumentException("Expected four color components for color");
        var wrapped = new IllegalStateException("Cannot load VFX resource", root);
        assertEquals("Expected four color components for color", EffectLoadFailureNotifier.summarize(wrapped));

        Identifier rejectedId = Identifier.parse("test:rejected_effect");
        VfxEngine.INSTANCE.recordRejectedEffects(List.of(
                new EffectLoadFailureNotifier.Failure(rejectedId, Identifier.parse("test:lumenfx/effects/rejected_effect.json"), "bad")));
        try {
            assertFalse(VfxEngine.INSTANCE.hasEffect(rejectedId));
            assertThrows(NullPointerException.class,
                    () -> VfxEngine.INSTANCE.spawn(null, rejectedId, Vec3.ZERO, 1L));
        } finally {
            VfxEngine.INSTANCE.recordRejectedEffects(List.of());
        }
    }
}
