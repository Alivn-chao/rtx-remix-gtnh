/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Arrays;

/**
 * Adaptive rolling frame-interval pacer for DLSS Frame Generation.
 *
 * <p>Holds real rendered frames to a steady interval derived from the rolling
 * P90/P95 busy-time distribution so interpolated frames land evenly spaced
 * instead of oscillating with GPU completion jitter. Allocation-free per frame.
 */
public final class FrameGenPacer {
    static final int WINDOW = 128;
    static final int RECOMPUTE_FRAMES = 15;
    static final double MISS_FRACTION = 0.05;
    static final long MISS_TOLERANCE_NANOS = 250_000L;
    static final double RAISE_MARGIN = 1.03;
    static final double SETTLE_MARGIN = 1.04;
    static final double LOWER_HEADROOM = 0.99;
    static final double LOWER_STEP = 0.95;
    static final int LOWER_AFTER_FRAMES = 120;
    static final long MIN_INTERVAL_NANOS = 1_000_000L;
    static final long MAX_INTERVAL_NANOS = 50_000_000L;

    private final long[] busy = new long[WINDOW];
    private final long[] sorted = new long[WINDOW];
    private int cursor;
    private int count;
    private int sinceRecompute;
    private int sinceRaise;
    private long target;

    public void reset() {
        cursor = 0;
        count = 0;
        sinceRecompute = 0;
        sinceRaise = 0;
        target = 0L;
    }

    /**
     * Records a completed real frame's busy duration and returns the target
     * frame interval in nanoseconds (or {@code userCapNanos} when unpaced).
     *
     * <p>{@code userCapNanos} is applied only as an output floor and never
     * enters the internal {@code target}, so lifting an FPS limit frees the
     * frame rate immediately.
     */
    public long onFrame(long busyNanos, long userCapNanos) {
        long clampedBusy = Math.max(0L, busyNanos);
        long safeCap = Math.max(0L, userCapNanos);
        long floor = Math.max(MIN_INTERVAL_NANOS, safeCap);

        busy[cursor] = clampedBusy;
        cursor = (cursor + 1) % WINDOW;
        if (count < WINDOW) count++;
        sinceRaise++;
        sinceRecompute++;

        if (count == WINDOW && (target == 0L || sinceRecompute >= RECOMPUTE_FRAMES)) {
            sinceRecompute = 0;
            recompute();
        }

        if (target == 0L) return safeCap;
        long interval = Math.max(target, floor);
        // Below 20 real FPS, stop pacing and respect only the user's explicit cap.
        return interval > MAX_INTERVAL_NANOS ? safeCap : interval;
    }

    public long targetIntervalNanos() {
        return target;
    }

    public int sampleCount() {
        return count;
    }

    private void recompute() {
        System.arraycopy(busy, 0, sorted, 0, WINDOW);
        Arrays.sort(sorted);
        long p90 = sorted[(int) (WINDOW * 0.90)];
        long p95 = sorted[(int) (WINDOW * 0.95)];

        if (target == 0L) {
            target = Math.max(MIN_INTERVAL_NANOS, (long) (p95 * SETTLE_MARGIN));
            sinceRaise = 0;
            return;
        }

        long missCutoff = target + MISS_TOLERANCE_NANOS;
        int misses = 0;
        for (int i = 0; i < WINDOW; i++) {
            if (busy[i] > missCutoff) misses++;
        }
        if (misses > WINDOW * MISS_FRACTION) {
            long raised = Math.max(MIN_INTERVAL_NANOS, (long) (p90 * RAISE_MARGIN));
            if (raised > target) {
                target = raised;
                sinceRaise = 0;
            }
            return;
        }

        long settled = (long) (p95 * SETTLE_MARGIN);
        if (sinceRaise >= LOWER_AFTER_FRAMES && settled < target * LOWER_HEADROOM) {
            long stepped = (long) (target * LOWER_STEP);
            target = Math.max(MIN_INTERVAL_NANOS, Math.max(settled, stepped));
            sinceRaise = 0;
        }
    }
}
