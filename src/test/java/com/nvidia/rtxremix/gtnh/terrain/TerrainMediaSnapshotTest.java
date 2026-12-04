package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class TerrainMediaSnapshotTest {
    @Test
    void separatesDifferentDyesAcrossSectionsWhileKeepingSameDyeSeamsAndExteriorFaces() {
        // Sections at world x -16 and 0 share the plane at world x=0.
        var left = face(16f, 1f);
        var right = face(0f, -1f);
        TranslucentMediaBoundary.MediumAt dyes = (x, y, z) -> y == 0 && z == 0 ? switch (x) {
            case -2, -1 -> TerrainMediaSnapshot.mediumId(Layer.STAINED_GLASS, 3);
            case 0 -> TerrainMediaSnapshot.mediumId(Layer.STAINED_GLASS, 14);
            default -> 0;
        } : 0;
        var west = TerrainMediaSnapshot.capture(section(-16), dyes);
        var east = TerrainMediaSnapshot.capture(section(0), dyes);
        west.separate(left, 4);
        east.separate(right, 4);
        assertTrue(left.getFloat(0) < 16f);
        assertTrue(right.getFloat(0) > 0f);
        assertEquals(16f - left.getFloat(0), right.getFloat(0));
        assertEquals(1f, left.getFloat(12));
        assertEquals(-1f, right.getFloat(12));

        var sameDye = face(15f, 1f);
        var exterior = face(1f, 1f);
        west.separate(sameDye, 4);
        east.separate(exterior, 4);
        assertEquals(15f, sameDye.getFloat(0));
        assertEquals(1f, exterior.getFloat(0));
    }

    @Test
    void iceAndWaterUseCapturedNeighborDataEvenAfterAnEdit() {
        var blocks = new Layer[]{Layer.ICE, Layer.WATER};
        TranslucentMediaBoundary.MediumAt world = (x, y, z) -> y == 0 && z == 0 && x >= -1 && x <= 0
                ? TerrainMediaSnapshot.mediumId(blocks[x + 1], 0) : 0;
        var ice = TerrainMediaSnapshot.capture(section(-16), world);
        var water = TerrainMediaSnapshot.capture(section(0), world);
        blocks[0] = Layer.HOST_CUTOUT;

        var iceFace = face(16f, 1f);
        var waterFace = face(0f, -1f);
        ice.separate(iceFace, 4);
        water.separate(waterFace, 4);
        assertEquals(16f - TranslucentMediaBoundary.MEDIA_GAP, iceFace.getFloat(0));
        assertEquals(TranslucentMediaBoundary.MEDIA_GAP, waterFace.getFloat(0));

        var rebuiltWater = face(0f, -1f);
        TerrainMediaSnapshot.capture(section(0), world).separate(rebuiltWater, 4);
        assertEquals(0f, rebuiltWater.getFloat(0));
    }

    @Test
    void separatesStainedGlassFromAFullBrightScreenAcrossSections() {
        int redGlass = TerrainMediaSnapshot.mediumId(Layer.STAINED_GLASS, 14);
        var snapshot = TerrainMediaSnapshot.capture(section(-16), (x, y, z) -> {
            if (y != 0 || z != 0) return TranslucentMediaBoundary.NO_MEDIUM;
            return x == -1 ? redGlass : x == 0 ? TerrainMediaSnapshot.GREEN_SCREEN_CONTACT
                    : TranslucentMediaBoundary.NO_MEDIUM;
        });

        var glassExit = face(16f, 1f);
        var oppositeExterior = face(15f, -1f);
        var waterOrOtherGlass = face(16f, 1f);
        snapshot.separateStainedGlass(glassExit, 4);
        snapshot.separateStainedGlass(oppositeExterior, 4);
        snapshot.separate(waterOrOtherGlass, 4);

        assertEquals(16f - TranslucentMediaBoundary.MEDIA_GAP, glassExit.getFloat(0));
        assertEquals(1f, glassExit.getFloat(12));
        assertEquals(15f, oppositeExterior.getFloat(0));
        assertEquals(16f, waterOrOtherGlass.getFloat(0));
    }

    private static TerrainSection section(int x) {
        return new TerrainSection(x, 0, 0, new Object(), () -> false, true);
    }

    private static ByteBuffer face(float x, float normalX) {
        var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
        for (int corner = 0; corner < 4; corner++) {
            int offset = corner * HardcodedVertex.STRIDE;
            vertices.putFloat(offset, x).putFloat(offset + 4, corner % 2)
                    .putFloat(offset + 8, corner / 2).putFloat(offset + 12, normalX);
        }
        return vertices;
    }
}
