/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.nio.ByteBuffer;

/**
 * Procedural limb-darkened round solar disc and tight corona glow ported from RTX Remix for
 * Minecraft Community Edition {@code RoundSun}. Replaces the large square vanilla sun billboard
 * with a clean photosphere tinted by live atmospheric transmittance.
 */
public final class RoundSun {
    public static final int TEXTURE_SIZE = 128;
    /** Billboard half-size in blocks at celestial distance 100 (~4.5 deg total billboard, ~1.5 deg disc). */
    public static final float HALF_SIZE = 7.9f;
    /** Emitted radiance at disc center, above daytime bloom threshold for natural corona glow. */
    public static final float DISC_RADIANCE = 300.0f;
    static final float DISC_FRACTION = 1.0f / 3.0f;
    static final float LIMB_DARKENING = 0.6f;
    static final float GLOW_PEAK = 0.08f;
    static final float GLOW_FALLOFF = 2.5f;
    public static final float COLOR_UPDATE_DELTA = 0.01f;

    private RoundSun() {}

    /**
     * Relative surface brightness at distance {@code radius} (in disc radii) from center.
     *
     * @param radius     distance from center in disc radii
     * @param pixelWidth width of one texel in disc radii for smooth antialiased limb
     */
    public static float profile(float radius, float pixelWidth) {
        float limb = 0.0f;
        if (radius < 1.0f + pixelWidth) {
            float inside = Math.min(1.0f, radius);
            float mu = (float) Math.sqrt(Math.max(0.0f, 1.0f - inside * inside));
            float coverage = clamp01((1.0f + 0.5f * pixelWidth - radius) / pixelWidth);
            limb = (1.0f - LIMB_DARKENING * (1.0f - mu)) * coverage;
        }
        float glow = radius > 1.0f
                ? GLOW_PEAK * (float) Math.exp(-(radius - 1.0f) * GLOW_FALLOFF)
                : GLOW_PEAK;
        float edge = 1.0f / DISC_FRACTION;
        float fade = clamp01((edge - radius) / (0.25f * edge));
        return Math.max(limb, glow * fade);
    }

    /**
     * Fills an RGBA8 buffer ({@code TEXTURE_SIZE * TEXTURE_SIZE * 4} bytes) with the limb-darkened
     * disc and corona tinted by linear RGB, sRGB-encoded, leaving the buffer flipped at position 0.
     */
    public static void fillTexture(ByteBuffer pixels, float red, float green, float blue) {
        int size = TEXTURE_SIZE;
        float half = size * 0.5f;
        float discRadiusPixels = half * DISC_FRACTION;
        float pixelWidth = 1.0f / discRadiusPixels;
        pixels.clear();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float dx = (x + 0.5f - half) / discRadiusPixels;
                float dy = (y + 0.5f - half) / discRadiusPixels;
                float value = profile((float) Math.sqrt(dx * dx + dy * dy), pixelWidth);
                byte r = encodeSrgb(value * red);
                byte g = encodeSrgb(value * green);
                byte b = encodeSrgb(value * blue);
                boolean visible = r != 0 || g != 0 || b != 0;
                pixels.put(r).put(g).put(b).put(visible ? (byte) 0xFF : 0);
            }
        }
        pixels.flip();
    }

    /** Returns true when linear RGB changed enough to re-upload the round-sun texture. */
    public static boolean colorChanged(float[] uploaded, float red, float green, float blue) {
        if (uploaded == null || uploaded.length < 3) return true;
        return Math.abs(uploaded[0] - red) > COLOR_UPDATE_DELTA
                || Math.abs(uploaded[1] - green) > COLOR_UPDATE_DELTA
                || Math.abs(uploaded[2] - blue) > COLOR_UPDATE_DELTA;
    }

    public static byte encodeSrgb(float linear) {
        float value = clamp01(linear);
        float encoded = value <= 0.0031308f
                ? value * 12.92f
                : 1.055f * (float) Math.pow(value, 1.0 / 2.4) - 0.055f;
        return (byte) Math.round(encoded * 255.0f);
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
