package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class VendingPanelTest {
    @Test
    void firstUploadAndEveryNewMaskRetainTheControlsWithoutFeedingThemToEmission() {
        var pixels = ByteBuffer.allocate(4 * 4 * 4).order(ByteOrder.LITTLE_ENDIAN);
        var rgba = pixels.duplicate().order(ByteOrder.BIG_ENDIAN);
        rgba.putInt(0, 0x93949eff).putInt(4, 0x181818ff);
        rgba.putInt(16, 0x000000ff).putInt(20, 0x534a4bff);
        rgba.putInt(40, 0xffffff00).putInt(44, 0x00ff00c0);
        rgba.putInt(56, 0xffffff00).putInt(60, 0x123456ff);
        var panel = VendingPanel.install(pixels, 4, 0, 0, 2, 2, 2, 2);
        assertNotNull(panel);
        assertEquals(0, pixels.position());
        assertEquals(ByteOrder.LITTLE_ENDIAN, pixels.order());
        assertEquals(0x93949eff, rgba.getInt(40));
        assertEquals(0x00ff00ff, rgba.getInt(44));
        assertEquals(0x000000ff, rgba.getInt(56));
        assertEquals(0x123456ff, rgba.getInt(60));

        int[] mask = {0x00ffffff, 0x7f00ff00, 0x8000ffff, 0x00000000};
        int[] before = mask.clone();
        assertArrayEquals(new int[]{0xff93949e, 0xff181818, 0xff00ffff, 0xff534a4b},
                panel.albedo(2, 2, 2, 2, mask));
        assertArrayEquals(before, mask);
        assertSame(mask, panel.albedo(2, 1, 2, 2, mask));
        assertSame(mask, panel.albedo(2, 2, 1, 2, mask));
        assertEquals(0xff000000, panel.albedo(2, 2, 2, 2, new int[4])[2]);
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
}
