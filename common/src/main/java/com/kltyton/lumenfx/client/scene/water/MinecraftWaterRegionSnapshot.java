package com.kltyton.lumenfx.client.scene.water;

import com.kltyton.lumenfx.host.LumenMcCompat;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Immutable local water surface field captured from a Minecraft {@link ClientLevel}.
 * All coordinates stored internally are in Minecraft world meters (Y-up); queries are lock-free and
 * safe to invoke concurrently from Niagara CPU simulation worker threads.
 */
public final class MinecraftWaterRegionSnapshot {
    private static final int MAX_DEPTH_SCAN = 64;
    private static final float FLOW_SPEED_MPS = 1.4f;

    private final int originX;
    private final int originZ;
    private final int width;
    private final int depthCells;
    private final float worldSeconds;
    private final float rainStrength;
    private final float thunderStrength;
    private final boolean[] hasWater;
    private final float[] surfaceY;
    private final float[] waterDepth;
    private final float[] flowX;
    private final float[] flowY;
    private final float[] flowZ;
    private final float[] normalX;
    private final float[] normalY;
    private final float[] normalZ;
    private final boolean anyWater;

    public record Sample(boolean valid, double surfaceY, float depth, double normalX, double normalY, double normalZ,
                         double flowX, double flowY, double flowZ) {
        public static final Sample EXCLUDED = new Sample(false, 0.0, 0.0f, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0);
    }

    public MinecraftWaterRegionSnapshot(int originX, int originZ, int width, int depthCells,
                                        float worldSeconds, float rainStrength, float thunderStrength,
                                        boolean[] hasWater, float[] surfaceY, float[] waterDepth,
                                        float[] flowX, float[] flowY, float[] flowZ) {
        int count = Math.multiplyExact(width, depthCells);
        if (width <= 0 || depthCells <= 0
                || hasWater.length != count || surfaceY.length != count || waterDepth.length != count
                || flowX.length != count || flowY.length != count || flowZ.length != count) {
            throw new IllegalArgumentException("Inconsistent Minecraft water region snapshot buffers");
        }
        this.originX = originX;
        this.originZ = originZ;
        this.width = width;
        this.depthCells = depthCells;
        this.worldSeconds = worldSeconds;
        this.rainStrength = rainStrength;
        this.thunderStrength = thunderStrength;
        this.hasWater = hasWater.clone();
        this.surfaceY = surfaceY.clone();
        this.waterDepth = waterDepth.clone();
        this.flowX = flowX.clone();
        this.flowY = flowY.clone();
        this.flowZ = flowZ.clone();
        this.normalX = new float[count];
        this.normalY = new float[count];
        this.normalZ = new float[count];

        boolean found = false;
        for (boolean w : this.hasWater) {
            if (w) {
                found = true;
                break;
            }
        }
        this.anyWater = found;
        computeSmoothNormals();
    }

    /** Captures a square water region centered at {@code (centerX, centerZ)} on the client thread. */
    public static MinecraftWaterRegionSnapshot capture(ClientLevel level, int centerX, int centerZ,
                                                       int radius, float worldSeconds) {
        int r = Math.max(4, Math.min(radius, 64));
        int size = r * 2 + 1;
        int originX = centerX - r;
        int originZ = centerZ - r;
        int count = size * size;

        boolean[] hasWater = new boolean[count];
        float[] surfaceY = new float[count];
        float[] waterDepth = new float[count];
        float[] flowX = new float[count];
        float[] flowY = new float[count];
        float[] flowZ = new float[count];

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int rz = 0; rz < size; rz++) {
            int wz = originZ + rz;
            int chunkZ = Math.floorDiv(wz, 16);
            for (int rx = 0; rx < size; ) {
                int wx = originX + rx;
                int chunkX = Math.floorDiv(wx, 16);
                ChunkAccess chunk = LumenMcCompat.getFullChunk(level, chunkX, chunkZ);
                int endX = Math.min(size, (chunkX + 1) * 16 - originX);
                if (chunk == null) {
                    rx = endX;
                    continue;
                }
                int minY = LumenMcCompat.chunkMinY(chunk);
                int maxY = LumenMcCompat.chunkMaxY(chunk);
                boolean hasSurfaceHm = chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE);
                for (; rx < endX; rx++) {
                    wx = originX + rx;
                    int top = hasSurfaceHm ? Math.min(maxY, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, wx & 15, wz & 15)) : maxY;
                    int scanBottom = Math.max(minY, top - MAX_DEPTH_SCAN);
                    int cell = rz * size + rx;

                    for (int y = top; y >= scanBottom; y--) {
                        cursor.set(wx, y, wz);
                        FluidState fluid = chunk.getFluidState(cursor);
                        if (!fluid.isEmpty() && fluid.is(FluidTags.WATER)) {
                            float fluidHeight = fluid.getHeight(level, cursor);
                            float topY = y + fluidHeight;
                            Vec3 flow = fluid.getFlow(level, cursor);

                            // Trace water column depth downwards until hitting a non-water floor or solid collision shape.
                            float floorY = y;
                            int depthEnd = Math.max(minY, y - MAX_DEPTH_SCAN);
                            for (int dy = y - 1; dy >= depthEnd; dy--) {
                                cursor.set(wx, dy, wz);
                                FluidState belowFluid = chunk.getFluidState(cursor);
                                if (belowFluid.isEmpty() || !belowFluid.is(FluidTags.WATER)) {
                                    var shape = chunk.getBlockState(cursor).getCollisionShape(level, cursor);
                                    if (!shape.isEmpty()) {
                                        double topFace = shape.max(Direction.Axis.Y, 0.5, 0.5);
                                        floorY = Double.isFinite(topFace) ? (float) (dy + topFace) : dy + 1.0f;
                                    } else {
                                        floorY = dy + 1.0f;
                                    }
                                    break;
                                }
                                floorY = dy;
                            }

                            hasWater[cell] = true;
                            surfaceY[cell] = topY;
                            waterDepth[cell] = Math.max(0.05f, topY - floorY);
                            flowX[cell] = (float) (flow.x * FLOW_SPEED_MPS);
                            flowY[cell] = (float) (flow.y * FLOW_SPEED_MPS);
                            flowZ[cell] = (float) (flow.z * FLOW_SPEED_MPS);
                            break;
                        }
                        var blockState = chunk.getBlockState(cursor);
                        if (!blockState.getCollisionShape(level, cursor).isEmpty()) {
                            break;
                        }
                    }
                }
            }
        }

        return new MinecraftWaterRegionSnapshot(
                originX, originZ, size, size, worldSeconds,
                level.getRainLevel(1.0f), level.getThunderLevel(1.0f),
                hasWater, surfaceY, waterDepth, flowX, flowY, flowZ
        );
    }

    private void computeSmoothNormals() {
        for (int rz = 0; rz < depthCells; rz++) {
            for (int rx = 0; rx < width; rx++) {
                int idx = rz * width + rx;
                if (!hasWater[idx]) {
                    normalY[idx] = 1.0f;
                    continue;
                }
                float centerH = surfaceY[idx];
                float hL = rx > 0 && hasWater[idx - 1] ? surfaceY[idx - 1] : centerH;
                float hR = rx + 1 < width && hasWater[idx + 1] ? surfaceY[idx + 1] : centerH;
                float hD = rz > 0 && hasWater[idx - width] ? surfaceY[idx - width] : centerH;
                float hU = rz + 1 < depthCells && hasWater[idx + width] ? surfaceY[idx + width] : centerH;

                float dx = (hR - hL) * 0.5f;
                float dz = (hU - hD) * 0.5f;
                float nx = -dx;
                float ny = 1.0f;
                float nz = -dz;
                float invLen = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
                normalX[idx] = nx * invLen;
                normalY[idx] = ny * invLen;
                normalZ[idx] = nz * invLen;
            }
        }
    }

    public boolean hasAnyWater() { return anyWater; }
    public int originX() { return originX; }
    public int originZ() { return originZ; }
    public int width() { return width; }
    public int depthCells() { return depthCells; }
    public float worldSeconds() { return worldSeconds; }
    public float rainStrength() { return rainStrength; }
    public float thunderStrength() { return thunderStrength; }

    /**
     * Bilinearly samples water surface attributes at Minecraft world coordinates {@code (mcX, mcZ)}.
     * Only active water cells contribute to interpolation weights so shorelines never dip artificially.
     */
    public Sample sampleMc(double mcX, double mcZ) {
        if (!anyWater) return Sample.EXCLUDED;
        double fx = mcX - 0.5 - originX;
        double fz = mcZ - 0.5 - originZ;
        int x0 = (int) Math.floor(fx);
        int z0 = (int) Math.floor(fz);
        if (x0 < -1 || z0 < -1 || x0 >= width || z0 >= depthCells) {
            return Sample.EXCLUDED;
        }
        double tx = fx - x0;
        double tz = fz - z0;

        // Require the nearest containing block cell itself to be water so dry blocks remain excluded.
        int nearestX = (int) Math.floor(mcX) - originX;
        int nearestZ = (int) Math.floor(mcZ) - originZ;
        if (nearestX < 0 || nearestZ < 0 || nearestX >= width || nearestZ >= depthCells
                || !hasWater[nearestZ * width + nearestX]) {
            return Sample.EXCLUDED;
        }

        double wSum = 0.0;
        double hSum = 0.0;
        double dSum = 0.0;
        double nxSum = 0.0, nySum = 0.0, nzSum = 0.0;
        double vxSum = 0.0, vySum = 0.0, vzSum = 0.0;

        for (int dz = 0; dz <= 1; dz++) {
            int cz = z0 + dz;
            if (cz < 0 || cz >= depthCells) continue;
            double wz = dz == 0 ? (1.0 - tz) : tz;
            for (int dx = 0; dx <= 1; dx++) {
                int cx = x0 + dx;
                if (cx < 0 || cx >= width) continue;
                int idx = cz * width + cx;
                if (!hasWater[idx]) continue;
                double w = (dx == 0 ? (1.0 - tx) : tx) * wz;
                if (w <= 0.0) continue;
                wSum += w;
                hSum += w * surfaceY[idx];
                dSum += w * waterDepth[idx];
                nxSum += w * normalX[idx];
                nySum += w * normalY[idx];
                nzSum += w * normalZ[idx];
                vxSum += w * flowX[idx];
                vySum += w * flowY[idx];
                vzSum += w * flowZ[idx];
            }
        }

        if (wSum <= 1.0e-6) {
            int idx = nearestZ * width + nearestX;
            return new Sample(true, surfaceY[idx], waterDepth[idx],
                    normalX[idx], normalY[idx], normalZ[idx],
                    flowX[idx], flowY[idx], flowZ[idx]);
        }
        double invW = 1.0 / wSum;
        double nx = nxSum * invW;
        double ny = nySum * invW;
        double nz = nzSum * invW;
        double nLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nLen > 1.0e-6) {
            nx /= nLen;
            ny /= nLen;
            nz /= nLen;
        } else {
            nx = 0.0;
            ny = 1.0;
            nz = 0.0;
        }
        return new Sample(true, hSum * invW, (float) (dSum * invW),
                nx, ny, nz, vxSum * invW, vySum * invW, vzSum * invW);
    }

    public @Nullable Float sampleBedHeightUe(double ueX, double ueY) {
        Sample s = sampleMc(ueX * 0.01, ueY * 0.01);
        if (!s.valid()) return null;
        return (float) ((s.surfaceY() - s.depth()) * 100.0);
    }
}
