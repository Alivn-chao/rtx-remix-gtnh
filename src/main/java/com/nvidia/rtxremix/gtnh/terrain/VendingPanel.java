package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** The active GT vending controller is a static front plus a cutout LED animation.
 * Keep the mask for emission, but make its visible front independent of a second
 * intersection a fraction of a millimetre behind the first one. */
final class VendingPanel {
    static final String FRONT = "vending_machine_front_on";
    static final String LIGHTS = "vending_machine_front_on_glow";

    private final int x, y, width, height;
    private final int[] front;
    private final int[] frame;

    private VendingPanel(int x, int y, int width, int height, int[] front) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.front = front;
        this.frame = new int[front.length];
    }

    static VendingPanel install(ByteBuffer rgba, int stride, TextureAtlasSprite front, TextureAtlasSprite lights) {
        if (front == null || lights == null || front.hasAnimationMetadata() || front.getFrameCount() > 1
                || front.getIconWidth() != lights.getIconWidth() || front.getIconHeight() != lights.getIconHeight()) {
            return null;
        }
        return install(rgba, stride, front.getOriginX(), front.getOriginY(), lights.getOriginX(), lights.getOriginY(),
                front.getIconWidth(), front.getIconHeight());
    }

    static VendingPanel install(ByteBuffer rgba, int stride, int bx, int by, int x, int y, int width, int height) {
        if (stride <= 0 || width <= 0 || height <= 0 || (bx | by | x | y) < 0
                || Math.max(bx, x) > stride - width || Math.max(by, y) > rgba.limit() / 4 / stride - height
                || (Math.abs(bx - x) < width && Math.abs(by - y) < height)) return null;
        // Validate the complete stitched base before changing a single texel. A
        // resource pack with a genuinely transparent or animated panel keeps its own layers.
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
        for (int row = 0; row < height; row++) {
            for (int col = 0; col < width; col++) {
                int offset = ((y + row) * stride + x + col) * 4;
                int mask = Integer.rotateRight(pixels.getInt(offset), 8);
                pixels.putInt(offset, Integer.rotateLeft(panel.color(row * width + col, mask), 8));
            }
        }
        return panel;
    }

    private int color(int pixel, int mask) {
        return (mask >>> 24) > TerrainAtlas.CUTOUT_ALPHA_THRESHOLD ? mask | 0xff000000 : front[pixel];
    }

    // Render-thread scratch is consumed immediately by the albedo patch writer.
    // The untouched ARGB input is still used for emission, PBR and deduplication.
    int[] albedo(int x, int y, int width, int height, int[] argb) {
        if (x != this.x || y != this.y || width != this.width || height != this.height
                || argb.length != frame.length) return argb;
        for (int i = 0; i < frame.length; i++) frame[i] = color(i, argb[i]);
        return frame;
    }
}
