/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core.light;

/** TerrainLight's power test, using the previous retained selection instead of a per-frame handle. */
public final class TerrainLightReach {
    private static final double FOUR_PI = 4.0 * Math.PI;
    private static final float HYSTERESIS = 1.5f;

    private TerrainLightReach() {}

    public static boolean shouldDraw(float power, double distanceSq, float threshold, boolean retained) {
        double weight = power / (FOUR_PI * Math.max(1.0, distanceSq));
        float floor = retained ? threshold / HYSTERESIS : threshold;
        return weight >= floor;
    }

    public static float thresholdFor(int reachBlocks, float referencePower) {
        double reach = Math.max(1, reachBlocks);
        return (float) (referencePower / (FOUR_PI * reach * reach));
    }
}
