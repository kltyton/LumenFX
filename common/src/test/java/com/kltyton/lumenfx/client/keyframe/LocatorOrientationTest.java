package com.kltyton.lumenfx.client.keyframe;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocatorOrientationTest {
    @Test
    void followsTheModelNotTheCamera() {
        Quaternionf pose = new Quaternionf().rotateYXZ(.84f, -.72f, .53f);
        Matrix4f model = new Matrix4f().translate(1, 2, -3).rotate(pose).scale(2, .3f, 1.8f);
        for (float angle : new float[] {0, .5f, 1.52f, 3.14f, -2.3f}) {
            Matrix4f root = new Matrix4f().rotateYXZ(angle, angle * .63f, -.18f)
                    .translate(1, 5000, 2).scale(1.25f, .8f, 2);
            Matrix4f stack = new Matrix4f(root).mul(model);
            Matrix4f before = new Matrix4f(root), current = new Matrix4f(stack);
            Quaternionf q = LocatorOrientation.relativeToRoot(root, stack);
            assertEquals(1, Math.abs(q.dot(pose)), 1e-5);
            assertEquals(before, root);
            assertEquals(current, stack);
        }
        assertEquals(1, Math.abs(LocatorOrientation.world(model).dot(pose)), 1e-5);
    }

    @Test
    void forwardMatchesTwoRenderedPointsWithShearAndReflection() {
        Matrix4f model = new Matrix4f().rotateY(-.78f).scale(3, .2f, -2).rotateX(.62f);
        Vector3f axis = model.transformPosition(new Vector3f(0, 0, 1))
                .sub(model.transformPosition(new Vector3f())).normalize();
        assertTrue(axis.distance(LocatorOrientation.world(model).transform(new Vector3f(0, 0, 1))) < 1e-5);
    }

    @Test
    void hiddenBonesNeverSendNonFiniteRotations() {
        assertEquals(new Quaternionf(), LocatorOrientation.relativeToRoot(new Matrix4f().scale(0), new Matrix4f()));
        assertEquals(new Quaternionf(), LocatorOrientation.world(new Matrix4f().scale(1, 0, 1)));
    }
}
