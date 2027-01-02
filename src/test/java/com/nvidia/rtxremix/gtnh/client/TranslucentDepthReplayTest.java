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

    @Test
    void successfulCaptureMarksDrawnAndRestoresBindingsWithoutFallback() {
        var events = new ArrayList<String>();
        assertTrue(TranslucentDepthReplay.capture(pass(events, null, null), () -> events.add("draw"),
                ignored -> fail("successful capture must not trigger fallback")));
        assertEquals(List.of("draw", "mark", "restore"), events);
    }

    @Test
    void markDrawnFailureAfterHostDrawReportsFallbackWithSuppressedRestoreError() {
        var events = new ArrayList<String>();
        var markFailure = new IllegalStateException("mark failed");
        var cleanup = new IllegalStateException("restore failed");
        var reported = new ArrayList<Throwable>();
        assertFalse(TranslucentDepthReplay.capture(pass(events, markFailure, cleanup), () -> events.add("draw"),
                reported::add));
        assertEquals(1, reported.size());
        assertSame(markFailure, reported.get(0));
        assertArrayEquals(new Throwable[] {cleanup}, reported.get(0).getSuppressed());
        assertEquals(List.of("draw", "mark", "restore"), events);
    }

    private static TranslucentDepthReplay.Pass pass(List<String> events, RuntimeException cleanup) {
        return pass(events, null, cleanup);
    }

    private static TranslucentDepthReplay.Pass pass(List<String> events, RuntimeException markFailure,
            RuntimeException cleanup) {
        return new TranslucentDepthReplay.Pass() {
            @Override public void markDrawn() {
                events.add("mark");
                if (markFailure != null) throw markFailure;
            }

            @Override public void close() {
                events.add("restore");
                if (cleanup != null) throw cleanup;
            }
        };
    }
}
