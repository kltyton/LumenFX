package com.kltyton.lumenfx.client;

import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import java.util.ArrayList;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectGlShaderpackFrameTest {
    @AfterEach
    void reset() {
        WorldSurfaceOverlayRuntime.cancelShaderpackWorld();
    }

    @Test
    void mainViewExecutesOnceAtFinalColorAndBeforeRegisteredOverlays() {
        List<String> events = new ArrayList<>();
        assertFalse(WorldSurfaceOverlayRuntime.awaitingShaderpackComposite());
        assertThrows(IllegalStateException.class, () -> WorldSurfaceOverlayRuntime.deferWorldEffects(() -> {}));
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
        WorldSurfaceOverlayRuntime.deferWorldEffects(() -> events.add("superseded"));
        WorldSurfaceOverlayRuntime.deferWorldEffects(() -> {
            assertTrue(WorldSurfaceOverlayRuntime.awaitingShaderpackComposite());
            events.add("effects");
        });
        events.add("final-color");
        WorldSurfaceOverlayRuntime.finishShaderpackWorld();
        assertFalse(WorldSurfaceOverlayRuntime.awaitingShaderpackComposite());
        WorldSurfaceOverlayRuntime.finishShaderpackWorld();
        assertEquals(List.of("final-color", "effects"), events);
    }

    @Test
    void aNewBeginOrDestroyDiscardsAnUnfinishedPass() {
        List<String> events = new ArrayList<>();
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
        WorldSurfaceOverlayRuntime.deferWorldEffects(() -> events.add("abandoned"));
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
        WorldSurfaceOverlayRuntime.finishShaderpackWorld();
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
        WorldSurfaceOverlayRuntime.deferWorldEffects(() -> events.add("destroyed"));
        WorldSurfaceOverlayRuntime.cancelShaderpackWorld();
        WorldSurfaceOverlayRuntime.finishShaderpackWorld();
        assertTrue(events.isEmpty());
    }

    @Test
    void aFailedDrawPropagatesAndCannotEscapeIntoTheNextWorld() {
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
        WorldSurfaceOverlayRuntime.deferWorldEffects(() -> { throw new IllegalArgumentException("fixture"); });
        assertThrows(IllegalArgumentException.class, WorldSurfaceOverlayRuntime::finishShaderpackWorld);
        assertFalse(WorldSurfaceOverlayRuntime.awaitingShaderpackComposite());
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
        WorldSurfaceOverlayRuntime.finishShaderpackWorld();
    }

    @Test
    void retainsProjectionReversedZAndViewEvenAfterTheEnginePopsItsMatrices() {
        Matrix4f projection = new Matrix4f().perspective(1.3f, 1.6f, 0.05f, 480f);
        Matrix4f view = new Matrix4f().rotateY(0.4f).translate(0f, 1f, 3f);
        for (float convention : new float[]{-1f, 1f}) {
            projection.m32(convention);
            Matrix4f expectedProjection = new Matrix4f(projection);
            Matrix4f expectedView = new Matrix4f(view);
            var frame = new DirectGlShaderpackFrame(this, null, this, 80, 60, 1, 5, projection, view);
            projection.identity();
            view.identity();
            assertEquals(expectedProjection, frame.projection());
            assertEquals(expectedView, frame.modelView());
            view.set(expectedView);
            projection.set(expectedProjection);
        }
    }

    @Test
    void rejectsChangedWorldCameraMainTargetSizeOrTextureAttachments() {
        Object world = new Object();
        Object camera = new Object();
        Object target = new Object();
        Matrix4f m = new Matrix4f();
        var frame = new DirectGlShaderpackFrame(world, camera, target, 80, 60, 11, 14, m, m);
        assertTrue(frame.matches(world, camera, target, 80, 60, 11, 14));
        assertFalse(frame.matches(new Object(), camera, target, 80, 60, 11, 14));
        assertFalse(frame.matches(null, camera, target, 80, 60, 11, 14));
        assertFalse(frame.matches(world, null, target, 80, 60, 11, 14));
        assertFalse(frame.matches(world, camera, new Object(), 80, 60, 11, 14));
        assertFalse(frame.matches(world, camera, target, 81, 60, 11, 14));
        assertFalse(frame.matches(world, camera, target, 80, 61, 11, 14));
        assertFalse(frame.matches(world, camera, target, 80, 60, 12, 14));
        assertFalse(frame.matches(world, camera, target, 80, 60, 11, 15));
        var missingDepth = new DirectGlShaderpackFrame(world, camera, target, 80, 60, 11, 0, m, m);
        assertFalse(missingDepth.matches(world, camera, target, 80, 60, 11, 0));
    }
}
