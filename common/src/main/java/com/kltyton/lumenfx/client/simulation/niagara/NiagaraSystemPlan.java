package com.kltyton.lumenfx.client.simulation.niagara;

import com.google.common.collect.MapMaker;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.NiagaraCollisionState;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraCollectionSources;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.VectorProgram;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

/**
 * Immutable per-{@link EffectDefinition} static execution plan shared by all {@link NiagaraSystem}
 * instances of the same resource generation.
 *
 * <p>Precomputes topology, schedules, variable tables, material texture interfaces, platform-set
 * references, collision/camera flags, and GPU dispatch order once per definition so spawning a
 * Niagara system never re-scans immutable JSON metadata or emitter graphs.
 */
final class NiagaraSystemPlan {
    record PlatformEntry(String identity, JsonObject source) { }

    private static final ConcurrentMap<EffectDefinition, NiagaraSystemPlan> CACHE =
            new MapMaker().weakKeys().makeMap();

    final NiagaraDefinition definition;
    final boolean limitsVariableDelta;
    final boolean alwaysVelocity;
    final boolean needsStaticCamera;
    final boolean systemLegacyCameraRequiresCurrent;
    final boolean gpuEmitterPropertiesUsed;
    final NiagaraCollectionSources.Sources collectionSources;
    final Map<String, JsonObject> materialRenderTargets;
    final Map<String, JsonObject> materialDimensionalTargets;
    final Map<String, JsonObject> materialSceneCaptures;
    final NiagaraEmitterSchedule schedule;
    final Map<String, NiagaraDefinition.Variable> variables;
    final NiagaraDefinition.@Nullable Variable executionStateBinding;
    final List<VectorProgram> parameterSourcePrograms;
    final List<PlatformEntry> platformEntries;
    final List<List<EmitterDefinition>> emitterRenderers;
    final boolean[] emitterSynchronousCollision;
    final boolean[] emitterLegacyCameraRequiresCurrent;
    final int[] gpuOrder;

    private NiagaraSystemPlan(EffectDefinition effect) {
        this.definition = Objects.requireNonNull(effect.niagara());
        var emitters = definition.emitters();
        int emitterCount = emitters.size();

        boolean hasCpuOrGpu = false;
        boolean velocity = false;
        boolean staticCamera = cameraUsed(definition.systemSpawn()) || cameraUsed(definition.systemUpdate());
        boolean gpuProps = false;
        this.systemLegacyCameraRequiresCurrent = legacyCameraRequiresCurrent(definition.systemSpawn())
                || legacyCameraRequiresCurrent(definition.systemUpdate());

        List<VectorProgram> paramPrograms = new ArrayList<>(2 + emitterCount * 2);
        addIfHasInterfaceKey(definition.systemSpawn(), paramPrograms);
        addIfHasInterfaceKey(definition.systemUpdate(), paramPrograms);

        List<PlatformEntry> platforms = new ArrayList<>();
        collectPlatformEntries(definition.systemSpawn(), platforms);
        collectPlatformEntries(definition.systemUpdate(), platforms);

        List<List<EmitterDefinition>> resolvedRenderers = new ArrayList<>(emitterCount);
        boolean[] syncCollision = new boolean[emitterCount];
        boolean[] legacyCam = new boolean[emitterCount];

        for (int index = 0; index < emitterCount; index++) {
            var source = emitters.get(index);
            var sim = source.simulation();
            if (sim instanceof NiagaraDefinition.CpuSimulation || sim instanceof NiagaraDefinition.GpuSimulation) {
                hasCpuOrGpu = true;
            }
            var rendererBindings = source.renderers();
            List<EmitterDefinition> emitterRendererList = new ArrayList<>(rendererBindings.size());
            for (var binding : rendererBindings) {
                if (binding.motion().enabled()) velocity = true;
                emitterRendererList.add(effect.niagaraRenderer(binding.name()));
            }
            resolvedRenderers.add(List.copyOf(emitterRendererList));

            if (sim instanceof NiagaraDefinition.CpuSimulation cpu) {
                addIfHasInterfaceKey(cpu.spawn(), paramPrograms);
                addIfHasInterfaceKey(cpu.update(), paramPrograms);
                collectPlatformEntries(cpu.spawn(), platforms);
                collectPlatformEntries(cpu.update(), platforms);
                if (!staticCamera && (cameraUsed(cpu.spawn()) || cameraUsed(cpu.update()))) {
                    staticCamera = true;
                }
                boolean sync = usesSynchronousCollision(cpu.spawn()) || usesSynchronousCollision(cpu.update());
                boolean camCurrent = legacyCameraRequiresCurrent(cpu.spawn()) || legacyCameraRequiresCurrent(cpu.update());
                for (var handler : source.eventHandlers()) {
                    var prog = handler.program();
                    if (prog != null) {
                        if (!sync && usesSynchronousCollision(prog)) sync = true;
                        if (!camCurrent && legacyCameraRequiresCurrent(prog)) camCurrent = true;
                    }
                }
                syncCollision[index] = sync;
                legacyCam[index] = camCurrent;
            } else if (sim instanceof NiagaraDefinition.GpuSimulation gpu) {
                var metadata = gpu.metadataView();
                collectPlatformEntries(metadata, platforms);
                if (!staticCamera && cameraUsed(metadata)) staticCamera = true;
                if (!gpuProps) {
                    for (var item : metadata.getAsJsonArray("interfaces")) {
                        var obj = item.getAsJsonObject();
                        if (obj.get("class").getAsString().equals("NiagaraDataInterfaceEmitterProperties")
                                && obj.has("shader_symbol")) {
                            gpuProps = true;
                            break;
                        }
                    }
                }
            }
            for (var handler : source.eventHandlers()) {
                var prog = handler.program();
                if (prog != null) {
                    addIfHasInterfaceKey(prog, paramPrograms);
                    collectPlatformEntries(prog, platforms);
                    if (!staticCamera && cameraUsed(prog)) staticCamera = true;
                }
            }
        }

        this.limitsVariableDelta = !definition.timing().fixedTick()
                && Float.isFinite(definition.timing().maximumDelta())
                && hasCpuOrGpu;
        this.alwaysVelocity = velocity;
        this.needsStaticCamera = staticCamera;
        this.gpuEmitterPropertiesUsed = gpuProps;
        this.parameterSourcePrograms = List.copyOf(paramPrograms);
        this.platformEntries = List.copyOf(platforms);
        this.emitterRenderers = List.copyOf(resolvedRenderers);
        this.emitterSynchronousCollision = syncCollision;
        this.emitterLegacyCameraRequiresCurrent = legacyCam;

        this.collectionSources = NiagaraCollectionSources.collect(definition);

        Map<String, JsonObject> rt2d = new LinkedHashMap<>();
        Map<String, JsonObject> rtDim = new LinkedHashMap<>();
        Map<String, JsonObject> captures = new LinkedHashMap<>();
        for (var material : effect.materials().values()) {
            for (var texture : material.instanceParameters().textureLayout()) {
                String type = texture.dataInterface();
                if (type == null || texture.interfaceDefinition() == null) continue;
                Map<String, JsonObject> target;
                if (type.endsWith(".NiagaraDataInterfaceRenderTarget2D")) target = rt2d;
                else if (type.endsWith(".NiagaraDataInterfaceRenderTarget2DArray")
                        || type.endsWith(".NiagaraDataInterfaceRenderTargetCube")
                        || type.endsWith(".NiagaraDataInterfaceRenderTargetVolume")) target = rtDim;
                else if (type.endsWith(".NiagaraDataInterfaceSceneCapture2D")) target = captures;
                else continue;
                String id = Objects.requireNonNull(texture.interfaceId());
                var data = texture.interfaceDefinition();
                var previous = target.putIfAbsent(id, data);
                if (previous != null && !previous.equals(data)) {
                    throw new IllegalArgumentException("Conflicting material texture interface " + id);
                }
            }
        }
        this.materialRenderTargets = Collections.unmodifiableMap(rt2d);
        this.materialDimensionalTargets = Collections.unmodifiableMap(rtDim);
        this.materialSceneCaptures = Collections.unmodifiableMap(captures);

        this.schedule = new NiagaraEmitterSchedule(emitters);

        Map<String, NiagaraDefinition.Variable> vars = new LinkedHashMap<>(definition.systemLayout().size() * 2);
        for (var variable : definition.systemLayout()) {
            vars.put(variable.name(), variable);
        }
        this.variables = Collections.unmodifiableMap(vars);
        this.executionStateBinding = this.variables.get("System.ExecutionState");

        this.gpuOrder = IntStream.range(0, emitterCount)
                .filter(index -> {
                    var sim = emitters.get(index).simulation();
                    return sim instanceof NiagaraDefinition.GpuSimulation
                            || (sim instanceof NiagaraDefinition.StatelessSimulation stateless
                                && !stateless.target().equals("CPUSim"));
                })
                .boxed()
                .sorted(Comparator.comparingInt((Integer index) -> this.schedule.group(index))
                        .thenComparingInt(index -> index))
                .mapToInt(Integer::intValue)
                .toArray();
    }

    static NiagaraSystemPlan of(EffectDefinition effect) {
        Objects.requireNonNull(effect, "effect");
        NiagaraSystemPlan existing = CACHE.get(effect);
        if (existing != null) return existing;
        NiagaraSystemPlan created = new NiagaraSystemPlan(effect);
        NiagaraSystemPlan raced = CACHE.putIfAbsent(effect, created);
        return raced != null ? raced : created;
    }

    static boolean prewarm(EffectDefinition effect) {
        if (effect == null || effect.niagara() == null) return false;
        if (CACHE.containsKey(effect)) return false;
        NiagaraSystemPlan created = new NiagaraSystemPlan(effect);
        return CACHE.putIfAbsent(effect, created) == null;
    }

    private static void addIfHasInterfaceKey(VectorProgram program, List<VectorProgram> out) {
        for (var fn : program.external()) {
            if (fn.interfaceKey() != null) {
                out.add(program);
                return;
            }
        }
    }

    private static void collectPlatformEntries(VectorProgram program, List<PlatformEntry> out) {
        for (var fn : program.external()) {
            if (fn.interfaceType().equals("platform_set")) {
                out.add(new PlatformEntry(fn.interfaceId(), Objects.requireNonNull(fn.interfaceData())));
            }
        }
    }

    private static void collectPlatformEntries(JsonObject program, List<PlatformEntry> out) {
        for (var element : program.getAsJsonArray("interfaces")) {
            var binding = element.getAsJsonObject();
            if (binding.get("class").getAsString().equals("NiagaraDataInterfacePlatformSet")) {
                out.add(new PlatformEntry(binding.get("interface_id").getAsString(),
                        Objects.requireNonNull(binding.getAsJsonObject("platform_set"))));
            }
        }
    }

    private static boolean cameraUsed(VectorProgram program) {
        for (var value : program.external()) {
            if (value.interfaceType().equals("camera")) return true;
        }
        return false;
    }

    private static boolean cameraUsed(JsonObject program) {
        for (var item : program.getAsJsonArray("interfaces")) {
            if (item.getAsJsonObject().get("class").getAsString().equals("NiagaraDataInterfaceCamera")) return true;
        }
        return false;
    }

    private static boolean legacyCameraRequiresCurrent(VectorProgram program) {
        for (var value : program.external()) {
            if (value.interfaceKey() == null && value.interfaceType().equals("camera") && value.requireCurrent()) {
                return true;
            }
        }
        return false;
    }

    private static boolean usesSynchronousCollision(VectorProgram program) {
        for (var binding : program.external()) {
            if (binding.interfaceType().equals("collision_query") && binding.name().equals(NiagaraCollisionState.SYNC)) {
                return true;
            }
        }
        return false;
    }
}
