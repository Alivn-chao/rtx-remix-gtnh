package com.nvidia.rtxremix.gtnh.client;

import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** CPU wall times for completed window presents. The native call includes any runtime waits. */
final class NativePresentTiming {
    private static final int CAPACITY = 256;
    private final long[] queue = new long[CAPACITY];
    private final long[] nativeCall = new long[CAPACITY];
    private final long[] resume = new long[CAPACITY];
    private final LongSupplier clock;
    private final Runnable timedCall;
    private long entered, returned;
    private int next, size;

    NativePresentTiming(Runnable present, LongSupplier clock) {
        this.clock = clock;
        timedCall = () -> {
            entered = clock.getAsLong();
            present.run();
            returned = clock.getAsLong();
        };
    }

    // MainThreadExec joins the submitted task before returning. Only the client thread touches the ring.
    void measure(Consumer<Runnable> runAndWait) {
        long start = clock.getAsLong();
        runAndWait.accept(timedCall);
        long end = clock.getAsLong();
        queue[next] = entered - start;
        nativeCall[next] = returned - entered;
        resume[next] = end - returned;
        next = (next + 1) % CAPACITY;
        size = Math.min(size + 1, CAPACITY);
    }

    String status() {
        if (size == 0) return "";
        return "Present CPU (" + size + " frames, p50/p95/p99 us) queue " + percentiles(queue)
                + " API " + percentiles(nativeCall) + " resume " + percentiles(resume) + ", ";
    }

    private String percentiles(long[] samples) {
        long[] sorted = Arrays.copyOf(samples, size);
        Arrays.sort(sorted);
        return micros(sorted, 50) + "/" + micros(sorted, 95) + "/" + micros(sorted, 99);
    }

    private long micros(long[] sorted, int percentile) {
        return Math.round(sorted[(size * percentile - 1) / 100] / 1000.0);
    }
}
