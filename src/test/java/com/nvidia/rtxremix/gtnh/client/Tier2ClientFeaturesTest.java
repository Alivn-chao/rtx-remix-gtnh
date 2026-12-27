package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

final class Tier2ClientFeaturesTest {

    @Test
    void blockDamageWriteQuadsConvertsValidQuadAndSkipsDegenerate() {
        int[] raw = new int[64];
        // Quad 0: unit XY square at z=0
        putTessVertex(raw, 0, 0f, 0f, 0f, 0.0f, 0.0f);
        putTessVertex(raw, 1, 1f, 0f, 0f, 0.25f, 0.0f);
        putTessVertex(raw, 2, 1f, 1f, 0f, 0.25f, 0.25f);
        putTessVertex(raw, 3, 0f, 1f, 0f, 0.0f, 0.25f);
        // Quad 1: degenerate collapsed quad
        for (int v = 4; v < 8; v++) putTessVertex(raw, v, 5f, 5f, 5f, 0f, 0f);

        ByteBuffer out = ByteBuffer.allocate(8 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        int written = BlockDamageCapture.writeQuads(raw, 2, out);
        assertEquals(1, written);
        assertEquals(4 * HardcodedVertex.STRIDE, out.position());
        // Normal of (0,0,0)->(1,0,0)->(1,1,0) is (0,0,1)
        assertEquals(0f, out.getFloat(12), 1e-5f);
        assertEquals(0f, out.getFloat(16), 1e-5f);
        assertEquals(1f, out.getFloat(20), 1e-5f);
        assertEquals(0.25f, out.getFloat(HardcodedVertex.STRIDE + 24), 1e-5f);
    }

    @Test
    void nameplateFormatterMeasuresColoredBoldAndUnicodeText() {
        int[] charWidth = new int[256];
        for (int i = 0; i < charWidth.length; i++) charWidth[i] = 6;
        byte[] glyphWidth = new byte[65536];
        glyphWidth['中'] = (byte) 0x0F; // start=0, end=15 -> width = (16)*0.5 + 1 = 9

        float plain = WorldNameplatePass.measureFormattedWidth("Alex", false, charWidth, glyphWidth);
        assertEquals(24.0f, plain, 1e-5f);

        float colored = WorldNameplatePass.measureFormattedWidth("\u00a7aAlex", false, charWidth, glyphWidth);
        assertEquals(24.0f, colored, 1e-5f);

        float bold = WorldNameplatePass.measureFormattedWidth("\u00a7lAB\u00a7rC", false, charWidth, glyphWidth);
        assertEquals((6 + 1) + (6 + 1) + 6, bold, 1e-5f);

        float cjk = WorldNameplatePass.measureFormattedWidth("A中", false, charWidth, glyphWidth);
        assertEquals(6.0f + 9.0f, cjk, 1e-5f);

        assertEquals(0xFF332211, WorldNameplatePass.toAbgr(0x112233, 0xFF));
    }

    @Test
    void graphicsSettingsValidateUnfocusedFpsAndWaterRapids() {
        assertEquals("10", GraphicsSettings.Option.UNFOCUSED_FPS.validValue("10"));
        assertEquals("60", GraphicsSettings.Option.UNFOCUSED_FPS.validValue("60"));
        assertEquals("260", GraphicsSettings.Option.UNFOCUSED_FPS.validValue("260"));
        assertNull(GraphicsSettings.Option.UNFOCUSED_FPS.validValue("5"));
        assertNull(GraphicsSettings.Option.UNFOCUSED_FPS.validValue("300"));
        assertTrue(GraphicsSettings.Option.UNFOCUSED_FPS.local());
        assertTrue(GraphicsSettings.Option.UNFOCUSED_FPS.independentOfPreset());

        assertEquals("True", GraphicsSettings.Option.WATER_RAPIDS.validValue("true"));
        assertEquals("False", GraphicsSettings.Option.WATER_RAPIDS.validValue("false"));
        assertTrue(GraphicsSettings.Option.WATER_RAPIDS.local());
    }

    private static void putTessVertex(int[] raw, int vertexIndex, float x, float y, float z, float u, float v) {
        int base = vertexIndex * 8;
        raw[base] = Float.floatToRawIntBits(x);
        raw[base + 1] = Float.floatToRawIntBits(y);
        raw[base + 2] = Float.floatToRawIntBits(z);
        raw[base + 3] = Float.floatToRawIntBits(u);
        raw[base + 4] = Float.floatToRawIntBits(v);
    }
}
