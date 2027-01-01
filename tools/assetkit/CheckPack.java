import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.effect.asset.VectorFieldLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.MultiPackResourceManager;

/** Optional offline check for native effects. Uses the client parser without launching a game. */
public final class CheckPack {
    private static PackResources root(String name, Path path) throws IOException {
        if (!Files.isDirectory(path) && !Files.isRegularFile(path)) {
            throw new IOException("No resource directory or archive " + path);
        }
        return PackRoots.open(name, path);
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Expected output.zip and runtime resources or JAR");
        var input = Path.of(args[0]);
        try (var single = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(root("input", input)));
             var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES,
                     List.of(root("runtime", Path.of(args[1])), root("assembled", input)))) {
            int count = 0, emitters = 0, physical = 0;
            var effects = single.listResources("lumenfx/effects", id -> id.getPath().endsWith(".json"));
            for (var entry : effects.entrySet()) {
                try (var reader = entry.getValue().openAsReader()) {
                    var effect = EffectJson.read(JsonParser.parseReader(reader).getAsJsonObject(),
                            id -> VectorFieldLoader.load(resources, id),
                            id -> StaticMeshAssetLoader.load(resources, id,
                                    path -> StaticMeshGeometryLoader.load(resources, path)));
                    for (var material : effect.materials().values()) {
                        var frag = material.fragmentShader();
                        if (LumenLegacyFragmentShaders.isCustomShader(frag)) {
                            String source = LumenLegacyFragmentShaders.getCustomShader(frag);
                            if (source == null || source.isBlank()) throw new IOException("Unregistered shader " + frag);
                        } else {
                            resources.getResourceOrThrow(frag.withPath("shaders/" + frag.getPath() + ".fsh"));
                        }
                        for (var tex : material.textures().values()) {
                            if (!tex.getNamespace().equals("minecraft")) resources.getResourceOrThrow(tex);
                        }
                    }
                    count++;
                    emitters += effect.emitters().size();
                    for (var emitter : effect.emitters()) if (emitter.gpuPhysics() != null) physical++;
                    System.out.println(entry.getKey() + " " + effect.emitters().size());
                } catch (RuntimeException | IOException error) {
                    throw new IOException("Loading " + entry.getKey(), error);
                }
            }
            if (count == 0) throw new IOException("No runtime effects");
            System.out.println("PASS effects=" + count + " emitters=" + emitters + " gpu_physics=" + physical);
        }
    }
}
