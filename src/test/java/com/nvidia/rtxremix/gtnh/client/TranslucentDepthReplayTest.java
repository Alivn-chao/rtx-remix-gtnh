package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentDepthReplayTest {
    @Test
    void aRenderFailureKeepsItsOriginalCauseAndRestoresTheBindings() {
        var events = new ArrayList<String>();
        var failure = new IllegalStateException("host draw failed");
        var cleanup = new IllegalStateException("restore failed");

        var error = assertThrows(IllegalStateException.class, () -> TranslucentDepthReplay.capture(
                pass(events, cleanup), () -> { events.add("draw"); throw failure; },
                ignored -> fail("host error cannot trigger a retry")));

        assertSame(failure, error);
        assertArrayEquals(new Throwable[] {cleanup}, error.getSuppressed());
        assertEquals(List.of("draw", "restore"), events);
    }

    @Test
    void captureCleanupFailureAllowsOnlyTheColorDrawToProceed() {
        var events = new ArrayList<String>();
        var cleanup = new IllegalStateException("restore failed");
        assertFalse(TranslucentDepthReplay.capture(pass(events, cleanup), () -> events.add("draw"),
                error -> { assertSame(cleanup, error); events.add("fallback"); }));
        assertEquals(List.of("draw", "mark", "restore", "fallback"), events);
    }

    private static TranslucentDepthReplay.Pass pass(List<String> events, RuntimeException cleanup) {
        return new TranslucentDepthReplay.Pass() {
            @Override public void markDrawn() { events.add("mark"); }

            @Override public void close() {
                events.add("restore");
                throw cleanup;
            }
        };
    }
}
