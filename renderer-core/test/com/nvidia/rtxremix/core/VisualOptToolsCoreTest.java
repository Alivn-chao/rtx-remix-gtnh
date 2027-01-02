/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class VisualOptToolsCoreTest {

    @Test
    void autoPbrClassifiesGtnhAlloysAndAutoSubsurfaceLeavesAndSnow() {
        var alloy = AutoPbrClassifier.classify("gregtech", "iconsets/machine_casing_tungstensteel");
        assertNotNull(alloy);
        assertTrue(alloy.metal());
        assertTrue(alloy.roughness() < 0.26f);

        var circuit = AutoPbrClassifier.classify("gregtech", "iconsets/circuit_board_epoxy");
        assertNotNull(circuit);
        assertFalse(circuit.metal());

        var snowSss = AutoPbrClassifier.classifySubsurface("minecraft", "snow");
        assertNotNull(snowSss);
        var honeySss = AutoPbrClassifier.classifySubsurface("minecraft", "honey_block_side");
        assertNotNull(honeySss);
        assertNull(AutoPbrClassifier.classifySubsurface("minecraft", "stone"));

        // Solid procedural SSS profile writes positive thickness and warm tinted scattering albedo.
        ByteBuffer albedo = ByteBuffer.allocate(4 * 4 * 4);
        for (int i = 0; i < 16; i++) {
            albedo.put((byte) 180).put((byte) 180).put((byte) 180).put((byte) 255);
        }
        ByteBuffer thick = ByteBuffer.allocate(4 * 4 * 4);
        ByteBuffer sssAlb = ByteBuffer.allocate(4 * 4 * 4);
        AutoPbrClassifier.writeAutoSubsurface(honeySss, thick, sssAlb, 4, 0, 0, 4, 4,
                albedo, 4, 4, 0, 0, 4, 4);
        int sr = Byte.toUnsignedInt(sssAlb.get(0));
        int sg = Byte.toUnsignedInt(sssAlb.get(1));
        int sb = Byte.toUnsignedInt(sssAlb.get(2));
        assertTrue(sr > sg && sg > sb, "Honey SSS must scatter warm amber, got (" + sr + "," + sg + "," + sb + ")");
        assertTrue(Byte.toUnsignedInt(thick.get(0)) > 60);
    }

    @Test
    void classifiesNetherAndTheEndDedicatedProfiles() {
        var nether = DimensionSkyProfile.classify(-1, "net.minecraft.world.WorldProviderHell",
                true, false, false, 0f, 0, 0, 0, 0);
        assertEquals(DimensionSkyProfile.Kind.NETHER, nether.kind());
        assertEquals("nether", nether.confChannel());
        assertTrue(nether.isCustomRtxSky());
        assertFalse(nether.hasDirectionalStarLight());
        assertTrue(nether.skyTintR() > nether.skyTintB());

        var end = DimensionSkyProfile.classify(1, "net.minecraft.world.WorldProviderEnd",
                true, false, false, 0f, 0, 0, 0, 0);
        assertEquals(DimensionSkyProfile.Kind.THE_END, end.kind());
        assertEquals("the_end", end.confChannel());
        assertTrue(end.isCustomRtxSky());
        assertTrue(end.starBrightnessFloor() >= 0.85f);
        assertTrue(end.skyTintB() > end.skyTintG());
    }

    @Test
    void volumetricQualityAndCameraEffectsWriteExpectedRemixKeys() {
        Map<String, String> written = new HashMap<>();
        var vol = new VolumetricQualitySettings(written::put);
        vol.setQuality(VolumetricQualitySettings.ULTRA);
        assertEquals("8", written.get(VolumetricQualitySettings.GRID_SCALE_KEY));
        assertEquals("64", written.get(VolumetricQualitySettings.DEPTH_SLICES_KEY));
        assertEquals("16", written.get(VolumetricQualitySettings.RIS_SAMPLES_KEY));

        written.clear();
        var cam = new CameraEffectsSettings(written::put, true);
        cam.setQuality(CameraEffectsSettings.HIGH);
        assertEquals("True", written.get(CameraEffectsSettings.ENABLE_KEY));
        assertEquals("True", written.get(CameraEffectsSettings.MOTION_BLUR_KEY));
        assertEquals("6", written.get(CameraEffectsSettings.SAMPLE_COUNT_KEY));

        // Fast turn under frame generation reduces exposure fraction below 1.0 to prevent FG jelly.
        cam.setFrameGeneration(true);
        long t = 1_000_000_000L;
        for (int i = 0; i < 10; i++) {
            cam.onFrame(t + i * 25_000_000L, i * 18.0f, 0.0f, 70.0f, 1920);
        }
        float frac = Float.parseFloat(written.get(CameraEffectsSettings.SHUTTER_KEY));
        assertTrue(frac <= CameraEffectsSettings.FG_MAX_EXPOSURE_FRACTION + 1e-4f);
    }

    @Test
    void pacedUnloadQueueJoinBurstHoldAndFrameTimeHistogramWorkDeterministically() {
        var queue = new PacedUnloadQueue();
        queue.enqueue(10L);
        queue.enqueue(20L);
        queue.enqueue(30L);
        queue.enqueue(20L); // dedup
        assertEquals(3, queue.size());
        List<Long> drained = new ArrayList<>();
        queue.drain(2, k -> k == 30L, drained::add);
        assertEquals(List.of(30L, 10L), drained);
        assertEquals(1, queue.size());

        var hold = new JoinBurstHold();
        long start = 10_000_000_000L;
        hold.begin(start);
        assertTrue(hold.isHolding());
        for (int i = 1; i <= JoinBurstHold.SETTLE_STREAK; i++) {
            hold.update(start + i * 16_000_000L);
        }
        assertFalse(hold.isHolding());

        var hist = new FrameTimeHistogram();
        for (int i = 0; i < 98; i++) hist.add(10_000_000L); // 10 ms (100 FPS)
        hist.add(40_000_000L); // 1% spike at 40 ms (25 FPS)
        hist.add(40_000_000L);
        assertEquals(100, hist.count());
        assertEquals(10.6, hist.meanMillis(), 0.05);
        assertEquals(40.0, hist.percentileMillis(0.99), 0.3);
        assertTrue(hist.onePercentLowFps() < hist.fps());
        assertTrue(hist.formatSummary("test").contains("1% Low"));
    }

    @Test
    void motionBlurDoesNotDisableExistingPostEffectsOrLeaveHiddenOnesActive() {
        Map<String, String> flags = new HashMap<>();
        flags.put(CameraEffectsSettings.ENABLE_KEY, "True");
        flags.put(CameraEffectsSettings.CHROMATIC_ABERRATION_KEY, "True");
        flags.put(CameraEffectsSettings.VIGNETTE_KEY, "False");
        var cam = new CameraEffectsSettings(flags::put, flags::get);
        cam.setQuality(CameraEffectsSettings.OFF);
        cam.setQuality(CameraEffectsSettings.HIGH);
        cam.setQuality(CameraEffectsSettings.OFF);
        assertEquals("True", flags.get(CameraEffectsSettings.ENABLE_KEY));
        assertEquals("True", flags.get(CameraEffectsSettings.CHROMATIC_ABERRATION_KEY));
        assertEquals("False", flags.get(CameraEffectsSettings.VIGNETTE_KEY));
        assertEquals("False", flags.get(CameraEffectsSettings.MOTION_BLUR_KEY));

        flags.put(CameraEffectsSettings.ENABLE_KEY, "False");
        flags.put(CameraEffectsSettings.VIGNETTE_KEY, "True");
        cam.setQuality(CameraEffectsSettings.STANDARD);
        cam.reapply();
        assertEquals("True", flags.get(CameraEffectsSettings.ENABLE_KEY));
        assertEquals("False", flags.get(CameraEffectsSettings.CHROMATIC_ABERRATION_KEY));
        assertEquals("False", flags.get(CameraEffectsSettings.VIGNETTE_KEY));
        cam.setQuality(CameraEffectsSettings.OFF);
        assertEquals("False", flags.get(CameraEffectsSettings.ENABLE_KEY));
        assertEquals("True", flags.get(CameraEffectsSettings.CHROMATIC_ABERRATION_KEY));
        assertEquals("True", flags.get(CameraEffectsSettings.VIGNETTE_KEY));
    }

    @Test
    void cutoutFoliageGrassLeavesAndFlowersKeepCutoutLightingWithoutSyntheticThinTransmission() {
        for (String sprite : List.of("tallgrass", "fern", "double_plant_grass_top", "double_plant_grass_bottom",
                "double_plant_fern_top", "double_plant_fern_bottom", "blocks/TALLGRASS", "short_grass",
                "leaves_oak", "leaves_spruce", "leaves_birch", "leaves_jungle",
                "flower_dandelion", "flower_rose", "double_plant_sunflower_front",
                "wheat_stage_7", "sapling_oak", "vine", "waterlily", "reeds")) {
            assertNull(AutoPbrClassifier.classifySubsurface("minecraft", sprite), sprite);
        }
        assertNull(AutoPbrClassifier.classifySubsurface("biomesoplenty", "spectralfern"));
        assertNull(AutoPbrClassifier.classifySubsurface("biomesoplenty", "leaves_willow"));
        assertNull(AutoPbrClassifier.classifySubsurface("minecraft", "mushroom_red"));
        assertNotNull(AutoPbrClassifier.classify("minecraft", "tallgrass"));
        assertNotNull(AutoPbrClassifier.classify("minecraft", "leaves_spruce"));
        assertNotNull(AutoPbrClassifier.classifySubsurface("minecraft", "snow"));
        assertNotNull(AutoPbrClassifier.classifySubsurface("minecraft", "slime"));
        assertNotNull(AutoPbrClassifier.classifySubsurface("minecraft", "mushroom_block_skin_red"));
    }
}
