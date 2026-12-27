/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ShoreFoamMathTest {
    @Test
    void generatesSeamlessLoopingSpriteSheetStrongestAtShoreEdge() {
        byte[] sheet = ShoreFoamMath.generateSpriteSheet();
        assertEquals(ShoreFoamMath.SHEET_WIDTH * ShoreFoamMath.SHEET_HEIGHT * 4, sheet.length);

        long shoreAlphaSum = 0;
        long innerAlphaSum = 0;
        for (int x = 0; x < ShoreFoamMath.FRAME_WIDTH; x++) {
            // Row 2 near shore edge vs row 29 near open water in frame 0.
            shoreAlphaSum += Byte.toUnsignedInt(sheet[(2 * ShoreFoamMath.SHEET_WIDTH + x) * 4 + 3]);
            innerAlphaSum += Byte.toUnsignedInt(sheet[(29 * ShoreFoamMath.SHEET_WIDTH + x) * 4 + 3]);
        }
        assertTrue(shoreAlphaSum > innerAlphaSum * 3,
                "Shore edge must have significantly stronger foam alpha than open-water tail");
        assertTrue(shoreAlphaSum > 2000, "Shore foam must produce visible white froth pixels");

        // Bilinear height interpolation sanity check.
        assertEquals(0.875f, ShoreFoamMath.interpolateCornerHeight(0.875f, 0.875f, 0.875f, 0.875f, 0.38f, 0.5f), 1e-5f);
        assertEquals(0.5f, ShoreFoamMath.interpolateCornerHeight(0.0f, 1.0f, 0.0f, 1.0f, 0.5f, 0.5f), 1e-5f);
    }
}
