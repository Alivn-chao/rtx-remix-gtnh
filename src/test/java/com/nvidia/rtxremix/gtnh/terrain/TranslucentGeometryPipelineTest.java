package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Automated geometry and vertex-format validation across Forge, Celeritas Compact,
 * and Celeritas Vanilla-like for connected glass panes and multi-medium interfaces.
 */
class TranslucentGeometryPipelineTest {
    private static final float LOW = 7f / 16f;
    private static final float HIGH = 9f / 16f;
    private static final float PANE_WIDTH = HIGH - LOW; // 2/16 = 0.125

    @Test
    void validatesAllSixteenHorizontalPaneConnectionTopologiesAcrossAllThreeBackends() {
        for (var format : TerrainVertexFormat.values()) {
            for (int mask = 0; mask < 16; mask++) {
                boolean north = (mask & 1) != 0; // -Z
                boolean south = (mask & 2) != 0; // +Z
                boolean west = (mask & 4) != 0;  // -X
                boolean east = (mask & 8) != 0;  // +X

                ByteBuffer raw = emitVanillaPaneHorizontalCaps(format, 3, 2, 5, north, south, west, east);
                int vertexCount = raw.remaining() / format.stride;
                var remix = ByteBuffer.allocate(vertexCount * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
                format.transcode(raw, remix);

                int remaining = StainedGlassPaneFaces.removeOverlappingCaps(remix);
                assertTrue(remaining > 0 && remaining % 4 == 0,
                        "Invalid vertex count for format=" + format + " mask=" + mask);

                var report = TranslucentGeometryValidator.inspect(remix);
                assertTrue(report.isClean(),
                        "Geometry defects for format=" + format + " mask=" + mask + ": " + report);

                // Expected top+bottom projected horizontal area of the connected pane union
                double expectedSingleFaceArea = expectedPaneFootprintArea(north, south, west, east);
                assertEquals(expectedSingleFaceArea * 2.0, report.horizontalProjectedArea(), 1e-4,
                        "Projected area mismatch for format=" + format + " mask=" + mask);
            }
        }
    }

    @Test
    void separatesMixedGlassWaterAndIceFacesConsistentlyAcrossAllVertexFormats() {
        int clearGlass = TranslucentMediaBoundary.encodeMediumId(0, 0);
        int water = TranslucentMediaBoundary.encodeMediumId(1, 0);
        int ice = TranslucentMediaBoundary.encodeMediumId(2, 0);

        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> {
            if (y != 1 || z != 4) return TranslucentMediaBoundary.NO_MEDIUM;
            if (x == 5) return clearGlass;
            if (x == 6) return water;
            if (x == 7) return ice;
            return TranslucentMediaBoundary.NO_MEDIUM;
        };

        for (var format : TerrainVertexFormat.values()) {
            // Emit +X face of clearGlass at x=6 and -X face of water at x=6 (coplanar interface)
            var raw = ByteBuffer.allocate(8 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putXQuad(raw, format, 6f, 1f, 2f, 4f, 5f, true);
            putXQuad(raw, format, 6f, 1f, 2f, 4f, 5f, false);
            raw.flip();

            var remix = ByteBuffer.allocate(8 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
            format.transcode(raw, remix);

            int adjusted = TranslucentMediaBoundary.separateMedia(remix, 8, 0, 0, 0, media);
            assertEquals(8, adjusted, "Expected both coincident faces separated for format=" + format);

            float glassX = remix.getFloat(0);
            float waterX = remix.getFloat(4 * HardcodedVertex.STRIDE);
            assertEquals(6f - TranslucentMediaBoundary.MEDIA_GAP, glassX, 1e-5f);
            assertEquals(6f + TranslucentMediaBoundary.MEDIA_GAP, waterX, 1e-5f);
            assertTrue(waterX - glassX >= 2f * TranslucentMediaBoundary.MEDIA_GAP - 1e-6f);

            var report = TranslucentGeometryValidator.inspect(remix);
            assertTrue(report.isClean(), "Separated faces should remain clean for format=" + format + ": " + report);
        }
    }

    private static double expectedPaneFootprintArea(boolean north, boolean south, boolean west, boolean east) {
        double center = PANE_WIDTH * PANE_WIDTH;
        double armLength = LOW; // 7/16
        double arm = PANE_WIDTH * armLength;
        // Vanilla 1.7.10 isolated pane (no connections) renders as a full cross in RenderBlocks,
        // whereas our helper models the actual emitted cap primitives of the connected arms + center.
        int arms = (north ? 1 : 0) + (south ? 1 : 0) + (west ? 1 : 0) + (east ? 1 : 0);
        return center + arms * arm;
    }

    /**
     * Emits the top (y + 0.999) and bottom (y + 0.001) horizontal caps following Minecraft 1.7.10
     * RenderBlocks.renderBlockStainedGlassPane semantics (including the duplicate center cap when
     * straight X/Z bars or 4-way crosses are emitted).
     */
    private static ByteBuffer emitVanillaPaneHorizontalCaps(TerrainVertexFormat format, int x, int y, int z,
            boolean north, boolean south, boolean west, boolean east) {
        var out = ByteBuffer.allocate(20 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        for (boolean up : new boolean[]{true, false}) {
            float fy = y + (up ? 0.999f : 0.001f);
            // Center pillar cap is always emitted in vanilla RenderBlocks
            putYQuad(out, format, x + LOW, x + HIGH, fy, z + LOW, z + HIGH, up);
            if (west && east) {
                putYQuad(out, format, x, x + 1f, fy, z + LOW, z + HIGH, up);
            } else {
                if (west) putYQuad(out, format, x, x + LOW, fy, z + LOW, z + HIGH, up);
                if (east) putYQuad(out, format, x + HIGH, x + 1f, fy, z + LOW, z + HIGH, up);
            }
            if (north && south) {
                putYQuad(out, format, x + LOW, x + HIGH, fy, z, z + 1f, up);
            } else {
                if (north) putYQuad(out, format, x + LOW, x + HIGH, fy, z, z + LOW, up);
                if (south) putYQuad(out, format, x + LOW, x + HIGH, fy, z + HIGH, z + 1f, up);
            }
        }
        out.flip();
        return out;
    }

    private static void putYQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y, float z0, float z1, boolean up) {
        if (up) {
            putVertex(out, format, x0, y, z0, x0 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
            putVertex(out, format, x0, y, z1, x0 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z1, x1 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z0, x1 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
        } else {
            putVertex(out, format, x0, y, z0, x0 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z0, x1 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z1, x1 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
            putVertex(out, format, x0, y, z1, x0 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
        }
    }

    private static void putXQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, boolean positiveX) {
        if (positiveX) {
            putVertex(out, format, x, y0, z0, 0f, 0f);
            putVertex(out, format, x, y1, z0, 0f, 1f);
            putVertex(out, format, x, y1, z1, 1f, 1f);
            putVertex(out, format, x, y0, z1, 1f, 0f);
        } else {
            putVertex(out, format, x, y0, z0, 0f, 0f);
            putVertex(out, format, x, y0, z1, 1f, 0f);
            putVertex(out, format, x, y1, z1, 1f, 1f);
            putVertex(out, format, x, y1, z0, 0f, 1f);
        }
    }

    private static void putVertex(ByteBuffer out, TerrainVertexFormat format, float x, float y, float z, float u, float v) {
        switch (format) {
            case FORGE -> out.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v).putInt(-1).putInt(0).putInt(0);
            case VANILLA_LIKE -> out.putFloat(x).putFloat(y).putFloat(z).putInt(-1).putFloat(u).putFloat(v).putLong(0);
            case COMPACT -> {
                int px = Math.round((x + 8f) * 65536f);
                int py = Math.round((y + 8f) * 65536f);
                int pz = Math.round((z + 8f) * 65536f);
                out.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
                out.putShort((short) ((px & 31) | ((py & 31) << 5) | ((pz & 31) << 10)));
                out.putInt(-1);
                int tu = Math.round(u * 131072f);
                int tv = Math.round(v * 131072f);
                out.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
                out.putInt(((tu & 3) << 4) | ((tv & 3) << 6)).putInt(0);
            }
        }
    }
}
