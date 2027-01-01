package com.kltyton.lumenfx.client.compat.interop;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.api.client.attachment.VfxModelAttachments;
import com.kltyton.lumenfx.api.client.playback.VfxReplay;
import com.kltyton.lumenfx.api.client.playback.VfxReplay.Sample;
import com.kltyton.lumenfx.client.playback.ReplayTimeline;
import com.kltyton.lumenfx.client.scene.physics.interop.MovingColliders;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.RigidBodySample;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class RuntimeInteropTest {
    @Test void embeddingRotatesTranslationsBeforeAddingTheWorldOrigin() {
        Vec3 origin = new Vec3(29000000, 70, -27000000);
        var parent = new Matrix4f().translate(.25f, 1, .125f).rotateY((float)Math.PI / 2);
        var pose = new Matrix4f().translate(1, 0, .5f);
        var local = new Matrix4f().translate(0, 1, .25f);
        var saved = new Matrix4f(parent);
        var socket = FlywheelPoses.compose(origin, parent, pose, local);
        assertNotNull(socket);
        assertTrue(socket.worldPosition().distanceTo(origin.add(1, 2, -.875)) < 1e-5);
        assertEquals(saved, parent);
        assertEquals(1, pose.m30());
        assertNull(FlywheelPoses.compose(origin, parent.zero(), pose, local));
    }

    @Test void automaticClockSeekInvalidatesEvenWithinATick() {
        var timeline = new ReplayTimeline();
        var session = new Object();
        timeline.advance(new Sample(session, 100, false, VfxReplay.automaticEpoch()));
        VfxReplay.notifySeek();
        assertTrue(timeline.advance(new Sample(session, 100.001, false, VfxReplay.automaticEpoch())));
        assertFalse(timeline.advance(new Sample(session, 100.002, false, VfxReplay.automaticEpoch())));
    }

    @Test void signedPoseKeepsHandednessAndDoublePrecisionOrigin() {
        Vec3 origin = new Vec3(29000000, 64, -29000000);
        Matrix4f pose = new Matrix4f().translate(.125f, 1, .375f).rotateY(1.1f).scale(-2, 3, 4);
        var socket = VfxModelAttachments.fromMatrix(pose, origin, origin);
        assertNotNull(socket);
        assertEquals(origin.add(.125, 1, .375), socket.worldPosition());
        assertEquals(-24, socket.scaleX() * socket.scaleY() * socket.scaleZ(), .0001);
        Vector3f axis = new Vector3f(.3f, .5f, -.8f);
        Vector3f actual = new Vector3f(axis).mul(socket.scaleX(), socket.scaleY(), socket.scaleZ())
                .rotate(socket.worldRotation());
        assertTrue(pose.transformDirection(axis).distance(actual) < 1e-5);
        assertNull(VfxModelAttachments.fromMatrix(pose.zero(), origin, origin));
        assertNull(VfxModelAttachments.fromMatrix(pose.identity().m21(Float.NaN), origin, origin));
        assertNull(VfxModelAttachments.sampleFlywheel(new Object(), new Object(), new Matrix4f()));
    }

    @Test void rotatedCompoundKeepsGapsAndFindsNearestHit() {
        var boxes = new ArrayList<AABB>();
        for (int i = 24; i >= 0; i--) boxes.add(new AABB(2 * i, 0, 1, 2 * i + 1, 1, 2));
        var shape = new MovingColliders.Shape(boxes);
        boxes.clear();
        var turn = new Quaternionf().rotationY((float) Math.PI / 2);
        Vec3 origin = new Vec3(10, 20, 30);
        var local = new MovingColliders(shape, origin, turn);
        var body = new RigidBodySample("a", origin, new Vec3(1, 0, 0), new Vec3(0, 2, 0),
                1, new AABB(10, 19, -25, 13, 22, 31), true, "test", local);
        var hit = PhysicsModInterop.raycastRigidBodies(List.of(body), new Vec3(11.5, 20.5, 32),
                new Vec3(11.5, 20.5, -22), false);
        assertNotNull(hit);
        assertEquals(30, hit.position().z, .00001);
        assertEquals(1, hit.normal().z, .00001);
        assertFalse(hit.inside());
        assertNull(PhysicsModInterop.raycastRigidBodies(List.of(body), new Vec3(9, 20.5, 28.5),
                new Vec3(14, 20.5, 28.5), true));
        assertEquals(new Vec3(1, 0, -2), body.velocityAt(origin.add(1, 0, 0)));
        assertTrue(PhysicsModInterop.raycastRigidBodies(List.of(body), new Vec3(11.5, 20.5, 29.5),
                new Vec3(12, 20.5, 29.5), true).inside());
    }

    @Test void shortestAngularStepIsInRadiansPerSecond() {
        // Use the same normalized basis conversion as Create. Direct half-angle float cosine
        // reconstructed from sin(89.5 degrees) loses the measured difference near the branch cut.
        var before = new Quaternionf().setFromNormalized(new Matrix3f().rotationY((float) Math.toRadians(179)));
        var after = new Quaternionf().setFromNormalized(new Matrix3f().rotationY((float) Math.toRadians(-179)));
        assertEquals(Math.toRadians(40), CreateStructures.angularVelocity(before, after).y, .00001);
        assertEquals(0, CreateStructures.angularVelocity(before, before).length(), .00001);
    }

    @Test void replayEpochsDistinguishPauseStepSpeedSeekAndLiveWorld() {
        ReplayTimeline clock = new ReplayTimeline();
        Object session = new Object();
        assertFalse(clock.advance(null));
        assertEquals(101, clock.position(101));
        assertTrue(clock.advance(new Sample(session, 10, false, 0)));
        assertFalse(clock.advance(new Sample(session, 10.1, false, 0)));
        assertFalse(clock.advance(new Sample(session, 10.1, true, 0)));
        assertFalse(clock.advance(new Sample(session, 10.1, true, 0)));
        assertEquals(10.1, clock.position(104));
        assertTrue(clock.advance(new Sample(session, 10.15, true, 0)));
        assertFalse(clock.advance(new Sample(session, 10.15, false, 0)));
        assertTrue(clock.advance(new Sample(session, 10.16, false, 1)));
        assertTrue(clock.advance(new Sample(session, 80, false, 1)));
        assertTrue(clock.advance(new Sample(session, 2, false, 1)));
        assertTrue(clock.advance(new Sample(new Object(), 2, false, 1)));
        assertTrue(clock.advance(null));
        assertEquals(204, clock.position(204));
        assertThrows(IllegalArgumentException.class, () -> new Sample(session, Double.NaN, false, 0));
    }

    @Test void boundExportClockAndOptionalAbsence() throws Exception {
        assertNull(ReplaySources.current());
        assertFalse(new CreateStructures().isAvailable());
        var selected = new Sample(this, 1.5, true, 3);
        try (var registration = VfxReplay.bind(() -> selected)) {
            assertSame(selected, ReplaySources.current());
            assertThrows(IllegalStateException.class, () -> VfxReplay.bind(() -> selected));
        }
        assertNull(ReplaySources.current());
    }

    @Test void fixedArityHandlesPreservePrimitiveValuesAndSessionIdentity() throws Exception {
        var read = OptionalBinding.method(String.class, "substring", int.class, int.class);
        assertEquals("bc", read.read("abcd", 1, 3));
        assertEquals(42, OptionalBinding.method(Integer.class, "parseInt", String.class).read("42"));
        assertNull(new OptionalBinding<>("unknown", () -> OptionalBinding.type("absent.NoSuchApi")).get());
        assertThrows(IndexOutOfBoundsException.class, () -> read.read("abcd", -1, 4));
    }
}
