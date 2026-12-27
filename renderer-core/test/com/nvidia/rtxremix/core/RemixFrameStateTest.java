package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InteropInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RemixFrameStateTest {
    @Test
    void nativeWindowReusesAnAcquiredFrameAndRequiresASuccessfulCopy() {
        var events = new ArrayList<String>();
        var state = new RemixFrameState(() -> events.add("submit"), InteropInfo::new,
                frame -> events.add("acquire"), (acquired, show) -> events.add(acquired + "/" + show));

        state.submitAndAcquire();
        state.transferAndPresent(() -> false);
        state.transferAndPresent(() -> true);
        assertEquals(List.of("submit", "acquire", "true/false", "submit", "acquire", "true/true"), events);
    }

    @Test
    void failedWindowTransferDiscardsTheFrameAndPreservesTheTransferError() {
        var events = new ArrayList<String>();
        var transfer = new IllegalStateException("copy failed");
        var release = new IllegalStateException("discard failed");
        var state = new RemixFrameState(() -> events.add("submit"), InteropInfo::new,
                frame -> events.add("acquire"), (acquired, show) -> {
                    events.add(acquired + "/" + show);
                    throw release;
                });

        var error = assertThrows(IllegalStateException.class,
                () -> state.transferAndPresent(() -> { throw transfer; }));
        assertSame(transfer, error);
        assertArrayEquals(new Throwable[] {release}, error.getSuppressed());
        assertEquals(List.of("submit", "acquire", "true/false"), events);
        assertFalse(state.isPending());
    }

    @Test
    void presentsAnAcquiredFrameOnlyOnce() {
        var events = new ArrayList<String>();
        var info = new InteropInfo();
        var state = new RemixFrameState(() -> events.add("submit"), () -> info,
                frame -> events.add("acquire"), (acquired, show) -> events.add(acquired + "/" + show));

        assertSame(info, state.submitAndAcquire());
        assertTrue(state.isAcquired());
        assertThrows(IllegalStateException.class, state::submitAndAcquire);
        state.finish(true);
        state.finish(true);
        assertFalse(state.isPending());
        assertEquals(List.of("submit", "acquire", "true/true"), events);
    }

    @Test
    void failedInteropCanDiscardTheSubmittedFrameWithoutUsingTheSharedImages() {
        var events = new ArrayList<String>();
        var state = new RemixFrameState(() -> events.add("submit"), InteropInfo::new,
                frame -> { throw new IllegalStateException("cannot import images"); },
                (acquired, show) -> events.add(acquired + "/" + show));

        assertThrows(IllegalStateException.class, state::submitAndAcquire);
        assertTrue(state.isPending());
        assertFalse(state.isAcquired());
        state.finish(true);
        assertEquals(List.of("submit", "false/false"), events);
        assertFalse(state.isPending());
    }

    @Test
    void ambiguousNativeSubmitFailureNeverReplaysOrPresentsThatSession() {
        var events = new ArrayList<String>();
        var submitFailure = new IllegalStateException("native submit failed");
        var state = new RemixFrameState(() -> {
            events.add("submit");
            throw submitFailure;
        }, InteropInfo::new, frame -> events.add("acquire"), (acquired, show) -> events.add("present"));

        assertSame(submitFailure, assertThrows(IllegalStateException.class, state::submitAndAcquire));
        assertFalse(state.isPending());
        assertFalse(state.isAcquired());
        state.finish(false);
        assertThrows(IllegalStateException.class, () -> state.transferAndPresent(() -> {
            events.add("copy");
            return true;
        }));
        assertEquals(List.of("submit"), events);
    }

    @Test
    void failedPresentationCannotBeReplayedOrFollowedByAnotherNativeSubmit() {
        var events = new ArrayList<String>();
        var state = new RemixFrameState(() -> events.add("submit"), InteropInfo::new, frame -> {},
                (acquired, show) -> {
                    events.add("present");
                    throw new IllegalStateException("native present failed");
                });

        state.submitAndAcquire();
        assertThrows(IllegalStateException.class, () -> state.finish(false));
        state.finish(false);
        assertThrows(IllegalStateException.class, state::submitAndAcquire);
        assertEquals(List.of("submit", "present"), events);
    }
}
