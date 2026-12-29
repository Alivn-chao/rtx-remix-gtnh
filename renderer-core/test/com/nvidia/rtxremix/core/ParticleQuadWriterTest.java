package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class ParticleQuadWriterTest {
    @Test
    void writesBillboardCornersNormalsUvsColorAndBounds() {
        ByteBuffer buf = ByteBuffer.allocateDirect(ParticleQuadWriter.VERTEX_BYTES_PER_PARTICLE * 2)
                .order(ByteOrder.nativeOrder());
        var basis = ParticleQuadWriter.basisFromCamera(0f, 0f, 0f, 1f);
        int color = ParticleQuadWriter.packColor(0.5f, 0.25f, 1.0f, 0.75f);
        int bMin = ParticleQuadWriter.packBoundsMin(0.0f, 0.1875f, 0.0625f, 0.25f);
        int bMax = ParticleQuadWriter.packBoundsMax(0.0f, 0.1875f, 0.0625f, 0.25f);

        ParticleQuadWriter.writeBillboard(buf, 0,
                1.0, 2.0, 3.0,
                3.0, 4.0, 5.0,
                0f, 0f,
                0.5f, 0.5f,
                basis,
                0.0f, 0.1875f, 0.0625f, 0.25f,
                color, bMin, bMax);

        // Center interpolated at t=0.5 -> (2, 3, 4), scale=0.5
        assertEquals(1.5f, buf.getFloat(0), 1e-5f);
        assertEquals(2.5f, buf.getFloat(4), 1e-5f);
        assertEquals(4.0f, buf.getFloat(8), 1e-5f);
        assertEquals(0f, buf.getFloat(12), 1e-5f);
        assertEquals(0f, buf.getFloat(16), 1e-5f);
        assertEquals(-1f, buf.getFloat(20), 1e-5f);
        assertEquals(0.0f, buf.getFloat(24), 1e-5f);
        assertEquals(0.25f, buf.getFloat(28), 1e-5f);
        assertEquals(color, buf.getInt(32));
        assertEquals(bMin, buf.getInt(36));
        assertEquals(bMax, buf.getInt(40));

        int v2 = HardcodedVertex.STRIDE * 2;
        assertEquals(2.5f, buf.getFloat(v2), 1e-5f);
        assertEquals(3.5f, buf.getFloat(v2 + 4), 1e-5f);
        assertEquals(0.0625f, buf.getFloat(v2 + 24), 1e-5f);
        assertEquals(0.1875f, buf.getFloat(v2 + 28), 1e-5f);
    }

    @Test
    void packsArgbColorAndClampsOutOfRangeChannels() {
        int color = ParticleQuadWriter.packColor(1.5f, 0.5f, -0.2f, 1.0f);
        assertEquals(0xFF, (color >>> 24) & 0xFF);
        assertEquals(0xFF, (color >>> 16) & 0xFF);
        assertEquals(127, (color >>> 8) & 0xFF);
        assertEquals(0x00, color & 0xFF);

        int soot = ParticleQuadWriter.packColor(
                ParticleTintPolicy.SOOT_GREY, ParticleTintPolicy.SOOT_GREY, ParticleTintPolicy.SOOT_GREY, 1.0f);
        assertEquals(10, (soot >>> 16) & 0xFF);
        assertEquals(10, (soot >>> 8) & 0xFF);
        assertEquals(10, soot & 0xFF);
    }
}
