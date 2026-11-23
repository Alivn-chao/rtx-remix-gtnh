package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineEmissionTest {
    @Test
    void limitsFallbackToKnownIndicatorSprites() {
        assertTrue(AtlasMaterials.isMachineIndicator("gregtech", "basicmachines/assembler/OVERLAY_FRONT_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockControllerLights"));
        assertFalse(AtlasMaterials.isMachineIndicator("gregtech", "iconsets/MACHINE_LV_SIDE"));
        assertFalse(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockController"));
    }

    @Test
    void retainsTheLampColorAndClearsNeutralAndTransparentTexels() {
        var frame = ByteBuffer.allocate(16);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffff0000);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff00ff00);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffc0c0c0);
        AtlasMaterials.writeAnimatedIndicator(frame, 0x00ff0000);

        assertTrue(Byte.toUnsignedInt(frame.get(0)) > 0);
        assertEquals(0, frame.get(1));
        assertEquals(0, frame.get(2));
        assertEquals(0, frame.get(4));
        assertTrue(Byte.toUnsignedInt(frame.get(5)) > 0);
        assertEquals(0, frame.get(6));
        assertEquals(0L, frame.getLong(8));
    }

    @Test
    void mapsTheSeparateWhiteDisplayOnlyOnTheAssemblerFront() {
        assertTrue(AtlasMaterials.isAssemblerFront("gregtech", "basicmachines/assembler/OVERLAY_FRONT_ACTIVE_GLOW"));
        assertFalse(AtlasMaterials.isAssemblerFront("gregtech", "basicmachines/assembler/OVERLAY_TOP_ACTIVE_GLOW"));
        assertTrue(AtlasMaterials.isWhiteLamp(192, 192, 192, 255, 11, 6, 16, 16));
        assertFalse(AtlasMaterials.isWhiteLamp(192, 192, 192, 255, 6, 6, 16, 16));
        assertFalse(AtlasMaterials.isWhiteLamp(192, 192, 192, 0, 11, 6, 16, 16));
    }
}
