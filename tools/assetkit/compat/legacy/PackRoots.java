import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PathPackResources;

final class PackRoots {
    static PackResources open(String name, Path path) {
        if (Files.isDirectory(path)) return new PathPackResources(name, path, true);
        return new FilePackResources(name, path.toFile(), true);
    }
}
