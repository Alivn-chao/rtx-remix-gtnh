/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Pure volumetric sun-shaft scaling model ported from RTX Remix for Minecraft Community Edition
 * {@code SunShafts}: boosts the sun's {@code volumetricRadianceScale} during golden hour (2..20 deg
 * elevation) and rain/thunder cloud breaks while dimming the unshadowed sky-ambient rect's
 * volumetric scattering during clear golden hour so tree and window shafts stay crisp.
 */
public final class SunShafts {
    public static final float DEFAULT_GOLDEN_PEAK = 4.0f;
    public static final float DEFAULT_RAIN_SHARE = 0.2f;
    public static final float THUNDER_SHARE_OF_RAIN = 0.4f;
    public static final float GOLDEN_AMBIENT_SCALE = 0.35f;
    public static final float MAX_SCALE = 150.0f;

    private SunShafts() {}

    /**
     * Golden-hour weight: 0 below the horizon and above ~22 degrees, 1 between ~3 and 8 degrees.
     *
     * @param sunHeight y component of the unit direction toward the sun
     */
    public static float goldenWeight(float sunHeight) {
        float elevation = (float) Math.toDegrees(Math.asin(Math.max(-1.0f, Math.min(1.0f, sunHeight))));
        return smoothstep(-1.0f, 3.0f, elevation) * (1.0f - smoothstep(8.0f, 22.0f, elevation));
    }

    /** Computes the sun distant light's {@code volumetricRadianceScale}. */
    public static float sunVolumetricScale(float sunHeight, float rain, float thunder,
            float surfaceWeatherScale, boolean enabled) {
        if (!enabled) return 1.0f;
        return sunVolumetricScale(sunHeight, rain, thunder, surfaceWeatherScale,
                true, true, DEFAULT_GOLDEN_PEAK, DEFAULT_RAIN_SHARE);
    }

    public static float sunVolumetricScale(float sunHeight, float rain, float thunder,
            float surfaceWeatherScale, boolean goldenHour, boolean rainShafts,
            float goldenPeak, float rainShare) {
        float scale = goldenHour ? 1.0f + (Math.max(1.0f, goldenPeak) - 1.0f) * goldenWeight(sunHeight) : 1.0f;
        float r = clamp01(rain);
        if (rainShafts && r > 0.0f && surfaceWeatherScale > 0.0f) {
            float share = lerp(1.0f, clamp01(rainShare) * lerp(1.0f, THUNDER_SHARE_OF_RAIN, clamp01(thunder)), r);
            scale *= Math.max(1.0f, share / surfaceWeatherScale);
        }
        return Math.min(MAX_SCALE, scale);
    }

    /**
     * Computes the sky-ambient rect's {@code volumetricRadianceScale}: lowered during clear golden
     * hour so shadowed air between shafts stays dark; kept at 1.0 otherwise (including rain).
     */
    public static float ambientVolumetricScale(float sunHeight, float weatherOpacity, boolean enabled) {
        if (!enabled) return 1.0f;
        float weight = goldenWeight(sunHeight) * (1.0f - clamp01(weatherOpacity));
        return lerp(1.0f, GOLDEN_AMBIENT_SCALE, weight);
    }

    private static float smoothstep(float edge0, float edge1, float value) {
        float t = clamp01((value - edge0) / (edge1 - edge0));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float lerp(float from, float to, float amount) {
        return from + (to - from) * amount;
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
