package com.kltyton.lumenfx.common.collision;

import net.minecraft.util.RandomSource;
import org.jspecify.annotations.Nullable;

/**
 * Continuous swept particle contact integrator supporting static voxel AABBs, moving entity AABBs,
 * and analytical plane / OBB colliders with multi-bounce restitution, damping, lifetime loss,
 * and speed kill bounds.
 */
public final class ParticleContactIntegrator {
    private static final double EPS = 1e-9;
    private static final double SKIN = 1e-5;
    private static final int DEFAULT_MAX_BOUNCES = 8;

    private ParticleContactIntegrator() { }

    public static final class Body {
        public double cx, cy, cz;
        public double hx, hy, hz;
        public double vx, vy, vz;
        public double svx, svy, svz;
        public double moveX, moveY, moveZ;
        public double elapsedOnDeath;
        public double lifetimeLost;
        public int previousAxes;
        public int previousTarget = -1;
        public int bounces;
        public int impacts;
        public boolean touched;
        public boolean killed;
        public boolean incomplete;
    }

    public static final class Params {
        public boolean depenetrate = true;
        public boolean checkExitSpeed;
        public boolean holdAtLifetimeEnd;
        public double minKillSpeed;
        public double maxKillSpeed = Double.POSITIVE_INFINITY;
        public double dampen;
        public double bounceRate = 1.0;
        public double lifetimeLoss;
        public double remainingLife = 1.0;
        public double lifeConsumedPerTime;
        public double frameVx, frameVy, frameVz;
        public double entityEndOffset;
        public int maxBounces = DEFAULT_MAX_BOUNCES;
        public int maxContacts = DEFAULT_MAX_BOUNCES;
    }

    public interface Events {
        void impact(CollisionHit contact, double speed);
        void killed(CollisionHit contact);
        void triggerEnter(CollisionHit contact);
        void impactAt(CollisionHit contact, double speed, double elapsed,
                      double x, double y, double z, Body source,
                      double vx, double vy, double vz);
    }

    public static void step(CollisionRaycaster query, CollisionContext scene, Body body, Params params,
                            double stepDuration, RandomSource random, @Nullable Events events,
                            CollisionHit hit, double[] scratch) {
        double startX = body.cx, startY = body.cy, startZ = body.cz;
        double curX = startX, curY = startY, curZ = startZ;
        double remTime = stepDuration;
        double elapsed = 0.0;
        double remLife = params.remainingLife;

        body.touched = false;
        body.killed = false;
        body.incomplete = false;
        body.elapsedOnDeath = stepDuration;
        body.lifetimeLost = 0.0;
        body.bounces = 0;
        body.impacts = 0;

        if (!(stepDuration > EPS)) {
            body.moveX = body.moveY = body.moveZ = 0.0;
            return;
        }

        int maxIter = Math.max(1, Math.min(
                params.maxBounces > 0 ? params.maxBounces : DEFAULT_MAX_BOUNCES,
                params.maxContacts > 0 ? params.maxContacts : DEFAULT_MAX_BOUNCES));

        double hx = Math.max(0.0, body.hx);
        double hy = Math.max(0.0, body.hy);
        double hz = Math.max(0.0, body.hz);

        for (int iter = 0; iter <= maxIter && remTime > EPS; iter++) {
            double dx = body.vx * remTime;
            double dy = body.vy * remTime;
            double dz = body.vz * remTime;

            double bestT = Double.POSITIVE_INFINITY;
            byte bestKind = CollisionHit.BLOCK;
            long bestKey = 0L;
            double bestNx = 0.0, bestNy = 1.0, bestNz = 0.0;
            double bestPx = curX, bestPy = curY, bestPz = curZ;
            double targetVx = 0.0, targetVy = 0.0, targetVz = 0.0;
            boolean bestTrigger = false;
            boolean bestInside = false;

            // 1. Static block boxes
            if (scene.blocks != null && scene.blockMask != 0) {
                double qMinX = Math.min(curX, curX + dx) - hx - SKIN;
                double qMinY = Math.min(curY, curY + dy) - hy - SKIN;
                double qMinZ = Math.min(curZ, curZ + dz) - hz - SKIN;
                double qMaxX = Math.max(curX, curX + dx) + hx + SKIN;
                double qMaxY = Math.max(curY, curY + dy) + hy + SKIN;
                double qMaxZ = Math.max(curZ, curZ + dz) + hz + SKIN;
                AabbList boxes = query.scratchBoxes;
                boxes.clear();
                scene.blocks.collect(qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, scene.blockMask, scene.filter, boxes);
                if (scene.stats != null) scene.stats.blockQueries++;

                for (int i = 0, n = boxes.size(); i < n; i++) {
                    double t = sweepMinkowskiAabb(
                            curX, curY, curZ, dx, dy, dz,
                            boxes.minX(i) - hx, boxes.minY(i) - hy, boxes.minZ(i) - hz,
                            boxes.maxX(i) + hx, boxes.maxY(i) + hy, boxes.maxZ(i) + hz,
                            scratch);
                    if (t >= 0.0 && t < bestT) {
                        bestT = t;
                        bestKind = CollisionHit.BLOCK;
                        bestKey = boxes.key(i);
                        bestNx = scratch[0]; bestNy = scratch[1]; bestNz = scratch[2];
                        bestPx = curX + dx * t - bestNx * hx;
                        bestPy = curY + dy * t - bestNy * hy;
                        bestPz = curZ + dz * t - bestNz * hz;
                        targetVx = targetVy = targetVz = 0.0;
                        bestTrigger = false;
                        bestInside = t == 0.0 && isInsideBox(curX, curY, curZ,
                                boxes.minX(i) - hx, boxes.minY(i) - hy, boxes.minZ(i) - hz,
                                boxes.maxX(i) + hx, boxes.maxY(i) + hy, boxes.maxZ(i) + hz);
                    }
                }
            }

            // 2. Moving entity AABBs
            for (EntityCollider entity : scene.entities) {
                double tStartOff = params.entityEndOffset - remTime;
                double ex0 = entity.vx() * tStartOff;
                double ey0 = entity.vy() * tStartOff;
                double ez0 = entity.vz() * tStartOff;
                double relDx = dx - entity.vx() * remTime;
                double relDy = dy - entity.vy() * remTime;
                double relDz = dz - entity.vz() * remTime;
                double t = sweepMinkowskiAabb(
                        curX, curY, curZ, relDx, relDy, relDz,
                        entity.minX() + ex0 - hx, entity.minY() + ey0 - hy, entity.minZ() + ez0 - hz,
                        entity.maxX() + ex0 + hx, entity.maxY() + ey0 + hy, entity.maxZ() + ez0 + hz,
                        scratch);
                if (t >= 0.0 && t < bestT) {
                    bestT = t;
                    bestKind = CollisionHit.ENTITY;
                    bestKey = entity.id();
                    bestNx = scratch[0]; bestNy = scratch[1]; bestNz = scratch[2];
                    bestPx = curX + dx * t - bestNx * hx;
                    bestPy = curY + dy * t - bestNy * hy;
                    bestPz = curZ + dz * t - bestNz * hz;
                    targetVx = entity.vx(); targetVy = entity.vy(); targetVz = entity.vz();
                    bestTrigger = entity.trigger();
                    bestInside = false;
                }
            }

            // 3. Analytical planes & OBB colliders
            for (OrientedCollider collider : scene.colliders) {
                double t = sweepOrientedCollider(curX, curY, curZ, dx, dy, dz, hx, hy, hz, collider, scratch);
                if (t >= 0.0 && t < bestT) {
                    bestT = t;
                    bestKind = CollisionHit.COLLIDER;
                    bestKey = collider.key;
                    bestNx = scratch[0]; bestNy = scratch[1]; bestNz = scratch[2];
                    bestPx = curX + dx * t - bestNx * hx;
                    bestPy = curY + dy * t - bestNy * hy;
                    bestPz = curZ + dz * t - bestNz * hz;
                    targetVx = targetVy = targetVz = 0.0;
                    bestTrigger = collider.trigger;
                    bestInside = false;
                }
            }

            if (!(bestT <= 1.0)) {
                curX += dx;
                curY += dy;
                curZ += dz;
                remTime = 0.0;
                break;
            }

            double dtHit = remTime * bestT;
            curX += dx * bestT + bestNx * SKIN;
            curY += dy * bestT + bestNy * SKIN;
            curZ += dz * bestT + bestNz * SKIN;
            elapsed += dtHit;
            remTime -= dtHit;
            remLife -= dtHit * params.lifeConsumedPerTime;

            hit.set(bestKind, bestKey, bestPx, bestPy, bestPz, bestNx, bestNy, bestNz, bestInside);

            if (bestTrigger) {
                if (events != null) events.triggerEnter(hit);
                continue;
            }

            body.touched = true;
            body.impacts++;
            if (scene.stats != null) scene.stats.contacts++;

            double incidentVx = body.svx;
            double incidentVy = body.svy;
            double incidentVz = body.svz;

            // Relative velocity response on both travel velocity (vx,vy,vz) and simulation velocity (svx,svy,svz)
            double rvx = body.vx - targetVx;
            double rvy = body.vy - targetVy;
            double rvz = body.vz - targetVz;
            double vn = rvx * bestNx + rvy * bestNy + rvz * bestNz;
            double impactSpeed = Math.abs(vn);

            applyBounceResponse(body, bestNx, bestNy, bestNz, targetVx, targetVy, targetVz,
                    params.bounceRate, params.dampen);
            body.bounces++;

            if (params.lifetimeLoss > 0.0) {
                body.lifetimeLost += params.lifetimeLoss;
                remLife -= params.lifetimeLoss;
            }

            if (events != null) {
                events.impact(hit, impactSpeed);
                events.impactAt(hit, impactSpeed, elapsed, curX, curY, curZ, body, incidentVx, incidentVy, incidentVz);
            }

            double exitSpeedSq = body.svx * body.svx + body.svy * body.svy + body.svz * body.svz;
            boolean killByLife = remLife <= 0.0 && (!params.holdAtLifetimeEnd || params.lifetimeLoss > 0.0);
            boolean killBySpeed = params.checkExitSpeed
                    && (exitSpeedSq < params.minKillSpeed * params.minKillSpeed
                    || exitSpeedSq > params.maxKillSpeed * params.maxKillSpeed);
            if (killByLife || killBySpeed) {
                body.killed = true;
                body.elapsedOnDeath = elapsed;
                if (events != null) events.killed(hit);
                break;
            }

            if (iter == maxIter) {
                body.incomplete = remTime > EPS;
                break;
            }
        }

        body.cx = curX;
        body.cy = curY;
        body.cz = curZ;
        body.moveX = curX - startX;
        body.moveY = curY - startY;
        body.moveZ = curZ - startZ;
    }

    private static void applyBounceResponse(Body body, double nx, double ny, double nz,
                                            double tvx, double tvy, double tvz,
                                            double bounceRate, double dampen) {
        double retain = Math.max(0.0, 1.0 - dampen);

        // Travel velocity
        double rvx = body.vx - tvx, rvy = body.vy - tvy, rvz = body.vz - tvz;
        double vn = rvx * nx + rvy * ny + rvz * nz;
        if (vn < 0.0) {
            double tx = rvx - vn * nx, ty = rvy - vn * ny, tz = rvz - vn * nz;
            double refN = -vn * bounceRate;
            body.vx = tvx + tx * retain + refN * nx;
            body.vy = tvy + ty * retain + refN * ny;
            body.vz = tvz + tz * retain + refN * nz;
        }

        // Simulation velocity (sv)
        double svrx = body.svx - tvx, svry = body.svy - tvy, svrz = body.svz - tvz;
        double svn = svrx * nx + svry * ny + svrz * nz;
        if (svn < 0.0) {
            double stx = svrx - svn * nx, sty = svry - svn * ny, stz = svrz - svn * nz;
            double sRefN = -svn * bounceRate;
            body.svx = tvx + stx * retain + sRefN * nx;
            body.svy = tvy + sty * retain + sRefN * ny;
            body.svz = tvz + stz * retain + sRefN * nz;
        }
    }

    private static boolean isInsideBox(double x, double y, double z,
                                       double minX, double minY, double minZ,
                                       double maxX, double maxY, double maxZ) {
        return x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ;
    }

    private static double sweepMinkowskiAabb(double ox, double oy, double oz,
                                            double dx, double dy, double dz,
                                            double minX, double minY, double minZ,
                                            double maxX, double maxY, double maxZ,
                                            double[] normalOut) {
        double tEnter = 0.0;
        double tExit = 1.0;
        double nx = 0.0, ny = 0.0, nz = 0.0;
        boolean hitAxis = false;

        // X slab
        if (Math.abs(dx) < EPS) {
            if (ox <= minX || ox >= maxX) return -1.0;
        } else {
            double inv = 1.0 / dx;
            double t1 = (minX - ox) * inv;
            double t2 = (maxX - ox) * inv;
            double s = -1.0;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; s = 1.0; }
            if (t1 > tEnter) { tEnter = t1; nx = s; ny = 0.0; nz = 0.0; hitAxis = true; }
            if (t2 < tExit) tExit = t2;
            if (tEnter > tExit) return -1.0;
        }

        // Y slab
        if (Math.abs(dy) < EPS) {
            if (oy <= minY || oy >= maxY) return -1.0;
        } else {
            double inv = 1.0 / dy;
            double t1 = (minY - oy) * inv;
            double t2 = (maxY - oy) * inv;
            double s = -1.0;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; s = 1.0; }
            if (t1 > tEnter) { tEnter = t1; nx = 0.0; ny = s; nz = 0.0; hitAxis = true; }
            if (t2 < tExit) tExit = t2;
            if (tEnter > tExit) return -1.0;
        }

        // Z slab
        if (Math.abs(dz) < EPS) {
            if (oz <= minZ || oz >= maxZ) return -1.0;
        } else {
            double inv = 1.0 / dz;
            double t1 = (minZ - oz) * inv;
            double t2 = (maxZ - oz) * inv;
            double s = -1.0;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; s = 1.0; }
            if (t1 > tEnter) { tEnter = t1; nx = 0.0; ny = 0.0; nz = s; hitAxis = true; }
            if (t2 < tExit) tExit = t2;
            if (tEnter > tExit) return -1.0;
        }

        if (!hitAxis) {
            // Started inside box: pick nearest face normal along which motion moves deeper
            double dMinX = Math.abs(ox - minX), dMaxX = Math.abs(maxX - ox);
            double dMinY = Math.abs(oy - minY), dMaxY = Math.abs(maxY - oy);
            double dMinZ = Math.abs(oz - minZ), dMaxZ = Math.abs(maxZ - oz);
            double best = dMinX; nx = -1.0; ny = 0.0; nz = 0.0;
            if (dMaxX < best) { best = dMaxX; nx = 1.0; ny = 0.0; nz = 0.0; }
            if (dMinY < best) { best = dMinY; nx = 0.0; ny = -1.0; nz = 0.0; }
            if (dMaxY < best) { best = dMaxY; nx = 0.0; ny = 1.0; nz = 0.0; }
            if (dMinZ < best) { best = dMinZ; nx = 0.0; ny = 0.0; nz = -1.0; }
            if (dMaxZ < best) { nx = 0.0; ny = 0.0; nz = 1.0; }
            if (dx * nx + dy * ny + dz * nz >= 0.0) return -1.0;
        }
        normalOut[0] = nx;
        normalOut[1] = ny;
        normalOut[2] = nz;
        return tEnter;
    }

    private static double sweepOrientedCollider(double ox, double oy, double oz,
                                                double dx, double dy, double dz,
                                                double hx, double hy, double hz,
                                                OrientedCollider collider, double[] normalOut) {
        if (collider.isPlane) {
            double support = Math.abs(collider.nx) * hx + Math.abs(collider.ny) * hy + Math.abs(collider.nz) * hz;
            double d0 = (ox - collider.px) * collider.nx + (oy - collider.py) * collider.ny + (oz - collider.pz) * collider.nz;
            double vDotN = dx * collider.nx + dy * collider.ny + dz * collider.nz;
            if (Math.abs(vDotN) < EPS) return -1.0;
            if (vDotN < 0.0) {
                double dist = d0 - support;
                if (dist < -SKIN) {
                    if (collider.oneSided) return -1.0;
                    return -1.0;
                }
                double t = Math.max(0.0, dist / (-vDotN));
                if (t <= 1.0) {
                    normalOut[0] = collider.nx; normalOut[1] = collider.ny; normalOut[2] = collider.nz;
                    return t;
                }
            } else if (!collider.oneSided) {
                double dist = -d0 - support;
                if (dist >= -SKIN) {
                    double t = Math.max(0.0, dist / vDotN);
                    if (t <= 1.0) {
                        normalOut[0] = -collider.nx; normalOut[1] = -collider.ny; normalOut[2] = -collider.nz;
                        return t;
                    }
                }
            }
            return -1.0;
        }

        // OBB: transform ray into collider local frame and sweep against expanded local AABB
        double r = Math.max(hx, Math.max(hy, hz));
        double relX = ox - collider.px, relY = oy - collider.py, relZ = oz - collider.pz;
        double lox = relX * collider.ax0 + relY * collider.ax1 + relZ * collider.ax2;
        double loy = relX * collider.ay0 + relY * collider.ay1 + relZ * collider.ay2;
        double loz = relX * collider.az0 + relY * collider.az1 + relZ * collider.az2;
        double ldx = dx * collider.ax0 + dy * collider.ax1 + dz * collider.ax2;
        double ldy = dx * collider.ay0 + dy * collider.ay1 + dz * collider.ay2;
        double ldz = dx * collider.az0 + dy * collider.az1 + dz * collider.az2;
        double t = sweepMinkowskiAabb(lox, loy, loz, ldx, ldy, ldz,
                -collider.hx - r, -collider.hy - r, -collider.hz - r,
                collider.hx + r, collider.hy + r, collider.hz + r, normalOut);
        if (t < 0.0) return -1.0;
        double lnx = normalOut[0], lny = normalOut[1], lnz = normalOut[2];
        normalOut[0] = lnx * collider.ax0 + lny * collider.ay0 + lnz * collider.az0;
        normalOut[1] = lnx * collider.ax1 + lny * collider.ay1 + lnz * collider.az1;
        normalOut[2] = lnx * collider.ax2 + lny * collider.ay2 + lnz * collider.az2;
        return t;
    }
}
