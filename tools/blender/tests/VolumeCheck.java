// SPDX-License-Identifier: MIT
import com.kltyton.lumenfx.client.resource.volume.SparseVolumeTextureLoader;
import com.kltyton.lumenfx.effect.render.volume.SparseVolumeTextureAsset.Frame;
import java.nio.ByteOrder;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;

/** Verify RG16F values in both physical tiles and across their 1-voxel border. */
public final class VolumeCheck {
    public static void main(String[] args) throws Exception {
        var pack = new PackLocationInfo("volume", Component.literal("Volume"), PackSource.DEFAULT, Optional.empty());
        try (var fs = FileSystems.newFileSystem(Path.of(args[0]), Map.of());
             var manager = new MultiPackResourceManager(PackType.CLIENT_RESOURCES,
                     List.of(new PathPackResources(pack, fs.getPath("/"))))) {
            var source = SparseVolumeTextureLoader.load(manager, Identifier.parse("qa:volume"));
            var frame = source.frames().getFirst();
            if (!source.directFrame() || source.resolution().x() != 19 || frame.pageExtent().x() != 2)
                throw new AssertionError("Incorrect frame layout");
            verify(frame, 19, 5, 1);
            verify(frame, 34, 4, 2);
            verify(frame, 35, 4, 2);
            verify(frame, 0, 22, 2);
            verify(frame, 1, 22, 2);
            System.out.println("LumenFX LFST density, flame, tile boundaries PASS");
        }
    }

    private static void verify(Frame frame, int x, int y, int z) {
        var data = frame.attributeA().pixels().order(ByteOrder.LITTLE_ENDIAN);
        var extent = frame.atlasExtent();
        int offset = ((z * extent.y() + y) * extent.x() + x) * 4;
        if (Float.float16ToFloat(data.getShort(offset)) != .5f
                || Float.float16ToFloat(data.getShort(offset + 2)) != .75f)
            throw new AssertionError("Incorrect density or flame at " + x + "," + y + "," + z);
    }
}
