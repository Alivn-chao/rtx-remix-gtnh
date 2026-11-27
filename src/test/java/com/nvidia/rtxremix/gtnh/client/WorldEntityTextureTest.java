package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldEntityTextureTest {
    @Test
    void itemAtlasFitsTheGtnhDimensionsAndRejectsUnsupportedImages() {
        assertEquals(64 * 1024 * 1024, WorldEntityCapture.itemAtlasBytes(4096, 4096));
        assertEquals(16 * 1024 * 1024, WorldEntityCapture.itemAtlasBytes(4096, 1024));
        assertEquals(0, WorldEntityCapture.itemAtlasBytes(4096, 4097));
        assertEquals(0, WorldEntityCapture.itemAtlasBytes(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(0, WorldEntityCapture.itemAtlasBytes(1024, 0));
    }
}
