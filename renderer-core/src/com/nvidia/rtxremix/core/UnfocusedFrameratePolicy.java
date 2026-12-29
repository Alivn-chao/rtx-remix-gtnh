/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * The framerate cap applied while the game window is unfocused.
 *
 * <p>The cap only ever lowers the focused limit supplied by Minecraft. At
 * {@link #UNLIMITED} (Minecraft 1.7.10's max framerate slider top, 260), the
 * cap is disabled and the focused limit is returned unchanged.</p>
 */
public final class UnfocusedFrameratePolicy {
    public static final int MIN = 10;
    public static final int STEP = 10;
    public static final int UNLIMITED = 260;
    public static final int DEFAULT = 10;

    private static volatile int limit = DEFAULT;

    private UnfocusedFrameratePolicy() {}

    public static int get() {
        return limit;
    }

    public static void set(int framerate) {
        limit = clamp(framerate);
    }

    public static int clamp(int framerate) {
        if (framerate >= UNLIMITED) return UNLIMITED;
        int clamped = Math.max(MIN, Math.min(UNLIMITED, framerate));
        return ((clamped + STEP / 2) / STEP) * STEP;
    }

    /**
     * @param vanillaLimit the limit Minecraft would use with the window focused
     * @return the limit to use while the window is unfocused
     */
    public static int apply(int vanillaLimit) {
        int current = limit;
        if (current >= UNLIMITED) return vanillaLimit;
        return Math.min(vanillaLimit, current);
    }
}
