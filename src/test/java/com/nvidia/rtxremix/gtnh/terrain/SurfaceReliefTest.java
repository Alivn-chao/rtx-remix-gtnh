package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurfaceReliefTest {
    @Test
    void derivesASlopeFromOpaqueDetail() {
        var albedo = ByteBuffer.allocate(12);
        setGray(albedo, 0, 160, 255);
        setGray(albedo, 1, 130, 255);
        setGray(albedo, 2, 100, 255);
        var normal = ByteBuffer.allocate(4);

        SurfaceRelief.MACHINE.writeNormal(normal, 0, albedo, 3, 1, 0, 0, 0, 3, 1);

        assertTrue(Byte.toUnsignedInt(normal.get(0)) > 128);
        assertEquals(128, Byte.toUnsignedInt(normal.get(1)));
        assertTrue(Byte.toUnsignedInt(normal.get(2)) < 255);
        assertEquals(255, Byte.toUnsignedInt(normal.get(3)));
    }

    @Test
    void ignoresOtherSpritesAndTransparentTexels() {
        var albedo = ByteBuffer.allocate(12);
        setGray(albedo, 0, 255, 255);
        setGray(albedo, 1, 150, 255);
        setGray(albedo, 2, 0, 0);
        var normal = ByteBuffer.allocate(4);

        SurfaceRelief.STONE.writeNormal(normal, 0, albedo, 3, 1, 0, 1, 0, 3, 1);

        assertEquals(128, Byte.toUnsignedInt(normal.get(0)));
        assertEquals(128, Byte.toUnsignedInt(normal.get(1)));
        assertEquals(255, Byte.toUnsignedInt(normal.get(2)));
    }

    @Test
    void preservesDirectXNormalOrientationAndAuthoredSmoothness() {
        var normal = ByteBuffer.allocate(4);
        SurfaceRelief.writeAuthoredNormal(normal, 0, 0xff80bf00);
        assertEquals(128, Byte.toUnsignedInt(normal.get(0)));
        assertEquals(191, Byte.toUnsignedInt(normal.get(1)));
        assertEquals(221, Byte.toUnsignedInt(normal.get(2)));
        assertEquals(255, Byte.toUnsignedInt(normal.get(3)));
        assertEquals(0, Byte.toUnsignedInt(SurfaceRelief.authoredRoughness(0xffff0000)));
        assertEquals(63, Byte.toUnsignedInt(SurfaceRelief.authoredRoughness(0xff800000)));
    }

    @Test
    void padsEmptyLeafPixelsWithoutChangingOpacityOrAuthoredColor() {
        var albedo = ByteBuffer.allocate(16);
        setGray(albedo, 0, 100, 255);
        setGray(albedo, 2, 112, 0);
        assertEquals(1, AtlasMaterials.padTransparentLeafColors(albedo, 4, 0, 0, 3, 1));
        assertEquals(0x4e4e4e00, albedo.getInt(4));
        assertEquals(0x70707000, albedo.getInt(8));
        assertEquals(0, albedo.getInt(12));
    }

    private static void setGray(ByteBuffer image, int pixel, int gray, int alpha) {
        int offset = pixel * 4;
        image.put(offset, (byte) gray).put(offset + 1, (byte) gray).put(offset + 2, (byte) gray);
        image.put(offset + 3, (byte) alpha);
    }
}
