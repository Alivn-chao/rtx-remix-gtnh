/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DimensionSkyProfileTest {
    @Test
    void classifiesOverworldSpaceAndTwilightForest() {
        var ow = DimensionSkyProfile.classify(0, "net.minecraft.world.WorldProviderSurface",
                false, false, false, 1f, 0, 0, 0, 0);
        assertEquals(DimensionSkyProfile.Kind.OVERWORLD_ATMOSPHERIC, ow.kind());

        var moon = DimensionSkyProfile.classify(-28, "micdoodle8.mods.galacticraft.core.dimension.WorldProviderMoon",
                false, true, false, 1.0f, 7.0, 0f, 0f, 0f);
        assertEquals(DimensionSkyProfile.Kind.SPACE_AIRLESS, moon.kind());
        assertEquals("space", moon.confChannel());
        assertTrue(moon.drawEarthDisc());
        assertFalse(moon.drawMoon());
        assertEquals(1.0f, moon.starBrightnessFloor(), 1e-4f);
        assertTrue(moon.ambientFillScale() < 0.05f);

        var mars = DimensionSkyProfile.classify(-29, "micdoodle8.mods.galacticraft.planets.mars.dimension.WorldProviderMars",
                false, true, true, 0.65f, 3.0, 0.62f, 0.30f, 0.18f);
        assertEquals(DimensionSkyProfile.Kind.SPACE_ATMOSPHERE, mars.kind());
        assertEquals("space_atmosphere", mars.confChannel());
        assertFalse(mars.drawEarthDisc());
        assertTrue(mars.skyTintR() > mars.skyTintB());

        var tf = DimensionSkyProfile.classify(7, "twilightforest.world.WorldProviderTwilightForest",
                false, false, false, 1.0f, 0.0, 0f, 0f, 0f);
        assertEquals(DimensionSkyProfile.Kind.TWILIGHT_FOREST, tf.kind());
        assertEquals("twilight_forest", tf.confChannel());
        assertTrue(tf.drawAurora());
        assertTrue(tf.isCustomRtxSky());
    }

    @Test
    void generatesAuroraAndEarthDiscTextures() {
        byte[] aurora = DimensionSkyProfile.buildAuroraTexture();
        assertEquals(DimensionSkyProfile.AURORA_WIDTH * DimensionSkyProfile.AURORA_HEIGHT * 4, aurora.length);
        int row = DimensionSkyProfile.AURORA_HEIGHT / 3;
        int maxAlpha = 0;
        for (int x = 0; x < DimensionSkyProfile.AURORA_WIDTH; x++) {
            int a = aurora[(row * DimensionSkyProfile.AURORA_WIDTH + x) * 4 + 3] & 0xFF;
            if (a > maxAlpha) maxAlpha = a;
        }
        assertTrue(maxAlpha > 140, "Expected luminous aurora curtain peak alpha, got " + maxAlpha);
        int topEdgeAlpha = aurora[((DimensionSkyProfile.AURORA_HEIGHT - 1) * DimensionSkyProfile.AURORA_WIDTH + 64) * 4 + 3] & 0xFF;
        assertTrue(topEdgeAlpha < 20, "Expected aurora upper edge fade, got " + topEdgeAlpha);

        byte[] earth = DimensionSkyProfile.buildEarthDiscTexture();
        assertEquals(DimensionSkyProfile.EARTH_SIZE * DimensionSkyProfile.EARTH_SIZE * 4, earth.length);
        int center = ((DimensionSkyProfile.EARTH_SIZE / 2) * DimensionSkyProfile.EARTH_SIZE + (DimensionSkyProfile.EARTH_SIZE / 2)) * 4;
        assertEquals(255, earth[center + 3] & 0xFF);
        assertEquals(0, earth[3] & 0xFF, "Corners outside globe must be transparent");
    }
}
