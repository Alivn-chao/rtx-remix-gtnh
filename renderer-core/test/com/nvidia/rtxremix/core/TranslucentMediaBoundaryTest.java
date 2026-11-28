package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentMediaBoundaryTest {

    @Test
    void separatesGlassToWaterAndGlassToIceAcrossChunkSeams() {
        int redGlass = TranslucentMediaBoundary.encodeMediumId(1, 14);
        int water = TranslucentMediaBoundary.encodeMediumId(2, 0);
        int ice = TranslucentMediaBoundary.encodeMediumId(3, 0);

        // Glass at world x=-1 (section -16) meets water at world x=0 (section 0)
        var glassFace = xFace(16f, 1f);
        var waterFace = xFace(0f, -1f);
        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> {
            if (y != 0 || z != 0) return TranslucentMediaBoundary.NO_MEDIUM;
            if (x == -2 || x == -1) return redGlass;
            if (x == 0) return water;
            if (x == 1) return ice;
            return TranslucentMediaBoundary.NO_MEDIUM;
        };

        assertEquals(4, TranslucentMediaBoundary.separateMedia(glassFace, 4, -16, 0, 0, media));
        assertEquals(4, TranslucentMediaBoundary.separateMedia(waterFace, 4, 0, 0, 0, media));

        assertEquals(16f - TranslucentMediaBoundary.MEDIA_GAP, glassFace.getFloat(0), 1e-6f);
        assertEquals(TranslucentMediaBoundary.MEDIA_GAP, waterFace.getFloat(0), 1e-6f);

        // Same-medium boundary (redGlass at x=-2 and x=-1) stays untouched
        var sameMedium = xFace(15f, 1f);
        assertEquals(0, TranslucentMediaBoundary.separateMedia(sameMedium, 4, -16, 0, 0, media));
        assertEquals(15f, sameMedium.getFloat(0));

        // Exterior boundary (ice at x=1 facing air at x=2) stays untouched
        var exterior = xFace(2f, 1f);
        assertEquals(0, TranslucentMediaBoundary.separateMedia(exterior, 4, 0, 0, 0, media));
        assertEquals(2f, exterior.getFloat(0));
    }

    @Test
    void separatesVerticalGlassOverWaterInterface() {
        int clearGlass = TranslucentMediaBoundary.encodeMediumId(0, 0);
        int water = TranslucentMediaBoundary.encodeMediumId(2, 0);

        var bottomOfGlass = yFace(1f, -1f);
        var topOfWater = yFace(1f, 1f);
        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> {
            if (x != 0 || z != 0) return TranslucentMediaBoundary.NO_MEDIUM;
            if (y == 0) return water;
            if (y == 1) return clearGlass;
            return TranslucentMediaBoundary.NO_MEDIUM;
        };

        assertEquals(4, TranslucentMediaBoundary.separateMedia(bottomOfGlass, 4, 0, 0, 0, media));
        assertEquals(4, TranslucentMediaBoundary.separateMedia(topOfWater, 4, 0, 0, 0, media));
        assertEquals(1f + TranslucentMediaBoundary.MEDIA_GAP, bottomOfGlass.getFloat(4), 1e-6f);
        assertEquals(1f - TranslucentMediaBoundary.MEDIA_GAP, topOfWater.getFloat(4), 1e-6f);
    }

    @Test
    void separatesInwardWaterBackfaceIntoWaterInsteadOfAdjacentGlass() {
        int water = TranslucentMediaBoundary.encodeMediumId(2, 0);
        int redGlass = TranslucentMediaBoundary.encodeMediumId(1, 14);

        var waterOutward = xFace(6f, 1f);
        var waterBackface = xFace(6f, -1f);
        var glassOutward = xFace(6f, -1f);
        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> {
            if (y != 0 || z != 0) return TranslucentMediaBoundary.NO_MEDIUM;
            if (x == 5) return water;
            if (x == 6) return redGlass;
            return TranslucentMediaBoundary.NO_MEDIUM;
        };

        assertEquals(4, TranslucentMediaBoundary.separateMedia(waterOutward, 4, 0, 0, 0, media, water));
        assertEquals(4, TranslucentMediaBoundary.separateMedia(waterBackface, 4, 0, 0, 0, media, water));
        assertEquals(4, TranslucentMediaBoundary.separateMedia(glassOutward, 4, 0, 0, 0, media));

        assertEquals(6f - TranslucentMediaBoundary.MEDIA_GAP, waterOutward.getFloat(0), 1e-6f);
        assertEquals(6f - TranslucentMediaBoundary.MEDIA_GAP, waterBackface.getFloat(0), 1e-6f);
        assertEquals(6f + TranslucentMediaBoundary.MEDIA_GAP, glassOutward.getFloat(0), 1e-6f);
    }

    @Test
    void leavesBoundaryInPlaceWhenNeitherSideMatchesExpectedMedium() {
        var face = xFace(6f, -1f);
        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> x == 5 ? 3 : x == 6 ? 4 : 0;
        assertEquals(0, TranslucentMediaBoundary.separateMedia(face, 4, 0, 0, 0, media, 1));
        assertEquals(6f, face.getFloat(0));
    }

    private static ByteBuffer xFace(float x, float normalX) {
        var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
        for (int corner = 0; corner < 4; corner++) {
            int offset = corner * HardcodedVertex.STRIDE;
            vertices.putFloat(offset, x)
                    .putFloat(offset + 4, corner % 2)
                    .putFloat(offset + 8, corner / 2)
                    .putFloat(offset + 12, normalX);
        }
        return vertices;
    }

    private static ByteBuffer yFace(float y, float normalY) {
        var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
        for (int corner = 0; corner < 4; corner++) {
            int offset = corner * HardcodedVertex.STRIDE;
            vertices.putFloat(offset, corner % 2)
                    .putFloat(offset + 4, y)
                    .putFloat(offset + 8, corner / 2)
                    .putFloat(offset + 16, normalY);
        }
        return vertices;
    }
}
