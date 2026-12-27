/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

final class FrameGenPacingTest {
    @Test
    void pacerConvergesRaisesOnMissesAndSettlesDown() {
        var pacer = new FrameGenPacer();
        long interval = 0L;
        // Fill 128-frame window with steady 12 ms frames -> target ~ 12.48 ms.
        for (int i = 0; i < FrameGenPacer.WINDOW; i++) {
            interval = pacer.onFrame(12_000_000L, 0L);
        }
        assertEquals((long) (12_000_000L * FrameGenPacer.SETTLE_MARGIN), interval);

        // User FPS cap acts only as floor and lifts immediately.
        assertEquals(20_000_000L, pacer.onFrame(12_000_000L, 20_000_000L));
        assertEquals(interval, pacer.onFrame(12_000_000L, 0L));

        // Inject 15 slower 16 ms frames (> 5% miss rate across 128 frames) -> raises toward p90 * 1.03.
        long raised = interval;
        for (int i = 0; i < 20; i++) {
            raised = pacer.onFrame(16_000_000L, 0L);
        }
        assertTrue(raised > interval, "Expected pacer to raise target on >5% misses");

        // Feed fast 8 ms frames for > LOWER_AFTER_FRAMES + WINDOW -> settles smoothly down by <= 5% per step.
        long previous = raised;
        for (int i = 0; i < 280; i++) {
            previous = pacer.onFrame(8_000_000L, 0L);
        }
        assertTrue(previous < raised, "Expected pacer to settle down after sustained headroom");
    }

    @Test
    void pacerStopsPacingBelow20RealFps() {
        var pacer = new FrameGenPacer();
        long out = 0L;
        for (int i = 0; i < FrameGenPacer.WINDOW; i++) {
            out = pacer.onFrame(55_000_000L, 0L);
        }
        assertEquals(0L, out, "Intervals above 50ms must fall back to unpaced userCapNanos");
    }

    @Test
    void preciseFrameWaitCalibratesOvershootAndSpinsFinalTail() {
        var now = new AtomicLong(100_000_000L);
        var parks = new AtomicInteger();
        var spins = new AtomicInteger();
        // Simulate OS timer with +3 ms overshoot on every park call.
        var waiter = new PreciseFrameWait(
                now::get,
                req -> {
                    parks.incrementAndGet();
                    now.addAndGet(req + 3_000_000L);
                },
                () -> {
                    spins.incrementAndGet();
                    now.addAndGet(100_000L);
                });

        // First wait discovers the 3 ms OS park overshoot and immediately calibrates to 3 ms.
        waiter.until(now.get() + 10_000_000L);
        assertEquals(1, parks.get());
        assertEquals(3_000_000L, waiter.estimatedOvershootNanos());
        assertTrue(now.get() >= 110_000_000L);

        // Second wait with calibrated 3 ms overshoot wakes 0.5 ms early and spins the exact tail!
        long secondDeadline = now.get() + 10_000_000L;
        waiter.until(secondDeadline);
        assertEquals(2, parks.get());
        assertTrue(spins.get() > 0, "Calibrated wait should spin across the final 0.5ms margin");
        assertEquals(secondDeadline, now.get());

        // Short spin-only wait gently relaxes overshoot back toward 2 ms.
        long before = waiter.estimatedOvershootNanos();
        waiter.until(now.get() + 500_000L);
        assertTrue(waiter.estimatedOvershootNanos() < before);
    }

    @Test
    void frameGenPacingSuppressesVanillaLimiterAndAvoidsDriftAndBurstCatchup() {
        var now = new AtomicLong(1_000_000_000L);
        var pacer = new FrameGenPacer();
        var waiter = new PreciseFrameWait(
                now::get,
                req -> now.addAndGet(req),
                () -> now.addAndGet(100_000L));
        var pacing = new FrameGenPacing(pacer, waiter, now::get, true);

        assertTrue(pacing.shouldRunVanillaLimiter(120));
        // Engage on first active FG frame.
        pacing.afterPresent(true);
        assertTrue(pacing.isEngaged());
        assertFalse(pacing.shouldRunVanillaLimiter(100));

        // 100 FPS user cap = 10 ms; frame finishes in 6 ms -> waiter advances to +10 ms.
        now.addAndGet(6_000_000L);
        pacing.afterPresent(true);
        assertTrue(now.get() >= 1_010_000_000L);
        assertEquals(1L, pacing.pacedFrames());

        // Turning FG off disengages cleanly and re-enables vanilla limiter.
        pacing.afterPresent(false);
        assertFalse(pacing.isEngaged());
        assertTrue(pacing.shouldRunVanillaLimiter(60));
    }

    @Test
    void presentWaitPolicySettlesAndVetoesAfterThreeStrikesInWindow() {
        var policy = new PresentWaitPolicy(true);
        assertEquals(PresentWaitPolicy.Mode.NO_WORLD, policy.evaluate(false, false, false));
        for (int i = 0; i < PresentWaitPolicy.SETTLE_FRAMES; i++) {
            assertEquals(PresentWaitPolicy.Mode.SETTLING, policy.evaluate(true, false, false));
        }
        assertEquals(PresentWaitPolicy.Mode.PIPELINED, policy.evaluate(true, false, false));
        assertTrue(policy.lastPresentPipelined());

        // Opening a GUI screen re-arms settling.
        assertEquals(PresentWaitPolicy.Mode.SCREEN_OPEN, policy.evaluate(true, false, true));
        assertEquals(PresentWaitPolicy.Mode.SETTLING, policy.evaluate(true, false, false));

        // Three failures within 600 frames permanently veto pipelining.
        assertFalse(policy.recordFailure());
        policy.evaluate(true, false, false);
        assertFalse(policy.recordFailure());
        policy.evaluate(true, false, false);
        assertTrue(policy.recordFailure());
        assertTrue(policy.isVetoed());
        assertEquals(PresentWaitPolicy.Mode.VETOED, policy.evaluate(true, false, false));
    }
}
