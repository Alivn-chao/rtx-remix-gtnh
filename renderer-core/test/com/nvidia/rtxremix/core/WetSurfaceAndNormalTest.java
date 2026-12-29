/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class WetSurfaceAndNormalTest {
    @Test
    void octahedralNormalRoundTripsFlatAndTiltedDirections() {
        byte[] rg = new byte[2];
        float[] decoded = new float[3];

        OctahedralNormal.encode(0f, 0f, 1f, rg, 0);
        OctahedralNormal.decode(rg[0], rg[1], decoded);
        assertEquals(0f, decoded[0], 0.02f);
        assertEquals(0f, decoded[1], 0.02f);
        assertEquals(1f, decoded[2], 0.02f);

        float inv = (float) (1.0 / Math.sqrt(0.3 * 0.3 + (-0.4) * (-0.4) + 0.85 * 0.85));
        float tx = 0.3f * inv, ty = -0.4f * inv, tz = 0.85f * inv;
        OctahedralNormal.encode(tx, ty, tz, rg, 0);
        OctahedralNormal.decode(rg[0], rg[1], decoded);
        assertEquals(tx, decoded[0], 0.03f);
        assertEquals(ty, decoded[1], 0.03f);
        assertEquals(tz, decoded[2], 0.03f);
    }

    @Test
    void wetnessRampsUpFastAndDriesSlowly() {
        float w = 0f;
        for (int i = 0; i < 80; i++) {
            w = WetSurfaceMath.advanceWetness(w, 1.0f, 0.25f);
        }
        assertEquals(1.0f, w, 1e-4f);
        assertEquals(WetSurfaceMath.LEVELS, WetSurfaceMath.quantizeLevel(w));

        // 20 seconds of dry weather reduces wetness by ~20/90 (~0.222).
        for (int i = 0; i < 80; i++) {
            w = WetSurfaceMath.advanceWetness(w, 0.0f, 0.25f);
        }
        assertEquals(1.0f - 20.0f / 90.0f, w, 0.01f);
        assertTrue(WetSurfaceMath.quantizeLevel(w) > 0 && WetSurfaceMath.quantizeLevel(w) < WetSurfaceMath.LEVELS);
    }

    @Test
    void puddleMaskIsZeroWhenDryAndPopulatedWhenWet() {
        float[] depth = WetSurfaceMath.generatePuddleDepthField();
        byte[] rgba = new byte[WetSurfaceMath.PUDDLE_SIZE * WetSurfaceMath.PUDDLE_SIZE * 4];
        WetSurfaceMath.fillPuddleRgba(depth, 0, rgba);
        int nonZeroDry = 0;
        for (int i = 3; i < rgba.length; i += 4) {
            if (rgba[i] != 0) nonZeroDry++;
        }
        assertEquals(0, nonZeroDry);

        WetSurfaceMath.fillPuddleRgba(depth, WetSurfaceMath.LEVELS, rgba);
        int nonZeroWet = 0;
        for (int i = 3; i < rgba.length; i += 4) {
            if ((rgba[i] & 0xFF) > 10) nonZeroWet++;
        }
        assertTrue(nonZeroWet > 10_000 && nonZeroWet < WetSurfaceMath.PUDDLE_SIZE * WetSurfaceMath.PUDDLE_SIZE,
                "Expected partial puddle coverage at full wetness, got " + nonZeroWet);

        assertTrue(WetSurfaceMath.pools("stonebrick"));
        assertTrue(WetSurfaceMath.pools("gregtech:gt.blockcasings"));
        assertFalse(WetSurfaceMath.pools("grass_top"));
        assertFalse(WetSurfaceMath.pools("minecraft:sand"));
    }

    @Test
    void rainRipplesGenerateValidAnimatedAlbedoAndOctahedralNormals() {
        var sheets = WetSurfaceMath.generateRippleSheets();
        assertEquals(WetSurfaceMath.RIPPLE_SHEET_PIXELS * WetSurfaceMath.RIPPLE_SHEET_PIXELS * 4,
                sheets.albedoRgba().length);
        assertEquals(WetSurfaceMath.RIPPLE_SHEET_PIXELS * WetSurfaceMath.RIPPLE_SHEET_PIXELS * 2,
                sheets.normalOthRg().length);
        int ringPixels = 0;
        int tiltedNormals = 0;
        for (int i = 0; i < WetSurfaceMath.RIPPLE_SHEET_PIXELS * WetSurfaceMath.RIPPLE_SHEET_PIXELS; i++) {
            if ((sheets.albedoRgba()[i * 4 + 3] & 0xFF) > 80) ringPixels++;
            int r = sheets.normalOthRg()[i * 2] & 0xFF;
            int g = sheets.normalOthRg()[i * 2 + 1] & 0xFF;
            if (Math.abs(r - 128) > 2 || Math.abs(g - 128) > 2) tiltedNormals++;
        }
        assertTrue(ringPixels > 5_000, "Expected visible ripple rings, got " + ringPixels);
        assertTrue(tiltedNormals > 5_000, "Expected perturbed ripple normals, got " + tiltedNormals);
    }

    @Test
    void lightningFlashSpikesAndDecaysExponentially() {
        assertEquals(1.0f, WetSurfaceMath.advanceLightning(0f, 2, 0.016f));
        float afterHalfLife = WetSurfaceMath.advanceLightning(1.0f, 0, WetSurfaceMath.LIGHTNING_HALF_LIFE_SECONDS);
        assertEquals(0.5f, afterHalfLife, 0.01f);
        float boost = WetSurfaceMath.skyAmbientBoost(1.0f, 0.8f);
        assertTrue(boost > 0.05f && boost < 0.2f, "Calibrated lightning sky ambient boost: " + boost);
        assertEquals(0.0f, WetSurfaceMath.advanceLightning(0.0005f, 0, 0.016f));
    }
}
