package com.kltyton.lumenfx.client.scene;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.api.client.parameter.NiagaraCollisionWorld;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField;
import com.kltyton.lumenfx.api.client.physics.PhysicsFieldGpuData;
import com.kltyton.lumenfx.api.client.water.NiagaraWaterBody;
import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackInteropCapabilities;
import com.kltyton.lumenfx.client.scene.physics.MinecraftChaosBridge;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterBody;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterRegionSnapshot;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.physics.NiagaraPhysicsFieldState;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.NiagaraCollisionState;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.terrain.MinecraftLandscape;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class MinecraftWorldBridgesTest {

    @Test
    void traceTimingPreservesSyncResultsAndNextStepDelivery() {
        var collision = new NiagaraCollisionState("trace_sample");
        var end = new Vec3(0, -2, 0);
        var hit = new NiagaraCollisionWorld.Hit(end, new Vec3(0, 1, 0), false, .25f, .8f, 17);
        var channels = new ArrayList<Integer>();
        NiagaraCollisionWorld world = (from, to, channel, complex) -> {
            channels.add(channel);
            return to.equals(end) ? hit : null;
        };
        collision.preTick(world, true, 0, 0, 0);
        assertSame(hit, collision.trace(Vec3.ZERO, end, 20, true));
        int query = collision.submit(Vec3.ZERO, end, 20, false);
        assertEquals(0, collision.submit(end, end, 20, false));
        assertNull(collision.result(query));
        assertEquals(List.of(20), channels);
        collision.postSimulate();
        assertEquals(List.of(20, 20), channels);
        assertNull(collision.result(query));
        collision.preTick(world, true, 0, 0, 0);
        assertSame(hit, collision.result(query));
        assertNull(collision.trace(end, Vec3.ZERO, 3, false));
        collision.postSimulate();
        assertEquals(List.of(20, 20, 3), channels);
    }

    @Test
    void waterRegionMapsHeightDepthFlowWavesAndExcludesDryCells() {
        int size = 5;
        boolean[] hasWater = new boolean[size * size];
        float[] surfaceY = new float[size * size];
        float[] depth = new float[size * size];
        float[] flowX = new float[size * size];
        float[] flowY = new float[size * size];
        float[] flowZ = new float[size * size];

        // Fill inner 3x3 with sloped water (row/col 1..3), leave border ring dry
        for (int z = 1; z <= 3; z++) {
            for (int x = 1; x <= 3; x++) {
                int idx = z * size + x;
                hasWater[idx] = true;
                surfaceY[idx] = 62.0f + (x - 1) * 0.25f;
                depth[idx] = 3.0f;
                flowX[idx] = 1.2f;
                flowY[idx] = -0.1f;
                flowZ[idx] = 0.5f;
            }
        }

        MinecraftWaterRegionSnapshot calm = new MinecraftWaterRegionSnapshot(
                10, 20, size, size, 1.25f, 0.0f, 0.0f, hasWater, surfaceY, depth, flowX, flowY, flowZ);
        MinecraftWaterRegionSnapshot storm = new MinecraftWaterRegionSnapshot(
                10, 20, size, size, 1.25f, 1.0f, 1.0f, hasWater, surfaceY, depth, flowX, flowY, flowZ);

        MinecraftWaterBody calmBody = new MinecraftWaterBody(0, calm);
        MinecraftWaterBody stormBody = new MinecraftWaterBody(0, storm);

        // Center cell (mcX=12.5, mcZ=22.5) -> UE (1250, 2250, 6225)
        Vec3 ueCenter = new Vec3(1250.0, 2250.0, 6225.0);
        NiagaraWaterBody.Flags allFlags = new NiagaraWaterBody.Flags(true, true, true, true, true, false);
        NiagaraWaterBody.Surface calmSurface = assertInstanceOf(NiagaraWaterBody.Surface.class, calmBody.query(ueCenter, allFlags));
        NiagaraWaterBody.Surface stormSurface = assertInstanceOf(NiagaraWaterBody.Surface.class, stormBody.query(ueCenter, allFlags));

        assertFalse(calmSurface.excluded());
        assertEquals(6225.0, calmSurface.planeLocation().z, 1.0);
        assertEquals(120.0, calmSurface.velocity().x, 1.0e-3);
        assertEquals(50.0, calmSurface.velocity().y, 1.0e-3);
        assertEquals(-10.0, calmSurface.velocity().z, 1.0e-3);
        assertTrue(calmSurface.planeNormal().x < 0.0, "Sloped water surface normal should tilt down-slope");
        assertTrue(Math.abs(stormSurface.waveHeight()) > Math.abs(calmSurface.waveHeight()),
                "Storm weather should amplify water surface waves");
        assertEquals(5925.0f, calmBody.height(ueCenter), 2.0f);

        // Dry border cell (mcX=10.5, mcZ=20.5) must be excluded
        NiagaraWaterBody.Surface drySurface = assertInstanceOf(NiagaraWaterBody.Surface.class,
                calmBody.query(new Vec3(1050.0, 2050.0, 6300.0), allFlags));
        assertTrue(drySurface.excluded());
        assertEquals(Vec3.ZERO, drySurface.velocity());
    }

    @Test
    void physicsFieldBridgeEvaluatesWindImpulseAndGpuGraph() {
        Vec3 calmWind = MinecraftPhysicsFieldBridge.computeWindVectorUe(10.0f, 0.0f, 0.0f);
        Vec3 stormWind = MinecraftPhysicsFieldBridge.computeWindVectorUe(10.0f, 1.0f, 1.0f);
        assertTrue(stormWind.length() > calmWind.length() * 2.5);

        var activeExplosion = new MinecraftPhysicsFieldBridge.TransientImpulse(
                new Vec3(10.0, 64.0, 20.0), 8.0f, 25.0f, 9.9f, 0.5f);
        var expiredExplosion = new MinecraftPhysicsFieldBridge.TransientImpulse(
                new Vec3(0.0, 64.0, 0.0), 8.0f, 25.0f, 8.0f, 0.5f);
        var wake = new PhysicsModInterop.ExternalForceSample(
                new Vec3(30.0, 64.0, 20.0), 5.0f, new Vec3(6.0, 0.0, 0.0), false);

        NiagaraPhysicsField field = MinecraftPhysicsFieldBridge.buildField(
                10.0f, new Vec3(10.0, 64.0, 20.0), 0.5f, 0.0f,
                List.of(activeExplosion, expiredExplosion), List.of(wake));

        assertNotNull(field.gpu());
        assertTrue(field.gpu().bytes(PhysicsFieldGpuData.Buffer.PARAMETERS) > 0);
        assertTrue(field.gpu().bytes(PhysicsFieldGpuData.Buffer.NODES) > 0);

        NiagaraPhysicsFieldState state = new NiagaraPhysicsFieldState();
        state.begin(field, 0.0, 0.0, 0.0);
        state.postSimulate(field);

        // Sample LINEAR_IMPULSE near explosion (+2m in MC X -> +200cm in UE X) vs far away
        float[] nearOut = sampleVectorTarget(state, NiagaraPhysicsField.VectorTarget.LINEAR_IMPULSE, 1200.0f, 2000.0f, 6400.0f);
        float[] farOut = sampleVectorTarget(state, NiagaraPhysicsField.VectorTarget.LINEAR_IMPULSE, 5000.0f, 2000.0f, 6400.0f);
        assertTrue(nearOut[0] > 500.0f, "Expected strong outward +X radial impulse near explosion");
        assertEquals(0.0f, farOut[0], 1.0e-3f);
    }

    @Test
    void chaosBridgeAndPhysicsModInteropRaycastWorkTogether() {
        var impact = new PhysicsModInterop.ImpactSample(
                new Vec3(5.0, 65.0, 10.0), new Vec3(100.0, 0.0, 0.0), new Vec3(1.0, 0.0, 0.0),
                new Vec3(12.0, 0.0, 0.0), Vec3.ZERO, 200.0f, 0.0f, "minecraft:stone");
        var brk = new PhysicsModInterop.BreakSample(
                new Vec3(6.0, 65.0, 10.0), new Vec3(0.0, 2.0, 0.0), Vec3.ZERO, 150.0f,
                new AABB(5.5, 64.5, 9.5, 6.5, 65.5, 10.5), "minecraft:stone");
        var rb = new PhysicsModInterop.RigidBodySample(
                "ship_1", new Vec3(10.0, 65.0, 10.0), new Vec3(4.0, 0.0, 0.0), Vec3.ZERO,
                1000.0f, new AABB(8.0, 64.0, 8.0, 12.0, 66.0, 12.0), true, "valkyrienskies:ship");
        var prop = new PhysicsModInterop.RigidBodySample(
                "crate_1", new Vec3(4.0, 65.0, 10.0), Vec3.ZERO, Vec3.ZERO,
                50.0f, new AABB(3.5, 64.5, 9.5, 4.5, 65.5, 10.5), false, "custom:crate");

        NiagaraChaosScene scene = MinecraftChaosBridge.buildScene(
                2.0f,
                List.of(MinecraftChaosBridge.toChaosCollision(impact)),
                List.of(MinecraftChaosBridge.toChaosBreaking(brk)),
                List.of(MinecraftChaosBridge.toChaosTrailing(rb)));

        assertNotNull(scene.worldSolver());
        assertEquals(1, scene.worldSolver().collisions().entries().size());
        assertEquals(500.0, scene.worldSolver().collisions().entries().get(0).location().x, 1.0e-3);
        assertEquals(6500.0, scene.worldSolver().collisions().entries().get(0).location().z, 1.0e-3);

        // Raycast across both bodies: all-bodies hits crate first, vehiclesOnly hits ship
        NiagaraCollisionWorld.Hit anyHit = PhysicsModInterop.raycastRigidBodies(
                List.of(rb, prop), new Vec3(0.0, 65.0, 10.0), new Vec3(20.0, 65.0, 10.0), false);
        assertNotNull(anyHit);
        assertEquals(3.5, anyHit.position().x, 1.0e-4);
        assertEquals(-1.0, anyHit.normal().x, 1.0e-4);

        NiagaraCollisionWorld.Hit vehicleHit = PhysicsModInterop.raycastRigidBodies(
                List.of(rb, prop), new Vec3(0.0, 65.0, 10.0), new Vec3(20.0, 65.0, 10.0), true);
        assertNotNull(vehicleHit);
        assertEquals(8.0, vehicleHit.position().x, 1.0e-4);
        assertEquals(-1.0, vehicleHit.normal().x, 1.0e-4);

        // Inside-box ray start returns inside=true
        NiagaraCollisionWorld.Hit insideHit = PhysicsModInterop.raycastRigidBodies(
                List.of(rb), new Vec3(10.0, 65.0, 10.0), new Vec3(20.0, 65.0, 10.0), true);
        assertNotNull(insideHit);
        assertTrue(insideHit.inside());
    }

    @Test
    void smoothHeightFieldBlendsSingleBlockStepsAndPreservesCliffs() {
        // 3x3 grid: left column at 6400cm, middle at 6500cm (+1 block step), right at 6900cm (+4 block cliff)
        float[] raw = {
                6400f, 6500f, 6900f,
                6400f, 6500f, 6900f,
                6400f, 6500f, 6900f
        };
        float[] smoothed = MinecraftLandscape.smoothHeightField(raw, 3, 3);
        // Middle cell blends with left 6400cm (100cm <= 105cm) and ignores cliff 6900cm (400cm > 105cm)
        assertTrue(smoothed[4] < 6500f && smoothed[4] > 6400f, "Single-block step should smooth into continuous ramp");
        // Cliff cell (6900cm) must remain untouched because all left neighbors are 400cm lower
        assertEquals(6900f, smoothed[5], 1.0e-3f);
    }

    @Test
    void shaderpackCapabilitiesDegradeSafelyWithoutIris() {
        ShaderpackInteropCapabilities caps = IrisBridge.capabilities();
        assertFalse(caps.shaderPackInUse());
        assertFalse(caps.renderingShadowPass());
    }

    private static float[] sampleVectorTarget(NiagaraPhysicsFieldState state,
                                              NiagaraPhysicsField.VectorTarget target,
                                              float x, float y, float z) {
        int[] out = new int[3];
        state.execute(NiagaraPhysicsFieldState.Operation.EvalPhysicsVectorField, 1,
                (reg, lane) -> switch (reg) {
                    case 0 -> Float.floatToRawIntBits(x);
                    case 1 -> Float.floatToRawIntBits(y);
                    case 2 -> Float.floatToRawIntBits(z);
                    case 3 -> target.ordinal();
                    default -> 0;
                },
                (reg, lane, val) -> out[reg] = val);
        return new float[]{
                Float.intBitsToFloat(out[0]),
                Float.intBitsToFloat(out[1]),
                Float.intBitsToFloat(out[2])
        };
    }
}
