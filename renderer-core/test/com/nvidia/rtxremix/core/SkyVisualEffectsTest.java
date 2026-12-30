/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class SkyVisualEffectsTest {
    @Test
    void sunShaftsPeakAtGoldenHourAndCompensateRain() {
        float golden = SunShafts.goldenWeight((float) Math.sin(Math.toRadians(5.0)));
        assertEquals(1.0f, golden, 1e-4f);
        assertEquals(0.0f, SunShafts.goldenWeight((float) Math.sin(Math.toRadians(45.0))), 1e-4f);
        assertEquals(0.0f, SunShafts.goldenWeight(-0.2f), 1e-4f);

        float goldenScale = SunShafts.sunVolumetricScale((float) Math.sin(Math.toRadians(5.0)), 0f, 0f, 1f, true);
        assertEquals(SunShafts.DEFAULT_GOLDEN_PEAK, goldenScale, 1e-4f);
        assertEquals(1.0f, SunShafts.sunVolumetricScale((float) Math.sin(Math.toRadians(5.0)), 0f, 0f, 1f, false), 1e-4f);

        float rainScale = SunShafts.sunVolumetricScale((float) Math.sin(Math.toRadians(45.0)), 1.0f, 0f, 0.0025f, true);
        assertTrue(rainScale > 50.0f && rainScale <= SunShafts.MAX_SCALE);

        float ambientClearGolden = SunShafts.ambientVolumetricScale((float) Math.sin(Math.toRadians(5.0)), 0f, true);
        assertEquals(SunShafts.GOLDEN_AMBIENT_SCALE, ambientClearGolden, 1e-4f);
        float ambientRainGolden = SunShafts.ambientVolumetricScale((float) Math.sin(Math.toRadians(5.0)), 1.0f, true);
        assertEquals(1.0f, ambientRainGolden, 1e-4f);
    }

    @Test
    void roundSunTextureHasBrightCenterAndTransparentCorners() {
        ByteBuffer buf = ByteBuffer.allocate(RoundSun.TEXTURE_SIZE * RoundSun.TEXTURE_SIZE * 4);
        RoundSun.fillTexture(buf, 1.0f, 0.85f, 0.6f);
        assertEquals(0, buf.position());
        assertEquals(RoundSun.TEXTURE_SIZE * RoundSun.TEXTURE_SIZE * 4, buf.limit());

        int center = ((RoundSun.TEXTURE_SIZE / 2) * RoundSun.TEXTURE_SIZE + (RoundSun.TEXTURE_SIZE / 2)) * 4;
        int centerR = buf.get(center) & 0xFF;
        int centerG = buf.get(center + 1) & 0xFF;
        int centerB = buf.get(center + 2) & 0xFF;
        int centerA = buf.get(center + 3) & 0xFF;
        assertEquals(255, centerR);
        assertTrue(centerG > centerB && centerB > 180);
        assertEquals(255, centerA);

        // Corner must fade cleanly to zero alpha so no square billboard shows.
        assertEquals(0, buf.get(3) & 0xFF);
        assertTrue(RoundSun.colorChanged(new float[]{1.0f, 0.85f, 0.6f}, 1.0f, 0.80f, 0.6f));
        assertFalse(RoundSun.colorChanged(new float[]{1.0f, 0.85f, 0.6f}, 1.0f, 0.851f, 0.6f));
    }

    @Test
    void meteorsSpawnMoveAndProduceStreakTexture() {
        byte[] tex = Meteors.buildStreakTexture();
        assertEquals(Meteors.TEXTURE_WIDTH * Meteors.TEXTURE_HEIGHT * 4, tex.length);
        int headPixel = ((Meteors.TEXTURE_HEIGHT / 2) * Meteors.TEXTURE_WIDTH + (Meteors.TEXTURE_WIDTH - 8)) * 4;
        int tailPixel = ((Meteors.TEXTURE_HEIGHT / 2) * Meteors.TEXTURE_WIDTH + 2) * 4;
        assertTrue((tex[headPixel + 3] & 0xFF) > (tex[tailPixel + 3] & 0xFF));

        var meteors = new Meteors(new Random(42L));
        long t0 = 1_000_000_000L;
        assertFalse(meteors.update(t0, 1.0f, 5L, 1.0f));
        boolean sawActive = false;
        float[] mat = new float[12];
        for (int step = 1; step <= 200; step++) {
            long now = t0 + step * 100_000_000L;
            if (meteors.update(now, 1.0f, 5L, 1.0f)) {
                sawActive = true;
                assertTrue(meteors.brightness() > 0f);
                meteors.writeTransform(10.0, 70.0, -20.0, mat);
                for (float v : mat) assertTrue(Float.isFinite(v));
                break;
            }
        }
        assertTrue(sawActive, "Expected a meteor to spawn within 20 seconds on a shower night");
    }
}
