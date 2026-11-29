package com.kltyton.lumenfx.client.render.ribbon;

import com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.niagara.NiagaraComponentGeometry;
import com.kltyton.lumenfx.effect.niagara.NiagaraComponentDefaults;
import com.kltyton.lumenfx.client.simulation.EmitterInstance;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraParticles;
import com.kltyton.lumenfx.effect.niagara.scalability.NiagaraRibbonScalability;
import com.kltyton.lumenfx.effect.render.RibbonSettings;
import com.kltyton.lumenfx.effect.render.RibbonShapeGeometry;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;

/** Native CPU ribbon sampling and instance packing; curves and cross-sections retain source float centimetres. */
public final class NiagaraCpuRibbonBuilder {
    private static final int ROW_STRIDE = 39, PARTICLE = 4, DYNAMIC = 8, U0 = 24, U1 = 25, V0 = 26, V1 = 28;
    private static final int UV_DISTANCE = 30, WIDTH = 31, TWIST = 32, FACING = 33, VELOCITY = 36;
    private static final class Point {
        final float[] simulation = new float[3], center = new float[3], direction = new float[3], right = new float[3];
        final float[] facing = new float[3], up = new float[3], velocity = new float[3], approximate = new float[3];
        final float[] world = new float[6], approximateWorld = new float[6];
        final float[] color = new float[4], particle = new float[4], dynamic = new float[16], vBounds = new float[4];
        float width, u0, u1;
    }

    private final NiagaraCpuRibbonData generated = new NiagaraCpuRibbonData();
    private final NiagaraComponentGeometry component = new NiagaraComponentGeometry();
    private final Point pointSlotA = new Point(), pointSlotB = new Point();
    private final Point oldSlotA = new Point(), oldSlotB = new Point();
    private final float[] instance = new float[59], extra = new float[84], vertex = new float[3];
    private float[] attributes = new float[0];
    private NiagaraParticles particles;
    private EmitterInstance.Snapshot snapshot;
    private RibbonSettings settings;
    private boolean local;
    private boolean sourceFrameDeltaKnown;
    private float sourceFrameDelta;
    private int dynamicMask, motionMode;
    private int extraDynamicSlots;
    private boolean needExtra, needMotion, needVelocity, needBasis;
    private boolean customFacingCurrent, customFacingPrevious;
    private boolean hasTwistCurrent, hasTwistPrevious;
    private boolean hasV0Override, hasV1Override;
    private float uv0ScaleV, uv0OffsetV, uv1ScaleV, uv1OffsetV;
    private float tintR, tintG, tintB, tintA, snapshotTime;

    public void append(EffectMesh output, EmitterInstance.Snapshot snapshot, Vec3 camera, float lodDistanceFactor,
                       RibbonShapeGeometry shape, Vec3 viewDirection) {
        append(output, snapshot, camera, lodDistanceFactor, shape, viewDirection, false, 0, false);
    }

    public void append(EffectMesh output, EmitterInstance.Snapshot snapshot, Vec3 camera, float lodDistanceFactor,
                       RibbonShapeGeometry shape, Vec3 viewDirection, float sourceFrameDelta) {
        append(output, snapshot, camera, lodDistanceFactor, shape, viewDirection, true, sourceFrameDelta, false);
    }

    public void appendPointShadow(EffectMesh output, EmitterInstance.Snapshot snapshot, Vec3 camera, float lodDistanceFactor,
                                  RibbonShapeGeometry shape, Vec3 viewDirection, float sourceFrameDelta) {
        append(output, snapshot, camera, lodDistanceFactor, shape, viewDirection, true, sourceFrameDelta, true);
    }

    private void append(EffectMesh output, EmitterInstance.Snapshot snapshot, Vec3 camera, float lodDistanceFactor,
                        RibbonShapeGeometry shape, Vec3 viewDirection, boolean sourceFrameDeltaKnown, float sourceFrameDelta,
                        boolean pointShadow) {
        if (output.kind() != EffectMesh.Kind.RIBBON) throw new IllegalArgumentException("Ribbon geometry requires a ribbon instance stream");
        particles = Objects.requireNonNull(snapshot.nativeParticles(), "Native ribbon particle data");
        settings = snapshot.nativeParticles().ribbonSettings(
                Objects.requireNonNull(snapshot.definition().ribbonSettings(), "Native ribbon settings"));
        this.snapshot = snapshot;
        this.sourceFrameDeltaKnown = sourceFrameDeltaKnown;
        this.sourceFrameDelta = sourceFrameDelta;
        local = snapshot.definition().localSpace();
        dynamicMask = particles.dynamicParameterMask();
        motionMode = particles.motion().precise() ? 1 : 2;
        extraDynamicSlots = output.material().dynamicSlots() & 14;
        needMotion = output.key().particleMotion();
        needBasis = output.needsMaterialBasis();
        needVelocity = needMotion || output.material().ribbonParticleData();
        needExtra = needMotion || extraDynamicSlots != 0 || output.material().ribbonParticleData() || needBasis;
        var scalability = NiagaraRibbonScalability.from(NiagaraPlatforms.snapshot());
        if (!generated.generate(particles, settings, scalability)) return;
        cacheAttributes(extraDynamicSlots);
        float viewDistance = NiagaraComponentDefaults.RENDERER_LOD_DISTANCE_OVERRIDE;
        int subdivisions = pointShadow ? snapshot.tessellation().sourceSubdivisions(settings, scalability, viewDistance, lodDistanceFactor)
                : snapshot.tessellation().updateSource(settings, scalability, generated.metrics(), particles.hasRibbonTwistAndWidth(),
                        viewDistance, lodDistanceFactor);
        if (generated.pointCount() == 0) return;
        component.prepare(particles, camera);

        customFacingCurrent = settings.shape().facing() != RibbonSettings.Facing.SCREEN && particles.hasRibbonFacing();
        customFacingPrevious = settings.shape().facing() != RibbonSettings.Facing.SCREEN && particles.hasPreviousRibbonFacing();
        hasTwistCurrent = particles.hasRibbonTwist(false);
        hasTwistPrevious = particles.hasRibbonTwist(true);
        hasV0Override = settings.uv0().vOverride() && particles.hasRibbonV(0);
        hasV1Override = settings.uv1().vOverride() && particles.hasRibbonV(1);
        uv0ScaleV = (float) settings.uv0().scaleV();
        uv0OffsetV = (float) settings.uv0().offsetV();
        uv1ScaleV = (float) settings.uv1().scaleV();
        uv1OffsetV = (float) settings.uv1().offsetV();
        var tint = snapshot.input();
        tintR = tint.red();
        tintG = tint.green();
        tintB = tint.blue();
        tintA = tint.alpha();
        snapshotTime = (float) snapshot.time();

        var edges = shape.edges();
        var shapeVerts = shape.vertices();
        int edgeCount = edges.size();
        int flipGeometryIndex = Math.min(Math.max(edgeCount / 2, 2), edgeCount);
        boolean samplePrevious = needMotion && motionMode == 1;
        float reciprocalSubdivisions = 1f / subdivisions;

        for (var strip : generated.strips()) {
            boolean reverse = output.material().blend().translucent() && reverse(strip, camera, viewDirection);
            int begin = reverse ? strip.last() - 1 : strip.first();
            int end = reverse ? strip.first() - 1 : strip.last();
            int increment = reverse ? -1 : 1;

            Point curA = pointSlotA, curB = pointSlotB;
            Point prevA = oldSlotA, prevB = oldSlotB;
            if (!reverse && begin != end) {
                sample(curA, begin, begin + 1, 0f, false, strip);
                if (samplePrevious) sample(prevA, begin, begin + 1, 0f, true, strip);
            }

            for (int point = begin; point != end; point += increment) {
                if (reverse) {
                    sample(curA, point, point + 1, 0f, false, strip);
                    if (samplePrevious) sample(prevA, point, point + 1, 0f, true, strip);
                }
                for (int step = 0; step < subdivisions; step++) {
                    int nextPoint = point, nextEnd = point + 1;
                    float nextAlpha = (float)(step + 1) * reciprocalSubdivisions;
                    if (step + 1 == subdivisions) {
                        nextPoint = point + 1;
                        nextEnd = Math.min(nextPoint + 1, strip.last());
                        nextAlpha = 0f;
                    }
                    sample(curB, nextPoint, nextEnd, nextAlpha, false, strip);
                    if (samplePrevious) sample(prevB, nextPoint, nextEnd, nextAlpha, true, strip);
                    for (int edge = 0; edge < edgeCount; edge += 2) {
                        write(output, curA, curB, prevA, prevB,
                                shapeVerts.get(edges.get(edge)), shapeVerts.get(edges.get(edge + 1)),
                                edge < flipGeometryIndex);
                    }
                    Point tmp = curA; curA = curB; curB = tmp;
                    if (samplePrevious) {
                        Point oldTmp = prevA; prevA = prevB; prevB = oldTmp;
                    }
                }
            }
        }
    }

    private boolean reverse(NiagaraCpuRibbonData.Strip strip, Vec3 camera, Vec3 viewDirection) {
        int first = strip.sourceFirstRow(), last = strip.sourceLastRow();
        double start = viewDirection.x * (particles.simulationPosition(first, 0) - camera.x * 100)
                + viewDirection.z * (particles.simulationPosition(first, 1) - camera.z * 100)
                + viewDirection.y * (particles.simulationPosition(first, 2) - camera.y * 100);
        double end = viewDirection.x * (particles.simulationPosition(last, 0) - camera.x * 100)
                + viewDirection.z * (particles.simulationPosition(last, 1) - camera.z * 100)
                + viewDirection.y * (particles.simulationPosition(last, 2) - camera.y * 100);
        return start >= end && settings.drawDirection() == RibbonSettings.DrawDirection.BACK_TO_FRONT
                || start < end && settings.drawDirection() == RibbonSettings.DrawDirection.FRONT_TO_BACK;
    }

    public void clear() { generated.clear(); particles = null; snapshot = null; settings = null; }

    private void cacheAttributes(int extraSlots) {
        int count = particles.count(), required = Math.multiplyExact(count, ROW_STRIDE);
        if (attributes.length < required) attributes = new float[Math.max(required, Math.max(256 * ROW_STRIDE, Math.multiplyExact(attributes.length, 2)))];
        float[] attr = attributes;
        var customData = snapshot.definition().customData();
        boolean readVelocity = needVelocity;
        boolean readFacing = settings.shape().facing() != RibbonSettings.Facing.SCREEN && particles.hasRibbonFacing();
        boolean readTwist = particles.hasRibbonTwist(false);
        boolean readV0 = settings.uv0().vOverride() && particles.hasRibbonV(0);
        boolean readV1 = settings.uv1().vOverride() && particles.hasRibbonV(1);
        for (int row = 0; row < count; row++) {
            int base = row * ROW_STRIDE;
            attr[base] = particles.color(row, 0);
            attr[base + 1] = particles.color(row, 1);
            attr[base + 2] = particles.color(row, 2);
            attr[base + 3] = particles.color(row, 3);
            float normAge = particles.normalizedAge(row);
            float rand = particles.random(row);
            attr[base + PARTICLE] = particles.ribbonNormalizedAge(row);
            attr[base + PARTICLE + 1] = rand;
            attr[base + PARTICLE + 2] = particles.lifetime(row);
            attr[base + PARTICLE + 3] = particles.age(row);
            for (int channel = 0; channel < 4; channel++) {
                attr[base + DYNAMIC + channel] = particles.dynamicParameter(row, channel,
                        (float) customData.get(channel).sample(normAge, rand));
            }
            if (extraSlots != 0) {
                for (int slot = 1; slot < 4; slot++) {
                    boolean active = (extraSlots & (1 << slot)) != 0;
                    int slotBase = base + DYNAMIC + slot * 4;
                    for (int channel = 0; channel < 4; channel++) {
                        attr[slotBase + channel] = active ? particles.dynamicParameter(row, slot, channel) : 0;
                    }
                }
            }
            attr[base + U0] = particles.ribbonU(row, 0);
            attr[base + U1] = particles.ribbonU(row, 1);
            if (readV0) {
                attr[base + V0] = particles.ribbonV(row, 0, 0);
                attr[base + V0 + 1] = particles.ribbonV(row, 0, 1);
            }
            if (readV1) {
                attr[base + V1] = particles.ribbonV(row, 1, 0);
                attr[base + V1 + 1] = particles.ribbonV(row, 1, 1);
            }
            attr[base + UV_DISTANCE] = particles.ribbonUvDistanceSource(row);
            attr[base + WIDTH] = particles.ribbonWidthSource(row);
            if (readTwist) attr[base + TWIST] = particles.ribbonTwist(row);
            if (readFacing) {
                attr[base + FACING] = particles.ribbonFacing(row, 0);
                attr[base + FACING + 1] = particles.ribbonFacing(row, 1);
                attr[base + FACING + 2] = particles.ribbonFacing(row, 2);
            }
            if (readVelocity) {
                attr[base + VELOCITY] = particles.ribbonVelocity(row, 0);
                attr[base + VELOCITY + 1] = particles.ribbonVelocity(row, 1);
                attr[base + VELOCITY + 2] = particles.ribbonVelocity(row, 2);
            }
        }
    }

    private void sample(Point output, int firstPoint, int secondPoint, float alpha, boolean previous, NiagaraCpuRibbonData.Strip strip) {
        int rowA = generated.row(firstPoint), rowB = generated.row(secondPoint);
        float span = generated.distance(secondPoint) - generated.distance(firstPoint);
        float sq = alpha * alpha;
        float cube = sq * alpha;
        float wStartPos = (2f * cube - 3f * sq) + 1f;
        float wStartTan = span * ((cube - 2f * sq) + alpha);
        float wEndPos = -2f * cube + 3f * sq;
        float wEndTan = span * (cube - sq);
        for (int axis = 0; axis < 3; axis++) {
            float firstPosition = previous ? particles.previousSimulationPosition(rowA, axis) : particles.simulationPosition(rowA, axis);
            float secondPosition = previous ? particles.previousSimulationPosition(rowB, axis) : particles.simulationPosition(rowB, axis);
            float tA = generated.tangent(firstPoint, axis);
            float tB = generated.tangent(secondPoint, axis);
            output.simulation[axis] = ((wStartPos * firstPosition + wStartTan * tA) + wEndTan * tB) + wEndPos * secondPosition;
            output.direction[axis] = lerp(tA, tB, alpha);
        }
        component.sourceWorldPosition(output.world, output.simulation[0], output.simulation[1], output.simulation[2], local, previous);
        component.sourceTranslatedPosition(output.center, output.world);
        component.sourceRibbonDirection(output.direction, 0, output.direction[0], output.direction[1], output.direction[2], local, previous);
        normalize(output.direction);
        boolean custom = previous ? customFacingPrevious : customFacingCurrent;
        if (custom) {
            if (previous) {
                output.facing[0] = lerp(particles.previousRibbonFacing(rowA, 0), particles.previousRibbonFacing(rowB, 0), alpha);
                output.facing[1] = lerp(particles.previousRibbonFacing(rowA, 1), particles.previousRibbonFacing(rowB, 1), alpha);
                output.facing[2] = lerp(particles.previousRibbonFacing(rowA, 2), particles.previousRibbonFacing(rowB, 2), alpha);
            } else {
                output.facing[0] = attribute(rowA, rowB, FACING, alpha);
                output.facing[1] = attribute(rowA, rowB, FACING + 1, alpha);
                output.facing[2] = attribute(rowA, rowB, FACING + 2, alpha);
            }
            component.sourceRibbonDirection(output.facing, 0, output.facing[0], output.facing[1], output.facing[2], local, previous);
        } else {
            output.facing[0] = -output.center[0];
            output.facing[1] = -output.center[1];
            output.facing[2] = -output.center[2];
        }
        normalize(output.facing);
        cross(output.right, output.facing, output.direction);
        normalize(output.right);
        if (settings.shape().facing() == RibbonSettings.Facing.CUSTOM_SIDE_VECTOR) {
            for (int axis = 0; axis < 3; axis++) {
                float old = output.right[axis]; output.right[axis] = -output.facing[axis]; output.facing[axis] = old;
            }
        }
        if (previous ? hasTwistPrevious : hasTwistCurrent) {
            float twist = previous ? lerp(particles.previousRibbonTwist(rowA), particles.previousRibbonTwist(rowB), alpha)
                    : attribute(rowA, rowB, TWIST, alpha);
            float sine = (float)Math.sin(twist), cosine = (float)Math.cos(twist);
            for (int axis = 0; axis < 3; axis++) {
                float right = output.right[axis], facing = output.facing[axis];
                output.right[axis] = cosine * right + sine * facing;
                output.facing[axis] = -sine * right + cosine * facing;
            }
        }
        cross(output.up, output.direction, output.right);
        output.width = previous ? lerp(particles.previousRibbonWidthSource(rowA), particles.previousRibbonWidthSource(rowB), alpha)
                : attribute(rowA, rowB, WIDTH, alpha);
        if (previous) return;
        if (needVelocity) {
            output.velocity[0] = attribute(rowA, rowB, VELOCITY, alpha);
            output.velocity[1] = attribute(rowA, rowB, VELOCITY + 1, alpha);
            output.velocity[2] = attribute(rowA, rowB, VELOCITY + 2, alpha);
            component.sourceRibbonDirection(output.velocity, 0, output.velocity[0], output.velocity[1], output.velocity[2], local, false);
            if (needMotion) {
                float speedSquared = dot(output.velocity, output.velocity);
                if (speedSquared > 0) {
                    float inverse = 1f / (float)Math.sqrt(speedSquared), magnitude = 1f / inverse;
                    float factor = sourceFrameDeltaKnown ? magnitude * sourceFrameDelta : magnitude;
                    float signedFactor = sourceFrameDeltaKnown ? -factor : factor;
                    output.approximate[0] = (output.velocity[0] * inverse) * signedFactor;
                    output.approximate[1] = (output.velocity[1] * inverse) * signedFactor;
                    output.approximate[2] = (output.velocity[2] * inverse) * signedFactor;
                } else {
                    output.approximate[0] = output.approximate[1] = output.approximate[2] = 0f;
                }
                component.sourceRibbonDirection(output.approximate, 0, output.approximate[0], output.approximate[1], output.approximate[2], local, false);
                if (sourceFrameDeltaKnown) {
                    output.approximateWorld[0] = output.world[0];
                    output.approximateWorld[1] = output.world[1];
                    output.approximateWorld[2] = output.world[2];
                    output.approximateWorld[3] = output.world[3] + output.approximate[0];
                    output.approximateWorld[4] = output.world[4] + output.approximate[1];
                    output.approximateWorld[5] = output.world[5] + output.approximate[2];
                }
            }
        }
        int baseA = rowA * ROW_STRIDE, baseB = rowB * ROW_STRIDE;
        float[] attr = attributes;
        output.color[0] = lerp(attr[baseA], attr[baseB], alpha) * tintR;
        output.color[1] = lerp(attr[baseA + 1], attr[baseB + 1], alpha) * tintG;
        output.color[2] = lerp(attr[baseA + 2], attr[baseB + 2], alpha) * tintB;
        output.color[3] = lerp(attr[baseA + 3], attr[baseB + 3], alpha) * tintA;
        output.particle[0] = lerp(attr[baseA + PARTICLE], attr[baseB + PARTICLE], alpha);
        output.particle[1] = lerp(attr[baseA + PARTICLE + 1], attr[baseB + PARTICLE + 1], alpha);
        output.particle[2] = lerp(attr[baseA + PARTICLE + 2], attr[baseB + PARTICLE + 2], alpha);
        output.particle[3] = snapshotTime - lerp(attr[baseA + PARTICLE + 3], attr[baseB + PARTICLE + 3], alpha);
        int dynLimit = extraDynamicSlots == 0 ? 4 : 16;
        for (int channel = 0; channel < dynLimit; channel++) {
            output.dynamic[channel] = lerp(attr[baseA + DYNAMIC + channel], attr[baseB + DYNAMIC + channel], alpha);
        }
        output.u0 = u(settings.uv0(), strip.uv0(), rowA, rowB, firstPoint - strip.first(), alpha, firstPoint, secondPoint, 0);
        output.u1 = u(settings.uv1(), strip.uv1(), rowA, rowB, firstPoint - strip.first(), alpha, firstPoint, secondPoint, 1);
        if (hasV0Override) {
            output.vBounds[0] = lerp(attr[baseA + V0], attr[baseB + V0], alpha);
            output.vBounds[1] = lerp(attr[baseA + V0 + 1], attr[baseB + V0 + 1], alpha);
        }
        if (hasV1Override) {
            output.vBounds[2] = lerp(attr[baseA + V1], attr[baseB + V1], alpha);
            output.vBounds[3] = lerp(attr[baseA + V1 + 1], attr[baseB + V1 + 1], alpha);
        }
    }

    private float u(RibbonSettings.Uv settings, NiagaraCpuRibbonData.Uv uv, int rowA, int rowB, int raw, float alpha,
                     int firstPoint, int secondPoint, int channel) {
        if (uv.override()) return attribute(rowA, rowB, channel == 0 ? U0 : U1, alpha);
        float value = switch (settings.distribution()) {
            case UNIFORM -> (float)raw + alpha;
            case LENGTH, DISTANCE -> lerp(generated.distance(firstPoint), generated.distance(secondPoint), alpha);
            case DISTANCE_FROM_START -> attribute(rowA, rowB, UV_DISTANCE, alpha);
        };
        return (value * uv.distribution()) * uv.scale() + uv.offset();
    }

    private void write(EffectMesh output, Point first, Point second, Point oldFirst, Point oldSecond,
                       RibbonShapeGeometry.Vertex a, RibbonShapeGeometry.Vertex b, boolean alternateDiagonal) {
        corner(first, a, false, instance, 0); corner(second, a, false, instance, 3);
        corner(first, b, false, instance, 6); corner(second, b, false, instance, 9);
        instance[12] = first.u0; instance[13] = second.u0; instance[14] = first.u1; instance[15] = second.u1;
        instance[16] = uv0ScaleV; instance[17] = uv0OffsetV;
        instance[18] = uv1ScaleV; instance[19] = uv1OffsetV;
        attributes(first, instance, 20); attributes(second, instance, 32);
        instance[44] = dynamicMask | EffectMesh.RIBBON_EXPLICIT_CORNERS
                | (alternateDiagonal ? EffectMesh.RIBBON_ALTERNATE_DIAGONAL : 0);
        vertical(first, a.textureV(), b.textureV(), instance, 45);
        vertical(second, a.textureV(), b.textureV(), instance, 49);
        minecraft(first.center, .01f, instance, 53); minecraft(second.center, .01f, instance, 56);
        if (needExtra) {
            if (extraDynamicSlots != 0) {
                System.arraycopy(first.dynamic, 4, extra, 0, 12);
                System.arraycopy(second.dynamic, 4, extra, 12, 12);
            } else {
                Arrays.fill(extra, 0, 24, 0f);
            }
            if (needVelocity) {
                minecraft(first.velocity, 1, extra, 24); extra[27] = first.width;
                minecraft(second.velocity, 1, extra, 28); extra[31] = second.width;
            }
            if (needMotion) {
                boolean preparedPrevious = motionMode == 1 || sourceFrameDeltaKnown;
                if (preparedPrevious) {
                    Point start = motionMode == 1 ? oldFirst : first, end = motionMode == 1 ? oldSecond : second;
                    corner(start, a, true, extra, 32); corner(start, b, true, extra, 36);
                    corner(end, a, true, extra, 40); corner(end, b, true, extra, 44);
                }
                extra[35] = extra[43] = preparedPrevious ? 1 : motionMode; extra[39] = extra[47] = 0;
                minecraft(first.approximate, 1, extra, 48); minecraft(second.approximate, 1, extra, 52);
                extra[51] = extra[55] = 0;
            }
            if (needBasis) {
                int base = output.materialBasisOffset();
                basis(first, extra, base); basis(second, extra, base + 12);
                extra[base + 3] = settings.shape().usesGeometryNormals() ? 1 : 0;
                extra[base + 7] = settings.shape().flipNormalToView() ? 1 : 0;
                extra[base + 24] = a.normalX(); extra[base + 25] = a.normalY(); extra[base + 26] = b.normalX(); extra[base + 27] = b.normalY();
            }
        }
        output.appendInstance(instance, 0, extra, 0);
    }

    private void corner(Point point, RibbonShapeGeometry.Vertex shape, boolean previous, float[] target, int offset) {
        float sx = shape.x(), sy = shape.y(), w = point.width;
        float x = (point.right[0] * sx + point.up[0] * sy) * w;
        float y = (point.right[1] * sx + point.up[1] * sy) * w;
        float z = (point.right[2] * sx + point.up[2] * sy) * w;
        float[] world = previous && motionMode == 2 && sourceFrameDeltaKnown ? point.approximateWorld : point.world;
        component.sourceTranslatedPositionOffset(vertex, world, x, y, z);
        minecraft(vertex, .01f, target, offset);
    }

    private void vertical(Point point, float firstV, float secondV, float[] target, int offset) {
        if (!hasV0Override) {
            target[offset] = firstV; target[offset + 1] = secondV;
        } else {
            target[offset] = (1f - firstV * point.vBounds[0]) + firstV * point.vBounds[1];
            target[offset + 1] = (1f - secondV * point.vBounds[0]) + secondV * point.vBounds[1];
        }
        if (!hasV1Override) {
            target[offset + 2] = firstV; target[offset + 3] = secondV;
        } else {
            target[offset + 2] = (1f - firstV * point.vBounds[2]) + firstV * point.vBounds[3];
            target[offset + 3] = (1f - secondV * point.vBounds[2]) + secondV * point.vBounds[3];
        }
    }

    private static void attributes(Point point, float[] target, int offset) {
        System.arraycopy(point.color, 0, target, offset, 4);
        System.arraycopy(point.particle, 0, target, offset + 4, 4);
        System.arraycopy(point.dynamic, 0, target, offset + 8, 4);
    }

    private static void basis(Point point, float[] target, int offset) {
        minecraft(point.direction, 1, target, offset); target[offset + 3] = 0;
        minecraft(point.right, 1, target, offset + 4); target[offset + 7] = 0;
        minecraft(point.facing, 1, target, offset + 8); target[offset + 11] = 0;
    }

    private float attribute(int first, int second, int field, float alpha) {
        return lerp(attributes[first * ROW_STRIDE + field], attributes[second * ROW_STRIDE + field], alpha);
    }
    private static float lerp(float first, float second, float alpha) { return first + alpha * (second - first); }
    private static float dot(float[] first, float[] second) { return (first[0] * second[0] + first[1] * second[1]) + first[2] * second[2]; }
    private static void normalize(float[] value) {
        float square = dot(value, value);
        if (square > 0) {
            float inverse = 1f / (float)Math.sqrt(square);
            value[0] *= inverse; value[1] *= inverse; value[2] *= inverse;
        } else {
            value[0] = value[1] = value[2] = 0f;
        }
    }
    private static void cross(float[] target, float[] first, float[] second) {
        target[0] = first[1] * second[2] - first[2] * second[1];
        target[1] = first[2] * second[0] - first[0] * second[2];
        target[2] = first[0] * second[1] - first[1] * second[0];
    }
    private static void minecraft(float[] source, float scale, float[] target, int offset) {
        target[offset] = source[0] * scale; target[offset + 1] = source[2] * scale; target[offset + 2] = source[1] * scale;
    }
}
