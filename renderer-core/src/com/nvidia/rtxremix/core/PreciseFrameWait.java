/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Objects;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Pure-JDK adaptive park-then-spin deadline waiter with zero Win32/JNI dependencies
 * and zero per-frame allocations.
 *
 * <p>Parks for the bulk of the interval using {@link LockSupport#parkNanos(long)},
 * continuously learns the OS timer overshoot granularity (up to 20 ms), and spins
 * with {@link Thread#onSpinWait()} across the final sub-millisecond tail.
 */
public final class PreciseFrameWait {
    static final long SPIN_MARGIN_NANOS = 500_000L;
    static final long INITIAL_OVERSHOOT_NANOS = 2_000_000L;
    static final long MAX_COUNTED_OVERSHOOT_NANOS = 20_000_000L;
    static final int DECAY = 64;
    static final int INITIAL_RELAX = 256;
    static final int MAX_RELAX = 1 << 16;

    private final LongSupplier clock;
    private final LongConsumer parker;
    private final Runnable spinner;
    private long overshoot = INITIAL_OVERSHOOT_NANOS;
    private int relax = INITIAL_RELAX;
    private boolean relaxed;

    public PreciseFrameWait() {
        this(System::nanoTime, LockSupport::parkNanos, Thread::onSpinWait);
    }

    PreciseFrameWait(LongSupplier clock, LongConsumer parker, Runnable spinner) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.parker = Objects.requireNonNull(parker, "parker");
        this.spinner = Objects.requireNonNull(spinner, "spinner");
    }

    public void until(long deadlineNanos) {
        boolean parked = false;
        long now = clock.getAsLong();
        while (deadlineNanos - now > overshoot + SPIN_MARGIN_NANOS) {
            long request = deadlineNanos - now - overshoot - SPIN_MARGIN_NANOS;
            parker.accept(request);
            long woke = clock.getAsLong();
            long overshot = woke - now - request;
            calibrate(overshot);
            parked = true;
            now = woke;
        }
        if (!parked) {
            relax();
        }
        while (now < deadlineNanos) {
            spinner.run();
            now = clock.getAsLong();
        }
    }

    private void calibrate(long overshot) {
        boolean afterRelaxing = relaxed;
        relaxed = false;
        if (overshot < 0L || overshot > MAX_COUNTED_OVERSHOOT_NANOS) return;
        if (overshot >= overshoot) {
            overshoot = overshot;
            if (afterRelaxing) {
                relax = Math.min(relax * 2, MAX_RELAX);
            }
        } else {
            overshoot -= (overshoot - overshot) / DECAY;
            relax = INITIAL_RELAX;
        }
    }

    private void relax() {
        if (overshoot > INITIAL_OVERSHOOT_NANOS) {
            long delta = Math.max(1L, (overshoot - INITIAL_OVERSHOOT_NANOS) / relax);
            overshoot -= delta;
            relaxed = true;
        }
    }

    public long estimatedOvershootNanos() {
        return overshoot;
    }

    int relaxDivisor() {
        return relax;
    }
}
