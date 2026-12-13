package com.kltyton.lumenfx.client.render;

import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import com.kltyton.lumenfx.effect.render.SpriteCutout;
import com.kltyton.lumenfx.effect.render.material.MaterialParametersOverride;
import com.kltyton.lumenfx.effect.render.mesh.MeshBatchGeometry;
import com.kltyton.lumenfx.effect.unity.UnityRendererBinding;
import org.jspecify.annotations.Nullable;
import java.util.Arrays;
import net.minecraft.world.phys.Vec3;

/** Frame-owned instance stream, refilled after its owning batch has been uploaded. */
public final class EffectMesh {
    public static final int RIBBON_EXPLICIT_CORNERS = 1 << 16;
    public static final int RIBBON_ALTERNATE_DIAGONAL = 1 << 17;
    public enum Kind {
        SPRITE(48), RIBBON(59), MESH(35);
        private final int stride;
        Kind(int stride) { this.stride = stride; }
        public int floatsPerInstance() { return stride; }
    }

    public record Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                      SpriteCoverage coverage, boolean disableCull, @Nullable SpriteCutout cutout,
                      @Nullable MeshBatchGeometry mesh, boolean particleMotion, boolean componentVelocity,
                      boolean receivesDecals, int drawRun) {
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                   SpriteCoverage coverage, boolean disableCull, @Nullable SpriteCutout cutout,
                   @Nullable MeshBatchGeometry mesh, boolean particleMotion, boolean componentVelocity, boolean receivesDecals) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, disableCull, cutout, mesh,
                    particleMotion, componentVelocity, receivesDecals, 0);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                   SpriteCoverage coverage, boolean disableCull, @Nullable SpriteCutout cutout,
                   @Nullable MeshBatchGeometry mesh, boolean particleMotion, boolean componentVelocity) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, disableCull, cutout, mesh, particleMotion, componentVelocity, true);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                   SpriteCoverage coverage, boolean disableCull, @Nullable SpriteCutout cutout,
                   @Nullable MeshBatchGeometry mesh, boolean particleMotion) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, disableCull, cutout, mesh, particleMotion, true);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                   SpriteCoverage coverage, boolean disableCull, @Nullable SpriteCutout cutout, @Nullable MeshBatchGeometry mesh) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, disableCull, cutout, mesh, false);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                   SpriteCoverage coverage, boolean disableCull, @Nullable SpriteCutout cutout) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, disableCull, cutout, null);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive,
                   SpriteCoverage coverage, boolean disableCull) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, disableCull, null);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive, SpriteCoverage coverage) {
            this(material, kind, widthSegments, sortOrder, primitive, coverage, false);
        }
        public Key(MaterialDefinition material, Kind kind, int widthSegments, int sortOrder, long primitive) {
            this(material, kind, widthSegments, sortOrder, primitive, SpriteCoverage.DISABLED, false);
        }
    }
    private static final float[] EMPTY = new float[0];

    private Key key;
    private float[] values = EMPTY;
    private float[] extraValues = EMPTY;
    private int size;
    private double depth;
    private float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
    private float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
    private boolean hasBounds;
    private Vec3 actorPosition = Vec3.ZERO;
    private double macroUVRadius;
    private boolean visited;
    private boolean firstPerson;
    private boolean niagaraRenderer;
    private @Nullable UnityRendererBinding unityRenderer;
    private long unityInstanceId;
    private boolean directionalRibbonBasis;
    private com.kltyton.lumenfx.client.render.mesh.scene.@Nullable MeshEmitterSceneData emitterScene;
    /** Opaque ownership token restricting {@link EffectMesh} unfreeze to the snapshot that froze it (C03). */
    public static final class FreezeToken {
        private FreezeToken() { }
    }

    public static FreezeToken newFreezeToken() {
        return new FreezeToken();
    }

    private com.kltyton.lumenfx.client.render.scene.material.@Nullable MaterialPrimitiveFrame materialPrimitive;
    private @Nullable MaterialParametersOverride materialParameters;
    private volatile @Nullable FreezeToken freezeOwner;

    EffectMesh(Key key) {
        this.key = key;
    }

    public boolean isFrozen() { return freezeOwner != null; }

    public void freeze(FreezeToken owner) {
        java.util.Objects.requireNonNull(owner, "owner");
        FreezeToken current = this.freezeOwner;
        if (current != null && current != owner) {
            throw new IllegalStateException("EffectMesh is already frozen by another snapshot owner");
        }
        this.freezeOwner = owner;
    }

    public void unfreeze(FreezeToken owner) {
        java.util.Objects.requireNonNull(owner, "owner");
        FreezeToken current = this.freezeOwner;
        if (current == null) return;
        if (current != owner) {
            throw new IllegalStateException("Cannot unfreeze EffectMesh without matching FreezeToken owner");
        }
        this.freezeOwner = null;
    }

    private void checkMutable() {
        if (freezeOwner != null) {
            throw new IllegalStateException("EffectMesh is frozen while owned by an extracted frame snapshot");
        }
    }

    public Key key() { return key; }
    public MaterialDefinition material() { return key.material(); }
    public Kind kind() { return key.kind(); }
    public int widthSegments() { return key.widthSegments(); }
    public int instanceCount() { return size / key.kind().floatsPerInstance(); }
    public int verticesPerInstance() { return key.kind() == Kind.SPRITE
            ? key.cutout() == null ? 6 : key.cutout().indexCount()
            : key.kind() == Kind.MESH ? key.mesh().geometry().sections().get(key.mesh().section()).indexCount() : key.widthSegments() * 6; }
    public int byteSize() { return Math.multiplyExact(size, Float.BYTES); }
    public double depth() { return depth; }
    public Vec3 actorPosition() { return actorPosition; }
    public double macroUVRadius() { return macroUVRadius; }
    public boolean firstPerson() { return firstPerson; }
    public void firstPerson(boolean value) { checkMutable(); firstPerson = value; }
    boolean niagaraRenderer() { return niagaraRenderer; }
    void niagaraRenderer(boolean value) { checkMutable(); niagaraRenderer = value; }
    @Nullable UnityRendererBinding unityRenderer() { return unityRenderer; }
    void unityRenderer(@Nullable UnityRendererBinding value) { checkMutable(); unityRenderer = value; }
    long unityInstanceId() { return unityInstanceId; }
    void unityInstanceId(long value) { checkMutable(); unityInstanceId = value; }
    public com.kltyton.lumenfx.client.render.mesh.scene.@Nullable MeshEmitterSceneData emitterScene() { return emitterScene; }
    public void emitterScene(com.kltyton.lumenfx.client.render.mesh.scene.@Nullable MeshEmitterSceneData value) { checkMutable(); emitterScene = value; }
    public com.kltyton.lumenfx.client.render.scene.material.@Nullable MaterialPrimitiveFrame materialPrimitive() { return materialPrimitive; }
    public void materialPrimitive(com.kltyton.lumenfx.client.render.scene.material.@Nullable MaterialPrimitiveFrame frame) { checkMutable(); materialPrimitive = frame; }
    public @Nullable MaterialParametersOverride materialParameters() { return materialParameters; }
    public void materialParameters(@Nullable MaterialParametersOverride value) { checkMutable(); materialParameters = value; }
    void macroUV(Vec3 position, double radius) { checkMutable(); actorPosition = position; macroUVRadius = radius; }
    void depth(double value) { checkMutable(); depth = value; }
    int floatCount() { return size; }
    float[] values() { checkMutable(); return values; }
    float[] extraValues() { checkMutable(); return extraValues; }

    /** Read-only view of packed vertex/instance floats safe to inspect while frozen (C03). */
    public java.nio.FloatBuffer readOnlyValues() {
        return java.nio.FloatBuffer.wrap(values, 0, size).asReadOnlyBuffer();
    }

    /** Read-only view of packed extra floats safe to inspect while frozen (C03). */
    public java.nio.FloatBuffer readOnlyExtraValues() {
        return java.nio.FloatBuffer.wrap(extraValues, 0, extraFloatCount()).asReadOnlyBuffer();
    }

    /** Zero-copy read-only GPU staging copy safe to invoke on frozen meshes without exposing mutable arrays. */
    void copyValuesTo(com.kltyton.lumenfx.compat.LumenOffHeapCopy.Target destination,
                      int srcFloatOffset, long dstByteOffset, int floatCount) {
        destination.copyFloats(values, srcFloatOffset, dstByteOffset, floatCount);
    }

    /** Zero-copy read-only GPU staging copy for extra instance floats safe to invoke on frozen meshes. */
    void copyExtraValuesTo(com.kltyton.lumenfx.compat.LumenOffHeapCopy.Target destination,
                           int srcFloatOffset, long dstByteOffset, int floatCount) {
        destination.copyFloats(extraValues, srcFloatOffset, dstByteOffset, floatCount);
    }
    public int materialBasisOffset() { return key.kind() == Kind.MESH ? 40 : key.particleMotion() ? key.kind() == Kind.SPRITE ? 32 : 56
            : key.kind() != Kind.RIBBON ? 12 : key.material().ribbonParticleData() ? 32 : 24; }
    boolean directionalRibbonBasis() { return directionalRibbonBasis; }
    void directionalRibbonBasis(boolean value) { checkMutable(); directionalRibbonBasis = value; }
    public boolean needsMaterialBasis() { return key.kind() == Kind.RIBBON && (directionalRibbonBasis || key.material().usesVertexBasis()); }
    public int extraFloatsPerInstance() { return materialBasisOffset() + (needsMaterialBasis() ? 28 : 0); }
    boolean needsExtra() { return key.kind() == Kind.MESH || key.particleMotion() || (key.material().dynamicSlots() & 14) != 0 || key.kind() == Kind.RIBBON && (key.material().ribbonParticleData() || needsMaterialBasis()); }
    int extraFloatCount() { return needsExtra() ? instanceCount() * extraFloatsPerInstance() : 0; }

    void reset() {
        checkMutable();
        size = 0; visited = false; materialPrimitive = null; materialParameters = null; firstPerson = false; niagaraRenderer = false;
        unityRenderer = null; unityInstanceId = 0; directionalRibbonBasis = false; emitterScene = null;
        minX = minY = minZ = Float.POSITIVE_INFINITY;
        maxX = maxY = maxZ = Float.NEGATIVE_INFINITY;
        hasBounds = false;
    }

    void reuse(Key nextKey) {
        checkMutable();
        this.key = nextKey;
        reset();
    }

    public boolean hasBounds() { return hasBounds; }
    public Vec3 boundsCenter() {
        return hasBounds
                ? new Vec3(0.5 * (minX + maxX), 0.5 * (minY + maxY), 0.5 * (minZ + maxZ))
                : actorPosition;
    }

    /**
     * Returns the squared distance from the camera origin {@code (0, 0, 0)} to this mesh's
     * camera-relative bounding box (0 when unbounded or when the camera lies inside the bounds).
     */
    public double cameraDistanceSquared() {
        if (!hasBounds) return 0.0;
        double dx = 0.0 < minX ? minX : (0.0 > maxX ? -maxX : 0.0);
        double dy = 0.0 < minY ? minY : (0.0 > maxY ? -maxY : 0.0);
        double dz = 0.0 < minZ ? minZ : (0.0 > maxZ ? -maxZ : 0.0);
        return dx * dx + dy * dy + dz * dz;
    }
    float minX() { return minX; }
    float minY() { return minY; }
    float minZ() { return minZ; }
    float maxX() { return maxX; }
    float maxY() { return maxY; }
    float maxZ() { return maxZ; }

    void includePoint(float x, float y, float z) {
        if (x < minX) minX = x;
        if (y < minY) minY = y;
        if (z < minZ) minZ = z;
        if (x > maxX) maxX = x;
        if (y > maxY) maxY = y;
        if (z > maxZ) maxZ = z;
        hasBounds = true;
    }

    void includeSphere(float x, float y, float z, float radius) {
        float r = Math.abs(radius);
        float lx = x - r, ly = y - r, lz = z - r;
        float hx = x + r, hy = y + r, hz = z + r;
        if (lx < minX) minX = lx;
        if (ly < minY) minY = ly;
        if (lz < minZ) minZ = lz;
        if (hx > maxX) maxX = hx;
        if (hy > maxY) maxY = hy;
        if (hz > maxZ) maxZ = hz;
        hasBounds = true;
    }

    void visit() { checkMutable(); visited = true; }
    boolean visited() { return visited; }

    int appendInstance() {
        checkMutable();
        int stride = key.kind().floatsPerInstance();
        int initialInstances = key.drawRun() == 0 ? 256 : 1;
        int next = Math.addExact(size, stride);
        if (values.length < next) {
            int capacity = values.length == 0 ? Math.multiplyExact(stride, initialInstances) : Math.multiplyExact(values.length, 2);
            values = Arrays.copyOf(values, Math.max(next, capacity));
        }
        int start = size;
        size = next;
        if (needsExtra()) {
            int required = Math.multiplyExact(instanceCount(), extraFloatsPerInstance());
            if (extraValues.length < required)
                extraValues = Arrays.copyOf(extraValues, Math.max(required,
                        Math.max(extraFloatsPerInstance() * initialInstances, extraValues.length * 2)));
        }
        return start;
    }

    public void appendInstance(float[] instance, int instanceOffset, float[] extra, int extraOffset) {
        int count = key.kind().floatsPerInstance();
        int extraCount = needsExtra() ? extraFloatsPerInstance() : 0;
        java.util.Objects.checkFromIndexSize(instanceOffset, count, instance.length);
        java.util.Objects.checkFromIndexSize(extraOffset, extraCount, extra.length);
        int start = appendInstance();
        System.arraycopy(instance, instanceOffset, values, start, count);
        if (extraCount != 0) System.arraycopy(extra, extraOffset, extraValues, (instanceCount() - 1) * extraCount, extraCount);
        recordBoundsFromArray(instance, instanceOffset);
    }

    private void recordBoundsFromArray(float[] instance, int off) {
        Kind kind = key.kind();
        if (kind == Kind.RIBBON) {
            int control = (int) instance[off + 44];
            if ((control & RIBBON_EXPLICIT_CORNERS) != 0) {
                includePoint(instance[off], instance[off + 1], instance[off + 2]);
                includePoint(instance[off + 3], instance[off + 4], instance[off + 5]);
                includePoint(instance[off + 6], instance[off + 7], instance[off + 8]);
                includePoint(instance[off + 9], instance[off + 10], instance[off + 11]);
            } else {
                float ax = instance[off], ay = instance[off + 1], az = instance[off + 2];
                float bx = instance[off + 3], by = instance[off + 4], bz = instance[off + 5];
                float ox = Math.abs(instance[off + 6]), oy = Math.abs(instance[off + 7]), oz = Math.abs(instance[off + 8]);
                float px = Math.abs(instance[off + 9]), py = Math.abs(instance[off + 10]), pz = Math.abs(instance[off + 11]);
                includePoint(ax - ox, ay - oy, az - oz);
                includePoint(ax + ox, ay + oy, az + oz);
                includePoint(bx - px, by - py, bz - pz);
                includePoint(bx + px, by + py, bz + pz);
            }
        } else if (kind == Kind.SPRITE) {
            float maxDim = Math.max(Math.abs(instance[off + 3]), Math.abs(instance[off + 4]));
            includeSphere(instance[off], instance[off + 1], instance[off + 2], maxDim * 1.5f);
        }
    }

    public void appendInstance(float[] instance, float[] extra) {
        boolean legacyRibbon = key.kind() == Kind.RIBBON && instance.length == 53;
        boolean uniformMesh = key.kind() == Kind.MESH && extra.length == 36;
        if (!legacyRibbon && instance.length != key.kind().floatsPerInstance()
                || needsExtra() && extra.length != extraFloatsPerInstance() && !uniformMesh)
            throw new IllegalArgumentException("Instance stream layout disagrees with its material/geometry");
        int start = appendInstance();
        System.arraycopy(instance, 0, values, start, instance.length);
        if (legacyRibbon) System.arraycopy(instance, 0, values, start + 53, 6);
        if (needsExtra()) {
            int destination = (instanceCount() - 1) * extraFloatsPerInstance();
            System.arraycopy(extra, 0, extraValues, destination, extra.length);
            if (uniformMesh) {
                extraValues[destination + 36] = extraValues[destination + 37] = instance[30];
                extraValues[destination + 38] = extraValues[destination + 39] = extra[31];
            }
        }
    }
}
