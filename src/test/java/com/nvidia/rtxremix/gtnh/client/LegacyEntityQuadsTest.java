package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyEntityQuadsTest {
    @Test
    void preservesTextureCoordinatesTintAndPackedNormals() {
        int[] raw = quad();
        var vertices = LegacyEntityQuads.decode(raw, raw.length, true, true);

        assertNotNull(vertices);
        assertEquals(4 * HardcodedVertex.STRIDE, vertices.remaining());
        assertEquals(3.0f, vertices.getFloat(0));
        assertEquals(-1.0f, vertices.getFloat(16));
        assertEquals(0.25f, vertices.getFloat(24));
        assertEquals(0.75f, vertices.getFloat(28));
        assertEquals(0x80345678, vertices.getInt(32));

        var withoutAttributes = LegacyEntityQuads.decode(raw, raw.length, false, false);
        assertNotNull(withoutAttributes);
        assertEquals(0xffffffff, withoutAttributes.getInt(32));
        assertEquals(1.0f, withoutAttributes.getFloat(20));
    }

    @Test
    void rejectsNonFiniteAndIncompleteBatches() {
        int[] raw = quad();
        assertNull(LegacyEntityQuads.decode(raw, raw.length - 8, true, true));
        assertNull(LegacyEntityQuads.decode(raw, raw.length + 32, true, true));
        raw[4] = Float.floatToRawIntBits(Float.NaN);
        assertNull(LegacyEntityQuads.decode(raw, raw.length, true, true));
    }

    private static int[] quad() {
        int[] raw = new int[32];
        for (int vertex = 0; vertex < 4; vertex++) {
            int offset = vertex * 8;
            raw[offset] = Float.floatToRawIntBits(vertex == 1 || vertex == 2 ? 4f : 3f);
            raw[offset + 1] = Float.floatToRawIntBits(vertex >= 2 ? 2f : 1f);
            raw[offset + 3] = Float.floatToRawIntBits(0.25f);
            raw[offset + 4] = Float.floatToRawIntBits(0.75f);
            raw[offset + 5] = 0x80785634;
            raw[offset + 6] = 0x8100;
        }
        return raw;
    }
}
