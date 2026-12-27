package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ResolvedUpscalerTest {
    @Test void tracksPresetLagWithoutWritingOrReadingEveryFrame() {
        var calls = new AtomicInteger();
        var value = new AtomicReference<>("0");
        var tracker = new ResolvedUpscaler(key -> {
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
        assertEquals(7, calls.get());
        assertFalse(tracker.onImage(false));
        tracker.settingsChanged();
        value.set("3");
        assertTrue(tracker.onImage(false));
        assertEquals(8, calls.get());
    }

    @Test void movingResolutionIsDebouncedAndStableResizeRearmsOnce() {
        var calls = new AtomicInteger();
        var tracker = new ResolvedUpscaler(key -> calls.getAndIncrement() < 7 ? "1" : "2");
        for (int frame = 0; frame < 1000; frame++) assertTrue(tracker.onImage(true));
        assertEquals(7, calls.get());
        assertTrue(tracker.onImage(false));
        assertFalse(tracker.onImage(false));
        for (int frame = 0; frame < 1000; frame++) assertFalse(tracker.onImage(false));
        assertEquals(13, calls.get());
    }

    @Test void unavailableAndUnknownReadsPreserveLastKnownModeAndRecover() {
        var step = new AtomicInteger();
        var tracker = new ResolvedUpscaler(key -> switch (step.getAndIncrement()) {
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
}
