package com.kltyton.lumenfx.api.client.geometry.capture;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.client.surface.capture.PosedModelTopology;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Opt-in snapshot of vanilla or modded ModelPart trees. Bind once per baked model and
 * sample on its owner thread, after animation setup and before another entity reuses the
 * model. Rebind after a resource reload or topology/UV change. A binding holds the model
 * parts, but its produced surfaces are immutable and safe to publish independently.
 *
 * <pre>{@code
 * var arm = ModelPartCapture.bind(root, p -> p.equals("/right_arm") || p.startsWith("/right_arm/"));
 * // In the host's posed-model callback:
 * var surface = ParticleSurface.builder().texture(width, height, skinArgb);
 * if (arm.appendTo(surface, ModelPartCapture.upright(), 0xffffffff) != 0) {
 *     var snapshot = surface.build();
 * }
 * }</pre>
 *
 * No draw submission, camera matrix, entity lookup or model mutation is involved.
 * Custom renderers with GPU-only deformation should submit their posed triangles to
 * {@link ParticleSurface.Builder} instead.
 */
public final class ModelPartCapture {
    private final PosedModelTopology topology;

    private ModelPartCapture(PosedModelTopology topology) {
        this.topology = topology;
    }

    public static ModelPartCapture bind(ModelPart root) {
        return bind(root, path -> true);
    }

    /**
     * Select cube-bearing parts by vanilla visitor path ({@code ""} for root, e.g.
     * {@code "/body/arm"} for a descendant). Ancestors still contribute pose and visibility.
     * The predicate runs only at bind time. Slash is reserved as the hierarchy separator.
     * Bindings support 4096 parts including ancestors and 32768 triangles including hidden
     * variants. Each active pose must fit the particle surface builder's 16384-triangle limit.
     */
    public static ModelPartCapture bind(ModelPart root, Predicate<String> parts) {
        return new ModelPartCapture(new PosedModelTopology(
                Objects.requireNonNull(root), Objects.requireNonNull(parts)));
    }

    /** Bound cube-bearing parts, including those hidden in the current animation. */
    public Set<String> paths() {
        return topology.paths();
    }

    /**
     * Default living-model basis before world yaw, at the feet in Y-up blocks.
     * Supply a custom model-to-emitter matrix for other origins, renderer offsets or body yaw.
     */
    public static Matrix4f upright() {
        return new Matrix4f().scale(-1, -1, 1).translate(0, -1.5f, 0);
    }

    public Optional<ParticleSurface> capture() {
        return capture(upright(), -1);
    }

    /** Returns empty for hidden, transparent or fully collapsed selections. */
    public Optional<ParticleSurface> capture(Matrix4fc modelToEmitter, int tintArgb) {
        var builder = ParticleSurface.builder();
        return appendTo(builder, modelToEmitter, tintArgb) == 0
                ? Optional.empty() : Optional.of(builder.build());
    }

    /**
     * Append current posed triangles and normalized texture UVs. The supplied matrix maps
     * model-space blocks to emitter-local blocks; cube pixels are already divided by 16.
     * Use one builder per texture or atlas. Returns the number of non-degenerate triangles added.
     */
    public int appendTo(ParticleSurface.Builder builder, Matrix4fc modelToEmitter, int tintArgb) {
        return topology.appendTo(Objects.requireNonNull(builder), Objects.requireNonNull(modelToEmitter), tintArgb);
    }
}
