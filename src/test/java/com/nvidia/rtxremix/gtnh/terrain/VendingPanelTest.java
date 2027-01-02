package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.TextureFormat;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class VendingPanelTest {
    @Test
    void firstUploadAndEveryUnpaddedMaskRetainControlsWithoutMutatingEmissionMask() {
        var pixels = ByteBuffer.allocate(4 * 4 * 4).order(ByteOrder.LITTLE_ENDIAN);
        var rgba = pixels.duplicate().order(ByteOrder.BIG_ENDIAN);
        // Base panel at (0, 0) size 2x2 (opaque)
        rgba.putInt(0, 0x93949eff).putInt(4, 0x181818ff);
        rgba.putInt(16, 0x000000ff).putInt(20, 0x534a4bff);
        // Initial glow frame at (2, 2) size 2x2
        rgba.putInt(40, 0xffffff00).putInt(44, 0x00ff00ff);
        rgba.putInt(56, 0xffffff00).putInt(60, 0x123456ff);
        var panel = VendingPanel.install(pixels, 4, 0, 0, 2, 2, 2, 2);
        assertNotNull(panel);
        assertEquals(0, pixels.position());
        assertEquals(ByteOrder.LITTLE_ENDIAN, pixels.order());
        assertEquals(0x93949eff, rgba.getInt(40));
        assertEquals(0x00ff00ff, rgba.getInt(44));
        assertEquals(0x000000ff, rgba.getInt(56));
        assertEquals(0x123456ff, rgba.getInt(60));

        // Mask with transparent, partial-alpha LED, opaque LED, and zero pixel
        int[] mask = {0x00ffffff, 0x8000ff00, 0xff00ffff, 0x00000000};
        int[] before = mask.clone();
        int[] visible = panel.albedo(2, 2, 2, 2, mask);
        assertArrayEquals(before, mask, "original mask must remain untouched for emission");
        assertEquals(0xff93949e, visible[0]);
        assertEquals(255, visible[1] >>> 24, "partial LED must composite to fully opaque");
        assertTrue(((visible[1] >>> 8) & 255) > 0x70, "partial green LED must blend over base");
        assertEquals(0xff00ffff, visible[2]);
        assertEquals(0xff534a4b, visible[3]);

        // Unrelated sprites must never be modified
        assertSame(mask, panel.albedo(2, 1, 2, 2, mask));
        assertSame(mask, panel.albedo(2, 2, 1, 2, mask));
    }

    @Test
    void angelicaPaddedMip4AndMip0UploadsPreservePanelAndFillOpaqueGutter() {
        // 128x64 atlas: base 16x16 at (16, 16), lights 16x16 at (80, 16) with gutter=16 -> padded slot [64..112, 0..48)
        int stride = 128, atlasH = 64;
        var pixels = ByteBuffer.allocate(stride * atlasH * 4).order(ByteOrder.LITTLE_ENDIAN);
        var rgba = pixels.duplicate().order(ByteOrder.BIG_ENDIAN);
        // Fill opaque panel at (16, 16) with distinct color per texel
        for (int row = 0; row < 16; row++) {
            for (int col = 0; col < 16; col++) {
                int r = 0x40 + col * 4;
                int g = 0x50 + row * 4;
                int b = 0x60;
                rgba.putInt(((16 + row) * stride + 16 + col) * 4, (r << 24) | (g << 16) | (b << 8) | 0xff);
            }
        }
        // Lights sprite at (80, 16): transparent everywhere except LED at (12, 1)
        rgba.putInt(((16 + 1) * stride + 80 + 12) * 4, 0x00ff44ff);

        var panel = VendingPanel.install(pixels, stride, 16, 16, 80, 16, 16, 16, 16);
        assertNotNull(panel);
        // Both inner sprite AND 16px gutter border must be 100% opaque after install
        for (int y = 0; y < 48; y++) {
            for (int x = 64; x < 112; x++) {
                int px = rgba.getInt((y * stride + x) * 4);
                assertEquals(255, px & 255, "install gutter/inner pixel must be opaque at (" + x + "," + y + ")");
            }
        }
        // Inner (0, 0) equals base (0, 0); gutter top-left (64, 0) clamps to inner (0, 0)
        int topLeftBase = rgba.getInt((16 * stride + 16) * 4);
        assertEquals(topLeftBase, rgba.getInt((16 * stride + 80) * 4));
        assertEquals(topLeftBase, rgba.getInt((0 * stride + 64) * 4));
        // LED at (80+12, 16+1) stays green
        assertEquals(0x00ff44ff, rgba.getInt(((16 + 1) * stride + 80 + 12) * 4));

        // Now simulate Angelica SpritePadding.uploadPadded with gutter=16 -> 48x48 upload at (64, 0)
        int[] innerFrame = new int[16 * 16]; // frame 2: LED at (12, 5) with alpha=192, rest alpha=0
        innerFrame[5 * 16 + 12] = 0xc000fe00;
        int[] padded48 = padClamped(innerFrame, 16, 16, 16);
        int[] before = padded48.clone();

        int[] out48 = panel.albedo(64, 0, 48, 48, padded48);
        assertArrayEquals(before, padded48, "padded input mask must remain untouched for emission");
        assertEquals(48 * 48, out48.length);
        for (int i = 0; i < out48.length; i++) {
            assertEquals(255, out48[i] >>> 24, "every pixel of padded albedo upload must be opaque, idx=" + i);
        }
        // Inner (0, 0) in 48x48 is at (16, 16); outer gutter (0, 0) must clamp to it
        int expectedBase00 = Integer.rotateRight(topLeftBase, 8);
        assertEquals(expectedBase00, out48[16 * 48 + 16]);
        assertEquals(expectedBase00, out48[0]);
        // LED at inner (12, 5) -> padded (28, 21) must carry bright green LED over base
        int ledOut = out48[(16 + 5) * 48 + (16 + 12)];
        assertTrue(((ledOut >>> 8) & 255) > 200, "blended green LED must shine");

        // Also test mip-0 block atlas gutter=1 -> 18x18 upload at (79, 15)
        int[] padded18 = padClamped(innerFrame, 16, 16, 1);
        int[] out18 = panel.albedo(79, 15, 18, 18, padded18);
        assertEquals(18 * 18, out18.length);
        assertEquals(expectedBase00, out18[0]);
        assertEquals(expectedBase00, out18[1 * 18 + 1]);
    }

    @Test
    void unsupportedPackLayoutsDoNotChangeAnyTexels() {
        var pixels = ByteBuffer.allocate(32);
        pixels.putInt(0, 0x123456ff).putInt(4, 0x56789aff).putInt(16, 0x111111ff);
        byte[] before = pixels.array().clone();
        assertNull(VendingPanel.install(pixels, 4, 0, 0, 2, 0, 2, 2));
        assertNull(VendingPanel.install(pixels, 4, 0, 0, 1, 0, 2, 2));
        assertNull(VendingPanel.install(pixels, 4, 0, 0, 3, 0, 2, 2));
        assertArrayEquals(before, pixels.array());
    }

    static int[] padClamped(int[] inner, int w, int h, int gutter) {
        int pw = w + 2 * gutter;
        int ph = h + 2 * gutter;
        int[] out = new int[pw * ph];
        for (int y = 0; y < ph; y++) {
            int sy = Math.max(0, Math.min(h - 1, y - gutter));
            for (int x = 0; x < pw; x++) {
                int sx = Math.max(0, Math.min(w - 1, x - gutter));
                out[y * pw + x] = inner[sy * w + sx];
            }
        }
        return out;
    }
}
