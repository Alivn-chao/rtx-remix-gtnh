package com.nvidia.rtxremix.gtnh.terrain;

import java.nio.ByteBuffer;

/** Relative linear radiance for a lamp, separate from its Minecraft light level. */
record BlockLightColor(float red, float green, float blue) {
    private static final float[] LINEAR = linearTable();
    static final BlockLightColor WARM = new BlockLightColor(1f, 0.35f, 0.10f);
    static final BlockLightColor NEUTRAL = new BlockLightColor(1f, 0.94f, 0.88f);
    static final BlockLightColor REDSTONE = fromSrgb(0xff2617);
    static final BlockLightColor SOUL_CYAN = fromSrgb(0x38e8ff);
    static final BlockLightColor END_ROD_PEARL = fromSrgb(0xfff5e6);
    static final BlockLightColor AMETHYST_VIOLET = fromSrgb(0xb85cff);
    static final BlockLightColor CAMPFIRE_WARM = fromSrgb(0xff7d26);

    static BlockLightColor fromSrgb(int rgb) {
        return new BlockLightColor(linear((rgb >>> 16) & 255), linear((rgb >>> 8) & 255), linear(rgb & 255));
    }

    static BlockLightColor fromRgb555(int rgb) {
        return fromSrgb(((rgb >>> 10) & 31) * 255 / 31 << 16
                | ((rgb >>> 5) & 31) * 255 / 31 << 8 | (rgb & 31) * 255 / 31);
    }

    BlockLightColor tinted(int rgb) {
        if ((rgb & 0xffffff) == 0xffffff) return this;
        var tint = fromSrgb(rgb);
        return new BlockLightColor(red * tint.red, green * tint.green, blue * tint.blue);
    }

    static Sample sample(ByteBuffer rgba, int atlasWidth, int atlasHeight, int x, int y, int width, int height) {
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > atlasWidth || y + height > atlasHeight) return null;
        // Use brighter pixels for light color so a dark frame contributes less than the lit surface.
        int peak = 0;
        for (int row = y; row < y + height; row++) {
            for (int col = x; col < x + width; col++) {
                int offset = (row * atlasWidth + col) * 4;
                if ((rgba.get(offset + 3) & 255) < 128) continue;
                peak = Math.max(peak, peakAt(rgba, offset));
            }
        }
        if (peak < 64) return null;
        int cutoff = Math.max(64, peak * 2 / 3);
        float red = 0, green = 0, blue = 0;
        int count = 0;
        for (int row = y; row < y + height; row++) {
            for (int col = x; col < x + width; col++) {
                int offset = (row * atlasWidth + col) * 4;
                if ((rgba.get(offset + 3) & 255) < 128 || peakAt(rgba, offset) < cutoff) continue;
                red += linear(rgba.get(offset) & 255);
                green += linear(rgba.get(offset + 1) & 255);
                blue += linear(rgba.get(offset + 2) & 255);
                count++;
            }
        }
        int area = width * height;
        if (count < Math.max(1, area / 32)) return null;
        float strongest = Math.max(red, Math.max(green, blue));
        return new Sample(new BlockLightColor(red / strongest, green / strongest, blue / strongest), strongest / area);
    }

    private static int peakAt(ByteBuffer pixels, int offset) {
        return Math.max(pixels.get(offset) & 255, Math.max(pixels.get(offset + 1) & 255, pixels.get(offset + 2) & 255));
    }

    private static float linear(int channel) { return LINEAR[channel]; }

    static float encodeSrgb(double linear) {
        double clamped = Math.max(0.0, Math.min(1.0, linear));
        return (float) (clamped <= 0.0031308 ? 12.92 * clamped : 1.055 * Math.pow(clamped, 1.0 / 2.4) - 0.055);
    }

    private static float[] linearTable() {
        var table = new float[256];
        for (int i = 0; i < table.length; i++) {
            float channel = i / 255f;
            table[i] = channel <= 0.04045f ? channel / 12.92f : (float) Math.pow((channel + 0.055) / 1.055, 2.4);
        }
        return table;
    }

    record Sample(BlockLightColor color, float brightness) {}
}
