package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The active GT Vending Machine controller is a static opaque front panel ({@code vending_machine_front_on})
 * plus a cutout animated LED overlay ({@code vending_machine_front_on_glow}). Keep the original LED mask
 * untouched for the emissive atlas, while compositing the opaque front panel into the visible albedo sprite
 * (including Angelica's mipmap gutter border on both initial stitch and padded animation uploads).
 */
final class VendingPanel {
    static final String FRONT = "vending_machine_front_on";
    static final String LIGHTS = "vending_machine_front_on_glow";

    private static final Method GET_GUTTER_WIDTH = resolveGutterMethod();

    private final int x, y, width, height;
    private final int[] front;
    private final int[] frame;
    private int[] paddedScratch;

    private VendingPanel(int x, int y, int width, int height, int[] front) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.front = front;
        this.frame = new int[front.length];
    }

    private static Method resolveGutterMethod() {
        try {
            Class<?> ext = Class.forName("com.gtnewhorizons.angelica.rendering.celeritas.SpriteExtension");
            return ext.getMethod("angelica$getGutterWidth");
        } catch (RuntimeException | ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    static int spriteGutter(TextureAtlasSprite sprite) {
        if (sprite == null || GET_GUTTER_WIDTH == null || !GET_GUTTER_WIDTH.getDeclaringClass().isInstance(sprite)) {
            return 0;
        }
        try {
            int g = (Integer) GET_GUTTER_WIDTH.invoke(sprite);
            return g > 0 && g <= 64 ? g : 0;
        } catch (RuntimeException | ReflectiveOperationException | LinkageError ignored) {
            return 0;
        }
    }

    static VendingPanel install(ByteBuffer rgba, int stride, TextureAtlasSprite front, TextureAtlasSprite lights) {
        if (front == null || lights == null || front.hasAnimationMetadata() || front.getFrameCount() > 1
                || front.getIconWidth() != lights.getIconWidth() || front.getIconHeight() != lights.getIconHeight()) {
            return null;
        }
        return install(rgba, stride, front.getOriginX(), front.getOriginY(), lights.getOriginX(), lights.getOriginY(),
                front.getIconWidth(), front.getIconHeight(), spriteGutter(lights));
    }

    static VendingPanel install(ByteBuffer rgba, int stride, int bx, int by, int x, int y, int width, int height) {
        return install(rgba, stride, bx, by, x, y, width, height, 0);
    }

    static VendingPanel install(ByteBuffer rgba, int stride, int bx, int by, int x, int y,
            int width, int height, int gutter) {
        if (stride <= 0 || width <= 0 || height <= 0 || (bx | by | x | y) < 0) return null;
        int atlasHeight = rgba.limit() / 4 / stride;
        if (Math.max(bx, x) > stride - width || Math.max(by, y) > atlasHeight - height
                || (Math.abs(bx - x) < width && Math.abs(by - y) < height)) return null;
        // Validate the complete stitched base before changing a single texel. A resource pack with
        // a genuinely transparent or animated panel keeps its own layers untouched.
        ByteBuffer pixels = rgba.duplicate().order(ByteOrder.BIG_ENDIAN);
        int[] base = new int[width * height];
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                int color = pixels.getInt(((by + row) * stride + bx + col) * 4);
                if ((color & 255) != 255) return null;
                base[row * width + col] = Integer.rotateRight(color, 8);
            }
        }
        var panel = new VendingPanel(x, y, width, height, base);
        int[] composited = new int[width * height];
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                int offset = ((y + row) * stride + x + col) * 4;
                int mask = Integer.rotateRight(pixels.getInt(offset), 8);
                int c = panel.color(row * width + col, mask);
                composited[row * width + col] = c;
                pixels.putInt(offset, Integer.rotateLeft(c, 8));
            }
        }
        if (gutter > 0) {
            int left = x - gutter;
            int top = y - gutter;
            int right = x + width + gutter;
            int bottom = y + height + gutter;
            boolean inBounds = left >= 0 && top >= 0 && right <= stride && bottom <= atlasHeight;
            boolean overlapsBase = bx < right && bx + width > left && by < bottom && by + height > top;
            if (inBounds && !overlapsBase) {
                for (int py = top; py < bottom; py++) {
                    int sy = clamp(py - y, height);
                    for (int px = left; px < right; px++) {
                        if (px >= x && px < x + width && py >= y && py < y + height) continue;
                        int sx = clamp(px - x, width);
                        int c = composited[sy * width + sx];
                        pixels.putInt((py * stride + px) * 4, Integer.rotateLeft(c, 8));
                    }
                }
            }
        }
        return panel;
    }

    private int color(int pixel, int mask) {
        int alpha = mask >>> 24;
        if (alpha == 0) return front[pixel];
        if (alpha == 255) return mask;
        int base = front[pixel];
        int inv = 255 - alpha;
        int r = (((mask >>> 16) & 255) * alpha + ((base >>> 16) & 255) * inv + 127) / 255;
        int g = (((mask >>> 8) & 255) * alpha + ((base >>> 8) & 255) * inv + 127) / 255;
        int b = ((mask & 255) * alpha + (base & 255) * inv + 127) / 255;
        return 0xff000000 | (r << 16) | (g << 8) | b;
    }

    private static int clamp(int coord, int size) {
        return coord < 0 ? 0 : (coord >= size ? size - 1 : coord);
    }

    // Render-thread scratch is consumed immediately by the albedo patch writer.
    // The untouched ARGB input is still used for emission, PBR and deduplication.
    int[] albedo(int x, int y, int width, int height, int[] argb) {
        int pad = AtlasAnimations.resolvePadding(x, y, width, height, this.x, this.y, this.width, this.height);
        if (pad < 0 || argb == null || argb.length < width * height) return argb;
        if (pad == 0) {
            for (int i = 0; i < frame.length; i++) frame[i] = color(i, argb[i]);
            return frame;
        }
        for (int row = 0; row < this.height; row++) {
            int srcRow = (row + pad) * width + pad;
            int dstRow = row * this.width;
            for (int col = 0; col < this.width; col++) {
                frame[dstRow + col] = color(dstRow + col, argb[srcRow + col]);
            }
        }
        int total = width * height;
        if (paddedScratch == null || paddedScratch.length != total) {
            paddedScratch = new int[total];
        }
        for (int py = 0; py < height; py++) {
            int sy = clamp(py - pad, this.height);
            int srcRow = sy * this.width;
            int dstRow = py * width;
            int leftPx = frame[srcRow];
            int rightPx = frame[srcRow + this.width - 1];
            for (int col = 0; col < pad; col++) paddedScratch[dstRow + col] = leftPx;
            System.arraycopy(frame, srcRow, paddedScratch, dstRow + pad, this.width);
            for (int col = 0; col < pad; col++) paddedScratch[dstRow + pad + this.width + col] = rightPx;
        }
        return paddedScratch;
    }
}
