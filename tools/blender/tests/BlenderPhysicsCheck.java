// SPDX-License-Identifier: GPL-3.0-or-later
package example;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import net.minecraft.world.phys.Vec3;

public final class BlenderPhysicsCheck {
    private static byte[] fixture(Path dir, String name) throws IOException {
        try (var zip = new ZipFile(dir.resolve(name + ".zip").toFile());
             var in = zip.getInputStream(zip.getEntry("assets/qa/lumenfx/physics/" + name + ".lfpc"))) {
            return in.readAllBytes();
        }
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Invalid field or swept collider");
    }

    private static void invalid(byte[] data) throws IOException {
        try {
            BlenderPhysicsClip.read(new ByteArrayInputStream(data));
            throw new AssertionError("Invalid data accepted");
        } catch (IOException expected) { }
    }

    public static void main(String[] args) throws Exception {
        var dir = Path.of(args[0]);
        var data = fixture(dir, "physics");
        var clip = BlenderPhysicsClip.read(new ByteArrayInputStream(data));
        require(clip.sampleCount() == 3 && clip.stepSeconds() == .1 && clip.durationSeconds() == .25);
        var origin = new Vec3(10, 20, 30);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var snap = clip.prepare(origin.add(-1,0,0), origin, .05, .15, pool).get(5, TimeUnit.SECONDS);
            var field = snap.fields().get(0);
            require(field.kind() == ParticleFields.Kind.DIRECTIONAL && field.strength() == 5
                    && field.center().distanceTo(new Vec3(14, 23, 28)) < 1e-5);
            var collider = snap.collider();
            require(collider != null && collider.origin().equals(origin));
            float[] bvh = new float[collider.storageFloats()];
            collider.copyTo(bvh, 0);
            require(bvh.length == 72 && bvh[0] == -2 && bvh[1] == 1.5f && bvh[4] == 1 && bvh[5] == 2.5f);
            for (int leaf : new int[]{8,40}) {
                require(bvh[leaf+7] == 1);
                for (int v = 20; v < 32; v += 4) {
                    require(bvh[leaf+v] == 1 && bvh[leaf+v+1] == 1 && bvh[leaf+v+2] == 0);
                }
            }
            var handle = new EffectHandle(origin);
            require(handle.particleFields(snap).particleFields() == snap);
            handle.invalidate();
            require(handle.particleFields(snap).particleFields() == ParticleFields.EMPTY);
        } finally { pool.shutdownNow(); }
        var fields = BlenderPhysicsClip.read(new ByteArrayInputStream(fixture(dir, "fields")));
        var forces = fields.sample(origin, origin, 0, 5);
        require(forces.fields().size() == 5 && forces.collider() == null);
        var surface = BlenderPhysicsClip.read(new ByteArrayInputStream(fixture(dir, "collider")));
        require(surface.sample(origin, origin, 0, 0).fields().isEmpty());
        invalid(Arrays.copyOf(data, data.length - 1));
        invalid(Arrays.copyOf(data, data.length + 1));
        var corrupt = data.clone();
        corrupt[38] = 8;
        invalid(corrupt);
        data[36] = 127;
        invalid(data);
        System.out.println("PASS LPC1 five fields, moving anchor, shape-key sweep, handle, 4 malformed inputs");
    }
}
