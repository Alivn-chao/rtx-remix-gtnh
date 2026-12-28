package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class ResolvedUpscalerTest {
    private static ResolvedUpscaler tracker(Function<String, String> read) {
        return new ResolvedUpscaler((key, buffer) -> {
            String value = read.apply(key);
            if (value == null) return 0;
            if (value.length() == 1) {
                buffer[0] = (byte) value.charAt(0);
                buffer[1] = 0;
            }
            return value.length() + 1;
        });
    }

    @Test void lateRuntimeEditsAtConstantDimensionsCannotLeaveTheCompositorStale() {
        var mode = new AtomicReference<>("0");
        var calls = new AtomicInteger();
        var tracker = tracker(key -> {
            calls.incrementAndGet();
            return mode.get();
        });
        for (int i = 0; i < 32; i++) assertFalse(tracker.onImage(false));
        for (String next : new String[]{"1", "3", "0", "1"}) {
            mode.set(next);
            int before = calls.get();
            for (int i = 0; i < 60; i++) tracker.onImage(false);
            assertEquals(next, tracker.mode());
            assertEquals(!next.equals("0"), tracker.reconstructed());
            assertEquals(before + 1, calls.get());
        }
    }

    @Test void tracksPresetLagWithoutWritingOrReadingEveryFrame() {
        var calls = new AtomicInteger();
        var value = new AtomicReference<>("0");
        var tracker = tracker(key -> {
            assertEquals("rtx.upscalerType", key);
            calls.incrementAndGet();
            return value.get();
        });
        assertFalse(tracker.reconstructed());
        tracker.settingsChanged();
        assertFalse(tracker.onImage(true));
        assertFalse(tracker.onImage(false));
        value.set("1");
        assertFalse(tracker.onImage(false));
        assertTrue(tracker.onImage(false));
        value.set("0"); // The Runtime preset subsequently wins even without a resolution change.
        for (int frame = 5; frame <= 512; frame++) tracker.onImage(false);
        assertFalse(tracker.reconstructed());
        assertEquals("0", tracker.mode());
        assertEquals(7 + 480 / 60, calls.get());
        assertFalse(tracker.onImage(false));
        tracker.settingsChanged();
        value.set("3");
        assertTrue(tracker.onImage(false));
        assertEquals(8 + 480 / 60, calls.get());
    }

    @Test void movingResolutionIsDebouncedAndStableResizeRearmsOnce() {
        var calls = new AtomicInteger();
        var mode = new AtomicReference<>("1");
        var tracker = tracker(key -> {
            calls.incrementAndGet();
            return mode.get();
        });
        for (int frame = 0; frame < 1000; frame++) assertTrue(tracker.onImage(true));
        int movingCalls = 7 + (1000 - 32) / 60;
        assertEquals(movingCalls, calls.get());
        mode.set("2");
        assertTrue(tracker.onImage(false));
        assertFalse(tracker.onImage(false));
        for (int frame = 0; frame < 1000; frame++) assertFalse(tracker.onImage(false));
        assertEquals(movingCalls + 6 + (1001 - 32) / 60, calls.get());
    }

    @Test void continuousOrAlternatingImageSizesCannotStarveLateRuntimeChanges() {
        for (boolean alternating : new boolean[]{false, true}) {
            var mode = new AtomicReference<>("0");
            var calls = new AtomicInteger();
            var tracker = tracker(key -> {
                calls.incrementAndGet();
                return mode.get();
            });
            for (int frame = 0; frame < 32; frame++) assertFalse(tracker.onImage(true));
            for (String next : new String[]{"1", "0", "3", "4"}) {
                mode.set(next);
                int before = calls.get();
                for (int frame = 0; frame < 60; frame++) tracker.onImage(!alternating || frame % 2 == 0);
                assertEquals(next, tracker.mode());
                assertEquals(before + 1, calls.get());
            }
        }
    }

    @Test void settlingOnAPeriodicCheckReadsTheModeOnlyOnce() {
        var calls = new AtomicInteger();
        var tracker = tracker(key -> calls.incrementAndGet() < 8 ? "1" : "0");
        for (int frame = 0; frame < 90; frame++) assertTrue(tracker.onImage(true));
        assertTrue(tracker.onImage(false));
        assertFalse(tracker.onImage(false));
        assertEquals(8, calls.get());
    }

    @Test void partialSuccessfulReadCannotCombineAChangedDigitWithAnOldTerminator() {
        var calls = new AtomicInteger();
        var tracker = new ResolvedUpscaler((key, buffer) -> {
            int n = calls.incrementAndGet();
            if (n != 3) buffer[0] = (byte) (n == 1 ? '1' : '0');
            if (n != 2) buffer[1] = 0;
            return 2;
        });
        assertTrue(tracker.onImage(false)); // digit only
        assertTrue(tracker.onImage(false)); // terminator only
        assertTrue(tracker.onImage(false));
        assertFalse(tracker.onImage(false)); // full read on image 4
    }

    @Test void unavailableAndUnknownReadsPreserveLastKnownModeAndRecover() {
        var step = new AtomicInteger();
        var tracker = tracker(key -> switch (step.getAndIncrement()) {
            case 0 -> throw new NoSuchMethodError();
            case 1 -> "1";
            case 2 -> throw new IllegalArgumentException();
            case 3 -> "99";
            case 4 -> null;
            default -> "4";
        });
        assertEquals("n/a", tracker.mode());
        for (int frame = 1; frame < 16; frame++) assertTrue(tracker.onImage(false));
        assertFalse(tracker.onImage(false));
        assertEquals("4", tracker.mode());
    }

    @Test void lastBurstFailureAndInvalidBufferResultsRecoverWithoutAResizeOrMenuWrite() {
        var storage = new AtomicReference<byte[]>();
        var calls = new AtomicInteger();
        var tracker = new ResolvedUpscaler((key, buffer) -> {
            storage.compareAndSet(null, buffer);
            assertSame(storage.get(), buffer);
            assertEquals(2, buffer.length);
            int n = calls.incrementAndGet();
            if (n == 7) throw new IllegalStateException();
            buffer[0] = (byte) (n < 7 ? '1' : n == 10 ? '9' : '0');
            buffer[1] = (byte) (n == 9 ? '0' : 0);
            return n == 8 ? 3 : 2;
        });
        for (int i = 1; i < 32 + 4 * 60; i++) assertTrue(tracker.onImage(false));
        assertFalse(tracker.onImage(false));
        assertEquals(11, calls.get());
        assertEquals("0", tracker.mode());
    }

    @Test void resizeRearmsTheBurstEvenBetweenPeriodicChecks() {
        var mode = new AtomicReference<>("0");
        var tracker = tracker(key -> mode.get());
        for (int i = 0; i < 78; i++) tracker.onImage(false);
        mode.set("1");
        assertFalse(tracker.onImage(true));
        assertFalse(tracker.onImage(false));
        assertTrue(tracker.onImage(false));
    }
}
