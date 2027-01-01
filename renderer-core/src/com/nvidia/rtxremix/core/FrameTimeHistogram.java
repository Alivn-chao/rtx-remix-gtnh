/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 RTX Remix for Minecraft Community Edition contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Arrays;
import java.util.Locale;

/**
 * Allocation-free wall-clock frame-time histogram in 0.25 ms buckets up to 100 ms
 * (plus one overflow bucket). The mean and extremes are exact. Percentiles
 * use bucket upper bounds, with the observed maximum for the overflow bucket.
 *
 * <p>Ported from upstream Community Edition {@code FrameTimeHistogram}.</p>
 */
public final class FrameTimeHistogram {
    public static final long BUCKET_NANOS = 250_000L;
    public static final int BUCKETS = 400;

    private final int[] counts = new int[BUCKETS + 1];
    private int count;
    private long totalNanos;
    private long minNanos = Long.MAX_VALUE;
    private long maxNanos;

    public void add(long nanos) {
        if (nanos <= 0L) return;
        int bucket = nanos >= BUCKET_NANOS * BUCKETS ? BUCKETS : (int) (nanos / BUCKET_NANOS);
        counts[bucket]++;
        count++;
        totalNanos += nanos;
        if (nanos < minNanos) minNanos = nanos;
        if (nanos > maxNanos) maxNanos = nanos;
    }

    public int count() { return count; }
    public long totalNanos() { return totalNanos; }
    public double meanMillis() { return count == 0 ? 0.0 : totalNanos / (double) count / 1_000_000.0; }
    public double minMillis() { return count == 0 ? 0.0 : minNanos / 1_000_000.0; }
    public double maxMillis() { return maxNanos / 1_000_000.0; }
    public double fps() { return totalNanos <= 0L ? 0.0 : count * 1.0e9 / totalNanos; }

    public double percentileMillis(double q) {
        if (count == 0) return 0.0;
        long rank = (long) Math.ceil(q * count);
        rank = Math.max(1L, Math.min(count, rank));
        long seen = 0L;
        for (int bucket = 0; bucket < BUCKETS; bucket++) {
            seen += counts[bucket];
            if (seen >= rank) {
                return Math.min((bucket + 1) * BUCKET_NANOS, maxNanos) / 1_000_000.0;
            }
        }
        return maxNanos / 1_000_000.0;
    }

    public double onePercentLowFps() {
        double p99 = percentileMillis(0.99);
        return p99 <= 0.0 ? 0.0 : 1000.0 / p99;
    }

    public double pointOnePercentLowFps() {
        double p999 = percentileMillis(0.999);
        return p999 <= 0.0 ? 0.0 : 1000.0 / p999;
    }

    public String formatSummary(String label) {
        if (count == 0) return "RTX Remix bench (" + label + "): 0 frames recorded.";
        return String.format(Locale.ROOT,
                "RTX Remix bench [%s]: %d frames (%.1fs) | Avg %.1f FPS (%.2f ms) | P95 %.2f ms"
                        + " | 1%% Low %.1f FPS (P99 %.2f ms) | 0.1%% Low %.1f FPS (P99.9 %.2f ms) | Max %.2f ms",
                label, count, totalNanos * 1.0e-9, fps(), meanMillis(), percentileMillis(0.95),
                onePercentLowFps(), percentileMillis(0.99),
                pointOnePercentLowFps(), percentileMillis(0.999), maxMillis());
    }

    public void reset() {
        Arrays.fill(counts, 0);
        count = 0;
        totalNanos = 0L;
        minNanos = Long.MAX_VALUE;
        maxNanos = 0L;
    }
}
