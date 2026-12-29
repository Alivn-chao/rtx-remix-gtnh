/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Safety state machine governing pipelined Vulkan present
 * ({@code PresentInfo.disableCpuWaitForExternalSemaphores}).
 *
 * <p>Requires {@value #SETTLE_FRAMES} consecutive steady world frames before
 * disabling the synchronous CPU wait, re-arms on any discontinuity (world switch,
 * resize, GUI screen), and permanently vetoes pipelining for the session if
 * {@value #STRIKE_LIMIT} present failures occur within {@value #STRIKE_WINDOW_FRAMES} frames.
 */
public final class PresentWaitPolicy {
    public enum Mode {
        OFF,
        VETOED,
        NO_WORLD,
        REMIX_MENU,
        SCREEN_OPEN,
        SETTLING,
        PIPELINED
    }

    public static final int SETTLE_FRAMES = 4;
    public static final int STRIKE_LIMIT = 3;
    public static final long STRIKE_WINDOW_FRAMES = 600L;

    private final long[] strikeFrames = new long[STRIKE_LIMIT];
    private boolean enabled;
    private boolean vetoed;
    private int settleRemaining = SETTLE_FRAMES;
    private int strikeCount;
    private int strikeCursor;
    private long frameIndex;
    private boolean lastPresentPipelined;
    private Mode lastMode = Mode.OFF;

    public PresentWaitPolicy(boolean enabled) {
        this.enabled = enabled;
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        discontinuity();
    }

    public boolean isEnabled() {
        return enabled && !vetoed;
    }

    public void discontinuity() {
        settleRemaining = SETTLE_FRAMES;
        lastPresentPipelined = false;
    }

    public Mode evaluate(boolean hasWorld, boolean remixMenuOpen, boolean screenOpen) {
        frameIndex++;
        Mode mode;
        if (!enabled) {
            mode = Mode.OFF;
            settleRemaining = SETTLE_FRAMES;
        } else if (vetoed) {
            mode = Mode.VETOED;
            settleRemaining = SETTLE_FRAMES;
        } else if (!hasWorld) {
            mode = Mode.NO_WORLD;
            settleRemaining = SETTLE_FRAMES;
        } else if (remixMenuOpen) {
            mode = Mode.REMIX_MENU;
            settleRemaining = SETTLE_FRAMES;
        } else if (screenOpen) {
            mode = Mode.SCREEN_OPEN;
            settleRemaining = SETTLE_FRAMES;
        } else if (settleRemaining > 0) {
            settleRemaining--;
            mode = Mode.SETTLING;
        } else {
            mode = Mode.PIPELINED;
        }
        lastMode = mode;
        lastPresentPipelined = (mode == Mode.PIPELINED);
        return mode;
    }

    /**
     * Records a present error; returns {@code true} if the strike budget has been
     * exhausted and pipelined present is now vetoed for the remainder of the session.
     */
    public boolean recordFailure() {
        settleRemaining = SETTLE_FRAMES;
        lastPresentPipelined = false;
        if (vetoed) return true;
        strikeFrames[strikeCursor] = frameIndex;
        strikeCursor = (strikeCursor + 1) % STRIKE_LIMIT;
        if (strikeCount < STRIKE_LIMIT) strikeCount++;
        if (strikeCount >= STRIKE_LIMIT) {
            long oldest = strikeFrames[strikeCursor];
            if (frameIndex - oldest < STRIKE_WINDOW_FRAMES) {
                vetoed = true;
                lastMode = Mode.VETOED;
                return true;
            }
        }
        return false;
    }

    public boolean lastPresentPipelined() {
        return lastPresentPipelined;
    }

    public boolean isVetoed() {
        return vetoed;
    }

    public Mode lastMode() {
        return lastMode;
    }
}
