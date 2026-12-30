/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;
import java.util.Random;

/**
 * Pure-Java procedural math and kinetics for rain-wet surfaces, puddles,
 * animated raindrop ripples, and lightning sky/bolt illumination, ported
 * from NVIDIA RTX Remix Community Edition.
 */
public final class WetSurfaceMath {
    // Wetness kinetics
    public static final float WETTING_SECONDS = 20.0f;
    public static final float DRYING_SECONDS = 90.0f;
    public static final int LEVELS = 12;
    public static final int DEFAULT_POROSITY = 128;
    public static final float MIN_WET_ROUGHNESS = 0.3f * 255.0f;
    public static final float MAX_DT_SECONDS = 0.25f;

    // Puddle mask parameters
    public static final int PUDDLE_SIZE = 512;
    public static final int PUDDLE_LATTICE = 8;
    public static final long PUDDLE_SEED = 0x5055_4444L;
    public static final float PUDDLE_TILE_BLOCKS = 16.0f;
    public static final float FULL_WET_THRESHOLD = 0.48f;
    public static final float PUDDLE_EDGE = 0.035f;
    public static final float PUDDLE_LIFT = 0.0022f;
    public static final float WET_FILM_LIFT = 0.0012f;

    // Rain ripple sprite sheet parameters
    public static final int RIPPLE_FRAME_SIZE = 256;
    public static final int RIPPLE_SHEET_SIDE = 4;
    public static final int RIPPLE_SHEET_PIXELS = RIPPLE_FRAME_SIZE * RIPPLE_SHEET_SIDE;
    public static final int RIPPLE_FRAMES = RIPPLE_SHEET_SIDE * RIPPLE_SHEET_SIDE;
    public static final int RIPPLE_FPS = 16;
    public static final long RIPPLE_SEED = 0x5241_494EL;
    public static final float RIPPLE_TILE_BLOCKS = 2.0f;
    public static final float RIPPLE_LIFT = 0.0034f;
    public static final float RIPPLE_SHOW_ABOVE = 0.20f;
    private static final int RIPPLE_DROPS = 42;
    private static final double RIPPLE_LIFETIME = 0.55;
    private static final double RIPPLE_MAX_RADIUS = 0.11;
    private static final double RIPPLE_RING_WIDTH = 0.012;
    private static final double RIPPLE_WAVELENGTH = 0.03;
    private static final double RIPPLE_FILM_ALPHA = 0.015;
    private static final double RIPPLE_RING_ALPHA = 0.78;
    private static final float RIPPLE_NORMAL_STRENGTH = 1.15f;

    // Lightning flash parameters
    public static final float LIGHTNING_HALF_LIFE_SECONDS = 0.035f;
    public static final float BOLT_RADIANCE = 320.0f;
    public static final float BOLT_TINT_R = 0.85f;
    public static final float BOLT_TINT_G = 0.90f;
    public static final float BOLT_TINT_B = 1.00f;
    public static final float[] BOLT_LIGHT_HEIGHTS = {1.5f, 24.0f, 64.0f};
    public static final float BOLT_LIGHT_RADIUS = 1.5f;
    public static final float BOLT_VOLUMETRIC_SCALE = 1.8f;
    public static final float CLOUD_LIGHT_RADIUS = 12.0f;
    public static final float CLOUD_LIGHT_RADIANCE_SCALE = 0.35f;
    public static final float CLOUD_LIGHT_BELOW_BASE = 16.0f;
    public static final float SKY_FLASH_AMBIENT = 0.085f;

    private static final String[] DRY_GROUND_KEYWORDS = {
            "grass", "sand", "snow", "moss", "leaves", "farmland",
            "mycelium", "podzol", "powder", "dirt", "gravel", "wool", "carpet"
    };

    private WetSurfaceMath() {}

    public static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    /** Advances normalized surface wetness toward target rain strength. */
    public static float advanceWetness(float current, float targetRain, float dtSeconds) {
        float clampedCurrent = clamp01(current);
        float target = clamp01(targetRain);
        float dt = Math.max(0.0f, Math.min(MAX_DT_SECONDS, dtSeconds));
        if (target > clampedCurrent) {
            return Math.min(target, clampedCurrent + dt / WETTING_SECONDS);
        }
        if (target < clampedCurrent) {
            return Math.max(target, clampedCurrent - dt / DRYING_SECONDS);
        }
        return clampedCurrent;
    }

    public static int quantizeLevel(float wetness) {
        return Math.max(0, Math.min(LEVELS, Math.round(clamp01(wetness) * LEVELS)));
    }

    /** Decodes LabPBR 1.3 specular blue channel [0..64] into porosity [0..255]. */
    public static int decodePorosity(int specularBlue) {
        int b = specularBlue & 0xFF;
        return b < 65 ? Math.round(b * 255.0f / 64.0f) : 64;
    }

    public static int wetFilmAlphaByte(int level) {
        return denseFilmAlphaByte(level);
    }

    /** CE WetSurfaces porosity-aware darkening alpha for dense stone/metal/brick (~14% at full wetness). */
    public static int denseFilmAlphaByte(int level) {
        if (level <= 0) return 0;
        float w = Math.min(LEVELS, level) / (float) LEVELS;
        return Math.round(w * 0.16f * 255.0f);
    }

    /** CE WetSurfaces porosity-aware darkening alpha for porous dirt/grass/wood (~36% at full wetness). */
    public static int porousFilmAlphaByte(int level) {
        if (level <= 0) return 0;
        float w = Math.min(LEVELS, level) / (float) LEVELS;
        return Math.round(w * 0.36f * 255.0f);
    }

    /** Dynamic roughness byte for dense rain-slick surfaces (0.42 dry -> 0.14 fully wet). */
    public static byte denseRoughnessByte(int level) {
        float w = Math.max(0, Math.min(LEVELS, level)) / (float) LEVELS;
        float rough = 0.42f - 0.28f * w;
        return (byte) Math.round(Math.max(0.10f, Math.min(1.0f, rough)) * 255.0f);
    }

    /** Dynamic roughness byte for porous rain-soaked surfaces (0.72 dry -> 0.44 fully wet). */
    public static byte porousRoughnessByte(int level) {
        float w = Math.max(0, Math.min(LEVELS, level)) / (float) LEVELS;
        float rough = 0.72f - 0.28f * w;
        return (byte) Math.round(Math.max(0.30f, Math.min(1.0f, rough)) * 255.0f);
    }

    /** Classifies porous outdoor ground materials (dirt, grass, wood, wool, gravel, sand). */
    public static boolean isPorousSurface(String blockOrSpriteName) {
        if (blockOrSpriteName == null || blockOrSpriteName.isEmpty()) return false;
        if (!pools(blockOrSpriteName)) return true;
        String lower = blockOrSpriteName.toLowerCase(Locale.ROOT);
        return lower.contains("log") || lower.contains("wood") || lower.contains("plank")
                || lower.contains("clay") || lower.contains("hay") || lower.contains("sponge")
                || lower.contains("netherrack") || lower.contains("soul_sand");
    }

    /**
     * Exact upstream CE {@code WetSurfaces.wetAtlas} porosity-aware darkening and film-sheen
     * calculation for RGBA8 albedo + R8 roughness + R8 porosity buffers.
     */
    public static void applyWetAtlas(byte[] dryAlbedo, byte[] dryRoughness, byte[] porosity,
            int level, byte[] wetAlbedo, byte[] wetRoughness) {
        float w = Math.max(0, Math.min(LEVELS, level)) / (float) LEVELS;
        int pixels = dryRoughness.length;
        for (int i = 0; i < pixels; i++) {
            float p = (porosity[i] & 0xFF) / 255.0f;
            float darken = 1.0f - w * (0.12f + 0.28f * p);
            int i4 = i * 4;
            wetAlbedo[i4] = (byte) Math.round((dryAlbedo[i4] & 0xFF) * darken);
            wetAlbedo[i4 + 1] = (byte) Math.round((dryAlbedo[i4 + 1] & 0xFF) * darken);
            wetAlbedo[i4 + 2] = (byte) Math.round((dryAlbedo[i4 + 2] & 0xFF) * darken);
            wetAlbedo[i4 + 3] = dryAlbedo[i4 + 3];

            float film = w * (1.0f - 0.55f * p);
            int dryR = dryRoughness[i] & 0xFF;
            float roughness = dryR * (1.0f - 0.5f * film);
            wetRoughness[i] = (byte) Math.round(Math.max(Math.min(MIN_WET_ROUGHNESS, dryR), roughness));
        }
    }

    public static float wetFilmRoughness(int level) {
        float w = Math.max(0, Math.min(LEVELS, level)) / (float) LEVELS;
        return 0.36f - 0.24f * w;
    }

    /** Returns true if puddles can pool on a block/sprite with the given name. */
    public static boolean pools(String blockOrSpriteName) {
        if (blockOrSpriteName == null || blockOrSpriteName.isEmpty()) return true;
        String lower = blockOrSpriteName.toLowerCase(Locale.ROOT);
        for (String keyword : DRY_GROUND_KEYWORDS) {
            if (lower.contains(keyword)) return false;
        }
        return true;
    }

    /** Generates the fixed 512x512 periodic 4-octave Hermite puddle depth field normalized to [0, 1]. */
    public static float[] generatePuddleDepthField() {
        float[] field = new float[PUDDLE_SIZE * PUDDLE_SIZE];
        int[] periods = {PUDDLE_LATTICE, PUDDLE_LATTICE * 2, PUDDLE_LATTICE * 4, PUDDLE_LATTICE * 8};
        float amp = 1.0f;
        for (int oct = 0; oct < periods.length; oct++) {
            int period = periods[oct];
            float[] lattice = new float[period * period];
            var rng = new Random(PUDDLE_SEED ^ (oct * 0x9E37_79B9_7F4A_7C15L));
            for (int i = 0; i < lattice.length; i++) {
                lattice[i] = rng.nextFloat();
            }
            float scale = period / (float) PUDDLE_SIZE;
            for (int y = 0; y < PUDDLE_SIZE; y++) {
                float fy = y * scale;
                int y0 = (int) fy;
                int y1 = (y0 + 1) % period;
                float ty = hermite(fy - y0);
                int row0 = y0 * period;
                int row1 = y1 * period;
                int outRow = y * PUDDLE_SIZE;
                for (int x = 0; x < PUDDLE_SIZE; x++) {
                    float fx = x * scale;
                    int x0 = (int) fx;
                    int x1 = (x0 + 1) % period;
                    float tx = hermite(fx - x0);
                    float a = lattice[row0 + x0] + (lattice[row0 + x1] - lattice[row0 + x0]) * tx;
                    float b = lattice[row1 + x0] + (lattice[row1 + x1] - lattice[row1 + x0]) * tx;
                    field[outRow + x] += (a + (b - a) * ty) * amp;
                }
            }
            amp *= 0.45f;
        }
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        for (float v : field) {
            if (v < min) min = v;
            if (v > max) max = v;
        }
        float span = Math.max(1e-6f, max - min);
        for (int i = 0; i < field.length; i++) {
            field[i] = (field[i] - min) / span;
        }
        return field;
    }

    /** Rasterizes the puddle RGBA8 mask for a quantized wetness level (0..12). */
    public static void fillPuddleRgba(float[] depthField, int level, byte[] rgbaOut) {
        int clamped = Math.max(0, Math.min(LEVELS, level));
        float threshold = 1.0f - (1.0f - FULL_WET_THRESHOLD) * (clamped / (float) LEVELS);
        float edge0 = threshold - PUDDLE_EDGE;
        float edge1 = threshold + PUDDLE_EDGE;
        for (int i = 0, n = PUDDLE_SIZE * PUDDLE_SIZE; i < n; i++) {
            float alpha = clamped == 0 ? 0.0f : smoothstep(edge0, edge1, depthField[i]);
            int p = i * 4;
            rgbaOut[p] = 34;
            rgbaOut[p + 1] = 38;
            rgbaOut[p + 2] = 44;
            rgbaOut[p + 3] = (byte) Math.round(alpha * 0.92f * 255.0f);
        }
    }

    /** Container for the procedural 1024x1024 (4x4, 16-frame) raindrop ripple sheets. */
    public record RippleSheets(byte[] albedoRgba, byte[] normalOthRg) {}

    /** Generates the animated 4x4 raindrop ripple albedo (RGBA8) and octahedral normal (RG8) sheets. */
    public static RippleSheets generateRippleSheets() {
        var rng = new Random(RIPPLE_SEED);
        double[] dropU = new double[RIPPLE_DROPS];
        double[] dropV = new double[RIPPLE_DROPS];
        double[] dropPhase = new double[RIPPLE_DROPS];
        double[] dropAmp = new double[RIPPLE_DROPS];
        for (int i = 0; i < RIPPLE_DROPS; i++) {
            dropU[i] = rng.nextDouble();
            dropV[i] = rng.nextDouble();
            dropPhase[i] = rng.nextDouble();
            dropAmp[i] = 0.6 + rng.nextDouble() * 0.4;
        }

        byte[] albedo = new byte[RIPPLE_SHEET_PIXELS * RIPPLE_SHEET_PIXELS * 4];
        byte[] normal = new byte[RIPPLE_SHEET_PIXELS * RIPPLE_SHEET_PIXELS * 2];
        float[] frameHeight = new float[RIPPLE_FRAME_SIZE * RIPPLE_FRAME_SIZE];
        float[] frameRing = new float[RIPPLE_FRAME_SIZE * RIPPLE_FRAME_SIZE];
        byte[] frameNormal = new byte[RIPPLE_FRAME_SIZE * RIPPLE_FRAME_SIZE * 2];

        double invSize = 1.0 / RIPPLE_FRAME_SIZE;
        double twoPiOverWave = (2.0 * Math.PI) / RIPPLE_WAVELENGTH;
        double invRingWidth = 1.0 / RIPPLE_RING_WIDTH;

        for (int frame = 0; frame < RIPPLE_FRAMES; frame++) {
            double t = frame / (double) RIPPLE_FRAMES;
            java.util.Arrays.fill(frameHeight, 0.0f);
            java.util.Arrays.fill(frameRing, 0.0f);

            for (int d = 0; d < RIPPLE_DROPS; d++) {
                double age = t - dropPhase[d];
                if (age < 0.0) age += 1.0;
                if (age >= RIPPLE_LIFETIME) continue;
                double life = age / RIPPLE_LIFETIME;
                double radius = RIPPLE_MAX_RADIUS * Math.sqrt(life);
                double amp = dropAmp[d] * (1.0 - life) * (1.0 - life);
                double maxDist = radius + RIPPLE_RING_WIDTH * 3.0;
                double cu = dropU[d];
                double cv = dropV[d];

                int yMin = (int) Math.floor((cv - maxDist) * RIPPLE_FRAME_SIZE);
                int yMax = (int) Math.ceil((cv + maxDist) * RIPPLE_FRAME_SIZE);
                int xMin = (int) Math.floor((cu - maxDist) * RIPPLE_FRAME_SIZE);
                int xMax = (int) Math.ceil((cu + maxDist) * RIPPLE_FRAME_SIZE);

                for (int gy = yMin; gy <= yMax; gy++) {
                    int py = Math.floorMod(gy, RIPPLE_FRAME_SIZE);
                    double dv = wrappedDelta((py + 0.5) * invSize, cv);
                    double dv2 = dv * dv;
                    int row = py * RIPPLE_FRAME_SIZE;
                    for (int gx = xMin; gx <= xMax; gx++) {
                        int px = Math.floorMod(gx, RIPPLE_FRAME_SIZE);
                        double du = wrappedDelta((px + 0.5) * invSize, cu);
                        double dist = Math.sqrt(du * du + dv2);
                        double offset = dist - radius;
                        double normOff = offset * invRingWidth;
                        double env = Math.exp(-(normOff * normOff));
                        if (env < 1e-3) continue;
                        int idx = row + px;
                        frameHeight[idx] += (float) (amp * env * Math.cos(offset * twoPiOverWave) * 0.004);
                        float ringVal = frameRing[idx] + (float) (amp * env);
                        frameRing[idx] = ringVal > 1.0f ? 1.0f : ringVal;
                    }
                }
            }

            OctahedralNormal.fromHeightMap(frameHeight, RIPPLE_FRAME_SIZE, RIPPLE_FRAME_SIZE,
                    RIPPLE_NORMAL_STRENGTH * 128.0f, true, frameNormal);

            int tileX = (frame % RIPPLE_SHEET_SIDE) * RIPPLE_FRAME_SIZE;
            int tileY = (frame / RIPPLE_SHEET_SIDE) * RIPPLE_FRAME_SIZE;
            for (int y = 0; y < RIPPLE_FRAME_SIZE; y++) {
                int dstRow = (tileY + y) * RIPPLE_SHEET_PIXELS + tileX;
                int srcRow = y * RIPPLE_FRAME_SIZE;
                for (int x = 0; x < RIPPLE_FRAME_SIZE; x++) {
                    int srcIdx = srcRow + x;
                    int dstIdx = dstRow + x;
                    double alpha = Math.min(1.0, RIPPLE_FILM_ALPHA + RIPPLE_RING_ALPHA * frameRing[srcIdx]);
                    int aOff = dstIdx * 4;
                    albedo[aOff] = 52;
                    albedo[aOff + 1] = 56;
                    albedo[aOff + 2] = 62;
                    albedo[aOff + 3] = (byte) Math.round(alpha * 255.0);
                    int nSrc = srcIdx * 2;
                    int nDst = dstIdx * 2;
                    normal[nDst] = frameNormal[nSrc];
                    normal[nDst + 1] = frameNormal[nSrc + 1];
                }
            }
        }
        return new RippleSheets(albedo, normal);
    }

    /** Advances lightning flash intensity using CE exponential decay. */
    public static float advanceLightning(float previousLevel, int lightningTicksLeft, float dtSeconds) {
        if (lightningTicksLeft > 0) return 1.0f;
        if (previousLevel <= 0.0f) return 0.0f;
        float dt = Math.max(0.0f, Math.min(MAX_DT_SECONDS, dtSeconds));
        float next = (float) (previousLevel * Math.pow(0.5, dt / LIGHTNING_HALF_LIFE_SECONDS));
        return next < 1e-3f ? 0.0f : next;
    }

    public static float skyAmbientBoost(float lightningLevel, float stormOpacity) {
        return SKY_FLASH_AMBIENT * clamp01(lightningLevel) * clamp01(stormOpacity);
    }

    public static float overcastFlashScale(float lightningLevel) {
        return 1.0f + 0.9f * clamp01(lightningLevel);
    }

    private static double wrappedDelta(double a, double b) {
        double d = a - b;
        if (d > 0.5) d -= 1.0;
        else if (d < -0.5) d += 1.0;
        return d;
    }

    private static float hermite(float t) {
        return t * t * (3.0f - 2.0f * t);
    }

    public static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) return x >= edge1 ? 1.0f : 0.0f;
        float t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0f - 2.0f * t);
    }
}
