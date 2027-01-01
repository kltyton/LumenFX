package com.kltyton.lumenfx.api.client.attachment;

import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.SocketTransform;
import com.kltyton.lumenfx.client.compat.interop.FlywheelPoses;
import com.kltyton.lumenfx.client.compat.interop.ModelTextures;
import com.kltyton.lumenfx.client.compat.interop.PlayerModelSockets;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import com.kltyton.lumenfx.client.surface.adapter.mixin.ModelPartSurfaceAccess;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** Sample during the owning model's main pass, after animation. Never supply a view or shadow matrix. */
public final class VfxModelAttachments {
    private VfxModelAttachments() {}

    /** Top-level visualization context, not an embedded local space. Does not retain the instance. */
    public static @Nullable SocketTransform sampleFlywheel(Object context, Object instance, Matrix4fc attachment) {
        return FlywheelPoses.sample(context, instance, attachment);
    }

    /** Parent pose is relative to the top-level render origin. Matrices are never retained or mutated. */
    public static @Nullable SocketTransform sampleFlywheel(Object topContext, Object instance,
            Matrix4fc embeddingToOrigin, Matrix4fc attachment) {
        return FlywheelPoses.sample(topContext, instance, embeddingToOrigin, attachment);
    }

    /** Replace the standard body transform for mounted, sleeping or custom animated roots. */
    public static @Nullable SocketTransform sampleCpm(Player player, int elementId, Vec3 actorOrigin,
            Matrix4fc rootParentToActor) {
        return PlayerModelSockets.sampleCpm(player, elementId, actorOrigin, rootParentToActor);
    }

    public record Part(SocketTransform socket, @Nullable Identifier texture) {}

    /** Walk child keys or EMF custom IDs relative to the supplied root. A hidden ancestor hides the socket. */
    public static @Nullable Part samplePart(ModelPart root, String path, Matrix4fc rootParentToActor,
            Vec3 actor, @Nullable Identifier texture) {
        if (IrisSurfaceCompat.isRenderingShadowPass() || path.length() > 1024) return null;
        PoseStack pose = new PoseStack();
        ModelPart part = root;
        int start = 0;
        for (int depth = 0; depth < 64 && part != null && part.visible; depth++) {
            part.translateAndRotate(pose);
            Identifier selected = ModelTextures.override(part);
            if (selected != null) texture = selected;
            if (start >= path.length()) {
                SocketTransform socket = fromMatrix(new Matrix4f(rootParentToActor).mul(pose.last().pose()), actor, actor);
                return socket == null ? null : new Part(socket, texture);
            }
            int end = path.indexOf('/', start);
            if (end < 0) end = path.length();
            if (end == start) return null;
            String name = path.substring(start, end);
            Map<String, ModelPart> children = ((ModelPartSurfaceAccess) (Object) part).lumenfx$getChildren();
            part = children.get(name);
            if (part == null) {
                for (ModelPart child : children.values()) {
                    if (name.equals(ModelTextures.partName(child))) {
                        if (part != null) return null;
                        part = child;
                    }
                }
            }
            start = end + 1;
        }
        return null;
    }

    /** Maintain double-precision origin and signed handedness. Remove shear before constructing rotation. */
    public static @Nullable SocketTransform fromMatrix(Matrix4fc matrix, Vec3 origin, @Nullable Vec3 actor) {
        if (!matrix.isFinite()) return null;
        Vector3f x = matrix.getColumn(0, new Vector3f());
        Vector3f y = matrix.getColumn(1, new Vector3f());
        Vector3f z = matrix.getColumn(2, new Vector3f());
        float sx = x.length();
        if (!(sx > 1e-7f)) return null;
        x.div(sx);
        y.fma(-x.dot(y), x);
        float sy = y.length();
        if (!(sy > 1e-7f)) return null;
        y.div(sy);
        Vector3f normal = x.cross(y, new Vector3f());
        float sz = normal.dot(z);
        if (!(Math.abs(sz) > 1e-7f) || !Float.isFinite(sx + sy + Math.abs(sz))) return null;
        Quaternionf orientation = new Quaternionf().setFromNormalized(new Matrix3f(x, y, normal));
        Vec3 position = origin.add(matrix.m30(), matrix.m31(), matrix.m32());
        return new SocketTransform(position, orientation, sx, sy, sz, actor);
    }
}
