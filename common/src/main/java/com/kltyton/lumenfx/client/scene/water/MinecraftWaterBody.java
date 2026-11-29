package com.kltyton.lumenfx.client.scene.water;

import com.kltyton.lumenfx.api.client.water.NiagaraWaterBody;
import com.kltyton.lumenfx.api.client.water.NiagaraWaterBodySnapshot;
import com.kltyton.lumenfx.api.client.water.NiagaraWaterWaves;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * {@link NiagaraWaterBody} backed by an immutable {@link MinecraftWaterRegionSnapshot}.
 * Translates between UE world centimeters (Z-up: X=mcX*100, Y=mcZ*100, Z=mcY*100) and Minecraft meters (Y-up),
 * with smooth shoreline-preserving interpolation and weather-modulated Gerstner-compatible surface ripples.
 */
public final class MinecraftWaterBody implements NiagaraWaterBody, NiagaraWaterBodySnapshot.Terrain {
    private static final Vec3 UE_UP = new Vec3(0.0, 0.0, 1.0);
    private static final float BASE_RIPPLE_AMPLITUDE_CM = 2.5f;
    private static final float RAIN_RIPPLE_BOOST_CM = 4.5f;
    private static final float THUNDER_RIPPLE_BOOST_CM = 6.0f;
    private static final float WAVE_ATTENUATION_DEPTH_CM = 150.0f;

    private final int index;
    private final MinecraftWaterRegionSnapshot snapshot;
    private final @Nullable NiagaraWaterWaves customWaves;

    public MinecraftWaterBody(int index, MinecraftWaterRegionSnapshot snapshot) {
        this(index, snapshot, null);
    }

    public MinecraftWaterBody(int index, MinecraftWaterRegionSnapshot snapshot, @Nullable NiagaraWaterWaves customWaves) {
        this.index = index;
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.customWaves = customWaves;
    }

    @Override
    public int index() {
        return index;
    }

    public MinecraftWaterRegionSnapshot snapshot() {
        return snapshot;
    }

    @Override
    public QueryResult query(Vec3 ueWorldPosition, Flags flags) {
        double mcX = ueWorldPosition.x * 0.01;
        double mcZ = ueWorldPosition.y * 0.01;
        MinecraftWaterRegionSnapshot.Sample sample = snapshot.sampleMc(mcX, mcZ);
        if (!sample.valid()) {
            return new Surface(ueWorldPosition, UE_UP, ueWorldPosition, UE_UP, 0.0f, Vec3.ZERO, 0.0f, true);
        }

        double surfaceZCm = sample.surfaceY() * 100.0;
        Vec3 planeLocation = new Vec3(ueWorldPosition.x, ueWorldPosition.y, surfaceZCm);
        // Convert MC (X, Y-up, Z) normal to UE (X, Y=mcZ, Z=mcY)
        Vec3 planeNormal = flags.normal()
                ? normalizeOrUp(sample.normalX(), sample.normalZ(), sample.normalY())
                : UE_UP;
        float depthCm = flags.depth() || flags.waves() ? Math.max(0.0f, sample.depth() * 100.0f) : 0.0f;

        float waveHeightCm = 0.0f;
        Vec3 surfaceNormal = planeNormal;
        if (flags.waves() && depthCm > 1.0f) {
            float depthAtten = Math.min(1.0f, depthCm / WAVE_ATTENUATION_DEPTH_CM);
            if (customWaves != null) {
                float atten = customWaves.attenuation(planeLocation, depthCm, WAVE_ATTENUATION_DEPTH_CM);
                if (atten > 0.0f) {
                    var wSample = customWaves.sample(planeLocation, depthCm, snapshot.worldSeconds(), flags.simpleWaves());
                    waveHeightCm = wSample.height() * atten;
                    if (!flags.simpleWaves()) {
                        Vec3 blended = planeNormal.lerp(wSample.normal(), atten);
                        if (blended.lengthSqr() > 1.0e-8) {
                            surfaceNormal = blended.normalize();
                        }
                    }
                }
            } else {
                float amp = (BASE_RIPPLE_AMPLITUDE_CM
                        + snapshot.rainStrength() * RAIN_RIPPLE_BOOST_CM
                        + snapshot.thunderStrength() * THUNDER_RIPPLE_BOOST_CM) * depthAtten;
                float t = snapshot.worldSeconds();
                double phase1 = mcX * 1.15 + mcZ * 0.85 - t * 2.1;
                double phase2 = mcX * -0.70 + mcZ * 1.45 - t * 2.9;
                double s1 = Math.sin(phase1);
                double s2 = Math.sin(phase2);
                waveHeightCm = (float) (amp * (0.65 * s1 + 0.35 * s2));
                if (!flags.simpleWaves() && flags.normal()) {
                    // Analytical spatial derivatives in meters (amplitude converted to meters for slope)
                    double ampM = amp * 0.01;
                    double c1 = Math.cos(phase1);
                    double c2 = Math.cos(phase2);
                    double dhdx = ampM * (0.65 * 1.15 * c1 - 0.35 * 0.70 * c2);
                    double dhdy = ampM * (0.65 * 0.85 * c1 + 0.35 * 1.45 * c2);
                    surfaceNormal = normalizeOrUp(planeNormal.x - dhdx, planeNormal.y - dhdy, planeNormal.z);
                }
            }
        }

        Vec3 surfaceLocation = new Vec3(planeLocation.x, planeLocation.y, surfaceZCm + waveHeightCm);
        Vec3 velocityUe = flags.velocity()
                ? new Vec3(sample.flowX() * 100.0, sample.flowZ() * 100.0, sample.flowY() * 100.0)
                : Vec3.ZERO;

        return new Surface(
                planeLocation,
                planeNormal,
                surfaceLocation,
                surfaceNormal,
                Math.max(0.0f, depthCm + waveHeightCm),
                velocityUe,
                waveHeightCm,
                false
        );
    }

    @Override
    public @Nullable Float height(Vec3 uePosition) {
        return snapshot.sampleBedHeightUe(uePosition.x, uePosition.y);
    }

    private static Vec3 normalizeOrUp(double x, double y, double z) {
        double lenSq = x * x + y * y + z * z;
        if (lenSq <= 1.0e-10) return UE_UP;
        double inv = 1.0 / Math.sqrt(lenSq);
        return new Vec3(x * inv, y * inv, z * inv);
    }
}
