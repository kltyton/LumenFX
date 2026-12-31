package com.kltyton.lumenfx.client;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class ReloadOwnershipTest {
    @Test void beforeSwapTheInstallerStillOwnsTheCandidate() {
        assertFalse(new ReloadOwnership().installed());
    }

    @Test void successTransfersOnlyTheRetiredSnapshotBackToTheCaller() {
        var publication = new ReloadOwnership();
        var old = new Object();
        Object returned = publication.afterSwap(old, () -> assertTrue(publication.installed()),
                ignored -> fail("retired too early"));
        assertSame(old, returned);
        assertTrue(publication.installed());
        assertThrows(IllegalStateException.class, () -> publication.afterSwap(old,
                () -> fail("double publication"), ignored -> fail("double release")));
    }

    @Test void failureAfterSwapNeverReleasesTheCurrentSnapshot() {
        var publication = new ReloadOwnership();
        List<String> events = new ArrayList<>();
        var error = new IllegalArgumentException("post-swap callback");
        assertSame(error, assertThrows(IllegalArgumentException.class, () -> {
            try {
                publication.afterSwap("old", () -> {
                    assertTrue(publication.installed());
                    events.add("callback");
                    throw error;
                }, events::add);
            } finally {
                if (!publication.installed()) events.add("live");
            }
        }));
        assertEquals(List.of("callback", "old"), events);
        assertTrue(publication.installed());
    }

    @Test void secondaryReleaseFailureDoesNotHideTheCallbackFailure() {
        var publication = new ReloadOwnership();
        var failure = new AssertionError("driver");
        var cleanup = new IllegalStateException("close");
        var attempts = new AtomicInteger();
        assertSame(failure, assertThrows(AssertionError.class, () ->
                publication.afterSwap(42, () -> { throw failure; }, old -> {
                    assertEquals(42, old);
                    attempts.incrementAndGet();
                    throw cleanup;
                })));
        assertEquals(1, attempts.get());
        assertArrayEquals(new Throwable[]{cleanup}, failure.getSuppressed());
        assertTrue(publication.installed());
    }
}
