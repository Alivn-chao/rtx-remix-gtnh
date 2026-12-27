/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Pure-Java seamless 15-layer starfield baker for the End Portal surface,
 * ported directly from upstream {@code EndPortalSurface} ({@code 0dcc57a}).
 *
 * <p>Sums rotated, scaled, tinted layers of {@code end_portal.png} over
 * {@code end_sky.png} onto a {@link #TILE_SIZE} square tile that repeats every
 * {@link #TILE_BLOCKS} world blocks without a seam.</p>
 */
public final class EndPortalSurfaceBaker {
    public static final int PORTAL_LAYERS = 15;
    public static final int GATEWAY_LAYERS = 16;
    public static final int TILE_BLOCKS = 48;
    public static final int SCREENS_PER_TILE = 2;
    public static final int TILE_SIZE = 2048;
    public static final float EMISSIVE_INTENSITY = 4.0f;
    public static final float DESATURATION = 0.3f;
    public static final float UV_PER_BLOCK = 1.0f / TILE_BLOCKS;

    /** {@code COLORS} in vanilla's end portal shader, as RGB triples. */
    private static final float[] COLORS = {
            0.022087f, 0.098399f, 0.110818f,
            0.011892f, 0.095924f, 0.089485f,
            0.027636f, 0.101689f, 0.100326f,
            0.046564f, 0.109883f, 0.114838f,
            0.064901f, 0.117696f, 0.097189f,
            0.063761f, 0.086895f, 0.123646f,
            0.084817f, 0.111994f, 0.166380f,
            0.097489f, 0.154120f, 0.091064f,
            0.106152f, 0.131144f, 0.195191f,
            0.097721f, 0.110188f, 0.187229f,
            0.133516f, 0.138278f, 0.148582f,
            0.070006f, 0.243332f, 0.235792f,
            0.196766f, 0.142899f, 0.214696f,
            0.047281f, 0.315338f, 0.321970f,
            0.204675f, 0.390010f, 0.302066f,
            0.080955f, 0.314821f, 0.661491f
    };

    private static final int[][] LATTICE = new int[GATEWAY_LAYERS][];
    static {
        for (int i = 0; i < GATEWAY_LAYERS; i++) {
            LATTICE[i] = layerLattice(i + 1);
        }
    }

    /** A texture's pixels as packed {@code 0xRRGGBB}, row-major from the top row. */
    public record Image(int[] rgb, int width, int height) {}

    private EndPortalSurfaceBaker() {}

    /** Continuous world-projected UV coordinate for an integer block axis coordinate. */
    public static float blockUvStart(int blockCoord) {
        return Math.floorMod(blockCoord, TILE_BLOCKS) * UV_PER_BLOCK;
    }

    /** Integer lattice step {@code (a, b)} of a layer over one repeating tile. */
    public static int[] layerLattice(int layer) {
        double scale = (4.5 - layer / 4.0) * SCREENS_PER_TILE;
        double angle = Math.toRadians((layer * layer * 4321 + layer * 9) * 2 % 360);
        return new int[] {
                (int) Math.round(scale * Math.cos(angle)),
                (int) Math.round(scale * Math.sin(angle))
        };
    }

    /** Bakes and desaturates one seamless RGBA tile. */
    public static byte[] bakeDesaturated(Image sky, Image portal, int layers, int size) {
        return desaturate(bake(sky, portal, layers, size), DESATURATION);
    }

    /** Sums the layers over one tile with nearest, repeating lookups, returning opaque RGBA bytes. */
    public static byte[] bake(Image sky, Image portal, int layers, int size) {
        byte[] rgba = new byte[size * size * 4];
        java.util.stream.IntStream.range(0, size).parallel().forEach(py -> {
            double y = (py + 0.5) / size;
            int rowBase = py * size * 4;
            for (int px = 0; px < size; px++) {
                int rgb = shade(sky, portal, layers, (px + 0.5) / size, y);
                int o = rowBase + px * 4;
                rgba[o] = (byte) (rgb >> 16);
                rgba[o + 1] = (byte) (rgb >> 8);
                rgba[o + 2] = (byte) rgb;
                rgba[o + 3] = (byte) 0xFF;
            }
        });
        return rgba;
    }

    /** Packed {@code 0xRRGGBB} colour at tile coordinates {@code (x, y)}. */
    public static int shade(Image sky, Image portal, int layers, double x, double y) {
        int skyTexel = sample(sky, x * SCREENS_PER_TILE, y * SCREENS_PER_TILE);
        float r = channel(skyTexel, 16) * COLORS[0];
        float g = channel(skyTexel, 8) * COLORS[1];
        float b = channel(skyTexel, 0) * COLORS[2];
        for (int i = 0; i < layers; i++) {
            int a = LATTICE[i][0];
            int c = LATTICE[i][1];
            double offsetX = 0.5 * (17.0 / (i + 1)) + 0.25;
            int texel = sample(portal, a * x - c * y + offsetX, c * x + a * y + 0.25);
            r += channel(texel, 16) * COLORS[i * 3];
            g += channel(texel, 8) * COLORS[i * 3 + 1];
            b += channel(texel, 0) * COLORS[i * 3 + 2];
        }
        return (unorm(r) << 16) | (unorm(g) << 8) | unorm(b);
    }

    /** Mixes each opaque RGBA texel toward its Rec. 709 luma by {@code amount}, in place. */
    public static byte[] desaturate(byte[] rgba, float amount) {
        for (int o = 0; o < rgba.length; o += 4) {
            int r = rgba[o] & 0xFF;
            int g = rgba[o + 1] & 0xFF;
            int b = rgba[o + 2] & 0xFF;
            float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            rgba[o] = (byte) Math.round(r + (luma - r) * amount);
            rgba[o + 1] = (byte) Math.round(g + (luma - g) * amount);
            rgba[o + 2] = (byte) Math.round(b + (luma - b) * amount);
        }
        return rgba;
    }

    private static int sample(Image image, double u, double v) {
        int x = Math.min((int) ((u - Math.floor(u)) * image.width()), image.width() - 1);
        int y = Math.min((int) ((v - Math.floor(v)) * image.height()), image.height() - 1);
        return image.rgb()[y * image.width() + x];
    }

    private static float channel(int rgb, int shift) {
        return ((rgb >> shift) & 0xFF) / 255.0f;
    }

    private static int unorm(float value) {
        return Math.round(Math.min(Math.max(value, 0.0f), 1.0f) * 255.0f);
    }
}
