package com.kltyton.lumenfx.client.render.niagara;

import com.kltyton.lumenfx.client.simulation.niagara.NiagaraParticles;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import net.minecraft.world.phys.Vec3;

/** Worker-owned CPU view of the same component packet consumed by the vertex factories. */
public final class NiagaraComponentGeometry {
    private static final float TILE_RECIPROCAL = 0.000000476837158203125f;
    private static final float TILE_SIZE = 2097152.0f;

    private final ByteBuffer packet = ByteBuffer.allocate(NiagaraComponentUniforms.BYTES).order(ByteOrder.nativeOrder());
    private final FloatBuffer packetFloats = packet.asFloatBuffer();
    private final float[] words = new float[NiagaraComponentUniforms.BYTES / Float.BYTES];
    private final float[] previousRibbonInverse = new float[3];
    private float localTile0, localTile1, localTile2;
    private float worldTile0, worldTile1, worldTile2;
    private float relTile0, relTile1, relTile2;
    private float relOff0, relOff1, relOff2;
    private Vec3 camera;

    public void prepare(NiagaraParticles particles, Vec3 camera) {
        var source = particles.renderData();
        packet.clear();
        NiagaraComponentUniforms.write(packet, particles.ownerPose(), particles.previousOwnerPose(),
                source.originX(), source.originY(), source.originZ(), camera);
        packetFloats.position(0);
        packetFloats.get(words);
        float[] w = words;
        for (int axis = 0; axis < 3; axis++) {
            float x = w[32 + axis], y = w[36 + axis], z = w[40 + axis];
            float square = (x * x + y * y) + z * z;
            previousRibbonInverse[axis] = (float)(1 / Math.sqrt(Math.max(.0001f, square)));
        }
        localTile0 = w[48] * TILE_RECIPROCAL;
        localTile1 = w[49] * TILE_RECIPROCAL;
        localTile2 = w[50] * TILE_RECIPROCAL;
        worldTile0 = w[56];
        worldTile1 = w[57];
        worldTile2 = w[58];
        relTile0 = w[60];
        relTile1 = w[61];
        relTile2 = w[62];
        relOff0 = w[64];
        relOff1 = w[65];
        relOff2 = w[66];
        this.camera = camera;
    }

    public void worldPosition(double[] target, int offset, float x, float y, float z, boolean local, boolean previous) {
        target[offset] = camera.x + translated(x, y, z, 0, local, previous) * .01f;
        target[offset + 1] = camera.y + translated(x, y, z, 2, local, previous) * .01f;
        target[offset + 2] = camera.z + translated(x, y, z, 1, local, previous) * .01f;
    }

    public void position(float[] target, int offset, float x, float y, float z, boolean local, boolean previous) {
        if (!local) {
            target[offset] = ((worldTile0 + relTile0) * TILE_SIZE + (x + relOff0)) * .01f;
            target[offset + 1] = ((worldTile2 + relTile2) * TILE_SIZE + (z + relOff2)) * .01f;
            target[offset + 2] = ((worldTile1 + relTile1) * TILE_SIZE + (y + relOff1)) * .01f;
            return;
        }
        float[] w = words;
        int m = previous ? 32 : 0;
        float ox = ((x * w[m] + y * w[m + 4]) + z * w[m + 8]) + w[m + 12];
        float oy = ((x * w[m + 1] + y * w[m + 5]) + z * w[m + 9]) + w[m + 13];
        float oz = ((x * w[m + 2] + y * w[m + 6]) + z * w[m + 10]) + w[m + 14];
        target[offset] = ((localTile0 + relTile0) * TILE_SIZE + (ox + relOff0)) * .01f;
        target[offset + 1] = ((localTile2 + relTile2) * TILE_SIZE + (oz + relOff2)) * .01f;
        target[offset + 2] = ((localTile1 + relTile1) * TILE_SIZE + (oy + relOff1)) * .01f;
    }

    public void direction(float[] target, int offset, float x, float y, float z, boolean local, boolean previous) {
        direction(target, offset, x, y, z, local, previous, false, true);
    }

    public void sourcePosition(float[] target, int offset, float x, float y, float z, boolean local, boolean previous) {
        for (int axis = 0; axis < 3; axis++) target[offset + axis] = translated(x, y, z, axis, local, previous);
    }

    public void sourcePositionOffset(float[] target, int offset, float x, float y, float z, float vx, float vy, float vz,
                                      boolean local, boolean previous) {
        target[offset] = translated(x, y, z, 0, local, previous, vx, true);
        target[offset + 1] = translated(x, y, z, 1, local, previous, vy, true);
        target[offset + 2] = translated(x, y, z, 2, local, previous, vz, true);
    }

    /** Tile and offset are kept separate until world-space velocity and cross-section offsets are applied. */
    public void sourceWorldPosition(float[] target, float x, float y, float z, boolean local, boolean previous) {
        if (local) {
            float[] w = words;
            int m = previous ? 32 : 0;
            target[0] = localTile0;
            target[1] = localTile1;
            target[2] = localTile2;
            target[3] = ((x * w[m] + y * w[m + 4]) + z * w[m + 8]) + w[m + 12];
            target[4] = ((x * w[m + 1] + y * w[m + 5]) + z * w[m + 9]) + w[m + 13];
            target[5] = ((x * w[m + 2] + y * w[m + 6]) + z * w[m + 10]) + w[m + 14];
        } else {
            target[0] = worldTile0;
            target[1] = worldTile1;
            target[2] = worldTile2;
            target[3] = x;
            target[4] = y;
            target[5] = z;
        }
    }

    public void sourceTranslatedPosition(float[] target, float[] world) {
        target[0] = (world[0] + relTile0) * TILE_SIZE + (world[3] + relOff0);
        target[1] = (world[1] + relTile1) * TILE_SIZE + (world[4] + relOff1);
        target[2] = (world[2] + relTile2) * TILE_SIZE + (world[5] + relOff2);
    }

    public void sourceTranslatedPositionOffset(float[] target, float[] world, float x, float y, float z) {
        target[0] = (world[0] + relTile0) * TILE_SIZE + (world[3] + x + relOff0);
        target[1] = (world[1] + relTile1) * TILE_SIZE + (world[4] + y + relOff1);
        target[2] = (world[2] + relTile2) * TILE_SIZE + (world[5] + z + relOff2);
    }

    public void sourceRibbonDirection(float[] target, int offset, float x, float y, float z, boolean local, boolean previous) {
        direction(target, offset, x, y, z, local, previous, true, false);
    }

    private void direction(float[] target, int offset, float x, float y, float z, boolean local, boolean previous,
                           boolean ribbon, boolean minecraft) {
        float dx = x, dy = y, dz = z;
        if (local) {
            float[] w = words;
            if (ribbon && previous) {
                x *= previousRibbonInverse[0];
                y *= previousRibbonInverse[1];
                z *= previousRibbonInverse[2];
            } else {
                x *= w[52];
                y *= w[53];
                z *= w[54];
            }
            int matrix = previous ? 32 : 0;
            dx = (x * w[matrix] + y * w[matrix + 4]) + z * w[matrix + 8];
            dy = (x * w[matrix + 1] + y * w[matrix + 5]) + z * w[matrix + 9];
            dz = (x * w[matrix + 2] + y * w[matrix + 6]) + z * w[matrix + 10];
        }
        target[offset] = dx; target[offset + 1] = minecraft ? dz : dy; target[offset + 2] = minecraft ? dy : dz;
    }

    private float translated(float x, float y, float z, int axis, boolean local, boolean previous) {
        return translated(x, y, z, axis, local, previous, 0, false);
    }

    private float translated(float x, float y, float z, int axis, boolean local, boolean previous, float vertexOffset,
                              boolean addVertexOffset) {
        float[] w = words;
        float tile, offset;
        if (local) {
            int matrix = (previous ? 32 : 0) + axis;
            offset = ((x * w[matrix] + y * w[matrix + 4]) + z * w[matrix + 8]) + w[matrix + 12];
            tile = w[48 + axis] * TILE_RECIPROCAL;
        } else {
            offset = axis == 0 ? x : axis == 1 ? y : z;
            tile = w[56 + axis];
        }
        if (addVertexOffset) offset += vertexOffset;
        float relativeTile = tile + w[60 + axis];
        float relativeOffset = offset + w[64 + axis];
        float tileOffset = relativeTile * TILE_SIZE;
        return tileOffset + relativeOffset;
    }
}
