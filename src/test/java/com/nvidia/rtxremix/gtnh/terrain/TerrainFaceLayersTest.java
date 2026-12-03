package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.util.IIcon;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class TerrainFaceLayersTest {
    @Test
    void transfersOnlyGrassOverlaysWithMatchingBaseFacesAcrossCaptureBatches() {
        var base = new Sprite(0.25f);
        var overlay = new Sprite(0.5f);
        for (var format : TerrainVertexFormat.values()) {
            var solid = new TerrainSurface(format, TerrainScene.Layer.SOLID, side(format, 2, 0.26f, false));
            var compatible = side(format, 2, 0.51f, false);
            var otherPlane = side(format, 3, 0.51f, false);
            var otherFacing = side(format, 2, 0.51f, true);
            var otherSprite = side(format, 2, 0.70f, false);
            var cutout = ByteBuffer.allocate(compatible.length * 4)
                    .put(compatible).put(otherPlane).put(otherFacing).put(otherSprite).array();
            var routed = TerrainDecals.split(List.of(solid, new TerrainSurface(format, TerrainScene.Layer.CUTOUT,
                    cutout)), base, overlay);
            assertEquals(List.of(TerrainScene.Layer.SOLID, TerrainScene.Layer.CUTOUT, TerrainScene.Layer.DECAL),
                    routed.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(ByteBuffer.allocate(compatible.length * 3)
                    .put(otherPlane).put(otherFacing).put(otherSprite).array(), routed.get(1).data());
            assertArrayEquals(compatible, routed.get(2).data());
            var decoded = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.LITTLE_ENDIAN);
            routed.get(2).writeRemixVertices(decoded);
            TerrainDecals.writeBounds(decoded, 4, overlay);
            assertEquals(2.0f, decoded.getFloat(8));
            assertEquals(HardcodedVertex.packHalf2x16(0.5f, 0.25f), decoded.getInt(36));
        }
    }

    private static byte[] side(TerrainVertexFormat format, int z, float u, boolean reverse) {
        var bytes = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        int[] x = {0, 1, 1, 0}, y = {0, 0, 1, 1};
        for (int i = 0; i < 4; i++) {
            int corner = reverse ? 3 - i : i;
            int offset = i * format.stride;
            if (format == TerrainVertexFormat.COMPACT) {
                bytes.putShort(offset, (short) ((x[corner] + 8) << 11));
                bytes.putShort(offset + 2, (short) ((y[corner] + 8) << 11));
                bytes.putShort(offset + 4, (short) ((z + 8) << 11));
                int packedU = Math.round(u * 131072);
                bytes.putShort(offset + 12, (short) (packedU >>> 2));
                bytes.putShort(offset + 14, (short) (0.26f * 32768));
                bytes.putShort(offset + 16, (short) ((packedU & 3) << 4));
            } else {
                int uv = offset + (format == TerrainVertexFormat.FORGE ? 12 : 16);
                bytes.putFloat(offset, x[corner]).putFloat(offset + 4, y[corner]).putFloat(offset + 8, z);
                bytes.putFloat(uv, u).putFloat(uv + 4, 0.26f);
            }
        }
        return bytes.array();
    }

    @Test
    void sendsOreInlaysWithOpaqueBasesToTheNativeDecalLayer() {
        var stone = new Sprite(0.25f);
        var inlay = new Sprite(0.5f);
        TerrainDecals.SpriteLookup lookup = (u, v) -> {
            if (u < 0.30f) return new AtlasMaterials.DecalSprite(stone, 0, 0, 16, 16, false);
            if (u > 0.50f && u < 0.55f) return new AtlasMaterials.DecalSprite(inlay, 16, 0, 32, 16, true);
            return null;
        };
        for (var format : TerrainVertexFormat.values()) {
            var base = top(format, 2, 0.26f);
            var matched = top(format, 2, 0.51f);
            var unmatched = top(format, 3, 0.51f);
            var input = ByteBuffer.allocate(matched.length + unmatched.length).put(matched).put(unmatched).array();
            var sources = TerrainDecals.split(List.of(
                    new TerrainSurface(format, TerrainScene.Layer.SOLID, base),
                    new TerrainSurface(format, TerrainScene.Layer.CUTOUT, input)), null, null, lookup);
            assertEquals(List.of(TerrainScene.Layer.SOLID, TerrainScene.Layer.CUTOUT, TerrainScene.Layer.DECAL),
                    sources.stream().map(TerrainSurface::layer).toList());
            assertArrayEquals(base, sources.get(0).data());
            assertArrayEquals(unmatched, sources.get(1).data());
            assertArrayEquals(matched, sources.get(2).data());
            var decoded = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.LITTLE_ENDIAN);
            sources.get(2).writeRemixVertices(decoded);
            TerrainDecals.writeBounds(decoded, 4, null, lookup);
            assertEquals(2f, decoded.getFloat(4));
            assertEquals(HardcodedVertex.packHalf2x16(0.5f, 0.25f), decoded.getInt(36));
        }
    }

    private static byte[] top(TerrainVertexFormat format, int y, float u) {
        var buffer = ByteBuffer.wrap(side(format, y, u, false)).order(ByteOrder.LITTLE_ENDIAN);
        for (int offset = 0; offset < buffer.limit(); offset += format.stride) {
            if (format == TerrainVertexFormat.COMPACT) {
                short z = buffer.getShort(offset + 2);
                buffer.putShort(offset + 2, buffer.getShort(offset + 4)).putShort(offset + 4, z);
            } else {
                float z = buffer.getFloat(offset + 4);
                buffer.putFloat(offset + 4, buffer.getFloat(offset + 8)).putFloat(offset + 8, z);
            }
        }
        return buffer.array();
    }

    private record Sprite(float minU) implements IIcon {
        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public float getMinU() { return minU; }
        @Override public float getMaxU() { return minU + 0.05f; }
        @Override public float getInterpolatedU(double position) { return minU + (float) position * 0.05f / 16; }
        @Override public float getMinV() { return 0.25f; }
        @Override public float getMaxV() { return 0.30f; }
        @Override public float getInterpolatedV(double position) { return 0.25f + (float) position * 0.05f / 16; }
        @Override public String getIconName() { return "test"; }
    }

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
