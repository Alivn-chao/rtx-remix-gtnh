/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Tracks post-join / dimension-switch frame bursts and signals when heavy chunk uploads
 * should be paced so 1% low frame times stay smooth during initial scene warming.
 *
 * <p>Ported and adapted from upstream Community Edition {@code JoinBurstHold}.</p>
 */
public final class JoinBurstHold {
    public static final long SLOW_FRAME_NANOS = 45_000_000L; // 45 ms (~22 FPS)
    public static final int SETTLE_STREAK = 6;
    public static final long MAX_HOLD_NANOS = 4_000_000_000L; // 4 s hard cap

    private boolean holding;
    private long startNanos;
    private long lastFrameNanos;
    private int fastStreak;

    public void begin(long nowNanos) {
        holding = true;
        startNanos = nowNanos;
        lastFrameNanos = nowNanos;
        fastStreak = 0;
    }

    public void reset() {
        holding = false;
        fastStreak = 0;
    }

    /** Advances hold state with the current frame timestamp. Returns true while burst is still settling. */
    public boolean update(long nowNanos) {
        if (!holding) return false;
        if (nowNanos - startNanos >= MAX_HOLD_NANOS) {
            holding = false;
            return false;
        }
        long dt = nowNanos - lastFrameNanos;
        lastFrameNanos = nowNanos;
        if (dt > 0L && dt < SLOW_FRAME_NANOS) {
            fastStreak++;
            if (fastStreak >= SETTLE_STREAK) {
                holding = false;
                return false;
            }
        } else if (dt >= SLOW_FRAME_NANOS) {
            fastStreak = 0;
        }
        return true;
    }

    public boolean isHolding() {
        return holding;
    }
}
