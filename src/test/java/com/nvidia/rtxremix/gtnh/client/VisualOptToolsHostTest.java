/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

final class VisualOptToolsHostTest {
    @TempDir Path tempDir;

    @Test
    void extractsAllNewBiomeAndDimensionConfsAndMatchesModdedBiomesAndQuickZones() {
        var nextHandle = new AtomicLong(1);
        Map<Long, String> paths = new HashMap<>();
        Map<Long, Float> strengths = new HashMap<>();
        var backend = new UpstreamProfileDriver.Backend() {
            @Override public long acquire(String path, float priority, float blendThreshold) {
                long h = nextHandle.getAndIncrement();
                paths.put(h, path.replace('\\', '/'));
                return h;
            }
            @Override public void blend(long handle, float strength, float blendThreshold) {
                strengths.put(handle, strength);
            }
            @Override public void release(long handle) {
                paths.remove(handle);
                strengths.remove(handle);
            }
        };

        Path confRoot = tempDir.resolve("rtx-remix/mods/minecraft-logic/confs");
        try (var driver = new UpstreamProfileDriver(backend, confRoot)) {
            assertTrue(driver.ensureAcquired());
            assertEquals(23, driver.acquiredCount(), "24 bundled confs minus water.conf owned by UnderwaterLook");

            // Nether (-1) activates dimensions/nether.conf
            driver.update(false, -1, "nether", 0, 64, 0, 6000, 0f, 0f, false, false, null, 12, false, 1_000_000_000L);
            driver.update(false, -1, "nether", 0, 64, 0, 6000, 0f, 0f, false, false, null, 12, false, 1_200_000_000L);
            assertTrue(strengthFor(paths, strengths, "/dimensions/nether.conf") > 0.1f);

            // Modded BOP biome "bayou" falls back to biomes/swamp.conf
            driver.update(true, 0, "", 0, 64, 0, 6000, 0f, 0f, false, false, "bayou", 12, false, 1_400_000_000L);
            driver.update(true, 0, "", 0, 64, 0, 6000, 0f, 0f, false, false, "bayou", 12, false, 1_600_000_000L);
            assertTrue(strengthFor(paths, strengths, "/biomes/swamp.conf") > 0.1f);

            // Modded biome "alps" falls back to biomes/snow.conf
            driver.update(true, 0, "", 0, 64, 0, 6000, 0f, 0f, false, false, "alps", 12, false, 1_800_000_000L);
            driver.update(true, 0, "", 0, 64, 0, 6000, 0f, 0f, false, false, "alps", 12, false, 2_000_000_000L);
            assertTrue(strengthFor(paths, strengths, "/biomes/snow.conf") > 0.1f);

            // Quick zone shortcut saves and activates reactor preset
            String msg = driver.defineQuickZone("fusion_room", "reactor", 20.0, 100.0, 64.0, 200.0, 0);
            assertTrue(msg.contains("fusion_room") && msg.contains("profile active"), msg);
            driver.update(true, 0, "", 100.0, 64.0, 200.0, 6000, 0f, 0f, false, false, "plains", 12, false, 2_200_000_000L);
            driver.update(true, 0, "", 100.0, 64.0, 200.0, 6000, 0f, 0f, false, false, "plains", 12, false, 2_400_000_000L);
            assertTrue(strengthFor(paths, strengths, "/zones/reactor.conf") > 0.1f);
        }
    }

    @Test
    void graphicsSettingsPersistsNewVisualAndAtmosphereOptions() throws IOException {
        var settings = new GraphicsSettings(tempDir);
        assertTrue(Option.AUTO_SSS.local());
        assertTrue(Option.VOLUMETRIC_QUALITY.local());
        assertTrue(Option.MOTION_BLUR.local());
        assertTrue(Option.NATIVE_WEATHER.local());
        assertEquals("True", Option.AUTO_SSS.defaultValue);
        assertEquals("1", Option.VOLUMETRIC_QUALITY.defaultValue);
        assertEquals("0", Option.MOTION_BLUR.defaultValue);
        assertEquals("True", Option.NATIVE_WEATHER.defaultValue);
        assertNull(Option.VOLUMETRIC_QUALITY.validValue("9"));
        assertNull(Option.MOTION_BLUR.validValue("9"));

        settings.save(Map.of(
                Option.AUTO_SSS, "False",
                Option.VOLUMETRIC_QUALITY, "2",
                Option.MOTION_BLUR, "3",
                Option.NATIVE_WEATHER, "False"));
        var reloaded = new GraphicsSettings(tempDir).values();
        assertEquals("False", reloaded.get(Option.AUTO_SSS));
        assertEquals("2", reloaded.get(Option.VOLUMETRIC_QUALITY));
        assertEquals("3", reloaded.get(Option.MOTION_BLUR));
        assertEquals("False", reloaded.get(Option.NATIVE_WEATHER));
    }

    @Test
    void benchmarkSessionRecordsFramesAndFormatsSummary() {
        var bench = new BenchmarkSession();
        String started = bench.startTimed(10.0);
        assertTrue(started.contains("started"));
        assertFalse(bench.startTimed(Double.NaN).contains("started"));
        assertFalse(bench.startTimed(Double.POSITIVE_INFINITY).contains("started"));
        assertFalse(bench.startTimed(-1.0).contains("started"));
        long t = System.nanoTime();
        for (int i = 0; i <= 25; i++) {
            bench.onFrame(t + i * 16_000_000L);
        }
        String summary = bench.stop();
        assertTrue(summary.contains("25 frames"), summary);
        assertTrue(summary.contains("Avg"), summary);
        assertTrue(summary.contains("1% Low"), summary);
        assertTrue(summary.contains("P95"), summary);
        assertTrue(summary.contains("P99.9"), summary);
    }

    private static float strengthFor(Map<Long, String> paths, Map<Long, Float> strengths, String suffix) {
        for (var e : paths.entrySet()) {
            if (e.getValue().endsWith(suffix)) {
                return strengths.getOrDefault(e.getKey(), 0f);
            }
        }
        return 0f;
    }

    @Test
    void cachedNodeGeometryIgnoresViewerDistanceButKeepsExactPositionAndRingFade() {
        var base = new GtswnWirelessPass.NodeEntry(10, 64, 5, 1, true, 2, 3, 9, 40, .0011f, 1, 1, 1);
        var movedEye = new GtswnWirelessPass.NodeEntry(10, 64, 5, 1, true, 2, 3, 9, 90, .0011f, 1, 1, 1);
        var faded = new GtswnWirelessPass.NodeEntry(10, 64, 5, 1, true, 2, 3, 9, 40, .0009f, 1, 1, 1);
        var moved = new GtswnWirelessPass.NodeEntry(11, 33, 5, 1, true, 2, 3, 9, 40, .0011f, 1, 1, 1);
        assertTrue(GtswnWirelessPass.sameLayout(List.of(base), List.of(movedEye)));
        assertFalse(GtswnWirelessPass.sameLayout(List.of(base), List.of(faded)));
        assertFalse(GtswnWirelessPass.sameLayout(List.of(base), List.of(moved)));
        assertFalse(GtswnWirelessPass.sameLayout(List.of(base), List.of()));
    }
}
