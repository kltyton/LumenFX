// SPDX-License-Identifier: MIT
package com.kltyton.lumenfx.client.render.niagara.gpu.scene;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.parameter.ObjectPropertyInputs.Transform;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;

/** Offline contract check on the centred two-block Blender test cube. */
public final class DistanceFieldCheck {
    public static void main(String[] args) throws Exception {
        try (var fs = FileSystems.newFileSystem(Path.of(args[0]), Map.of())) {
            var root = fs.getPath("/assets");
            ResourceProvider resources = id -> {
                Path path = root.resolve(id.getNamespace()).resolve(id.getPath());
                return Files.isRegularFile(path)
                        ? Optional.of(new Resource(null, () -> Files.newInputStream(path))) : Optional.empty();
            };
            var json = JsonParser.parseString(Files.readString(root.resolve("qa/lumenfx/effects/sdf.json")));
            int[] checked = {0};
            var effect = EffectJson.read(json.getAsJsonObject(), id -> { throw new AssertionError(id); }, id -> {
                var mesh = StaticMeshAssetLoader.load(resources, id, key -> StaticMeshGeometryLoader.load(resources, key));
                var field = mesh.sampling().distanceField();
                if (field == null || field.mips().size() != 3) throw new AssertionError("Missing LFDF levels");
                var pose = new Transform(0, 0, 0, 0, 0, 0, 1, .01, .01, .01);
                var volume = NiagaraMeshDistanceVolume.create(pose, field);
                if (volume == null || volume.distance(0, 0, 0, 2) >= 0) throw new AssertionError("Bad interior");
                for (double x : new double[]{-.99, -.97, .92, .99, 1, 1.015, 1.2}) {
                    double distance = volume.distance(x, 0, 0, 2);
                    if (!(Math.abs(distance - (Math.abs(x) - 1)) < .015))
                        throw new AssertionError("Incorrect distance at " + x + " = " + distance);
                }
                checked[0]++;
                return mesh;
            });
            if (effect.emitters().size() != 1 || checked[0] == 0) throw new AssertionError("No distance mesh");
            System.out.println("LumenFX LFDF geometry, metadata, 3 mips and signed-distance sampling PASS");
        }
    }
}
