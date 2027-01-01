import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.reflect.AccessFlag;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.zip.ZipFile;

/** Offline public ABI probe. Pass third-party jars, including extracted nested Flywheel jars, as arguments.
 * Uses only Java 25 class-file metadata. Never executes the input or requires a running Minecraft client. */
public final class CheckPublicApi {
    private final ZipFile jar;
    private int checked;

    private CheckPublicApi(ZipFile jar) { this.jar = jar; }

    private ClassModel find(String name) throws IOException {
        var entry = jar.getEntry(name.replace('.', '/') + ".class");
        if (entry == null) return null;
        try (var stream = jar.getInputStream(entry)) {
            return ClassFile.of().parse(stream.readAllBytes());
        }
    }

    private void expect(String name, String... members) throws IOException {
        ClassModel type = find(name);
        if (type == null || !type.flags().has(AccessFlag.PUBLIC)) throw new IOException("Missing public class " + name);
        var declarations = new ArrayList<String>();
        for (var field : type.fields()) if (field.flags().has(AccessFlag.PUBLIC))
            declarations.add((field.flags().has(AccessFlag.STATIC) ? "+" : "") + field.fieldName() + ":" + field.fieldType());
        for (MethodModel method : type.methods()) if (method.flags().has(AccessFlag.PUBLIC))
            declarations.add((method.flags().has(AccessFlag.STATIC) ? "+" : "") + method.methodName() + method.methodType());
        for (String member : members) {
            if (declarations.stream().noneMatch(m -> member.endsWith("*")
                    ? m.startsWith(member.substring(0, member.length() - 1)) : m.equals(member))) {
                throw new IOException(name + " missing " + member);
            }
            checked++;
        }
    }

    private void check() throws IOException {
        String etf = "traben.entity_texture_features.ETFApi";
        if (find(etf) != null) {
            String args = "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/Identifier;";
            if (find(etf).methods().stream().anyMatch(m -> m.methodType().stringValue().contains("net/minecraft/class_1297;")))
                args = "(Lnet/minecraft/class_1297;Lnet/minecraft/class_2960;)Lnet/minecraft/class_2960;";
            else if (find(etf).methods().stream().anyMatch(m -> m.methodType().stringValue().contains("resources/ResourceLocation;")))
                args = args.replace("Identifier", "ResourceLocation");
            expect(etf, "+getCurrentETFVariantTextureOfEntity" + args, "+getCurrentETFEmissiveTextureOfEntityOrNull" + args);
        }
        String emf = "traben.entity_model_features.models.parts.EMFModelPart";
        if (find(emf) != null) {
            expect(emf, "textureOverride:Lnet/minecraft/*");
            expect(emf + "Custom", "id:Ljava/lang/String;");
        }
        String cpm = "com.tom.cpm.shared.";
        if (find(cpm + "MinecraftClientAccess") != null) {
            expect(cpm + "MinecraftClientAccess", "+get()Lcom/tom/cpm/shared/MinecraftClientAccess;", "getDefinitionLoader()*");
            expect(cpm + "definition.ModelDefinitionLoader", "getLoadedPlayer(Ljava/lang/Object;)Lcom/tom/cpm/shared/config/Player;");
            expect(cpm + "config.Player", "getModelDefinition()Lcom/tom/cpm/shared/definition/ModelDefinition;");
            expect(cpm + "definition.ModelDefinition", "getElementById(I)Lcom/tom/cpm/shared/model/RenderedCube;");
            expect(cpm + "model.RenderedCube", "getParent()*", "isVisible()Z", "isHidden()Z",
                    "getTransformPosition()Lcom/tom/cpl/math/Vec3f;", "getTransformRotation()Lcom/tom/cpl/math/Rotation;",
                    "getRenderScale()Lcom/tom/cpl/math/Vec3f;");
            expect("com.tom.cpl.math.Rotation", "asQ()Lcom/tom/cpl/math/Quaternion;");
            expect("com.tom.cpl.math.Quaternion", "getX()F", "getY()F", "getZ()F", "getW()F");
            expect("com.tom.cpl.math.Vec3f", "x:F", "y:F", "z:F");
        }
        String figura = "org.figuramc.figura.";
        if (find(figura + "avatar.AvatarManager") != null) {
            expect(figura + "avatar.AvatarManager", "+getLoadedAvatar(Ljava/util/UUID;)Lorg/figuramc/figura/avatar/Avatar;");
            expect(figura + "avatar.Avatar", "renderer:Lorg/figuramc/figura/model/rendering/AvatarRenderer;");
            expect(figura + "model.rendering.AvatarRenderer", "root:Lorg/figuramc/figura/model/FiguraModelPart;");
            expect(figura + "model.FiguraModelPart", "children:Ljava/util/List;", "getName()Ljava/lang/String;",
                    "getVisible()Z", "partToWorldMatrix()Lorg/figuramc/figura/math/matrix/FiguraMat4;");
            expect(figura + "math.matrix.FiguraMat4", "toMatrix4f()Lorg/joml/Matrix4f;");
        }
        String create = "com.simibubi.create.content.contraptions.";
        if (find(create + "AbstractContraptionEntity") != null) {
            String list = "com.simibubi.create.foundation.collision.CollisionList";
            String vec = find(create + "AbstractContraptionEntity").methods().stream()
                    .anyMatch(m -> m.methodType().stringValue().contains("net/minecraft/class_243;"))
                    ? "Lnet/minecraft/class_243;" : "Lnet/minecraft/world/phys/Vec3;";
            expect(create + "AbstractContraptionEntity", "getContraption()Lcom/simibubi/create/content/contraptions/Contraption;",
                    "toGlobalVector(" + vec + "F)" + vec, "applyRotation(" + vec + "F)" + vec,
                    "getContactPointMotion(" + vec + ")" + vec);
            expect(create + "Contraption", "getBlocks()Ljava/util/Map;", find(list) == null
                    ? "getSimplifiedEntityColliders()Ljava/util/Optional;"
                    : "getSimplifiedEntityColliders()Lcom/simibubi/create/foundation/collision/CollisionList;");
            if (find(list) != null) expect(list, "size:I", "centerX:[D", "centerY:[D", "centerZ:[D",
                    "extentsX:[D", "extentsY:[D", "extentsZ:[D");
        }
        String wheel = "dev.engine_room.flywheel.";
        if (find(wheel + "api.visualization.VisualizationContext") != null) {
            expect(wheel + "api.visualization.VisualizationContext", "renderOrigin()Lnet/minecraft/*");
            expect(wheel + "lib.instance.TransformedInstance", "pose:Lorg/joml/Matrix4f;");
        }
        if (find("com.moulberry.flashback.Flashback") != null) {
            expect("com.moulberry.flashback.Flashback", "+getReplayServer()Lcom/moulberry/flashback/playback/ReplayServer;");
            expect("com.moulberry.flashback.playback.ReplayServer", "getPartialReplayTick()D", "replayPaused:Z");
        }
        String replay = "com.replaymod.replay.";
        if (find(replay + "ReplayModReplay") != null) {
            expect(replay + "ReplayModReplay", "+instance:Lcom/replaymod/replay/ReplayModReplay;",
                    "getReplayHandler()Lcom/replaymod/replay/ReplayHandler;");
            expect(replay + "ReplayHandler", "getReplaySender()Lcom/replaymod/replay/ReplaySender;");
            expect(replay + "ReplaySender", "currentTimeStamp()I", "paused()Z");
        }
        if (checked == 0) throw new IOException("No supported APIs in " + jar.getName());
    }

    public static void main(String[] arguments) throws IOException {
        if (arguments.length == 0) throw new IllegalArgumentException("Expected installed mod jar paths");
        for (String argument : arguments) {
            try (var zip = new ZipFile(argument)) {
                var probe = new CheckPublicApi(zip);
                probe.check();
                System.out.println(Path.of(argument).getFileName() + " checked=" + probe.checked);
            }
        }
    }
}
