package com.kltyton.lumenfx.client.render.compute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

final class RenderLoadSlicesTest {
    private final ArrayDeque<Runnable> timer = new ArrayDeque<>();
    private final ArrayDeque<Runnable> game = new ArrayDeque<>();
    private final List<String> events = new ArrayList<>();

    @Test void compilerHintRespectsExplicitSettingsAndOtherDrivers() {
        assertTrue(GlProgramLink.needsCompilerHint("NVIDIA Corporation", -1));
        assertFalse(GlProgramLink.needsCompilerHint("NVIDIA Corporation", 0));
        assertFalse(GlProgramLink.needsCompilerHint("NVIDIA Corporation", 4));
        assertFalse(GlProgramLink.needsCompilerHint("Mesa", -1));
    }

    @Test void mainLoopKeepsOwnershipUntilAllJobsFinish() {
        int[] linked = {0};
        var result = RenderLoadSlices.run(timer::add, game::add, () -> ++linked[0] == 356,
                () -> events.add("publish"), () -> events.add("release"));
        for (int i = 1; i < 356; i++) {
            assertFalse(result.isDone());
            assertTrue(events.isEmpty());
            assertEquals(1, timer.size());
            assertTrue(game.isEmpty());
            timer.remove().run();
            assertEquals(i, linked[0]);
            game.remove().run();
        }
        result.join();
        assertTrue(timer.isEmpty());
        assertEquals(List.of("publish", "release"), events);
    }

    @Test void evenInlineRenderExecutorsHaveABoundaryBetweenSlices() {
        int[] remaining = {4};
        var result = RenderLoadSlices.run(timer::add, Runnable::run, () -> --remaining[0] == 0,
                () -> events.add("publish"), () -> events.add("release"));
        assertEquals(3, remaining[0]);
        while (!timer.isEmpty()) timer.remove().run();
        result.join();
        assertEquals(List.of("publish", "release"), events);
    }

    @Test void failedLinkKeepsThePreviousGenerationAndClosesPendingJobs() {
        var error = new IllegalArgumentException("link");
        int[] steps = {0};
        var result = RenderLoadSlices.run(timer::add, game::add, () -> {
            if (++steps[0] == 2) throw error;
            return false;
        }, () -> events.add("publish"), () -> events.add("release"));
        timer.remove().run();
        game.remove().run();
        assertSame(error, assertThrows(CompletionException.class, result::join).getCause());
        assertEquals(List.of("release"), events);
    }

    @Test void failedInstallationReleasesUnclaimedResourcesAndPreservesTheFailure() {
        var failure = new IllegalStateException("install");
        var cleanup = new IllegalStateException("cleanup");
        var result = RenderLoadSlices.run(timer::add, game::add, () -> true,
                () -> { throw failure; }, () -> { throw cleanup; });
        assertSame(failure, assertThrows(CompletionException.class, result::join).getCause());
        assertSame(cleanup, failure.getSuppressed()[0]);
    }

    @Test void cancellationClosesOnNextGameTaskWithoutPublishing() {
        var result = RenderLoadSlices.run(timer::add, game::add, () -> false,
                () -> events.add("publish"), () -> events.add("release"));
        result.cancel(false);
        timer.remove().run();
        assertTrue(events.isEmpty());
        game.remove().run();
        assertTrue(result.isCancelled());
        assertEquals(List.of("release"), events);
        assertTrue(timer.isEmpty());
    }

    @Test void schedulerFailureDoesNotLeaveReloadWaiting() {
        var rejected = new RejectedExecutionException();
        var result = RenderLoadSlices.run(task -> { throw rejected; }, game::add, () -> false,
                () -> events.add("publish"), () -> events.add("release"));
        assertSame(rejected, assertThrows(CompletionException.class, result::join).getCause());
        assertEquals(List.of("release"), events);
    }

    @Test void sameFailureDuringImmediateInstallAndReleaseKeepsItsIdentity() {
        var reused = new IllegalStateException("same install error");
        var result = RenderLoadSlices.run(timer::add, game::add, () -> true,
                () -> { throw reused; }, () -> { events.add("release"); throw reused; });
        assertTrue(result.isCompletedExceptionally());
        assertSame(reused, assertThrows(CompletionException.class, result::join).getCause());
        assertEquals(0, reused.getSuppressed().length);
        assertEquals(List.of("release"), events);
    }

    @Test void sameFailureDuringDeferredStepAndReleaseCompletesTheWaitingFuture() {
        var reused = new LinkageError("same driver error");
        var result = RenderLoadSlices.run(timer::add, game::add, () -> {
            if (!events.isEmpty()) throw reused;
            events.add("first");
            return false;
        }, () -> events.add("publish"), () -> { events.add("release"); throw reused; });
        assertFalse(result.isDone());
        timer.remove().run();
        game.remove().run();
        assertTrue(result.isCompletedExceptionally());
        assertSame(reused, assertThrows(CompletionException.class, result::join).getCause());
        assertEquals(0, reused.getSuppressed().length);
        assertEquals(List.of("first", "release"), events);
        assertTrue(timer.isEmpty() && game.isEmpty());
    }
}
