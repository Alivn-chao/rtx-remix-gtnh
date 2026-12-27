/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Category;
import com.nvidia.rtxremix.gtnh.client.GraphicsSettings.Option;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import com.nvidia.rtxremix.gtnh.terrain.TranslucentMaterialRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class VisualSuiteFeaturesTest {
    @Test
    void newFeatureOptionsHaveExpectedCategoriesDefaultsAndCaptionPlacement() {
        Option[] opts = {
                Option.FG_FRAME_PACING,
                Option.RAIN_WET_SURFACES,
                Option.LIGHTNING_FLASH,
                Option.SHORE_FOAM,
                Option.AUTO_PBR,
                Option.NATIVE_NETHER_PORTAL
        };
        for (Option opt : opts) {
            assertTrue(opt.local(), opt.name() + " should be local");
            assertTrue(opt.independentOfPreset(), opt.name() + " should be independent of preset");
            assertEquals("True", opt.defaultValue, opt.name() + " default should be True");
            assertEquals("True", opt.validValue("true"));
            assertEquals("False", opt.validValue("false"));
            assertNull(opt.validValue("bogus"));
            assertTrue(opt.ordinal() >= Option.VOLUME_CLOUDS.ordinal(),
                    opt.name() + " must sit at/after VOLUME_CLOUDS for On/Off captions");
        }
        assertEquals(Category.QUALITY, Option.FG_FRAME_PACING.category());
        assertEquals(Category.ATMOSPHERE, Option.RAIN_WET_SURFACES.category());
        assertEquals(Category.ATMOSPHERE, Option.LIGHTNING_FLASH.category());
        assertEquals(Category.WATER, Option.SHORE_FOAM.category());
        assertEquals(Category.MATERIAL, Option.AUTO_PBR.category());
        assertEquals(Category.MATERIAL, Option.NATIVE_NETHER_PORTAL.category());
    }

    @Test
    void parsesFrameGenProbeAsciiWithoutAllocation() {
        assertTrue(RemixSession.parseTruthyAscii("1".getBytes(StandardCharsets.US_ASCII), 1));
        assertTrue(RemixSession.parseTruthyAscii("True\0".getBytes(StandardCharsets.US_ASCII), 5));
        assertTrue(RemixSession.parseTruthyAscii(" true ".getBytes(StandardCharsets.US_ASCII), 6));
        assertFalse(RemixSession.parseTruthyAscii("0".getBytes(StandardCharsets.US_ASCII), 1));
        assertFalse(RemixSession.parseTruthyAscii("False".getBytes(StandardCharsets.US_ASCII), 5));
        assertFalse(RemixSession.parseTruthyAscii(new byte[0], 0));
    }

    @Test
    void netherPortalIsRegisteredAsNativePhysicalTranslucentWithEmissiveAtlas() {
        var match = TranslucentMaterialRegistry.defaults().resolve("minecraft:portal", 0);
        assertNotNull(match);
        assertTrue(match.isEligibleForNativeCapture());
        assertEquals("vanilla:nether_portal", match.profile().id());
        assertTrue(match.profile().sampleAtlasTransmittance());
        assertTrue(match.profile().sampleAtlasEmission());
        assertTrue(match.profile().surface().diffuseLayer());
        assertEquals(1, match.expectedRenderPass());
        assertTrue(TerrainScene.Layer.NETHER_PORTAL.isGlass());
        assertTrue(TerrainScene.Layer.NETHER_PORTAL.isTranslucent());
    }

    @Test
    void profileDriverBlendsCustomZonesAcrossDimensionsAndHotReloads(@TempDir Path tempDir) throws Exception {
        Path modConfs = tempDir.resolve("mod/confs");
        Path worldDir = tempDir.resolve("world");
        Path worldZones = worldDir.resolve("rtx-remix/confs/zones");
        Files.createDirectories(worldZones);
        Files.writeString(worldZones.resolve("reactor.conf"),
                "rtx.volumetrics.anisotropy = 0.45\n", StandardCharsets.UTF_8);

        Map<Long, String> acquiredPaths = new HashMap<>();
        Map<Long, Float> acquiredPriorities = new HashMap<>();
        Map<Long, Float> blended = new HashMap<>();
        long[] nextHandle = {1L};
        int[] releaseCount = {0};

        var backend = new UpstreamProfileDriver.Backend() {
            @Override
            public long acquire(String path, float priority, float blendThreshold) {
                long h = nextHandle[0]++;
                acquiredPaths.put(h, path);
                acquiredPriorities.put(h, priority);
                blended.put(h, 0f);
                return h;
            }

            @Override
            public void blend(long handle, float strength, float blendThreshold) {
                blended.put(handle, strength);
            }

            @Override
            public void release(long handle) {
                releaseCount[0]++;
                acquiredPaths.remove(handle);
            }
        };

        try (var driver = new UpstreamProfileDriver(backend, modConfs)) {
            driver.setWorldRoot(worldDir);
            assertTrue(driver.ensureAcquired());
            // Verify world-scoped zones/reactor.conf acquired at priority 11500 above mod 11000.
            assertTrue(acquiredPriorities.containsValue(11500f));
            assertTrue(acquiredPriorities.containsValue(11000f));

            // Define a spatial zone in Nether (dim -1, non-atmospheric) targeting mc.zone.reactor.
            String msg = driver.defineZone(new String[]{"nether_core", "--center", "10", "64", "10",
                    "--inner", "5", "--outer", "15", "--dim", "-1", "--channel", "reactor"}, 0, 0, 64, 0, -1);
            assertTrue(msg.contains("profile active"), msg);

            // Update at center in non-atmospheric Nether -> smooth blend rises > 0.
            long t = 1_000_000_000L;
            for (int i = 0; i < 20; i++) {
                t += 50_000_000L;
                driver.update(false, -1, 10.0, 64.0, 10.0, 6000L, 0f, 0f, false, false, null, 12, false, t);
            }
            float worldReactorStrength = findStrength(acquiredPaths, acquiredPriorities, blended, "reactor.conf", 11500f);
            assertTrue(worldReactorStrength > 0.5f, "Expected smooth zone blend > 0.5, got " + worldReactorStrength);

            // Hot-reload releases old handles first and preserves eased current strength.
            int beforeReleases = releaseCount[0];
            assertTrue(driver.reload());
            assertTrue(releaseCount[0] > beforeReleases);
            float preservedStrength = findStrength(acquiredPaths, acquiredPriorities, blended, "reactor.conf", 11500f);
            assertEquals(worldReactorStrength, preservedStrength, 1e-4f);
        }
    }

    private static float findStrength(Map<Long, String> paths, Map<Long, Float> priorities,
            Map<Long, Float> blended, String suffix, float priority) {
        for (var entry : paths.entrySet()) {
            if (entry.getValue().endsWith(suffix)
                    && Float.compare(priorities.getOrDefault(entry.getKey(), -1f), priority) == 0) {
                return blended.getOrDefault(entry.getKey(), 0f);
            }
        }
        return -1f;
    }
}
