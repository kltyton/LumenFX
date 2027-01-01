import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;

final class PackRoots {
    static PackResources open(String name, Path path) throws IOException {
        var info = new PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty());
        if (Files.isDirectory(path)) return new PathPackResources(info, path);
        // 26.3 splits metadata and overlay access. The base ZIP supplies both interfaces.
        var archive = new FilePackResources.FileResourcesSupplier(path).openMetadata(info);
        if (archive instanceof PackResources resources) return resources;
        archive.close();
        throw new IOException("Base archive does not expose resources " + path);
    }
}
