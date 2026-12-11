package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class StoneSpriteTextureTest {
    @Test
    void uploadedTileContainsOnlyOpaqueStonePixels() {
        var bounds = new StoneSpriteTexture.Bounds(1, 1, 2, 2, 4, 4);
        var atlas = ByteBuffer.allocate(4 * 4 * 4);
        for (int pixel = 0; pixel < 16; pixel++) atlas.putInt(pixel * 4, 0xf800f8ff);
        atlas.putInt(20, 0x707070ff).putInt(24, 0x808080ff)
                .putInt(36, 0x909090ff).putInt(40, 0xa0a0a0ff);
        var tile = ByteBuffer.allocate(16);

        assertTrue(bounds.copyOpaquePixels(atlas, tile));
        assertEquals(0x707070ff, tile.getInt());
        assertEquals(0x808080ff, tile.getInt());
        assertEquals(0x909090ff, tile.getInt());
        assertEquals(0xa0a0a0ff, tile.getInt());
        assertFalse(tile.hasRemaining());
        assertEquals(0, atlas.position());

        atlas.put(43, (byte) 127);
        assertFalse(bounds.copyOpaquePixels(atlas, tile.clear()));
    }

    @Test
    void splitKeepsNeighborAndSpanningQuadsInAtlasAndRemapsStone() {
        var bounds = new StoneSpriteTexture.Bounds(16, 16, 16, 16, 64, 64);
        for (var format : TerrainVertexFormat.values()) {
            var input = ByteBuffer.allocate(12 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            quad(input, format, 0, 0.25f, 0.5f);
            quad(input, format, 4, 0.5f, 0.75f);
            quad(input, format, 8, 0.375f, 0.625f);
            var raw = new TerrainSurface(format, TerrainScene.Layer.SOLID, input.array());

            for (var source : new TerrainSurface[]{raw, raw.prepare()}) {
                var split = bounds.split(source);
                assertEquals(4, split.stone().vertexCount(), format.name());
                assertEquals(8, split.atlas().vertexCount(), format.name());
                var full = write(source);
                var regular = write(split.atlas());
                for (int i = 0; i < regular.remaining(); i++) {
                    assertEquals(full.get(i + 4 * HardcodedVertex.STRIDE), regular.get(i));
                }
                var isolated = write(split.stone());
                bounds.remap(isolated, 4);
                assertEquals(0f, isolated.getFloat(24));
                assertEquals(0f, isolated.getFloat(28));
                assertEquals(1f, isolated.getFloat(HardcodedVertex.STRIDE + 24));
                assertEquals(1f, isolated.getFloat(2 * HardcodedVertex.STRIDE + 28));
                assertEquals(0.25f, full.getFloat(24));
            }
        }
    }

    private static ByteBuffer write(TerrainSurface surface) {
        var output = ByteBuffer.allocate(surface.vertexCount() * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        surface.writeRemixVertices(output);
        return output;
    }

    private static void quad(ByteBuffer out, TerrainVertexFormat format, int first, float minU, float maxU) {
        for (int i = 0; i < 4; i++) {
            int offset = (first + i) * format.stride;
            float u = i == 0 || i == 3 ? minU : maxU;
            float v = i < 2 ? 0.25f : 0.5f;
            switch (format) {
                case FORGE -> out.putFloat(offset + 12, u).putFloat(offset + 16, v);
                case VANILLA_LIKE -> out.putFloat(offset + 16, u).putFloat(offset + 20, v);
                case COMPACT -> out.putShort(offset + 12, (short) (u * 32768))
                        .putShort(offset + 14, (short) (v * 32768));
            }
        }
    }
}
