/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoCylinderEXT;
import com.nvidia.rtxremix.LightInfoDiskEXT;
import com.nvidia.rtxremix.LightInfoLightShaping;

/**
 * Pure-Java optical model for active Minecraft beacon beams, combining an upward volumetric
 * spotlight ({@link LightInfoDiskEXT} + {@link LightInfoLightShaping}) with a vertical shaft
 * cylinder emitter ({@link LightInfoCylinderEXT}) tinted by stained glass blocks above the beacon.
 */
public final class BeaconBeamLights {
    public static final float SPOT_RADIUS = 0.22f;
    public static final float SPOT_CONE_ANGLE_DEGREES = 16.0f;
    public static final float SPOT_CONE_SOFTNESS = 0.25f;
    public static final float SPOT_FOCUS_EXPONENT = 2.0f;
    public static final float SPOT_VOLUMETRIC_SCALE = 0.14f;
    public static final float SHAFT_RADIUS = 0.18f;
    public static final float SHAFT_VOLUMETRIC_SCALE = 0.30f;
    public static final double MAX_RANGE = 128.0;
    public static final int MAX_GLASS_SCAN_HEIGHT = 64;

    private static final float[][] DYE_RGB = {
            {0.98f, 0.98f, 0.98f}, // 0 White
            {0.95f, 0.50f, 0.20f}, // 1 Orange
            {0.80f, 0.30f, 0.85f}, // 2 Magenta
            {0.40f, 0.65f, 0.95f}, // 3 Light Blue
            {0.95f, 0.90f, 0.25f}, // 4 Yellow
            {0.48f, 0.85f, 0.22f}, // 5 Lime
            {0.95f, 0.52f, 0.66f}, // 6 Pink
            {0.40f, 0.40f, 0.44f}, // 7 Gray
            {0.68f, 0.70f, 0.70f}, // 8 Light Gray
            {0.25f, 0.62f, 0.72f}, // 9 Cyan
            {0.55f, 0.25f, 0.85f}, // 10 Purple
            {0.22f, 0.34f, 0.90f}, // 11 Blue
            {0.52f, 0.35f, 0.22f}, // 12 Brown
            {0.34f, 0.56f, 0.22f}, // 13 Green
            {0.85f, 0.20f, 0.20f}, // 14 Red
            {0.18f, 0.18f, 0.22f}, // 15 Black
    };

    private BeaconBeamLights() {}

    /**
     * Blends a stained-glass block's dye color (metadata 0..15) into the running beam color.
     * Matches vanilla 1.8+/Et Futurum beacon beam coloring: the first stained glass replaces
     * white directly, and subsequent panes average 50/50 with the running color.
     */
    public static void blendGlassDyeRgb(float[] currentRgb, int dyeMeta, boolean firstGlass) {
        if (currentRgb == null || currentRgb.length < 3) return;
        float[] glass = DYE_RGB[dyeMeta & 15];
        if (firstGlass) {
            currentRgb[0] = glass[0];
            currentRgb[1] = glass[1];
            currentRgb[2] = glass[2];
        } else {
            currentRgb[0] = (currentRgb[0] + glass[0]) * 0.5f;
            currentRgb[1] = (currentRgb[1] + glass[1]) * 0.5f;
            currentRgb[2] = (currentRgb[2] + glass[2]) * 0.5f;
        }
    }

    /** Upward shaped volumetric spotlight seated just above the beacon crystal top. */
    public static LightInfo buildUpwardSpotlight(float relX, float beaconTopY, float relZ,
            float r, float g, float b, int levels, float scale) {
        int tier = Math.max(1, Math.min(4, levels));
        float radiance = (1400.0f + tier * 200.0f) * Math.max(0.0f, scale);
        var shaping = new LightInfoLightShaping();
        shaping.direction.x = 0.0f;
        shaping.direction.y = 1.0f;
        shaping.direction.z = 0.0f;
        shaping.coneAngleDegrees = SPOT_CONE_ANGLE_DEGREES;
        shaping.coneSoftness = SPOT_CONE_SOFTNESS;
        shaping.focusExponent = SPOT_FOCUS_EXPONENT;

        var disk = LightInfoDiskEXT.builder()
                .position(relX, beaconTopY + 0.08f, relZ)
                .xAxis(1.0f, 0.0f, 0.0f).xRadius(SPOT_RADIUS)
                .yAxis(0.0f, 0.0f, 1.0f).yRadius(SPOT_RADIUS)
                .direction(0.0f, 1.0f, 0.0f)
                .volumetricRadianceScale(SPOT_VOLUMETRIC_SCALE)
                .shaping(shaping)
                .build();
        return LightInfo.builder()
                .radiance(r * radiance, g * radiance, b * radiance)
                .diskExt(disk)
                .build();
    }

    /** Vertical glowing cylinder along the lower beacon shaft to illuminate nearby architecture. */
    public static LightInfo buildShaftGlow(float relX, float beaconTopY, float relZ,
            float r, float g, float b, int levels, float scale) {
        int tier = Math.max(1, Math.min(4, levels));
        float length = 24.0f + tier * 4.0f;
        float radiance = (65.0f + tier * 12.0f) * Math.max(0.0f, scale);
        var cylinder = LightInfoCylinderEXT.builder()
                .position(relX, beaconTopY + length * 0.5f + 0.25f, relZ)
                .radius(SHAFT_RADIUS)
                .axis(0.0f, 1.0f, 0.0f)
                .axisLength(length)
                .volumetricRadianceScale(SHAFT_VOLUMETRIC_SCALE)
                .build();
        return LightInfo.builder()
                .radiance(r * radiance, g * radiance, b * radiance)
                .cylinderExt(cylinder)
                .build();
    }
}
