/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Random;

/**
 * Pure-Java procedural shore-foam looping sprite sheet generator and shoreline
 * ribbon geometry constants, ported from NVIDIA RTX Remix Community Edition.
 */
public final class ShoreFoamMath {
    public static final int FRAME_WIDTH = 128;
    public static final int FRAME_HEIGHT = 32;
    public static final int SHEET_COLUMNS = 4;
    public static final int SHEET_ROWS = 2;
    public static final int SHEET_WIDTH = FRAME_WIDTH * SHEET_COLUMNS;   // 512
    public static final int SHEET_HEIGHT = FRAME_HEIGHT * SHEET_ROWS;    // 64
    public static final int FRAMES = SHEET_COLUMNS * SHEET_ROWS;         // 8
    public static final int FRAMES_PER_SECOND = 6;
    public static final int NOISE_PERIOD = 16;
    public static final long SEED = 0x464F_414DL;

    public static final float WIDTH = 0.38f;
    public static final float LIFT = 0.004f;
    public static final float TILE_BLOCKS = 4.0f;
    public static final float V_MARGIN = 0.03f;
    public static final float V_SHORE = V_MARGIN;
    public static final float V_INNER = 1.0f - V_MARGIN;

    private ShoreFoamMath() {}

    /**
     * Generates the seamless 512x64 (4x2, 8-frame) RGBA8 looping shore-foam sprite sheet.
     * Across axis V=0 touches the solid bank and fades softly into open water toward V=1;
     * along axis U shifts by one full noise period over the 8-frame cycle.
     */
    public static byte[] generateSpriteSheet() {
        float[][] octaves = new float[4][];
        int[] periods = new int[4];
        for (int o = 0; o < 4; o++) {
            int p = NOISE_PERIOD << o;
            periods[o] = p;
            float[] grid = new float[p * p];
            var rng = new Random(SEED ^ (o * 0x9E37_79B9_7F4A_7C15L));
            for (int i = 0; i < grid.length; i++) {
                grid[i] = rng.nextFloat();
            }
            octaves[o] = grid;
        }

        byte[] rgba = new byte[SHEET_WIDTH * SHEET_HEIGHT * 4];
        for (int frame = 0; frame < FRAMES; frame++) {
            double phase = frame / (double) FRAMES;
            double lap = 0.08 * Math.sin(phase * 2.0 * Math.PI);
            int tileX = (frame % SHEET_COLUMNS) * FRAME_WIDTH;
            int tileY = (frame / SHEET_COLUMNS) * FRAME_HEIGHT;

            for (int y = 0; y < FRAME_HEIGHT; y++) {
                double across = clamp01((y + 0.5) / FRAME_HEIGHT + lap);
                double edge = Math.pow(1.0 - across, 1.6);
                double sqrtEdge = Math.sqrt(edge);
                double ny = across * 5.0;
                int dstRow = (tileY + y) * SHEET_WIDTH + tileX;

                for (int x = 0; x < FRAME_WIDTH; x++) {
                    double along = (x + 0.5) / FRAME_WIDTH * NOISE_PERIOD + phase * NOISE_PERIOD;
                    double n = sampleFbm(octaves, periods, along, ny);
                    double coverage = smoothstep(0.42, 0.62, n * 0.75 + edge * 0.55) * sqrtEdge;
                    int off = (dstRow + x) * 4;
                    rgba[off] = (byte) 245;
                    rgba[off + 1] = (byte) 248;
                    rgba[off + 2] = (byte) 252;
                    rgba[off + 3] = (byte) Math.round(clamp01(coverage) * 255.0);
                }
            }
        }
        return rgba;
    }

    /** Bilinearly interpolates a water height at local (lx, lz) in [0, 1] from corner heights. */
    public static float interpolateCornerHeight(float h00, float h10, float h01, float h11, float lx, float lz) {
        float top = h00 + (h10 - h00) * lx;
        float bot = h01 + (h11 - h01) * lx;
        return top + (bot - top) * lz;
    }

    private static double sampleFbm(float[][] octaves, int[] periods, double x, double y) {
        double sum = 0.0;
        double norm = 0.0;
        double amp = 1.0;
        double freq = 1.0;
        for (int o = 0; o < octaves.length; o++) {
            sum += samplePeriodic(octaves[o], periods[o], x * freq, y * freq) * amp;
            norm += amp;
            amp *= 0.5;
            freq *= 2.0;
        }
        return sum / norm;
    }

    private static double samplePeriodic(float[] grid, int period, double x, double y) {
        double wx = x - Math.floor(x / period) * period;
        double wy = y - Math.floor(y / period) * period;
        int x0 = (int) wx;
        int y0 = (int) wy;
        int x1 = (x0 + 1) % period;
        int y1 = (y0 + 1) % period;
        double tx = wx - x0;
        double ty = wy - y0;
        tx = tx * tx * (3.0 - 2.0 * tx);
        ty = ty * ty * (3.0 - 2.0 * ty);
        int row0 = y0 * period;
        int row1 = y1 * period;
        double a = grid[row0 + x0] + (grid[row0 + x1] - grid[row0 + x0]) * tx;
        double b = grid[row1 + x0] + (grid[row1 + x1] - grid[row1 + x0]) * tx;
        return a + (b - a) * ty;
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        double t = clamp01((x - edge0) / (edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }
}
