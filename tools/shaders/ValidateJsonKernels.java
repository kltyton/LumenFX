package com.kltyton.lumenfx.client.render.gpu.json;

import com.google.gson.GsonBuilder;
import com.kltyton.lumenfx.client.render.gpu.skinning.SkinProbePrograms;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.geometry.capture.ModelPartCapture;
import com.kltyton.lumenfx.api.client.physics.GpuPhysicsBudget;
import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import com.kltyton.lumenfx.api.client.physics.SweptMesh;
import com.kltyton.lumenfx.api.client.physics.GpuPhysicsTrace;
import com.kltyton.lumenfx.api.client.sync.VisualReceiver;
import com.kltyton.lumenfx.api.client.timeline.EffectLinks;
import com.kltyton.lumenfx.api.client.timeline.EffectTimeline;
import com.kltyton.lumenfx.api.client.timeline.PoseHistory;
import com.kltyton.lumenfx.api.sync.VisualSync;
import com.kltyton.lumenfx.api.sync.VisualTracker;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.gpu.skinning.GltfMorphAsset;
import com.kltyton.lumenfx.client.render.gpu.skinning.GltfSkinAsset;
import com.kltyton.lumenfx.client.render.gpu.skinning.GpuSkinning;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.GpuPhysics;
import com.kltyton.lumenfx.effect.GpuDynamics;
import com.kltyton.lumenfx.api.client.physics.GpuMemoryTimeline;
import com.kltyton.lumenfx.api.client.physics.GpuParticleEvents;
import com.kltyton.lumenfx.api.client.physics.ParticleEventPorts;
import com.kltyton.lumenfx.api.client.fragment.TriangleContacts;
import com.kltyton.lumenfx.api.client.fragment.TriangleShell;
import com.kltyton.lumenfx.api.client.fragment.ClosedSolid;
import com.kltyton.lumenfx.api.client.fragment.SolidFracture;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.stream.Stream;

/** On Shaderc targets, dump the exact runtime binaries for offline spirv-val. */
public final class ValidateJsonKernels {
    private ValidateJsonKernels() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Pass an output directory");
        Path out = Files.createDirectories(Path.of(args[0]));
        var bundle = JsonGpuShaders.compileAll();
        var programs = new ArrayList<>(List.of(bundle.simStep(), bundle.emitSprites(), bundle.emitRibbons(),
                JsonPhysicsShader.compile(), JsonEventShader.compile(), JsonSignalReadback.compile(), JsonMediumShader.compile(), JsonMediumShader.compile(true)));
        programs.addAll(SkinProbePrograms.get());
        for (var program : programs) {
            dump(out.resolve(program.name() + ".vk.spv"), program.vulkanSpirv());
            dump(out.resolve(program.name() + ".gl.spv"), program.openglSpirv());
        }
        exportCatalog(out, programs);
    }

    /** Only public members of the selected authoring types. Never instantiate a game client. */
    private static List<String> api(Class<?> type) {
        var methods = Arrays.stream(type.getDeclaredMethods())
                .filter(m -> !m.isSynthetic() && !m.isBridge() && Modifier.isPublic(m.getModifiers()))
                .map(m -> m.toGenericString());
        var constructors = Arrays.stream(type.getConstructors()).map(c -> c.toGenericString());
        return Stream.concat(methods, constructors).sorted().toList();
    }

    private static void exportCatalog(Path out, List<ShaderProgram> programs) throws IOException {
        var catalog = new LinkedHashMap<String, Object>();
        catalog.put("format", 1);
        var solvers = new LinkedHashMap<String, Integer>();
        for (var s : GpuPhysics.Solver.values()) solvers.put(s.name().toLowerCase(Locale.ROOT), s.code);
        catalog.put("solvers", solvers);
        catalog.put("triggers", GpuPhysics.Trigger.values());
        catalog.put("fields", ParticleFields.Kind.values());
        catalog.put("volumes", ParticleFields.Shape.values());
        catalog.put("motion", ParticleSurface.Motion.values());
        catalog.put("sampling", ParticleSurface.Sampling.values());
        catalog.put("policies", EmitterDefinition.SimulationPolicy.values());
        var parameters = new LinkedHashMap<String, Object>();
        for (var type : EffectHandle.ParameterType.values()) {
            parameters.put(type.name(), List.of(type.components(), type.storage()));
        }
        catalog.put("parameter_components_storage", parameters);
        catalog.put("array_parameters", EffectHandle.ArrayType.values());
        var presets = new LinkedHashMap<String, List<Integer>>();
        for (var b : List.of(GpuPhysicsBudget.OFF, GpuPhysicsBudget.LOW, GpuPhysicsBudget.MEDIUM,
                GpuPhysicsBudget.HIGH, GpuPhysicsBudget.ULTRA)) {
            presets.put(b.quality().name(), List.of(b.slots(), b.windows(), b.routes()));
        }
        catalog.put("slots_windows_routes", presets);
        catalog.put("scratch_bytes", JsonPhysicsShader.NODE_BYTES);
        var doc = new StringBuilder("# Native JSON compute and public authoring types\n\n")
                .append("Generated from the selected client classpath. Internal binding numbers can change between builds.\n");
        var kernels = new LinkedHashMap<String, Object>();
        for (var program : programs) {
            var params = new LinkedHashMap<String, Object>();
            var workgroup = List.of(program.workgroupX(), program.workgroupY(), program.workgroupZ());
            params.put("workgroup", workgroup);
            var bindings = new ArrayList<Object>();
            doc.append("\n## ").append(program.name()).append("\n\nWorkgroup `").append(workgroup)
                    .append("`\n\n|Buffer|Access|Set|VK|GL|\n|---|---|---:|---:|---:|\n");
            for (var b : program.bindings()) {
                var row = new LinkedHashMap<String, Object>();
                String access = switch (b) {
                    case ShaderBinding.UniformBuffer u -> "UNIFORM";
                    case ShaderBinding.StorageBuffer s -> s.access().name();
                    default -> throw new IllegalArgumentException("Unsupported binding " + b);
                };
                row.put("name", b.name());
                row.put("access", access);
                row.put("set", b.descriptorSet());
                row.put("vk", b.descriptorBinding());
                row.put("gl", b.glBinding());
                bindings.add(row);
                doc.append("|`").append(b.name()).append("`|").append(access).append('|')
                        .append(b.descriptorSet()).append('|').append(b.descriptorBinding()).append('|')
                        .append(b.glBinding()).append("|\n");
            }
            params.put("bindings", bindings);
            kernels.put(program.name(), params);
        }
        catalog.put("programs", kernels);
        var signatures = new TreeMap<String, List<String>>();
        for (var type : List.of(EffectHandle.class, ParticleSurface.class, ParticleSurface.Binding.class,
                ParticleEventPorts.class, ParticleEventPorts.Port.class, TriangleContacts.class, TriangleShell.class,
                GpuDynamics.Vapor.class, GpuDynamics.Condensation.class, ParticleFields.class, ParticleFields.Field.class, SweptMesh.class, GpuPhysics.Medium.class,
                GpuPhysicsTrace.class, GpuPhysicsTrace.Capture.class, GpuPhysicsTrace.Sample.class, ModelPartCapture.class, GpuPhysicsBudget.class,
                GpuDynamics.class, GpuDynamics.Phase.class, GpuDynamics.Light.class,
                GpuMemoryTimeline.class, GpuMemoryTimeline.Sample.class, GpuParticleEvents.class, GpuParticleEvents.Event.class,
                ClosedSolid.class, SolidFracture.class,
                GpuPhysics.class, GpuPhysics.EventInput.class, GpuPhysics.Lattice.class, GpuProgramCompiler.class,
                GltfSkinAsset.class, GltfMorphAsset.class, GpuSkinning.class, GpuSkinning.Instance.class, EffectLinks.class,
                PoseHistory.class, EffectTimeline.class, VisualSync.class, VisualTracker.class, VisualReceiver.class)) {
            signatures.put(type.getName(), api(type));
        }
        catalog.put("api", signatures);
        signatures.forEach((type, methods) -> {
            doc.append("\n## `").append(type).append("`\n\n```java\n");
            methods.forEach(m -> doc.append(m).append('\n'));
            doc.append("```\n");
        });
        var gson = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
        Files.writeString(out.resolve("runtime-catalog.json"), gson.toJson(catalog) + "\n");
        Files.writeString(out.resolve("runtime-api.md"), doc);
    }

    private static void dump(Path file, ByteBuffer buffer) throws IOException {
        if (buffer == null || !buffer.hasRemaining()) throw new IOException("Missing binary for " + file);
        byte[] bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        Files.write(file, bytes);
    }
}
