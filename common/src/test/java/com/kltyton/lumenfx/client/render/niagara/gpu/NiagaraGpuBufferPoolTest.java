package com.kltyton.lumenfx.client.render.niagara.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.render.depth.HierarchicalSceneDepth;
import com.kltyton.lumenfx.client.render.niagara.visibility.NiagaraRenderVisibility;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class NiagaraGpuBufferPoolTest {
    private static final class FakeBuffer implements LumenGpuBuffer {
        final long bytes;
        final int usageFlags;
        final AtomicBoolean closed = new AtomicBoolean();

        FakeBuffer(long bytes, int usageFlags) {
            this.bytes = bytes;
            this.usageFlags = usageFlags;
        }

        @Override public long size() { return bytes; }
        @Override public int usage() { return usageFlags; }
        @Override public boolean isClosed() { return closed.get(); }
        @Override public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
        @Override public void close() { closed.set(true); }
    }

    private static final class TestGpuHarness implements AutoCloseable {
        final ArrayDeque<Runnable> fencedTasks = new ArrayDeque<>();
        final List<FakeBuffer> created = new ArrayList<>();
        final List<LumenRenderPipeline> precompiledPipelines = new ArrayList<>();
        final AtomicInteger textureCreateCount = new AtomicInteger();
        final AtomicInteger textureCloseCount = new AtomicInteger();
        final AtomicInteger createCount = new AtomicInteger();
        Object deviceHandle = new Object();
        final LumenGpuDevice device;
        final LumenGpu.Backend backend;
        private final Object previousBackend;

        TestGpuHarness() {
            this.previousBackend = readStaticBackend();
            this.device = (LumenGpuDevice) Proxy.newProxyInstance(
                    LumenGpuDevice.class.getClassLoader(),
                    new Class<?>[] { LumenGpuDevice.class },
                    (proxy, method, args) -> switch (method.getName()) {
                        case "nativeHandle" -> deviceHandle;
                        case "createBuffer" -> {
                            int usage = (int) args[1];
                            long size = ((Number) args[2]).longValue();
                            var buf = new FakeBuffer(size, usage);
                            created.add(buf);
                            createCount.incrementAndGet();
                            yield buf;
                        }
                        case "precompilePipeline" -> {
                            precompiledPipelines.add((LumenRenderPipeline) args[0]);
                            yield null;
                        }
                        case "createTexture" -> {
                            textureCreateCount.incrementAndGet();
                            yield (LumenGpuTexture) Proxy.newProxyInstance(
                                    LumenGpuTexture.class.getClassLoader(),
                                    new Class<?>[] { LumenGpuTexture.class },
                                    (tp, tm, ta) -> switch (tm.getName()) {
                                        case "close" -> { textureCloseCount.incrementAndGet(); yield null; }
                                        case "isClosed" -> false;
                                        case "getWidth" -> args.length > 3 ? ((Number) args[3]).intValue() : 1;
                                        case "getHeight" -> args.length > 4 ? ((Number) args[4]).intValue() : 1;
                                        default -> throw new UnsupportedOperationException(tm.getName());
                                    });
                        }
                        case "createTextureView" -> (LumenGpuTextureView) Proxy.newProxyInstance(
                                LumenGpuTextureView.class.getClassLoader(),
                                new Class<?>[] { LumenGpuTextureView.class },
                                (vp, vm, va) -> switch (vm.getName()) {
                                    case "close" -> null;
                                    case "isClosed" -> false;
                                    case "texture" -> args[0];
                                    case "getWidth" -> ((LumenGpuTexture) args[0]).getWidth(0);
                                    case "getHeight" -> ((LumenGpuTexture) args[0]).getHeight(0);
                                    default -> throw new UnsupportedOperationException(vm.getName());
                                });
                        case "isVulkan" -> true;
                        case "isOpenGl" -> false;
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            this.backend = (LumenGpu.Backend) Proxy.newProxyInstance(
                    LumenGpu.Backend.class.getClassLoader(),
                    new Class<?>[] { LumenGpu.Backend.class },
                    (proxy, method, args) -> switch (method.getName()) {
                        case "assertOnRenderThread" -> null;
                        case "isOnRenderThread" -> true;
                        case "getDevice", "tryGetDevice" -> device;
                        case "queueFencedTask" -> {
                            fencedTasks.addLast((Runnable) args[0]);
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        void drainFences() {
            while (!fencedTasks.isEmpty()) fencedTasks.pollFirst().run();
        }

        void install() {
            LumenGpu.install(backend);
        }

        @Override public void close() {
            writeStaticBackend(previousBackend);
        }

        private static Object readStaticBackend() {
            try {
                var field = LumenGpu.class.getDeclaredField("backend");
                field.setAccessible(true);
                return field.get(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private static void writeStaticBackend(Object value) {
            try {
                var field = LumenGpu.class.getDeclaredField("backend");
                field.setAccessible(true);
                field.set(null, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    void readbackAndParticleDataPoolsReuseAfterFenceAndIsolateSimultaneousInstances() {
        try (var harness = new TestGpuHarness()) {
            harness.install();

            var attrs = List.of(
                    new NiagaraDefinition.Attribute("Position", 0, 0, 3, ""),
                    new NiagaraDefinition.Attribute("UniqueID", 1, 0, 1, ""));
            long[] initial = NiagaraGpuDataBuffer.initialBufferSizes(attrs);
            assertEquals(64L * 3 * 4, initial[0]);
            assertEquals(64L * 4, initial[1]);
            assertEquals(0L, initial[2]);

            try (var pool = new NiagaraGpuBufferPool(8, 16, 1024 * 1024)) {
                pool.prewarmReadbacks(3);
                pool.prewarmParticleData(initial[0], 1);
                pool.prewarmParticleData(initial[1], 1);
                int afterPrewarm = harness.createCount.get();
                assertEquals(5, afterPrewarm);

                // First instance reuses prewarmed readback + data buffers with zero new device allocations.
                var rb1 = new NiagaraGpuCountReadback("NE_Smoke", pool);
                var db1 = new NiagaraGpuDataBuffer("NE_Smoke.0", 0, attrs, pool);
                assertEquals(afterPrewarm, harness.createCount.get());
                LumenGpuBuffer db1Float = db1.floats();
                LumenGpuBuffer db1Int = db1.integers();

                // Simultaneous second instance allocates distinct buffers (no aliasing).
                var db2 = new NiagaraGpuDataBuffer("NE_Smoke_2.0", 0, attrs, pool);
                assertNotSame(db1Float, db2.floats());
                assertNotSame(db1Int, db2.integers());
                assertEquals(afterPrewarm + 2, harness.createCount.get());

                // Closing db1 queues fenced release; until fence completes, a 3rd instance cannot alias db1.
                db1.close();
                assertEquals(2, harness.fencedTasks.size());
                var db3 = new NiagaraGpuDataBuffer("NE_Smoke_3.0", 0, attrs, pool);
                assertNotSame(db1Float, db3.floats());

                // Once fence completes, db1 buffers return to pool and are reused by db4.
                harness.drainFences();
                var db4 = new NiagaraGpuDataBuffer("NE_Smoke_4.0", 0, attrs, pool);
                assertSame(db1Float, db4.floats());
                assertSame(db1Int, db4.integers());

                // Closing readback without in-flight work returns slots immediately for reuse.
                rb1.close();
                assertEquals(3, pool.pooledReadbackCount());
                int beforeRb2 = harness.createCount.get();
                var rb2 = new NiagaraGpuCountReadback("NE_Smoke_2", pool);
                assertEquals(beforeRb2, harness.createCount.get());

                rb2.close();
                db2.close();
                db3.close();
                db4.close();
            }
            // After pool.close() (resource reload / teardown), draining late fenced tasks closes every buffer.
            harness.drainFences();
            for (var buf : harness.created) {
                assertTrue(buf.isClosed(), "Every pooled and late-fenced buffer must close on pool teardown");
            }
        }
    }

    @Test
    void deviceSwitchInvalidatesPooledBuffersInsteadOfReusingAcrossDevices() {
        try (var harness = new TestGpuHarness()) {
            harness.install();

            try (var pool = new NiagaraGpuBufferPool(4, 4, 65536)) {
                pool.prewarmReadbacks(1);
                var fromOldDevice = pool.acquireReadback("rb", "E");
                pool.releaseReadback(fromOldDevice, false);
                assertEquals(1, pool.pooledReadbackCount());

                // Simulate graphics device recreation (new nativeHandle).
                harness.deviceHandle = new Object();
                var fromNewDevice = pool.acquireReadback("rb2", "E");
                assertNotSame(fromOldDevice, fromNewDevice);
                assertFalse(fromNewDevice.isClosed());

                // Releasing a buffer after device switch closes it immediately rather than pooling it.
                pool.releaseReadback(fromNewDevice, false);
                assertTrue(fromNewDevice.isClosed());
            }
        }
    }

    @Test
    void gpuInterfacesDemandDrivenInstantiationSkipsUnusedBindingClasses() throws Exception {
        var program = new com.google.gson.JsonObject();
        var interfaces = new com.google.gson.JsonArray();
        var curve = new com.google.gson.JsonObject();
        curve.addProperty("class", "NiagaraDataInterfaceCurve");
        interfaces.add(curve);
        var collision = new com.google.gson.JsonObject();
        collision.addProperty("class", "NiagaraDataInterfaceCollisionQuery");
        collision.addProperty("shader_symbol", "CollisionQuery_0");
        interfaces.add(collision);
        program.add("interfaces", interfaces);

        var gpuIfaces = new NiagaraGpuInterfaces(
                net.minecraft.resources.Identifier.fromNamespaceAndPath("test", "ne_smoke"),
                null, null, program, null, null, "NE_Smoke",
                null, name -> null, name -> null, null,
                new com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraPlatformSetProxies(
                        com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms.publication()),
                null, null, null);
        // None of the 41 optional binding fields should have been allocated for Curve + CollisionQuery.
        int nonNullOptionalBindings = 0;
        for (var field : NiagaraGpuInterfaces.class.getDeclaredFields()) {
            if (field.getType().getSimpleName().endsWith("Bindings")
                    || field.getType().getSimpleName().endsWith("Interfaces")
                    || field.getType().getSimpleName().endsWith("Readers")
                    || field.getType().getSimpleName().endsWith("Writers")
                    || field.getType().getSimpleName().endsWith("Targets")) {
                field.setAccessible(true);
                if (field.get(gpuIfaces) != null) nonNullOptionalBindings++;
            }
        }
        assertEquals(0, nonNullOptionalBindings, "Unused optional GPU interface bindings must stay null");
        var collisionField = NiagaraGpuInterfaces.class.getDeclaredField("hasCollisionInterface");
        collisionField.setAccessible(true);
        assertTrue(collisionField.getBoolean(gpuIfaces));
        gpuIfaces.releaseTickSnapshots();
        gpuIfaces.close();

        // When an optional interface IS declared (e.g. NiagaraDataInterfaceIntRenderTarget2D), only that binding is created.
        var rtProgram = new com.google.gson.JsonObject();
        var rtIfaces = new com.google.gson.JsonArray();
        var intRt = new com.google.gson.JsonObject();
        intRt.addProperty("class", "NiagaraDataInterfaceIntRenderTarget2D");
        intRt.addProperty("interface_id", "int_rt_1");
        intRt.addProperty("shader_symbol", "IntRT_0");
        intRt.addProperty("parameter_name", "IntRT");
        intRt.addProperty("compile_name", "IntRT");
        var intRtDesc = new com.google.gson.JsonObject();
        intRtDesc.addProperty("size_x", 4);
        intRtDesc.addProperty("size_y", 4);
        intRt.add("int_render_target_2d", intRtDesc);
        rtIfaces.add(intRt);
        rtProgram.add("interfaces", rtIfaces);

        var gpuWithIntRt = new NiagaraGpuInterfaces(
                net.minecraft.resources.Identifier.fromNamespaceAndPath("test", "int_rt"),
                null, null, rtProgram, null, null, "IntRtEmitter",
                null, name -> null, name -> null, null,
                new com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraPlatformSetProxies(
                        com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms.publication()),
                null, null, null);
        var intRtField = NiagaraGpuInterfaces.class.getDeclaredField("intRenderTargets");
        intRtField.setAccessible(true);
        assertTrue(intRtField.get(gpuWithIntRt) != null, "Declared int_render_target_2d binding must be instantiated");
        gpuWithIntRt.releaseTickSnapshots();
        gpuWithIntRt.close();
    }

    @Test
    void visibilityAndTranslucencyVolumePrewarmCompilePipelinesAndReleaseTargets() {
        try (var harness = new TestGpuHarness()) {
            harness.install();
            try (var visibility = new NiagaraRenderVisibility();
                 var tlv = new TranslucencyLightingVolume();
                 var fullHzb = HierarchicalSceneDepth.fullPrecision()) {
                int visCount = visibility.prewarm(854, 480);
                int tlvCount = tlv.prewarm(true, true, true);
                int fullHzbCount = fullHzb.prewarm(0, 0);

                assertEquals(2, visCount);
                assertEquals(5, tlvCount);
                assertEquals(1, fullHzbCount);
                assertEquals(8, harness.precompiledPipelines.size());
                assertEquals(2, harness.textureCreateCount.get(),
                        "Visibility prewarm should pre-allocate HZB mip chain + 128x1 visibility target");
            }
            assertEquals(harness.textureCreateCount.get(), harness.textureCloseCount.get(),
                    "Prewarmed HZB and visibility textures must close cleanly");
        }
    }

    @Test
    void hostWorldFallbackLightsProvideDirectionalContrastAndScaleWithSkyBrightness() {
        var noon = TranslucencyLightingVolume.buildHostWorldFallbackLights(true, 0, 0f, 0f);
        var night = TranslucencyLightingVolume.buildHostWorldFallbackLights(true, 11, 0f, 0f);
        var rainy = TranslucencyLightingVolume.buildHostWorldFallbackLights(true, 0, 1.0f, 0f);
        assertEquals(2, noon.lights().size());
        var sun = noon.lights().get(0);
        var bounce = noon.lights().get(1);
        assertTrue(sun.affectsTranslucency() && bounce.affectsTranslucency());
        assertTrue(sun.direction().z > 0.8, "Fallback sun direction should point upward in UE Z-up space");
        assertTrue(sun.color().x > bounce.color().x * 2.0, "Sun hemisphere must dominate bounce hemisphere for directional SH contrast");
        assertTrue(noon.lights().get(0).color().x > rainy.lights().get(0).color().x);
        assertTrue(rainy.lights().get(0).color().x > night.lights().get(0).color().x);
        assertTrue(night.lights().get(0).color().x > 0.0, "Nighttime fallback lighting must stay strictly positive");
        assertTrue(TranslucencyLightingVolume.hostWorldFallbackLights(null).lights().isEmpty());
    }

    @Test
    void indirectDrawBuffersReuseAfterFenceAndCloseOnPoolTeardown() {
        try (var harness = new TestGpuHarness()) {
            harness.install();
            try (var pool = new NiagaraGpuBufferPool(4, 8, 1024 * 1024)) {
                pool.prewarmIndirectDraws(2);
                int afterPrewarm = harness.createCount.get();
                assertEquals(4, afterPrewarm);
                assertEquals(2, pool.pooledIndirectTaskCount());
                assertEquals(2, pool.pooledIndirectCommandCount());

                LumenGpuBuffer task1 = pool.acquireIndirectTask("t1");
                LumenGpuBuffer cmd1 = pool.acquireIndirectCommand("c1");
                assertEquals(afterPrewarm, harness.createCount.get(), "Prewarmed indirect buffers should be reused");

                pool.releaseIndirectTask(task1);
                pool.releaseIndirectCommand(cmd1);
                assertEquals(1, pool.pooledIndirectTaskCount(), "In-flight buffers wait for GPU fence before reuse");

                harness.drainFences();
                assertEquals(2, pool.pooledIndirectTaskCount());
                assertEquals(2, pool.pooledIndirectCommandCount());

                LumenGpuBuffer task2 = pool.acquireIndirectTask("t2");
                LumenGpuBuffer cmd2 = pool.acquireIndirectCommand("c2");
                assertEquals(afterPrewarm, harness.createCount.get());
                pool.releaseIndirectTask(task2);
                pool.releaseIndirectCommand(cmd2);
            }
            harness.drainFences();
            assertEquals(harness.createCount.get(),
                    harness.created.stream().filter(FakeBuffer::isClosed).count(),
                    "All pooled and late-fenced indirect buffers must close on pool teardown");
        }
    }

    @Test
    void transientMemoryDefaultsPassNonZeroMinSizeAndUnitGranularity() {
        long[] captured = new long[2];
        var memory = new com.kltyton.lumenfx.gpu.LumenTransientMemory() {
            @Override public java.nio.ByteBuffer allocateCpu(long size, long alignment, long minSize, long granularity) {
                captured[0] = minSize; captured[1] = granularity; return java.nio.ByteBuffer.allocate(0);
            }
            @Override public LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage, long minSize, long granularity) {
                captured[0] = minSize; captured[1] = granularity; return null;
            }
            @Override public LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage, long minSize, long granularity) {
                captured[0] = minSize; captured[1] = granularity; return null;
            }
            @Override public LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage, long minSize, long granularity) {
                captured[0] = minSize; captured[1] = granularity; return null;
            }
            @Override public LumenGpuBufferSlice uploadStaging(List<java.nio.ByteBuffer> buffers, long alignment, int usage, long minSize, long granularity) {
                captured[0] = minSize; captured[1] = granularity; return null;
            }
            @Override public LumenGpuBufferSlice uploadGpu(List<java.nio.ByteBuffer> buffers, long alignment, int usage, long minSize, long granularity) {
                captured[0] = minSize; captured[1] = granularity; return null;
            }
            @Override public List<LumenGpuBufferSlice> multiUploadStaging(List<java.nio.ByteBuffer> buffers, long alignment, int usage) {
                return List.of();
            }
            @Override public List<LumenGpuBufferSlice> multiUploadGpu(List<java.nio.ByteBuffer> buffers, long alignment, int usage) {
                return List.of();
            }
        };
        memory.allocateGpuMapped(256L, 64L, LumenGpuBuffer.USAGE_UNIFORM);
        assertEquals(256L, captured[0]);
        assertEquals(1L, captured[1]);
        memory.allocateGpu(128L, 16L, LumenGpuBuffer.USAGE_STORAGE);
        assertEquals(128L, captured[0]);
        assertEquals(1L, captured[1]);
        memory.uploadGpu(List.of(java.nio.ByteBuffer.allocate(16), java.nio.ByteBuffer.allocate(24)), 16L, LumenGpuBuffer.USAGE_STORAGE);
        assertEquals(40L, captured[0]);
        assertEquals(1L, captured[1]);
    }
}
