/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;

/**
 * Pure-Java sky, lighting, and procedural celestial profile for GTNH dimensions outside the
 * Overworld, specifically Galacticraft / GalaxySpace airless worlds, alien atmosphere planets,
 * and the Twilight Forest permanent-twilight aurora dimension.
 */
public final class DimensionSkyProfile {
    public enum Kind {
        OVERWORLD_ATMOSPHERIC,
        NETHER,
        THE_END,
        SPACE_AIRLESS,
        SPACE_ATMOSPHERE,
        TWILIGHT_FOREST,
        GENERIC_DIMENSION
    }

    public record Profile(
            Kind kind,
            String confChannel,
            float solarSizeScale,
            float sunLuminanceScale,
            float sunAngularDiameter,
            float ambientFillScale,
            float starBrightnessFloor,
            float meteorFrequencyScale,
            float skyTintR,
            float skyTintG,
            float skyTintB,
            boolean drawMoon,
            boolean drawEarthDisc,
            boolean drawAurora) {

        public boolean isCustomRtxSky() {
            return kind == Kind.SPACE_AIRLESS || kind == Kind.SPACE_ATMOSPHERE
                    || kind == Kind.TWILIGHT_FOREST || kind == Kind.NETHER || kind == Kind.THE_END;
        }

        public boolean hasDirectionalStarLight() {
            return kind != Kind.NETHER && kind != Kind.THE_END && kind != Kind.GENERIC_DIMENSION;
        }
    }

    public static final int AURORA_WIDTH = 256;
    public static final int AURORA_HEIGHT = 64;
    public static final float AURORA_RADIANCE = 3.2f;
    public static final int EARTH_SIZE = 128;
    public static final float EARTH_RADIANCE = 2.4f;
    public static final float EARTH_HALF_SIZE = 12.5f;

    public static final Profile OVERWORLD = new Profile(
            Kind.OVERWORLD_ATMOSPHERIC, "", 1.0f, 1.0f, 0.53f, 1.0f, 0.0f, 1.0f,
            0.45f, 0.68f, 1.0f, true, false, false);

    public static final Profile GENERIC = new Profile(
            Kind.GENERIC_DIMENSION, "", 1.0f, 1.0f, 0.53f, 0.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, false, false, false);

    private DimensionSkyProfile() {}

    /**
     * Resolves the RTX sky & lighting profile for a world provider using only verified
     * class names and provider metrics (zero compile-time mod dependencies).
     */
    public static Profile classify(int dimensionId, String providerClassName, boolean hasNoSky,
            boolean galacticraftProvider, boolean hasSpaceAtmosphere,
            float solarSize, double meteorFrequency,
            float skyR, float skyG, float skyB) {
        String name = providerClassName == null ? "" : providerClassName;
        String lower = name.toLowerCase(Locale.ROOT);
        if (dimensionId == -1 || lower.contains("worldproviderhell") || lower.contains("nether")) {
            return new Profile(
                    Kind.NETHER,
                    "nether",
                    0.0f,
                    0.0f,
                    1.0f,
                    0.48f,
                    0.0f,
                    0.0f,
                    0.32f, 0.085f, 0.045f,
                    false,
                    false,
                    false);
        }
        if (dimensionId == 1 || lower.contains("worldproviderend")) {
            return new Profile(
                    Kind.THE_END,
                    "the_end",
                    0.0f,
                    0.0f,
                    1.0f,
                    0.30f,
                    0.90f,
                    0.35f,
                    0.045f, 0.025f, 0.095f,
                    false,
                    false,
                    false);
        }
        if (hasNoSky) return GENERIC;
        if (dimensionId == 0 || name.equals("me.eigenraven.personalspace.world.PersonalWorldProvider")) {
            return OVERWORLD;
        }
        if (lower.contains("twilightforest") || lower.endsWith(".worldprovidertwilightforest")) {
            return new Profile(
                    Kind.TWILIGHT_FOREST,
                    "twilight_forest",
                    0.85f,
                    0.28f,
                    1.20f,
                    0.55f,
                    0.72f,
                    0.75f,
                    0.10f, 0.14f, 0.28f,
                    true,
                    false,
                    true);
        }
        boolean isSpace = galacticraftProvider
                || lower.startsWith("micdoodle8.mods.galacticraft.")
                || lower.startsWith("galaxyspace.");
        if (isSpace) {
            float clampedSolar = Float.isFinite(solarSize) && solarSize > 0.01f
                    ? clamp(solarSize, 0.30f, 3.0f) : 1.0f;
            float sunLum = clamp(0.65f + 0.55f * clampedSolar, 0.45f, 2.20f);
            float sunDiam = clamp(0.53f * clampedSolar, 0.20f, 2.20f);
            float meteorRate = Double.isFinite(meteorFrequency) && meteorFrequency > 0.0
                    ? clamp((float) (0.8 + meteorFrequency * 0.35), 1.0f, 5.0f) : 1.4f;
            boolean earthVisible = lower.contains("moon") || lower.contains("orbit") || lower.contains("spacestation");

            if (!hasSpaceAtmosphere) {
                return new Profile(
                        Kind.SPACE_AIRLESS,
                        "space",
                        clampedSolar,
                        sunLum,
                        sunDiam,
                        0.035f,
                        1.0f,
                        meteorRate,
                        0.002f, 0.003f, 0.006f,
                        false,
                        earthVisible,
                        false);
            }
            float r = Float.isFinite(skyR) ? clamp(skyR, 0.02f, 1.0f) : 0.48f;
            float g = Float.isFinite(skyG) ? clamp(skyG, 0.02f, 1.0f) : 0.26f;
            float b = Float.isFinite(skyB) ? clamp(skyB, 0.02f, 1.0f) : 0.16f;
            return new Profile(
                    Kind.SPACE_ATMOSPHERE,
                    "space_atmosphere",
                    clampedSolar,
                    sunLum * 0.85f,
                    sunDiam * 1.15f,
                    0.26f,
                    0.35f,
                    meteorRate,
                    r, g, b,
                    false,
                    earthVisible,
                    false);
        }
        return GENERIC;
    }

    /** Generates a seamless horizontal 256x64 RGBA8 Aurora Borealis curtain texture (emerald/cyan/violet). */
    public static byte[] buildAuroraTexture() {
        byte[] pixels = new byte[AURORA_WIDTH * AURORA_HEIGHT * 4];
        for (int y = 0; y < AURORA_HEIGHT; y++) {
            // v = 0 at bottom edge (sharp glowing curtain base), 1 at top (fading wispy tendrils)
            float v = (y + 0.5f) / AURORA_HEIGHT;
            float verticalProfile = smoothstep(0.0f, 0.18f, v) * (1.0f - smoothstep(0.28f, 1.0f, v));
            for (int x = 0; x < AURORA_WIDTH; x++) {
                float u = (x + 0.5f) / AURORA_WIDTH;
                double a1 = u * Math.PI * 2.0 * 3.0;
                double a2 = u * Math.PI * 2.0 * 7.0 + 1.3;
                double a3 = u * Math.PI * 2.0 * 13.0 + 2.7;
                float curtain = clamp(0.56f
                        + 0.24f * (float) Math.sin(a1 + v * 2.2)
                        + 0.12f * (float) Math.sin(a2 - v * 3.5)
                        + 0.08f * (float) Math.sin(a3 + v * 1.8), 0.22f, 1.0f);
                float rays = 0.58f + 0.42f * (float) Math.sin(u * Math.PI * 2.0 * 29.0 + Math.sin(a1) * 2.0);
                float intensity = clamp(verticalProfile * curtain * rays * 1.45f, 0.0f, 1.0f);
                // Emerald-green base transitioning through cyan into violet-magenta upper altitude
                float upperMix = smoothstep(0.22f, 0.78f, v);
                float r = lerp(0.12f, 0.58f, upperMix) * intensity;
                float g = lerp(0.98f, 0.28f, upperMix) * intensity;
                float b = lerp(0.56f, 0.96f, upperMix) * intensity;
                int idx = (y * AURORA_WIDTH + x) * 4;
                pixels[idx] = toByte(r);
                pixels[idx + 1] = toByte(g);
                pixels[idx + 2] = toByte(b);
                pixels[idx + 3] = toByte(intensity);
            }
        }
        return pixels;
    }

    /** Generates a 128x128 RGBA8 Earth globe texture with oceans, continents, clouds, and limb glow. */
    public static byte[] buildEarthDiscTexture() {
        byte[] pixels = new byte[EARTH_SIZE * EARTH_SIZE * 4];
        float half = EARTH_SIZE * 0.5f;
        float radiusPx = half * 0.86f;
        for (int y = 0; y < EARTH_SIZE; y++) {
            for (int x = 0; x < EARTH_SIZE; x++) {
                float nx = (x + 0.5f - half) / radiusPx;
                float ny = (y + 0.5f - half) / radiusPx;
                float r2 = nx * nx + ny * ny;
                int idx = (y * EARTH_SIZE + x) * 4;
                if (r2 > 1.15f) {
                    continue;
                }
                if (r2 >= 1.0f) {
                    // Thin atmospheric blue rim halo
                    float d = (float) Math.sqrt(r2) - 1.0f;
                    float halo = (float) Math.exp(-d * 24.0) * 0.45f;
                    pixels[idx] = toByte(0.25f * halo);
                    pixels[idx + 1] = toByte(0.55f * halo);
                    pixels[idx + 2] = toByte(1.00f * halo);
                    pixels[idx + 3] = toByte(halo);
                    continue;
                }
                float nz = (float) Math.sqrt(1.0f - r2);
                // Sunlit gibbous phase from upper-left
                float diffuse = clamp(nx * -0.45f + ny * -0.35f + nz * 0.82f, 0.04f, 1.0f);
                float lon = (float) Math.atan2(nx, nz);
                float lat = (float) Math.asin(clamp(ny, -1.0f, 1.0f));
                float continentNoise = (float) (Math.sin(lon * 2.5 + 0.4) * Math.cos(lat * 2.2)
                        + 0.55 * Math.sin(lon * 5.2 - lat * 3.1 + 1.1)
                        + 0.30 * Math.cos(lon * 8.0 + lat * 6.0));
                boolean land = continentNoise > 0.35f;
                float polarIce = smoothstep(1.05f, 1.32f, Math.abs(lat));
                float cloudNoise = (float) (Math.sin(lon * 4.0 + lat * 5.0 + 2.0)
                        + 0.6 * Math.cos(lon * 9.0 - lat * 4.0));
                float clouds = smoothstep(0.55f, 1.25f, cloudNoise) * 0.72f;

                float baseR = land ? 0.24f : 0.07f;
                float baseG = land ? 0.46f : 0.24f;
                float baseB = land ? 0.18f : 0.62f;
                baseR = lerp(baseR, 0.92f, Math.max(polarIce, clouds));
                baseG = lerp(baseG, 0.94f, Math.max(polarIce, clouds));
                baseB = lerp(baseB, 0.98f, Math.max(polarIce, clouds));

                // Rayleigh blue Fresnel limb scatter
                float rim = (float) Math.pow(1.0f - nz, 2.5) * 0.55f;
                float r = clamp(baseR * diffuse + 0.18f * rim, 0.0f, 1.0f);
                float g = clamp(baseG * diffuse + 0.48f * rim, 0.0f, 1.0f);
                float b = clamp(baseB * diffuse + 0.95f * rim, 0.0f, 1.0f);
                pixels[idx] = toByte(r);
                pixels[idx + 1] = toByte(g);
                pixels[idx + 2] = toByte(b);
                pixels[idx + 3] = (byte) 0xFF;
            }
        }
        return pixels;
    }

    private static byte toByte(float v) {
        return (byte) Math.round(clamp(v, 0.0f, 1.0f) * 255.0f);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * clamp(t, 0.0f, 1.0f);
    }

    private static float smoothstep(float e0, float e1, float v) {
        float t = clamp((v - e0) / (e1 - e0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
