/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.nio.ByteBuffer;

/**
 * CPU-side RGBA mirror of a font glyph page so world-space text (player
 * nameplates) can be uploaded to Remix textures and version-tracked cleanly.
 */
public final class GlyphPageMirror {
    public static final int DEFAULT_PAGE_SIZE = 256;
    private static final int CHANNELS = 4;

    private static long nextVersion = 1L;
    private static GlyphPageMirror uploadTarget;

    private final int width;
    private final int height;
    private final boolean intensity;
    private final byte[] data;
    private long version;

    public GlyphPageMirror(boolean intensity) {
        this(DEFAULT_PAGE_SIZE, DEFAULT_PAGE_SIZE, intensity);
    }

    public GlyphPageMirror(int width, int height, boolean intensity) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid glyph page dimensions: " + width + "x" + height);
        }
        this.width = width;
        this.height = height;
        this.intensity = intensity;
        this.data = new byte[Math.multiplyExact(Math.multiplyExact(width, height), CHANNELS)];
    }

    public int width() { return width; }
    public int height() { return height; }
    public boolean intensity() { return intensity; }

    /** Tightly packed RGBA rows ({@code width * height * 4} bytes). */
    public byte[] data() { return data; }

    /** Advances with every glyph upload; 0 until the first pixels land. */
    public long version() { return version; }

    /**
     * Copies one uploaded glyph rectangle into the mirrored page.
     */
    public void blit(int x, int y, int rectWidth, int rectHeight, int channels, ByteBuffer src, int srcRowPitch) {
        if (x < 0 || y < 0 || rectWidth < 0 || rectHeight < 0
                || x + rectWidth > width || y + rectHeight > height) {
            throw new IllegalArgumentException("glyph " + rectWidth + "x" + rectHeight + " at " + x + "," + y
                    + " does not fit a " + width + "x" + height + " page");
        }
        int srcRow = src.position();
        for (int row = 0; row < rectHeight; row++, srcRow += srcRowPitch) {
            int s = srcRow;
            int d = ((y + row) * width + x) * CHANNELS;
            for (int col = 0; col < rectWidth; col++, s += channels, d += CHANNELS) {
                int r = src.get(s) & 0xFF;
                int g = channels > 1 ? src.get(s + 1) & 0xFF : 0;
                int b = channels > 2 ? src.get(s + 2) & 0xFF : 0;
                int a = channels > 3 ? src.get(s + 3) & 0xFF : 0xFF;
                if (intensity) {
                    g = r;
                    b = r;
                    a = r;
                }
                data[d] = (byte) r;
                data[d + 1] = (byte) g;
                data[d + 2] = (byte) b;
                data[d + 3] = (byte) a;
            }
        }
        version = nextVersion++;
    }

    /**
     * Replaces the entire mirrored page from a tightly packed RGBA8 buffer
     * (e.g. a 1.7.10 OpenGL font texture readback). Returns {@code true} if
     * the pixels changed or this is the initial upload.
     */
    public boolean replaceRgba(ByteBuffer rgba) {
        if (rgba == null || rgba.remaining() < data.length) {
            throw new IllegalArgumentException("Expected at least " + data.length + " RGBA bytes");
        }
        int start = rgba.position();
        boolean changed = version == 0;
        for (int i = 0; i < data.length; i++) {
            byte v = rgba.get(start + i);
            if (data[i] != v) {
                data[i] = v;
                changed = true;
            }
        }
        if (changed) {
            version = nextVersion++;
        }
        return changed;
    }

    public static void beginUpload(GlyphPageMirror page) {
        uploadTarget = page;
    }

    public static void endUpload() {
        uploadTarget = null;
    }

    public static GlyphPageMirror uploadTarget() {
        return uploadTarget;
    }
}
