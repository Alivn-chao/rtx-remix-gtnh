package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineEmissionTest {
    @Test
    void limitsFallbackToKnownIndicatorSprites() {
        assertTrue(AtlasMaterials.isMachineIndicator("gregtech", "basicmachines/assembler/OVERLAY_FRONT_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("gregtech", "iconsets/OVERLAY_AUTOMAINTENANCE_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("ggfab", "iconsets/OVERLAY_FRONT_ADV_ASSLINE_GLOW"));
        assertTrue(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockControllerLights"));
        assertFalse(AtlasMaterials.isMachineIndicator("gregtech", "iconsets/MACHINE_LV_SIDE"));
        assertFalse(AtlasMaterials.isMachineIndicator("appliedenergistics2", "BlockController"));
    }

    @Test
    void retainsTheLampColorAndClearsNeutralAndTransparentTexels() {
        var frame = ByteBuffer.allocate(16);
        var indicator = AtlasMaterials.EmissionMask.INDICATOR;
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffff0000, indicator);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff00ff00, indicator);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffc0c0c0, indicator);
        AtlasMaterials.writeAnimatedIndicator(frame, 0x00ff0000, indicator);

        assertTrue(Byte.toUnsignedInt(frame.get(0)) > 0);
        assertEquals(0, frame.get(1));
        assertEquals(0, frame.get(2));
        assertEquals(0, frame.get(4));
        assertTrue(Byte.toUnsignedInt(frame.get(5)) > 0);
        assertEquals(0, frame.get(6));
        assertEquals(0L, frame.getLong(8));
    }

    @Test
    void heatingCoilOnlyEmitsFromActiveForegroundIncludingConnectedTextures() {
        assertTrue(AtlasMaterials.isLitHeatingCoil("gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL_FOREGROUND"));
        assertTrue(AtlasMaterials.isLitHeatingCoil("gregtech", "mcpatcher/ctm/coils/trinium/10.png"));
        assertTrue(AtlasMaterials.isLitHeatingCoil("gregtech", "/mcpatcher/ctm/coils/infinity/11.png"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL_BACKGROUND"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("gregtech", "iconsets/MACHINE_COIL_CUPRONICKEL"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("gregtech", "mcpatcher/ctm/coils/trinium/1.png"));
        assertFalse(AtlasMaterials.isLitHeatingCoil("othermod", "iconsets/MACHINE_COIL_CUPRONICKEL_FOREGROUND"));

        var frame = ByteBuffer.allocate(16);
        var coil = AtlasMaterials.EmissionMask.HEATING_COIL;
        AtlasMaterials.writeAnimatedIndicator(frame, 0xffc0c0c0, coil);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff287fff, coil);
        AtlasMaterials.writeAnimatedIndicator(frame, 0x00287fff, coil);
        AtlasMaterials.writeAnimatedIndicator(frame, 0xff000000, coil);
        assertTrue(Byte.toUnsignedInt(frame.get(0)) > 0);
        assertEquals(frame.get(0), frame.get(1));
        assertTrue(Byte.toUnsignedInt(frame.get(6)) > Byte.toUnsignedInt(frame.get(5)));
        assertEquals(0L, frame.getLong(8));
    }

    @Test
    void clipsCoilAreaLightToTheCapturedConnectedTextureQuad() {
        var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
        float[][] uvs = {{0.25f, 0.25f}, {0.25f, 0f}, {0.5f, 0f}, {0.5f, 0.25f}};
        for (int vertex = 0; vertex < uvs.length; vertex++) {
            int offset = vertex * HardcodedVertex.STRIDE;
            vertices.putFloat(offset + 24, uvs[vertex][0]);
            vertices.putFloat(offset + 28, uvs[vertex][1]);
        }
        var full = new AtlasMaterials.IndicatorLamp(0.25f, 0.25f, 0.5f, 0.5f, 2f, 3f, 4f);
        assertEquals(new AtlasMaterials.IndicatorLamp(0.375f, 0.125f, 0.25f, 0.25f, 2f, 3f, 4f),
                TerrainFaceLayers.clipCoilLamp(vertices, 0, full));
        var outside = new AtlasMaterials.IndicatorLamp(0.125f, 0.125f, 0.25f, 0.25f, 2f, 3f, 4f);
        assertNull(TerrainFaceLayers.clipCoilLamp(vertices, 0, outside));
    }

    @Test
    void mapsTheSeparateWhiteDisplayOnlyOnTheAssemblerFront() {
        assertTrue(AtlasMaterials.isAssemblerFront("gregtech", "basicmachines/assembler/OVERLAY_FRONT_ACTIVE_GLOW"));
        assertFalse(AtlasMaterials.isAssemblerFront("gregtech", "basicmachines/assembler/OVERLAY_TOP_ACTIVE_GLOW"));
        assertTrue(AtlasMaterials.isWhiteLamp(192, 192, 192, 255, 11, 6, 16, 16));
        assertFalse(AtlasMaterials.isWhiteLamp(192, 192, 192, 255, 6, 6, 16, 16));
        assertFalse(AtlasMaterials.isWhiteLamp(192, 192, 192, 0, 11, 6, 16, 16));
    }

    @Test
    void acceptsSixteenKBlockAtlasAndDownsamplesCleanlyOnFallback() {
        assertTrue(16384L * 16384L * 4L <= TerrainAtlas.MAX_ATLAS_BYTES);
        var src = ByteBuffer.allocate(4 * 4 * 4);
        // Top-left 2x2: average of (40, 80, 120, 160) = 100
        int[] vals = {40, 80, 120, 160};
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                int off = (y * 4 + x) * 4;
                byte v = (byte) vals[y * 2 + x];
                src.put(off, v).put(off + 1, v).put(off + 2, v).put(off + 3, (byte) 255);
            }
        }
        var dst = ByteBuffer.allocate(2 * 2 * 4);
        TerrainAtlas.downsample2x(src, 4, 4, dst, 2, 2);
        assertEquals(100, Byte.toUnsignedInt(dst.get(0)));
        assertEquals(100, Byte.toUnsignedInt(dst.get(1)));
        assertEquals(100, Byte.toUnsignedInt(dst.get(2)));
        assertEquals(255, Byte.toUnsignedInt(dst.get(3)));
    }
}
