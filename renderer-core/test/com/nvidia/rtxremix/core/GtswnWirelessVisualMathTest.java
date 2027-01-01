/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

final class GtswnWirelessVisualMathTest {

    @Test
    void faceAxesAreOrthonormalForAllSixForgeDirections() {
        for (int side = 0; side < 6; side++) {
            float[] a = GtswnWirelessVisualMath.faceAxes(side);
            assertEquals(9, a.length);
            float nLen = a[0] * a[0] + a[1] * a[1] + a[2] * a[2];
            float uLen = a[3] * a[3] + a[4] * a[4] + a[5] * a[5];
            float vLen = a[6] * a[6] + a[7] * a[7] + a[8] * a[8];
            assertEquals(1.0f, nLen, 1e-5f);
            assertEquals(1.0f, uLen, 1e-5f);
            assertEquals(1.0f, vLen, 1e-5f);
            assertEquals(0.0f, a[0] * a[3] + a[1] * a[4] + a[2] * a[5], 1e-5f);
            assertEquals(0.0f, a[0] * a[6] + a[1] * a[7] + a[2] * a[8], 1e-5f);
            assertEquals(0.0f, a[3] * a[6] + a[4] * a[7] + a[5] * a[8], 1e-5f);
        }
    }

    @Test
    void packsHexBaseAndGlowIntoAlbedoAndEmissiveWithCleanCutouts() {
        int[] base = new int[GtswnWirelessVisualMath.HEX_TEX_PIXELS];
        int[] glow = new int[GtswnWirelessVisualMath.HEX_TEX_PIXELS];
        // Pixel 0: empty transparent gap
        // Pixel 1: steady purple border (alpha 125, no pulse)
        base[1] = (125 << 24) | 0xDE4AFF;
        // Pixel 2: active pulsing emerald core (base alpha 38, glow alpha 240)
        base[2] = (38 << 24) | 0x20FF40;
        glow[2] = (240 << 24) | 0x80FF90;

        ByteBuffer albedo = ByteBuffer.allocate(GtswnWirelessVisualMath.HEX_TEX_PIXELS * 4);
        ByteBuffer emissive = ByteBuffer.allocate(GtswnWirelessVisualMath.HEX_TEX_PIXELS * 4);
        float avgGlow = GtswnWirelessVisualMath.packCombinedHexFrame(base, glow, 0.9f, albedo, emissive);

        assertTrue(avgGlow > 0.3f && avgGlow < 0.7f);
        // Pixel 0 remains completely transparent and dark.
        assertEquals(0, albedo.get(3) & 0xFF);
        assertEquals(0, emissive.get(3) & 0xFF);
        // Pixel 1 (steady border) is translucent purple with soft self-emission.
        assertTrue((albedo.get(4 + 3) & 0xFF) > 90);
        assertTrue((emissive.get(4) & 0xFF) > 35 && (emissive.get(4 + 2) & 0xFF) > 45);
        // Pixel 2 (pulsing core) has higher alpha and near-max green emission.
        assertTrue((albedo.get(8 + 3) & 0xFF) > 220);
        assertTrue((emissive.get(8 + 1) & 0xFF) > 240);
    }

    @Test
    void computesNodeLightColorsMatchingDynamoAndEnergyVoltageTiers() {
        float[] rgb = new float[3];
        // Pure dynamo without voltage tint -> neon purple-magenta
        GtswnWirelessVisualMath.computeNodeLightColor(false, -1, 75, rgb);
        assertTrue(rgb[0] > 0.8f && rgb[2] > 0.9f && rgb[1] < 0.4f);

        // Energy node with emerald voltage tint -> warm gold blended with emerald
        GtswnWirelessVisualMath.computeNodeLightColor(true, 0x20FF40, 75, rgb);
        assertTrue(rgb[1] > 0.75f && rgb[0] > 0.5f);
    }

    @Test
    void writesSixFaceCubeInHardcodedVertexLayout() {
        ByteBuffer buf = ByteBuffer.allocate(24 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        GtswnWirelessVisualMath.writeCubeQuads(buf, 1.0f, 2.0f, 3.0f, 0.05f, 0.2f, 1.0f, 0.4f, 0.85f, null);
        buf.flip();
        assertEquals(24 * HardcodedVertex.STRIDE, buf.remaining());
        // First vertex is on DOWN face (-Y)
        assertEquals(0.95f, buf.getFloat(0), 1e-5f);
        assertEquals(1.95f, buf.getFloat(4), 1e-5f);
        assertEquals(-1.0f, buf.getFloat(16), 1e-5f);
    }

    @Test
    void preservesSubTickAnimationPrecisionInLongRunningWorlds() {
        // Past 2^25 (33,554,432) ticks, converting totalWorldTime to float jumps in steps of 4 ticks
        // and completely drops partialTicks. Double promotion before addition preserves smooth motion.
        long oldWorldTick = 40_000_000L;
        float brokenA = (float) oldWorldTick + 0.0f;
        float brokenB = (float) oldWorldTick + 0.5f;
        assertEquals(brokenA, brokenB, "Sanity check: float addition loses fractional ticks at 40M ticks");

        double t0 = GtswnWirelessVisualMath.worldTicks(oldWorldTick, 0.0f);
        double t1 = GtswnWirelessVisualMath.worldTicks(oldWorldTick, 0.25f);
        double t2 = GtswnWirelessVisualMath.worldTicks(oldWorldTick, 0.5f);
        double t3 = GtswnWirelessVisualMath.worldTicks(oldWorldTick, 0.75f);
        assertEquals(0.25, t1 - t0, 1e-9);
        assertEquals(0.25, t2 - t1, 1e-9);
        assertEquals(0.25, t3 - t2, 1e-9);

        // Compare the actual float input on both sides of the 60 Hz texture refresh interval.
        double s0 = GtswnWirelessVisualMath.worldTimeSeconds(oldWorldTick, 0.0f);
        double refreshInterval = 1.0 / 60.0;
        float before = 0.32f;
        float after = 0.35f;
        double sBefore = GtswnWirelessVisualMath.worldTimeSeconds(oldWorldTick, before);
        double sAfter = GtswnWirelessVisualMath.worldTimeSeconds(oldWorldTick, after);
        // The absolute timestamps are near two million seconds, so their spacing bounds the delta precision.
        assertEquals(before / 20.0, sBefore - s0, Math.ulp(sBefore));
        assertEquals(after / 20.0, sAfter - s0, Math.ulp(sAfter));
        assertTrue(sBefore - s0 < refreshInterval);
        assertTrue(sAfter - s0 >= refreshInterval);
    }
}
