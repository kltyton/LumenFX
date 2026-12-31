package com.kltyton.lumenfx.client.compat.iris.surface;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntitySurfaceUboShaderTest {
    private static final String PATCHER_CLASS = "net.irisshaders.iris.pipeline.transform.vulkan.VulkanShaderPatcher";
    private static final String PATCHER_RESOURCE = PATCHER_CLASS.replace('.', '/') + ".class";

    private static final String SAMPLE_VERTEX = """
            #version 460 core
            in vec3 iris_Position;
            in vec2 iris_UV0;
            out vec2 texcoord;
            layout(std140) uniform DynamicTransforms {
                mat4 ModelViewMat;
            } iris_transforms;
            void main() {
                texcoord = iris_UV0;
                gl_Position = iris_transforms.ModelViewMat * vec4(iris_Position, 1.0);
            }
            """;

    private static final String SAMPLE_FRAGMENT = """
            #version 460 core
            uniform sampler2D gtexture;
            uniform sampler2D normals;
            uniform sampler2D specular;
            in vec2 texcoord;
            layout(location = 0) out vec4 color0;
            layout(location = 1) out vec4 color1;
            layout(location = 2) out vec4 color2;
            void main() {
                color0 = texture(gtexture, texcoord);
                color1 = texture(normals, texcoord);
                color2 = texture(specular, texcoord);
            }
            """;

    @Test
    void lateInjectionNeedsNoSecondPreprocessingPass() {
        for (boolean intermediate : new boolean[]{false, true}) {
            var patched = EntitySurfaceShaderSource.prepareUboShaders(
                    "hand_cutout_diffuse", SAMPLE_VERTEX, SAMPLE_FRAGMENT, intermediate, false);
            assertNotNull(patched);
            String fragment = patched.fragment();
            assertTrue(fragment.contains("vec2 lfxSurf_AtlasParams;"));
            assertTrue(fragment.contains("mat3 lfxSurf_ViewToWorld;"));
            assertFalse(fragment.contains("LFX_SURFACE_VIEW_POSITION"));
            assertEquals(!intermediate, patched.vertex().contains("out vec3 lfxSurf_ViewPosition;"));
            assertEquals(!intermediate, fragment.contains("in vec3 lfxSurf_ViewPosition;"));
            assertEquals(!intermediate, fragment.contains("vec3 viewPos = lfxSurf_ViewPosition;"));
            assertEquals(intermediate, fragment.contains("vec3 viewPos = viewH.xyz / viewH.w;"));
        }
    }

    @Test
    void iris112CanResolveSamplerDescriptionBeforeNativeTextureLookup() throws Exception {
        // The shared suite also runs on Iris 1.11, where RenderPearl and TextureBinding do not exist.
        if (getClass().getClassLoader().getResource(PATCHER_RESOURCE) == null) return;
        Class<?> filterMode = Class.forName("com.mojang.renderpearl.api.textures.FilterMode");
        var selected = new AtomicReference<>();
        var factory = IrisEntitySurfaceProgram.class.getDeclaredMethod(
                "surfaceSampler", String.class, Supplier.class, Supplier.class);
        Supplier<?> view = () -> { throw new AssertionError("Texture resolved before draw"); };
        Object binding = factory.invoke(null, "surface_test", view, (Supplier<?>) selected::get);
        Supplier<?> sampler = (Supplier<?>) binding.getClass().getMethod("sampler").invoke(binding);
        assertNotNull(binding.getClass().getMethod("nativeSampler").invoke(binding));
        for (String filter : List.of("NEAREST", "LINEAR", "NEAREST")) {
            selected.set(filterMode.getField(filter).get(null));
            Object value = sampler.get();
            assertNotNull(value);
            Object description = value.getClass().getMethod("description").invoke(value);
            assertEquals(filter.equals("LINEAR"), description.getClass().getMethod("linear").invoke(description));
            assertEquals(true, description.getClass().getMethod("clamp").invoke(description));
        }
    }

    @Test
    void prepareUboShadersEmitsStd140BlockAndDiscoverableIris112Layout(@TempDir Path tempDir) throws Exception {
        assertEquals(704, EntitySurfaceShaderSource.UBO_BYTE_SIZE);
        EntitySurfaceShaderSource.SurfaceShaders patched = EntitySurfaceShaderSource.prepareUboShaders(
                "gbuffers_entities",
                SAMPLE_VERTEX,
                SAMPLE_FRAGMENT,
                false,
                false
        );
        assertNotNull(patched, "Expected gbuffers_entities to be patched in UBO mode");
        assertTrue(patched.fragment().contains("layout(std140) uniform " + EntitySurfaceShaderSource.UBO_BLOCK_NAME));
        assertTrue(patched.vertex().contains("layout(std140) uniform " + EntitySurfaceShaderSource.UBO_BLOCK_NAME));
        assertFalse(patched.fragment().contains("uniform int lfxSurf_Active;"));
        assertFalse(patched.fragment().contains("uniform vec4 lfxSurf_State0;"));
        assertTrue(patched.fragment().contains("uniform sampler2D lfxSurf_ZonesTex;"));
        assertTrue(patched.fragment().contains("uniform sampler2D lfxSurf_SpecTex;"));
        assertTrue(patched.fragment().contains("uniform sampler2D lfxSurf_NormalTex;"));
        assertTrue(patched.fragment().contains("uniform sampler2D lfxSurf_FlowTex;"));

        URL patcherResource = getClass().getClassLoader().getResource(PATCHER_RESOURCE);
        if (patcherResource == null) {
            return;
        }
        try (URLClassLoader loader = createIrisPatcherClassLoader(patcherResource, tempDir)) {
            Class<?> patcherClass = Class.forName(PATCHER_CLASS, true, loader);
            @SuppressWarnings("unchecked")
            Class<? extends Enum> stageEnum = (Class<? extends Enum>) Class.forName(
                    "net.irisshaders.iris.pipeline.transform.PatchShaderType", true, loader);
            @SuppressWarnings({"unchecked", "rawtypes"})
            Map<Object, String> stageSources = new EnumMap(stageEnum);
            stageSources.put(Enum.valueOf(stageEnum, "VERTEX"), patched.vertex());
            stageSources.put(Enum.valueOf(stageEnum, "FRAGMENT"), patched.fragment());

            Method discover = patcherClass.getMethod("discover", Map.class);
            Object discovered = discover.invoke(null, stageSources);
            Object layout = discovered.getClass().getMethod("layout").invoke(discovered);
            List<?> descriptors = (List<?>) layout.getClass().getMethod("descriptors").invoke(layout);

            Set<String> uboNames = new HashSet<>();
            Set<String> samplerNames = new HashSet<>();
            for (Object desc : descriptors) {
                String kind = desc.getClass().getMethod("kind").invoke(desc).toString();
                String name = desc.getClass().getMethod("name").invoke(desc).toString();
                if ("UNIFORM_BUFFER".equals(kind)) {
                    uboNames.add(name);
                } else if ("SAMPLER".equals(kind)) {
                    samplerNames.add(name);
                }
            }
            assertTrue(uboNames.contains(EntitySurfaceShaderSource.UBO_BLOCK_NAME)
                    || uboNames.contains("iris_" + EntitySurfaceShaderSource.UBO_BLOCK_NAME),
                    "Expected VulkanShaderPatcher to discover UBO block, got: " + uboNames);
            assertTrue(samplerNames.contains("lfxSurf_ZonesTex"), "Missing lfxSurf_ZonesTex in " + samplerNames);
            assertTrue(samplerNames.contains("lfxSurf_SpecTex"), "Missing lfxSurf_SpecTex in " + samplerNames);
            assertTrue(samplerNames.contains("lfxSurf_NormalTex"), "Missing lfxSurf_NormalTex in " + samplerNames);
            assertTrue(samplerNames.contains("lfxSurf_FlowTex"), "Missing lfxSurf_FlowTex in " + samplerNames);

            Map<?, ?> uniforms = (Map<?, ?>) layout.getClass().getMethod("uniforms").invoke(layout);
            for (Object key : uniforms.keySet()) {
                String uName = key.toString();
                assertFalse(uName.startsWith("lfxSurf_"),
                        "Entity surface uniform leaked out of UBO into push/loose uniforms: " + uName);
            }
        }
    }

    private static URLClassLoader createIrisPatcherClassLoader(URL patcherResource, Path tempDir) throws Exception {
        String spec = patcherResource.toString();
        int bang = spec.indexOf("!/");
        URL irisJarUrl = URI.create(spec.substring("jar:".length(), bang)).toURL();
        Path irisJarPath = Path.of(irisJarUrl.toURI());
        List<URL> urls = new ArrayList<>();
        urls.add(irisJarUrl);
        try (JarFile jar = new JarFile(irisJarPath.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!entry.isDirectory() && name.endsWith(".jar")
                        && (name.startsWith("META-INF/jarjar/") || name.startsWith("META-INF/jars/"))) {
                    Path extracted = tempDir.resolve(Path.of(name).getFileName().toString());
                    try (InputStream in = jar.getInputStream(entry)) {
                        Files.copy(in, extracted);
                    }
                    urls.add(extracted.toUri().toURL());
                }
            }
        }
        return new ChildFirstUrlClassLoader(urls.toArray(URL[]::new), EntitySurfaceUboShaderTest.class.getClassLoader());
    }

    private static final class ChildFirstUrlClassLoader extends URLClassLoader {
        ChildFirstUrlClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("net.irisshaders.iris.") || name.startsWith("io.github.douira.")
                    || name.startsWith("org.antlr.") || name.startsWith("org.anarres.")) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        try {
                            loaded = findClass(name);
                        } catch (ClassNotFoundException ignored) {
                            return super.loadClass(name, resolve);
                        }
                    }
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }
    }
}
