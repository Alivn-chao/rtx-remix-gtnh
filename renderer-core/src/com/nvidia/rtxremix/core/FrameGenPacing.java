/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Coordinates {@link FrameGenPacer} and {@link PreciseFrameWait} around window present,
 * maintaining drift-free frame cadence without burst catch-up after hitches.
 */
public final class FrameGenPacing {
    public static final String KILL_SWITCH_PROPERTY = "rtxremix.gtnh.frameGenPacing";
    static final long LATE_WAKE_NANOS = 1_000_000L;

    private static final boolean ALLOWED = !Boolean.FALSE.toString()
            .equalsIgnoreCase(System.getProperty(KILL_SWITCH_PROPERTY));

    private final FrameGenPacer pacer;
    private final PreciseFrameWait wait;
    private final LongSupplier clock;
    private final boolean allowed;
    private boolean enabled = true;
    private boolean engaged;
    private long frameStart;
    private long userCapNanos;
    private long lastIntervalNanos;
    private long pacedFrames;

    public FrameGenPacing() {
        this(new FrameGenPacer(), new PreciseFrameWait(), System::nanoTime, ALLOWED);
    }

    FrameGenPacing(FrameGenPacer pacer, PreciseFrameWait wait, LongSupplier clock, boolean allowed) {
        this.pacer = Objects.requireNonNull(pacer, "pacer");
        this.wait = Objects.requireNonNull(wait, "wait");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.allowed = allowed;
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        if (!enabled) reset();
    }

    public boolean isEnabled() {
        return enabled && allowed;
    }

    public boolean isEngaged() {
        return engaged;
    }

    public void reset() {
        pacer.reset();
        engaged = false;
        frameStart = 0L;
        userCapNanos = 0L;
        lastIntervalNanos = 0L;
    }

    /**
     * Records the user's requested FPS limit and returns whether Minecraft's coarse
     * vanilla limiter should still run. When pacing is engaged, returns {@code false}
     * so only the precise pacer sleeps.
     */
    public boolean shouldRunVanillaLimiter(int framerateLimit) {
        userCapNanos = framerateLimit > 0 ? 1_000_000_000L / framerateLimit : 0L;
        return !engaged;
    }

    /**
     * Called on the client render thread immediately after presenting a frame.
     * Never invoke inside the OS/SDL main-thread executor.
     */
    public void afterPresent(boolean frameGenerationActive) {
        if (!frameGenerationActive || !enabled || !allowed) {
            if (engaged) reset();
            return;
        }
        long now = clock.getAsLong();
        if (!engaged) {
            pacer.reset();
            engaged = true;
            frameStart = now;
            userCapNanos = 0L;
            lastIntervalNanos = 0L;
            return;
        }
        long busy = Math.max(0L, now - frameStart);
        long cap = userCapNanos;
        userCapNanos = 0L;
        long interval = pacer.onFrame(busy, cap);
        lastIntervalNanos = interval;
        long deadline = frameStart + interval;
        if (interval > 0L && deadline > now) {
            wait.until(deadline);
            long woke = clock.getAsLong();
            frameStart = (woke - deadline > LATE_WAKE_NANOS) ? woke : deadline;
            pacedFrames++;
        } else {
            frameStart = now;
        }
    }

    public long targetIntervalNanos() {
        return pacer.targetIntervalNanos();
    }

    public long lastIntervalNanos() {
        return lastIntervalNanos;
    }

    public long pacedFrames() {
        return pacedFrames;
    }

    public String status() {
        if (!engaged) return "";
        long targetUs = pacer.targetIntervalNanos() / 1_000L;
        if (targetUs <= 0L) return "FG pacing warming (" + pacer.sampleCount() + "/" + FrameGenPacer.WINDOW + ")";
        double fps = 1_000_000.0 / targetUs;
        return String.format(java.util.Locale.ROOT, "FG pacing %.2f ms (%.1f real FPS, overshoot %.2f ms)",
                targetUs / 1000.0, fps, wait.estimatedOvershootNanos() / 1_000_000.0);
    }
}
