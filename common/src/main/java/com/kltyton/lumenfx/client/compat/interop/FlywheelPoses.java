package com.kltyton.lumenfx.client.compat.interop;

import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.SocketTransform;
import com.kltyton.lumenfx.api.client.attachment.VfxModelAttachments;
import com.kltyton.lumenfx.client.compat.interop.OptionalBinding.Access;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Samples the public Flywheel instance pose, once, on the thread owning its visualization context. */
public final class FlywheelPoses {
    private record Api(Class<?> context, Access origin, Class<?> instance, Access pose) {}
    private static final OptionalBinding<Api> FLYWHEEL = new OptionalBinding<>("flywheel", () -> {
        Class<?> context = OptionalBinding.type("dev.engine_room.flywheel.api.visualization.VisualizationContext");
        Class<?> instance = OptionalBinding.type("dev.engine_room.flywheel.lib.instance.TransformedInstance");
        return new Api(context, OptionalBinding.method(context, "renderOrigin"),
                instance, OptionalBinding.field(instance, "pose"));
    });

    private FlywheelPoses() {}

    public static @Nullable SocketTransform sample(Object context, Object instance, Matrix4fc attachment) {
        return sample(context, instance, null, attachment);
    }

    public static @Nullable SocketTransform sample(Object context, Object instance,
            @Nullable Matrix4fc embedding, Matrix4fc attachment) {
        Api api = FLYWHEEL.get();
        if (api == null || !api.context.isInstance(context) || !api.instance.isInstance(instance)) return null;
        try {
            Vec3i offset = (Vec3i) api.origin.read(context);
            Matrix4fc pose = (Matrix4fc) api.pose.read(instance);
            Vec3 origin = new Vec3(offset.getX(), offset.getY(), offset.getZ());
            return compose(origin, embedding, pose, attachment);
        } catch (RuntimeException | LinkageError ex) {
            FLYWHEEL.failed(ex);
            return null;
        }
    }

    static @Nullable SocketTransform compose(Vec3 origin, @Nullable Matrix4fc embedding,
            Matrix4fc pose, Matrix4fc attachment) {
        Matrix4f local = embedding == null ? new Matrix4f(pose) : new Matrix4f(embedding).mul(pose);
        return VfxModelAttachments.fromMatrix(local.mul(attachment), origin, null);
    }
}
