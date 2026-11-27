package com.nvidia.rtxremix.gtnh.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class CeleritasTranslucentCaptureTest {
    private static final CeleritasTranslucentCapture.SpriteBounds STILL =
            new CeleritasTranslucentCapture.SpriteBounds(0.25f, 0.25f, 0.5f, 0.5f);
    private static final CeleritasTranslucentCapture.SpriteBounds FLOWING =
            new CeleritasTranslucentCapture.SpriteBounds(0.5f, 0.5f, 0.75f, 0.75f);

    @Test
    void requiresEveryUvAndTheBlockBelowTheTopFaceToMatch() {
        var format = TerrainVertexFormat.VANILLA_LIKE;
        var vertices = ByteBuffer.allocate((4 * 4 + 1) * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        vertices.position(format.stride);
        quad(vertices, format, 2, 0.25f, 0.25f);
        quad(vertices, format, 3, 0.25f, 0.25f);
        // This quad uses a water sprite on a non-water block.
        quad(vertices, format, 4, 0.25f, 0.25f);
        // Three water UVs and one non-water UV must also be rejected.
        quad(vertices, format, 2, 0.25f, 0.25f);
        vertices.putFloat(vertices.position() - format.stride + 16, 0.80f);
        vertices.flip().position(format.stride);

        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices), STILL, FLOWING,
                (x, y, z) -> {
                    assertEquals(0, y);
                    assertEquals(4, z);
                    return x == 2 ? TerrainScene.Layer.WATER : x == 3 ? TerrainScene.Layer.WATER_SWAMP : null;
                });

        assertEquals(2, surfaces.size());
        assertEquals(TerrainScene.Layer.WATER, surfaces.get(0).layer());
        assertEquals(TerrainScene.Layer.WATER_SWAMP, surfaces.get(1).layer());
        assertTrue(surfaces.stream().allMatch(surface -> surface.vertices().remaining() == 4 * format.stride));
        assertEquals(format.stride, vertices.position());
    }

    @Test
    void acceptsCompactFlowingWaterWithinOneUvStepAndKeepsItsProfile() {
        var format = TerrainVertexFormat.COMPACT;
        var vertices = ByteBuffer.allocate(4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, format, 7, 0.5f - 1f / 131072, 0.5f);
        vertices.flip();
        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices), STILL, FLOWING,
                (x, y, z) -> x == 7 && y == 0 && z == 4 ? TerrainScene.Layer.WATER_COLD : null);

        assertEquals(1, surfaces.size());
        assertEquals(TerrainScene.Layer.WATER_COLD, surfaces.get(0).layer());
        assertEquals(vertices, surfaces.get(0).vertices());
    }

    @Test
    void deferredWaterKeepsEveryUnclassifiedQuadForHostOcclusion() {
        var format = TerrainVertexFormat.VANILLA_LIKE;
        int quadBytes = 4 * format.stride;
        var vertices = ByteBuffer.allocate(quadBytes * 3).order(ByteOrder.LITTLE_ENDIAN);
        quad(vertices, format, 2, 0.25f, 0.25f);
        quad(vertices, format, 3, 0.25f, 0.25f);
        quad(vertices, format, 4, 0.08f, 0.08f);
        vertices.flip();
        var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices), STILL, FLOWING,
                (x, y, z) -> x == 2 ? TerrainScene.Layer.WATER : null, true);

        assertEquals(2, surfaces.size());
        assertEquals(TerrainScene.Layer.WATER, surfaces.get(0).layer());
        assertEquals(vertices.duplicate().limit(quadBytes), surfaces.get(0).vertices());
        assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, surfaces.get(1).layer());
        assertEquals(vertices.duplicate().position(quadBytes), surfaces.get(1).vertices());
        assertEquals(0, vertices.position());
    }

    @Test
    void bothLayoutsKeepEveryStainedGlassColorAndRejectAnUnmatchedSprite() {
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            var vertices = ByteBuffer.allocate(18 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            var glassSprites = new CeleritasTranslucentCapture.SpriteBounds[16];
            for (int dye = 0; dye < glassSprites.length; dye++) {
                float u = (dye % 4) * 0.25f, v = (dye / 4) * 0.25f;
                glassSprites[dye] = new CeleritasTranslucentCapture.SpriteBounds(u, v, u + 0.125f, v + 0.125f);
                quad(vertices, format, dye, u, v);
            }
            quad(vertices, format, 15, 0f, 0f);
            quad(vertices, format, 16, 0.75f, 0.75f);
            vertices.flip();

            var surfaces = CeleritasTranslucentCapture.capture(new CeleritasTranslucentCapture.Input(format, vertices),
                    null, null, glassSprites, (x, y, z) -> null, (x, y, z) -> x, true);

            assertEquals(2, surfaces.size());
            assertEquals(TerrainScene.Layer.STAINED_GLASS, surfaces.get(0).layer());
            assertEquals(vertices.duplicate().limit(16 * quadBytes), surfaces.get(0).vertices());
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, surfaces.get(1).layer());
            assertEquals(vertices.duplicate().position(16 * quadBytes), surfaces.get(1).vertices());
        }
    }

    private static void quad(ByteBuffer output, TerrainVertexFormat format, float x, float u, float v) {
        vertex(output, format, x, 4, u, v);
        vertex(output, format, x, 5, u, v + 0.125f);
        vertex(output, format, x + 1, 5, u + 0.125f, v + 0.125f);
        vertex(output, format, x + 1, 4, u + 0.125f, v);
    }

    private static void vertex(ByteBuffer output, TerrainVertexFormat format, float x, float z, float u, float v) {
        if (format == TerrainVertexFormat.VANILLA_LIKE) {
            output.putFloat(x).putFloat(1).putFloat(z).putInt(-1).putFloat(u).putFloat(v).putLong(0);
            return;
        }
        int px = (int) ((x + 8) * 65536), py = 9 * 65536, pz = (int) ((z + 8) * 65536);
        output.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
        output.putShort((short) ((px & 31) | (py & 31) << 5 | (pz & 31) << 10));
        output.putInt(-1);
        int tu = Math.round(u * 131072), tv = Math.round(v * 131072);
        output.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
        output.putInt((tu & 3) << 4 | (tv & 3) << 6).putInt(0);
    }
}
