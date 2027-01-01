/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class EtFuturumLightsTest {

    @Test
    void etFuturumLightColorsHaveDistinctPalettes() {
        assertTrue(BlockLightColor.SOUL_CYAN.blue() > BlockLightColor.SOUL_CYAN.red());
        assertTrue(BlockLightColor.AMETHYST_VIOLET.blue() > BlockLightColor.AMETHYST_VIOLET.green());
        assertTrue(BlockLightColor.END_ROD_PEARL.red() > 0.9f && BlockLightColor.END_ROD_PEARL.blue() > 0.75f);
        assertTrue(BlockLightColor.CAMPFIRE_WARM.red() > BlockLightColor.CAMPFIRE_WARM.blue());
    }
}
