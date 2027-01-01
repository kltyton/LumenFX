package com.kltyton.lumenfx.client.compat.interop;

import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.field;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.method;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.type;

import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.SocketTransform;
import com.kltyton.lumenfx.api.client.attachment.VfxModelAttachments;
import com.kltyton.lumenfx.client.compat.interop.OptionalBinding.Access;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/** Lazy, namespaced fallback after host-provided final transforms. Reads only already loaded avatars. */
public final class PlayerModelSockets {
    private PlayerModelSockets() {}

    public static @Nullable SocketTransform sample(Entity entity, String name, float partialTick) {
        if (name.length() > 1024 || !(entity instanceof Player player)
                || !(name.startsWith("figura:") || name.startsWith("cpm:"))) return null;
        if (!Minecraft.getInstance().isSameThread() || IrisSurfaceCompat.isRenderingShadowPass()) return null;
        Vec3 actor = new Vec3(Mth.lerp(partialTick, player.xo, player.getX()),
                Mth.lerp(partialTick, player.yo, player.getY()), Mth.lerp(partialTick, player.zo, player.getZ()));
        if (name.startsWith("figura:")) {
            Figura api = Figura.API.get();
            if (api == null) return null;
            try {
                return api.sample(player.getUUID(), name.substring(7), actor);
            } catch (RuntimeException | LinkageError ex) {
                Figura.API.failed(ex);
                return null;
            }
        }
        int id;
        try {
            id = Integer.parseInt(name, 4, name.length(), 10);
        } catch (NumberFormatException invalid) {
            return null;
        }
        Cpm cpm = Cpm.API.get();
        if (id < 0 || cpm == null) return null;
        float yaw = Mth.rotLerp(partialTick, player.yBodyRotO, player.yBodyRot);
        Matrix4f model = new Matrix4f().rotateY((float) Math.toRadians(180.0 - yaw))
                .scale(-1, -1, 1).translate(0, -1.501f, 0);
        return sampleCpm(cpm, player, id, actor, model);
    }

    public static @Nullable SocketTransform sampleCpm(Player player, int id, Vec3 actor, Matrix4fc root) {
        if (id < 0 || !root.isFinite() || !Minecraft.getInstance().isSameThread()
                || IrisSurfaceCompat.isRenderingShadowPass()) return null;
        Cpm api = Cpm.API.get();
        if (api == null) return null;
        return sampleCpm(api, player, id, actor, new Matrix4f(root));
    }

    private static @Nullable SocketTransform sampleCpm(Cpm api, Player player, int id, Vec3 actor, Matrix4f model) {
        try {
            return api.sample(player.getGameProfile(), id, actor, model);
        } catch (RuntimeException | LinkageError ex) {
            Cpm.API.failed(ex);
            return null;
        }
    }

    private static final class Figura {
        static final OptionalBinding<Figura> API = new OptionalBinding<>("figura", Figura::new);
        final Class<?> part = type("org.figuramc.figura.model.FiguraModelPart");
        final Access avatar = method(type("org.figuramc.figura.avatar.AvatarManager"), "getLoadedAvatar", UUID.class);
        final Access renderer = field(type("org.figuramc.figura.avatar.Avatar"), "renderer");
        final Access root = field(type("org.figuramc.figura.model.rendering.AvatarRenderer"), "root");
        final Access children = field(part, "children");
        final Access name = method(part, "getName");
        final Access visible = method(part, "getVisible");
        final Access world = method(part, "partToWorldMatrix");
        final Access convert = method(type("org.figuramc.figura.math.matrix.FiguraMat4"), "toMatrix4f");

        Figura() throws ReflectiveOperationException {}

        @Nullable SocketTransform sample(UUID owner, String path, Vec3 actor) {
            Object loaded = avatar.read(owner);
            Object model = loaded == null ? null : renderer.read(loaded);
            Object current = model == null ? null : root.read(model);
            int start = 0;
            for (int depth = 0; depth < 64 && current != null && (boolean) visible.read(current); depth++) {
                if (start >= path.length()) {
                    Object absolute = world.read(current);
                    if (absolute == null) return null;
                    Matrix4f transform = (Matrix4f) convert.read(absolute);
                    return VfxModelAttachments.fromMatrix(transform, Vec3.ZERO, actor);
                }
                int end = path.indexOf('/', start);
                if (end < 0) end = path.length();
                if (start == end) return null;
                String key = path.substring(start, end);
                Object found = null;
                for (Object child : (List<?>) children.read(current)) {
                    if (key.equals(name.read(child))) {
                        if (found != null) return null;
                        found = child;
                    }
                }
                current = found;
                start = end + 1;
            }
            return null;
        }
    }

    private static final class Cpm {
        static final OptionalBinding<Cpm> API = new OptionalBinding<>("cpm", Cpm::new);
        final Class<?> client = type("com.tom.cpm.shared.MinecraftClientAccess");
        final Class<?> cube = type("com.tom.cpm.shared.model.RenderedCube");
        final Class<?> vec = type("com.tom.cpl.math.Vec3f");
        final Class<?> quat = type("com.tom.cpl.math.Quaternion");
        final Access instance = method(client, "get");
        final Access loader = method(client, "getDefinitionLoader");
        final Access player = method(type("com.tom.cpm.shared.definition.ModelDefinitionLoader"),
                "getLoadedPlayer", Object.class);
        final Access model = method(type("com.tom.cpm.shared.config.Player"), "getModelDefinition");
        final Access element = method(type("com.tom.cpm.shared.definition.ModelDefinition"), "getElementById", int.class);
        final Access parent = method(cube, "getParent");
        final Access visible = method(cube, "isVisible");
        final Access hidden = method(cube, "isHidden");
        final Access position = method(cube, "getTransformPosition");
        final Access rotation = method(cube, "getTransformRotation");
        final Access scale = method(cube, "getRenderScale");
        final Access asQ = method(type("com.tom.cpl.math.Rotation"), "asQ");
        final Access x = field(vec, "x"), y = field(vec, "y"), z = field(vec, "z");
        final Access qx = method(quat, "getX"), qy = method(quat, "getY");
        final Access qz = method(quat, "getZ"), qw = method(quat, "getW");

        Cpm() throws ReflectiveOperationException {}

        @Nullable SocketTransform sample(Object profile, int id, Vec3 actor, Matrix4f pose) {
            Object access = instance.read();
            Object definitions = access == null ? null : loader.read(access);
            Object owner = definitions == null ? null : player.read(definitions, profile);
            Object definition = owner == null ? null : model.read(owner);
            Object target = definition == null ? null : element.read(definition, id);
            if (target == null || !append(target, pose, 0)) return null;
            return VfxModelAttachments.fromMatrix(pose, actor, actor);
        }

        boolean append(Object target, Matrix4f pose, int depth) {
            if (depth >= 64 || !(boolean) visible.read(target) || (boolean) hidden.read(target)) return false;
            Object above = parent.read(target);
            if (above != null && !append(above, pose, depth + 1)) return false;
            Object p = position.read(target);
            Object q = asQ.read(rotation.read(target));
            Object s = scale.read(target);
            pose.translate((float) x.read(p) / 16, (float) y.read(p) / 16, (float) z.read(p) / 16);
            pose.rotate(new Quaternionf((float) qx.read(q), (float) qy.read(q), (float) qz.read(q), (float) qw.read(q)));
            if (s != null) pose.scale((float) x.read(s), (float) y.read(s), (float) z.read(s));
            return true;
        }
    }
}
