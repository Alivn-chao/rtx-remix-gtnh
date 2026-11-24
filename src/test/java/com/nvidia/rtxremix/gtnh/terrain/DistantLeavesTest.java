package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DistantLeavesTest {
    private final TerrainSection section = new TerrainSection(160, 64, -48, new Object(), () -> false);

    @Test
    void switchesUsingTheNearestPartOfTheChunkSection() {
        assertFalse(TerrainScene.isDistant(section, 100, 72, -40, false));
        assertTrue(TerrainScene.isDistant(section, 88, 72, -40, false));
        assertTrue(TerrainScene.isDistant(section, 168, 152, -40, false));
    }

    @Test
    void keepsThePreviousModeWithinTheTransitionBand() {
        assertFalse(TerrainScene.isDistant(section, 92, 72, -40, false));
        assertTrue(TerrainScene.isDistant(section, 92, 72, -40, true));
        assertFalse(TerrainScene.isDistant(section, 97, 72, -40, true));
    }
}
