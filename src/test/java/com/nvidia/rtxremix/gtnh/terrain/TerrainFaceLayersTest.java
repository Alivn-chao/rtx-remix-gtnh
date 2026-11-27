package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainFaceLayersTest {
    @Test
    void classifiesOnlyKnownCutoutFoliageSprites() {
        assertEquals(TerrainScene.Layer.TALL_GRASS, AtlasMaterials.foliageLayer("minecraft", "tallgrass"));
        assertEquals(TerrainScene.Layer.TALL_GRASS, AtlasMaterials.foliageLayer("minecraft", "fern"));
        assertEquals(TerrainScene.Layer.LEAVES, AtlasMaterials.foliageLayer("biomesoplenty", "leaves_pinkcherry_fancy"));
        assertEquals(TerrainScene.Layer.LEAVES, AtlasMaterials.foliageLayer("natura", "eucalyptus_leaves_fancy"));
        assertEquals(TerrainScene.Layer.LEAVES, AtlasMaterials.foliageLayer("forestry", "leaves/conifers.fancy"));
        assertNull(AtlasMaterials.foliageLayer("forestry", "leaves/fruits.berries"));
        assertNull(AtlasMaterials.foliageLayer("minecraft", "grass_side_overlay"));
        assertNull(AtlasMaterials.foliageLayer("minecraft", "tallgrass_overlay"));
    }

    @Test
    void movesOnlyLaterLayersThatHaveTheSameFace() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, 0, 0, 3, 1);
        quad(vertices, 4, 0, 3, 1);
        quad(vertices, 8, 1, 3, 1);
        quad(vertices, 12, 0, 3, -1);

        TerrainFaceLayers.separate(vertices, 16);

        assertEquals(3f, vertices.getFloat(8));
        assertTrue(vertices.getFloat(4 * stride + 8) > 3f);
        assertEquals(3f, vertices.getFloat(8 * stride + 8));
        assertEquals(3f, vertices.getFloat(12 * stride + 8));
    }

    @Test
    void dropsExactCopiesBeforeOrderingDifferentPanelLayers() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.LITTLE_ENDIAN);
        for (int first = 0; first < 16; first += 4) quad(vertices, first, 0, 3, 1);
        vertices.putFloat(8 * stride + 24, 0.5f);
        vertices.putInt(12 * stride + 32, 0xff2050ff);

        int count = TerrainFaceLayers.removeIdenticalQuads(vertices, 16);
        TerrainFaceLayers.separate(vertices, count);

        assertEquals(12, count);
        assertEquals(12 * stride, vertices.limit());
        assertEquals(0.5f, vertices.getFloat(4 * stride + 24));
        assertEquals(0xff2050ff, vertices.getInt(8 * stride + 32));
        assertTrue(vertices.getFloat(8 * stride + 8) > vertices.getFloat(4 * stride + 8));
    }

    @Test
    void compactsMirroredGrassFacesButKeepsDifferentTextures() {
        int stride = HardcodedVertex.STRIDE;
        var vertices = ByteBuffer.allocate(16 * stride).order(ByteOrder.LITTLE_ENDIAN);
        for (int face = 0; face < 4; face++) {
            for (int i = 0; i < 4; i++) {
                int corner = (face & 1) == 0 ? i : 3 - i;
                int offset = (face * 4 + i) * stride;
                vertices.putFloat(offset, corner & 1);
                vertices.putFloat(offset + 4, corner >> 1);
                vertices.putFloat(offset + 8, face / 2);
                vertices.putFloat(offset + 24, face == 3 ? 0.5f : i * 0.125f);
            }
        }

        assertEquals(12, TerrainFaceLayers.removeMirroredBackfaces(vertices));
        assertEquals(12 * stride, vertices.limit());
        assertEquals(1f, vertices.getFloat(4 * stride + 8));
        assertEquals(0.5f, vertices.getFloat(8 * stride + 24));
    }

    private static void quad(ByteBuffer vertices, int first, float x, float z, float normalZ) {
        for (int i = 0; i < 4; i++) {
            int offset = (first + i) * HardcodedVertex.STRIDE;
            vertices.putFloat(offset, x + (i & 1));
            vertices.putFloat(offset + 4, i >> 1);
            vertices.putFloat(offset + 8, z);
            vertices.putFloat(offset + 20, normalZ);
        }
    }
}
