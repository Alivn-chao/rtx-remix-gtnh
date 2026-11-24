package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TerrainVertexFormatTest {
    private static final float[][] QUAD = {
            {-0.125f, 0.03125f, 3.125f}, {0.625f, 0.03125f, 3.125f},
            {0.625f, 1.25f, 3.125f}, {-0.125f, 1.25f, 3.125f}
    };
    private static final float U = 51573 / 131072f;
    private static final float V = 98315 / 131072f;

    @Test
    void decodesCompactPositionAndUvBitFields() {
        ByteBuffer source = buffer(4 * TerrainVertexFormat.COMPACT.stride);
        for (float[] position : QUAD) {
            int x = encodePosition(position[0]);
            int y = encodePosition(position[1]);
            int z = encodePosition(position[2]);
            int u = Math.round(U * 131072);
            int v = Math.round(V * 131072);
            int offset = source.position();
            source.putShort((short) (x >>> 5)).putShort((short) (y >>> 5)).putShort((short) (z >>> 5));
            source.putShort((short) ((x & 31) | ((y & 31) << 5) | ((z & 31) << 10)));
            source.putInt(0x33224466).putShort((short) (u >>> 2)).putShort((short) (v >>> 2));
            source.putInt(((u & 3) << 4) | ((v & 3) << 6));
            source.position(offset + TerrainVertexFormat.COMPACT.stride);
        }
        assertQuad(TerrainVertexFormat.COMPACT, source.flip());
    }

    @Test
    void decodesVanillaLikeAndConvertsTintWithoutBakedAlpha() {
        ByteBuffer source = buffer(4 * TerrainVertexFormat.VANILLA_LIKE.stride);
        for (float[] position : QUAD) {
            source.putFloat(position[0]).putFloat(position[1]).putFloat(position[2]);
            source.putInt(0x33224466).putFloat(U).putFloat(V).putInt(0).putInt(0);
        }
        assertQuad(TerrainVertexFormat.VANILLA_LIKE, source.flip());
    }

    @Test
    void decodesForgeTessellatorWithUvsBeforeColor() {
        ByteBuffer source = buffer(4 * TerrainVertexFormat.FORGE.stride);
        for (float[] position : QUAD) {
            source.putFloat(position[0]).putFloat(position[1]).putFloat(position[2]);
            source.putFloat(U).putFloat(V).putInt(0x33224466).putInt(0x007f00).putInt(0x00f000f0);
        }
        assertQuad(TerrainVertexFormat.FORGE, source.flip());
    }

    private static void assertQuad(TerrainVertexFormat format, ByteBuffer source) {
        ByteBuffer result = buffer(4 * HardcodedVertex.STRIDE);
        format.transcode(source, result);
        var prepared = new TerrainSurface(format, TerrainScene.Layer.SOLID, source.array()).prepare();
        ByteBuffer published = ByteBuffer.allocateDirect(result.remaining()).order(ByteOrder.nativeOrder());
        prepared.writeRemixVertices(published);
        assertEquals(result, published);
        assertEquals(4 * HardcodedVertex.STRIDE, result.remaining());
        for (int i = 0; i < QUAD.length; i++) {
            int vertex = i * HardcodedVertex.STRIDE;
            assertEquals(QUAD[i][0], result.getFloat(vertex), 1e-5f);
            assertEquals(QUAD[i][1], result.getFloat(vertex + 4), 1e-5f);
            assertEquals(QUAD[i][2], result.getFloat(vertex + 8), 1e-5f);
            assertEquals(0, result.getFloat(vertex + 12), 1e-5f);
            assertEquals(0, result.getFloat(vertex + 16), 1e-5f);
            assertEquals(1, result.getFloat(vertex + 20), 1e-5f);
            assertEquals(U, result.getFloat(vertex + 24), 1e-5f);
            assertEquals(V, result.getFloat(vertex + 28), 1e-5f);
            assertEquals(0xff664422, result.getInt(vertex + 32));
            assertEquals(0L, result.getLong(vertex + 36));
        }
    }

    private static int encodePosition(float coordinate) {
        return (int) ((coordinate + 8f) * 65536);
    }

    private static ByteBuffer buffer(int capacity) {
        return ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN);
    }
}
