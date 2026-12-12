package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class NativePresentTimingTest {
    private long now;

    @Test
    void separatesDispatchFromRuntimeAndResume() {
        var timing = new NativePresentTiming(() -> now += 4_000_000, () -> now);
        assertEquals("", timing.status());
        timing.measure(call -> {
            now += 12_000;
            call.run();
            now += 9_000;
        });
        assertEquals("Present CPU (1 frames, p50/p95/p99 us) queue 12/12/12 API 4000/4000/4000 resume 9/9/9, ",
                timing.status());
    }

    @Test
    void keepsOnlyRecentFramesAndDoesNotSortLiveSamples() {
        var timing = new NativePresentTiming(() -> {}, () -> now);
        for (int i = 256; i > 0; i--) {
            int duration = i * 1000;
            timing.measure(call -> {
                now += duration;
                call.run();
            });
        }
        assertEquals("Present CPU (256 frames, p50/p95/p99 us) queue 128/244/254 API 0/0/0 resume 0/0/0, ",
                timing.status());
        timing.measure(Runnable::run);
        assertEquals("Present CPU (256 frames, p50/p95/p99 us) queue 127/243/253 API 0/0/0 resume 0/0/0, ",
                timing.status());
    }

    @Test
    void failedPresentPropagatesWithoutRetryOrPartialSample() {
        var timing = new NativePresentTiming(() -> {
            now++;
            throw new IllegalStateException();
        }, () -> now);
        assertThrows(IllegalStateException.class, () -> timing.measure(Runnable::run));
        assertEquals(1, now);
        assertEquals("", timing.status());
    }
}
