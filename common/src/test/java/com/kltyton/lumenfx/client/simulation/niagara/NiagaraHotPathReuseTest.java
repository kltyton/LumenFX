package com.kltyton.lumenfx.client.simulation.niagara;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraDataSetStoreBinding;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraParameterStore;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.store.NiagaraRendererParameterStores;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition.Attribute;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition.GpuSimulation;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition.Renderer;
import com.kltyton.lumenfx.effect.niagara.VectorProgram;
import com.kltyton.lumenfx.effect.niagara.parameter.RendererParameterDefaults;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout.Key;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout.Storage;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout.Variable;
import com.kltyton.lumenfx.effect.niagara.water.WaterDefinition;
import com.kltyton.lumenfx.effect.render.ParticleMotionSettings;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

final class NiagaraHotPathReuseTest {
    @Test
    void gpuSimulationMetadataViewAvoidsDeepCopyWhileMetadataPreservesDefensiveCopy() {
        var meta = new JsonObject();
        meta.addProperty("shader_pipeline", "test_emitter");
        var ifaces = new JsonArray();
        var iface = new JsonObject();
        iface.addProperty("class", "NiagaraDataInterfaceCurve");
        ifaces.add(iface);
        meta.add("interfaces", ifaces);

        var gpu = new GpuSimulation(
                Identifier.fromNamespaceAndPath("test", "emitter.hlsl"),
                "test_emitter",
                meta,
                null,
                List.of());

        // Internal read-only view returns the exact same JsonObject instance (zero deepCopy).
        JsonObject view1 = gpu.metadataView();
        JsonObject view2 = gpu.metadataView();
        assertSame(view1, view2);
        assertEquals("test_emitter", view1.get("shader_pipeline").getAsString());

        // Public metadata() continues to return an independent defensive copy.
        JsonObject copy = gpu.metadata();
        assertNotSame(view1, copy);
        copy.addProperty("shader_pipeline", "mutated_by_caller");
        assertEquals("test_emitter", gpu.metadataView().get("shader_pipeline").getAsString());
        assertEquals("test_emitter", gpu.metadata().get("shader_pipeline").getAsString());
    }

    @Test
    void niagaraParticlesLayoutCacheReusesLayoutAndKeepsPerInstanceStateIsolated() {
        NiagaraParticles.clearLayoutCacheForTests();
        var attributes = List.of(
                new Attribute("Position", 0, 0, 3, ""),
                new Attribute("Color", 0, 3, 4, ""),
                new Attribute("SpriteSize", 0, 7, 2, ""),
                new Attribute("SpriteRotation", 0, 9, 1, ""));
        var renderer = new Renderer(
                "SpriteRenderer",
                SpriteCoverage.DISABLED,
                1f, 1f, false, "", false, 0f,
                "", false, "", false, 0,
                "", "", false,
                false, "", false, "Low",
                false, 0f, 0f,
                0, "", false, null, "Particles",
                Map.of(), "Unaligned", "FaceCamera",
                0.5f, 0.5f, 0f, 1f,
                ParticleMotionSettings.DEFAULT,
                null, null);
        var emitter = new NiagaraDefinition.Emitter(
                "NE_Energy_01", "NE_Energy_01", 0, true, null, attributes, List.of(),
                SpriteCoverage.DISABLED, 1f, 1f, false, "", false, 0f,
                List.of(renderer), false, 100);

        var p1 = new NiagaraParticles(emitter, renderer, false, false);
        var p2 = new NiagaraParticles(emitter, renderer, false, false);

        var data1 = new VectorDataSet(10, 0, 0);
        data1.count(1);
        data1.floating(0, 0, 100f); // Position.x = 100 cm -> 1.0 m
        data1.floating(1, 0, 200f);
        data1.floating(2, 0, 300f);
        data1.floating(3, 0, 1f);
        data1.floating(4, 0, 0.5f);
        data1.floating(5, 0, 0.25f);
        data1.floating(6, 0, 0.8f);
        data1.floating(7, 0, 10f);
        data1.floating(8, 0, 20f);

        var data2 = new VectorDataSet(10, 0, 0);
        data2.count(1);
        data2.floating(0, 0, 400f);
        data2.floating(1, 0, 500f);
        data2.floating(2, 0, 600f);
        data2.floating(3, 0, 0.2f);
        data2.floating(4, 0, 0.9f);
        data2.floating(5, 0, 0.7f);
        data2.floating(6, 0, 0.4f);
        data2.floating(7, 0, 30f);
        data2.floating(8, 0, 40f);

        var sys = new VectorDataSet(0, 0, 0);
        var handle = new com.kltyton.lumenfx.api.client.EffectHandle(net.minecraft.world.phys.Vec3.ZERO);
        p1.bind(data1, 0, 0, 0, sys, Map.of(), handle.input());
        p2.bind(data2, 0, 0, 0, sys, Map.of(), handle.input());

        // Each instance reads its own bound particle data independently despite sharing ResolvedLayout.
        assertEquals(1, p1.count());
        assertEquals(1, p2.count());
        assertEquals(1.0, p1.x(0), 1e-4);
        assertEquals(4.0, p2.x(0), 1e-4);
        assertEquals(0.8f, p1.color(0, 3), 1e-4f);
        assertEquals(0.4f, p2.color(0, 3), 1e-4f);
        assertEquals(0.10f, p1.width(0), 1e-4f);
        assertEquals(0.30f, p2.width(0), 1e-4f);
        assertFalse(p1.hasRibbonFacing());
        assertTrue(p1.height(0) > 0f);
    }

    @Test
    void sourceNamesLexicalComparePreservesUnrealFNameNumericSuffixOrdering() {
        assertEquals(0, SourceNames.lexicalCompare("User.Scale", "user.scale"));
        assertTrue(SourceNames.lexicalCompare("Param", "Param_0") < 0);
        assertTrue(SourceNames.lexicalCompare("Param_0", "Param_1") < 0);
        assertTrue(SourceNames.lexicalCompare("Param_2", "Param_10") < 0);
        assertTrue(SourceNames.lexicalCompare("Param_01", "Param_1") != 0);
        assertEquals(0, SourceNames.lexicalCompare("Param_01", "param_01"));
        assertTrue(SourceNames.lexicalCompare("Param_2147483646", "Param_2147483647") != 0);
    }

    @Test
    void parameterStoreReusesCompiledLayoutAndBindingPairsWithoutLeakingInstanceValues() {
        Key userScale = new Key("User.Scale", "/Script/Niagara.NiagaraFloat", 2, 0, Storage.NUMERIC);
        Key userSpeed = new Key("User.Speed", "/Script/Niagara.NiagaraFloat", 2, 0, Storage.NUMERIC);
        Key userDi = new Key("User.Curve", "/Script/Niagara.NiagaraDataInterfaceCurve", 1, 0, Storage.INTERFACE);
        var srcLayout = new NiagaraParameterLayout(List.of(
                new Variable(userScale, 4, false, 0),
                new Variable(userSpeed, 4, false, 4),
                new Variable(userDi, 0, false, -1, 0)), 8, 1, 0);
        var dstLayout = new NiagaraParameterLayout(List.of(
                new Variable(userScale, 4, false, 0),
                new Variable(userDi, 0, false, -1, 0)), 4, 1, 0);

        try (var srcA = new NiagaraParameterStore(srcLayout, true);
             var srcB = new NiagaraParameterStore(srcLayout, true);
             var dstA = new NiagaraParameterStore(dstLayout, false);
             var dstB = new NiagaraParameterStore(dstLayout, false)) {
            assertSame(srcA.layout(), srcB.layout());
            assertNotSame(srcLayout, srcA.layout());
            assertEquals(srcLayout, srcA.layout());

            // Redirected user alias lookup works identically for exact and ignore-type queries.
            Key shortScale = new Key("Scale", "/Script/Niagara.NiagaraFloat", 2, 0, Storage.NUMERIC);
            assertTrue(srcA.contains(shortScale));
            assertEquals(0, srcA.dataSetNumericOffset("Scale"));
            assertEquals(4, srcA.dataSetNumericOffset("Speed"));

            byte[] bufA = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(3.5f).array();
            byte[] bufB = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(9.25f).array();
            Object diA = new Object();
            Object diB = new Object();

            srcA.setNumeric(shortScale, bufA, 0, 4);
            srcA.setDataInterface(userDi, diA);
            srcB.setNumeric(shortScale, bufB, 0, 4);
            srcB.setDataInterface(userDi, diB);

            srcA.bindTo(dstA);
            srcB.bindTo(dstB);

            assertEquals(3.5f, Float.intBitsToFloat(dstA.numericWord(0)), 1e-6f);
            assertEquals(9.25f, Float.intBitsToFloat(dstB.numericWord(0)), 1e-6f);
            assertSame(diA, dstA.dataInterface(userDi));
            assertSame(diB, dstB.dataInterface(userDi));

            // Subsequent tick propagation stays strictly isolated per instance.
            byte[] bufA2 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(7.75f).array();
            srcA.setNumeric(userScale, bufA2, 0, 4);
            srcA.tick();
            assertEquals(7.75f, Float.intBitsToFloat(dstA.numericWord(0)), 1e-6f);
            assertEquals(9.25f, Float.intBitsToFloat(dstB.numericWord(0)), 1e-6f);
        }
    }

    @Test
    void niagaraInterfacesTracksWaterRegistrationForOnDemandWorldSnapshots() {
        var interfaces = new NiagaraInterfaces();
        assertFalse(interfaces.hasWaters());
        interfaces.registerWater("water_0", new WaterDefinition("world_water", true, true, false), null);
        assertTrue(interfaces.hasWaters());
    }

    @Test
    void vectorMachinePrewarmAndCachedPlanShareBytecodeWithoutCrossInstanceLeakage() {
        // Simple program: output0 = input0 + 1.5f
        byte[] constants = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1.5f).array();
        var program = new VectorProgram(
                0, 1, 1, 0, 0, 32, false, 0, List.of(),
                constants, new int[] { 0 },
                List.of(new VectorProgram.Input(0, 0, 0, false)),
                List.of(new VectorProgram.Output(0, 0, 0)),
                List.of(),
                List.of(new VectorProgram.Instruction(
                        VectorProgram.Opcode.ADD,
                        2, 0, 0,
                        // temp=0, const=1 -> reg0=const0(1.5f), inputBase=1 -> reg1=input0, outputBase=3 -> reg3=output0
                        new int[] { 1, 0, 3 })));

        assertTrue(VectorMachine.prewarm(program));
        assertFalse(VectorMachine.prewarm(program));

        var vmA = new VectorMachine(program);
        var vmB = new VectorMachine(program);

        var inA = new VectorDataSet(1, 0, 0);
        inA.count(2);
        inA.floating(0, 0, 10.0f);
        inA.floating(0, 1, 20.0f);
        var outA = new VectorDataSet(1, 0, 0);
        outA.count(2);

        var inB = new VectorDataSet(1, 0, 0);
        inB.count(2);
        inB.floating(0, 0, -4.0f);
        inB.floating(0, 1, 100.0f);
        var outB = new VectorDataSet(1, 0, 0);
        outB.count(2);

        vmA.execute(2, new VectorDataSet[] { inA }, new VectorDataSet[] { outA }, 0, constants);
        vmB.execute(2, new VectorDataSet[] { inB }, new VectorDataSet[] { outB }, 0, constants);

        assertEquals(11.5f, outA.floating(0, 0), 1e-5f);
        assertEquals(21.5f, outA.floating(0, 1), 1e-5f);
        assertEquals(-2.5f, outB.floating(0, 0), 1e-5f);
        assertEquals(101.5f, outB.floating(0, 1), 1e-5f);
    }

    @Test
    void identityWeakCachesKeyByReferenceAndPrewarmLayoutIdempotently() {
        Key scaleKey = new Key("User.IdentityCheck", "/Script/Niagara.NiagaraFloat", 2, 0, Storage.NUMERIC);
        var layoutGen1 = new NiagaraParameterLayout(List.of(new Variable(scaleKey, 4, false, 0)), 4, 0, 0);
        var layoutGen2 = new NiagaraParameterLayout(List.of(new Variable(scaleKey, 4, false, 0)), 4, 0, 0);
        assertEquals(layoutGen1, layoutGen2);
        assertNotSame(layoutGen1, layoutGen2);

        // Distinct equal record instances get independent identity entries (proving identity equivalence, not structural hashCode/equals).
        assertTrue(NiagaraParameterStore.prewarm(layoutGen1, false));
        assertFalse(NiagaraParameterStore.prewarm(layoutGen1, false));
        assertTrue(NiagaraParameterStore.prewarm(layoutGen2, false));
        assertFalse(NiagaraParameterStore.prewarm(layoutGen2, false));

        byte[] c1 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(2.0f).array();
        byte[] c2 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(2.0f).array();
        var prog1 = new VectorProgram(0, 1, 1, 0, 0, 32, false, 0, List.of(), c1, new int[] { 0 },
                List.of(new VectorProgram.Input(0, 0, 0, false)),
                List.of(new VectorProgram.Output(0, 0, 0)),
                List.of(),
                List.of(new VectorProgram.Instruction(VectorProgram.Opcode.ADD, 2, 0, 0, new int[] { 1, 0, 3 })));
        var prog2 = new VectorProgram(0, 1, 1, 0, 0, 32, false, 0, List.of(), c2, new int[] { 0 },
                List.of(new VectorProgram.Input(0, 0, 0, false)),
                List.of(new VectorProgram.Output(0, 0, 0)),
                List.of(),
                List.of(new VectorProgram.Instruction(VectorProgram.Opcode.ADD, 2, 0, 0, new int[] { 1, 0, 3 })));
        assertTrue(VectorMachine.prewarm(prog1));
        assertFalse(VectorMachine.prewarm(prog1));
        assertTrue(VectorMachine.prewarm(prog2));
        assertFalse(VectorMachine.prewarm(prog2));
    }

    private static final class BrokenRequiredClass {
        static {
            if (true) throw new IllegalStateException("simulated broken initializer");
        }
    }

    @Test
    void runtimePrewarmInitializesRequiredClassesOnceAndNeverSwallowsLinkageErrors() {
        var first = NiagaraRuntimePrewarm.prewarmRuntimeClassesOnce();
        var second = NiagaraRuntimePrewarm.prewarmRuntimeClassesOnce();
        assertTrue(NiagaraRuntimePrewarm.isRuntimeClassesPrewarmed());
        if (first.executed()) {
            assertTrue(first.initializedCount() >= NiagaraRuntimePrewarm.REQUIRED_RUNTIME_CLASSES.size());
        }
        assertFalse(second.executed());
        assertEquals(0, second.initializedCount());
        assertEquals(0L, second.elapsedNanos());

        // Broken required class initializers must propagate LinkageError instead of being silently ignored.
        assertThrows(ExceptionInInitializerError.class,
                () -> NiagaraRuntimePrewarm.initializeRequiredClasses(List.of(BrokenRequiredClass.class)));
    }

    @Test
    void dataSetBindingAndRendererDefaultsCachePlansAcrossInstances() {
        Key scaleKey = new Key("User.CachedScale", "/Script/Niagara.NiagaraFloat", 2, 0, Storage.NUMERIC);
        var srcLayout = new NiagaraParameterLayout(List.of(new Variable(scaleKey, 4, false, 0)), 4, 0, 0);
        var dstLayout = new NiagaraParameterLayout(List.of(new Variable(scaleKey, 4, false, 0)), 4, 0, 0);
        var dataSetVar = new NiagaraDefinition.Variable(
                "User.CachedScale", 0, 1, 0, 0, 0, 0,
                "/Script/Niagara.NiagaraFloat",
                new NiagaraDefinition.ComponentOffsets(List.of(0), List.of(), List.of()));
        var dataSetLayout = List.of(dataSetVar);

        assertTrue(NiagaraParameterStore.prewarmBinding(srcLayout, true, dstLayout, false));
        assertFalse(NiagaraParameterStore.prewarmBinding(srcLayout, true, dstLayout, false));

        assertTrue(NiagaraDataSetStoreBinding.prewarm(dstLayout, false, dataSetLayout));
        assertFalse(NiagaraDataSetStoreBinding.prewarm(dstLayout, false, dataSetLayout));

        try (var storeA = new NiagaraParameterStore(dstLayout, false);
             var storeB = new NiagaraParameterStore(dstLayout, false)) {
            var bindA = new NiagaraDataSetStoreBinding(storeA, dataSetLayout);
            var bindB = new NiagaraDataSetStoreBinding(storeB, dataSetLayout);
            var dsA = new VectorDataSet(1, 0, 0);
            dsA.count(1);
            dsA.floating(0, 0, 4.25f);
            var dsB = new VectorDataSet(1, 0, 0);
            dsB.count(1);
            dsB.floating(0, 0, -9.5f);
            bindA.toStore(dsA, 0);
            bindB.toStore(dsB, 0);
            assertEquals(4.25f, Float.intBitsToFloat(storeA.numericWord(0)), 1e-6f);
            assertEquals(-9.5f, Float.intBitsToFloat(storeB.numericWord(0)), 1e-6f);
        }

        byte[] raw = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(2.5f).array();
        var defaults = new RendererParameterDefaults(
                raw,
                List.of(new RendererParameterDefaults.Variable(
                        "User.CachedScale", "/Script/Niagara.NiagaraFloat", 0, 0, 2, 4, false)),
                null, null, List.of());
        var layout1 = NiagaraRendererParameterStores.resolvedCompiledLayout(defaults);
        var layout2 = NiagaraRendererParameterStores.resolvedCompiledLayout(defaults);
        assertSame(layout1, layout2);
    }

    @Test
    void vfxFrameExecutorCancelsUnscheduledWorkersWithoutDroppingOrDuplicatingWork() {
        var exec = com.kltyton.lumenfx.client.concurrent.VfxFrameExecutor.INSTANCE;
        exec.prewarm();
        int partitions = Math.min(exec.maximumWorkers(), 6);
        // 200 rapid small batches where the caller frequently completes all items before all OS workers wake.
        for (int round = 0; round < 200; round++) {
            int items = 12;
            var hits = new java.util.concurrent.atomic.AtomicIntegerArray(items);
            exec.executeIndexed(items, partitions, null, (part, idx) -> hits.incrementAndGet(idx));
            for (int i = 0; i < items; i++) {
                assertEquals(1, hits.get(i), "Item " + i + " count mismatch on round " + round);
            }
        }
        // Verify range execution still completes every element cleanly across all partitions.
        var rangeHits = new java.util.concurrent.atomic.AtomicIntegerArray(64);
        exec.executeRanges(0, 64, partitions, (part, from, to) -> {
            for (int i = from; i < to; i++) rangeHits.incrementAndGet(i);
        });
        for (int i = 0; i < 64; i++) {
            assertEquals(1, rangeHits.get(i));
        }
        // Verify worker exception propagation still surfaces cleanly.
        assertThrows(IllegalStateException.class, () -> exec.executeIndexed(8, partitions, null, (part, idx) -> {
            if (idx == 5) throw new IllegalArgumentException("boom");
        }));
    }

    @Test
    void gpuParameterValuesPrewarmCachesCompiledPlanAndPreservesDefaults() {
        var meta = new com.google.gson.JsonObject();
        meta.add("interfaces", new com.google.gson.JsonArray());
        var bindings = new com.google.gson.JsonArray();
        var param = new com.google.gson.JsonObject();
        param.addProperty("name", "User.TestScalar");
        param.addProperty("source_type", "/Script/Niagara.NiagaraFloat");
        param.addProperty("shader_symbol", "User_TestScalar");
        param.addProperty("underlying", 2);
        param.addProperty("type_flags", 0);
        byte[] raw = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(3.75f).array();
        param.addProperty("data", java.util.Base64.getEncoder().encodeToString(raw));
        bindings.add(param);
        meta.add("parameter_bindings", bindings);

        assertTrue(com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues.prewarm(meta, false));
        assertFalse(com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues.prewarm(meta, false));
        assertTrue(com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues.prewarm(meta, true));
        assertFalse(com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues.prewarm(meta, true));

        var valuesA = new com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues(meta);
        var valuesB = new com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuParameterValues(meta);
        var ds = new VectorDataSet(0, 0, 0);
        ds.count(1);
        var snapA = valuesA.snapshot(ds, Map.of(), Map.of());
        var snapB = valuesB.snapshot(ds, Map.of(), Map.of());
        byte[] valA = snapA.value("User_TestScalar");
        byte[] valB = snapB.value("User_TestScalar");
        org.junit.jupiter.api.Assertions.assertNotNull(valA);
        org.junit.jupiter.api.Assertions.assertNotNull(valB);
        assertEquals(3.75f, ByteBuffer.wrap(valA).order(ByteOrder.LITTLE_ENDIAN).getFloat(), 1e-6f);
        assertEquals(3.75f, ByteBuffer.wrap(valB).order(ByteOrder.LITTLE_ENDIAN).getFloat(), 1e-6f);
        // Mutating caller's returned array must not corrupt cached defaults.
        valA[0] ^= (byte) 0xFF;
        byte[] valA2 = snapA.value("User_TestScalar");
        assertEquals(3.75f, ByteBuffer.wrap(valA2).order(ByteOrder.LITTLE_ENDIAN).getFloat(), 1e-6f);
        valuesA.close();
        valuesB.close();
    }

    @Test
    void parameterStoreDataSetNumericOffsetCachesExactAndCaseFoldedLookupsAndRejectsNonNumeric() {
        var layout = new NiagaraParameterLayout(List.of(
                new Variable(
                        new Key("Emitter.SpawnRate", "/Script/Niagara.NiagaraFloat", 2, 0, Storage.NUMERIC),
                        4, false, 0, -1),
                new Variable(
                        new Key("User.MyCurve", "/Script/Niagara.NiagaraDataInterfaceCurve", 1, 0, Storage.INTERFACE),
                        0, false, -1, 0)),
                4, 1, 0);
        var store = new NiagaraParameterStore(layout);
        assertEquals(0, store.dataSetNumericOffset("Emitter.SpawnRate"));
        assertEquals(0, store.dataSetNumericOffset("Emitter.SpawnRate"));
        assertEquals(0, store.dataSetNumericOffset("emitter.spawnrate"));
        assertEquals(-1, store.dataSetNumericOffset("Emitter.MissingParam"));
        assertEquals(-1, store.dataSetNumericOffset("Emitter.MissingParam"));
        assertThrows(IllegalArgumentException.class,
                () -> store.dataSetNumericOffset("User.MyCurve"));
        store.close();
    }

    @Test
    void sourceNamesCanonicalCachesAsciiFoldingAndPreservesNonAsciiAndLongStrings() {
        String mixed = "Emitter.SpawnRate_Alpha01";
        String first = SourceNames.canonical(mixed);
        String second = SourceNames.canonical(mixed);
        assertEquals("emitter.spawnrate_alpha01", first);
        assertSame(first, second);
        String alreadyLower = "emitter.already_lower";
        assertSame(alreadyLower, SourceNames.canonical(alreadyLower));
        String nonAscii = "Emitter.Éclair_Ω";
        assertEquals("emitter.Éclair_Ω", SourceNames.canonical(nonAscii));
        String longMixed = "A".repeat(140) + "_End";
        assertEquals("a".repeat(140) + "_end", SourceNames.canonical(longMixed));
    }

    @Test
    void deterministicSeedingDerivesIdenticalSystemAndBatchRandomStreamsForMatchingSeeds() {
        int sysA = NiagaraSeed.fromSeed(0x123456789ABCDEF0L);
        int sysB = NiagaraSeed.fromSeed(0x123456789ABCDEF0L);
        int sysC = NiagaraSeed.fromSeed(0x123456789ABCDEF1L);
        assertEquals(sysA, sysB);
        assertTrue(sysA >= 0 && sysA <= 0x7fff);
        assertTrue(sysA != sysC);

        int em0A = NiagaraSeed.derive(sysA, 0);
        int em0B = NiagaraSeed.derive(sysB, 0);
        int em1A = NiagaraSeed.derive(sysA, 1);
        assertEquals(em0A, em0B);
        assertTrue(em0A != em1A);

        BatchRandom r1 = BatchRandom.fromSeed(0xDEADBEEFCAFEBABEL);
        BatchRandom r2 = BatchRandom.fromSeed(0xDEADBEEFCAFEBABEL);
        BatchRandom r3 = BatchRandom.fromSeed(0xDEADBEEFCAFEBABFL);
        float[] lane1 = new float[4];
        float[] lane2 = new float[4];
        float[] lane3 = new float[4];
        for (int step = 0; step < 8; step++) {
            r1.next(lane1);
            r2.next(lane2);
            r3.next(lane3);
            boolean anyDiff = false;
            for (int i = 0; i < 4; i++) {
                assertEquals(lane1[i], lane2[i], 0.0f);
                assertTrue(lane1[i] >= 0.0f && lane1[i] < 1.0f);
                if (lane1[i] != lane3[i]) anyDiff = true;
            }
            assertTrue(anyDiff);
        }
    }
}
