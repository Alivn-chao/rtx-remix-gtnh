/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Playback clocks for {@link CameraPath}: stall-resilient wall-clock ({@link Presentation})
 * and deterministic frame-stepped 60 FPS ({@link Fixed60}).
 */
public interface PlaybackClock {
    enum Mode { TIME, FIXED_60 }

    double advance(long nowNanos, double speed);
    double positionSeconds();
    void seek(double seconds, long nowNanos);
    void pause();
    void resume(long nowNanos);
    boolean isPaused();
    Mode mode();

    /**
     * Real-time presentation clock matching upstream CE stall bounds:
     * clamps frame stalls >100 ms to 50 ms, caps catchup at 1.25× (max 100 ms step),
     * drops lag >250 ms, and ignores hard gaps >1 s.
     */
    final class Presentation implements PlaybackClock {
        static final long STALL_THRESHOLD_NS = 100_000_000L;
        static final long STALL_ADVANCE_NS = 50_000_000L;
        static final long MAX_LAG_NS = 250_000_000L;
        static final long MAX_STEP_NS = 100_000_000L;
        static final long HARD_GAP_NS = 1_000_000_000L;
        static final double CATCHUP_RATE = 1.25;

        private double positionSec;
        private long lastNowNanos;
        private long pendingLagNs;
        private boolean started;
        private boolean paused;

        public Presentation(long startNanos) {
            this.lastNowNanos = startNanos;
            this.started = true;
        }

        @Override
        public double advance(long nowNanos, double speed) {
            if (paused) {
                lastNowNanos = nowNanos;
                return positionSec;
            }
            if (!started) {
                lastNowNanos = nowNanos;
                started = true;
                return positionSec;
            }
            long rawDt = Math.max(0L, nowNanos - lastNowNanos);
            lastNowNanos = nowNanos;
            long stepNs;
            if (rawDt >= HARD_GAP_NS) {
                stepNs = 0L;
                pendingLagNs = 0L;
            } else if (rawDt > STALL_THRESHOLD_NS) {
                stepNs = STALL_ADVANCE_NS;
                pendingLagNs = Math.min(MAX_LAG_NS, pendingLagNs + (rawDt - STALL_ADVANCE_NS));
            } else {
                long catchup = 0L;
                if (pendingLagNs > 0L) {
                    long budget = Math.min(pendingLagNs, Math.round(rawDt * (CATCHUP_RATE - 1.0)));
                    catchup = budget;
                    pendingLagNs -= budget;
                }
                stepNs = Math.min(MAX_STEP_NS, rawDt + catchup);
            }
            positionSec += (stepNs * 1.0e-9) * Math.max(0.05, speed);
            return positionSec;
        }

        @Override public double positionSeconds() { return positionSec; }

        @Override
        public void seek(double seconds, long nowNanos) {
            positionSec = Math.max(0.0, seconds);
            lastNowNanos = nowNanos;
            pendingLagNs = 0L;
            started = true;
        }

        @Override public void pause() { paused = true; }

        @Override
        public void resume(long nowNanos) {
            paused = false;
            lastNowNanos = nowNanos;
            pendingLagNs = 0L;
        }

        @Override public boolean isPaused() { return paused; }
        @Override public Mode mode() { return Mode.TIME; }
    }

    /** Deterministic 60 FPS frame-stepped clock (exact 1/60 s per rendered frame). */
    final class Fixed60 implements PlaybackClock {
        private static final double STEP_SEC = 1.0 / 60.0;
        private double positionSec;
        private boolean firstFrame = true;
        private boolean paused;

        @Override
        public double advance(long nowNanos, double speed) {
            if (paused) return positionSec;
            if (firstFrame) {
                firstFrame = false;
                return positionSec;
            }
            positionSec += STEP_SEC * Math.max(0.05, speed);
            return positionSec;
        }

        @Override public double positionSeconds() { return positionSec; }

        @Override
        public void seek(double seconds, long nowNanos) {
            positionSec = Math.max(0.0, seconds);
            firstFrame = true;
        }

        @Override public void pause() { paused = true; }
        @Override public void resume(long nowNanos) { paused = false; }
        @Override public boolean isPaused() { return paused; }
        @Override public Mode mode() { return Mode.FIXED_60; }
    }
}
