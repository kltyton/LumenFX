package com.kltyton.lumenfx.common.collision;

/**
 * Mutable contact output populated by raycast and swept particle collision solvers.
 */
public final class CollisionHit {
    public static final byte BLOCK = 0;
    public static final byte ENTITY = 1;
    public static final byte COLLIDER = 2;

    public byte kind;
    public long key;
    public double px, py, pz;
    public double nx, ny, nz;
    public boolean rayStartedInside;

    public void set(byte kind, long key, double px, double py, double pz,
                    double nx, double ny, double nz, boolean rayStartedInside) {
        this.kind = kind;
        this.key = key;
        this.px = px;
        this.py = py;
        this.pz = pz;
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
        this.rayStartedInside = rayStartedInside;
    }
}
