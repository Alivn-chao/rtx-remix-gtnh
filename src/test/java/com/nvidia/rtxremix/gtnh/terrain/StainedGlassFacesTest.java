package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class StainedGlassFacesTest {
    @Test
    void separatesDifferentDyesAcrossSectionsWhileKeepingSameDyeSeamsAndExteriorFaces() {
        // Sections at world x -16 and 0 share the plane at world x=0.
        var left = face(16f, 1f);
        var right = face(0f, -1f);
        StainedGlassFaces.DyeAt dyes = (x, y, z) -> y == 0 && z == 0 ? switch (x) {
            case -2, -1 -> 3;
            case 0 -> 14;
            default -> -1;
        } : -1;
        StainedGlassFaces.separateMedia(left, 4, -16, 0, 0, dyes);
        StainedGlassFaces.separateMedia(right, 4, 0, 0, 0, dyes);
        assertTrue(left.getFloat(0) < 16f);
        assertTrue(right.getFloat(0) > 0f);
        assertEquals(16f - left.getFloat(0), right.getFloat(0));
        assertEquals(1f, left.getFloat(12));
        assertEquals(-1f, right.getFloat(12));

        var sameDye = face(15f, 1f);
        var exterior = face(1f, 1f);
        StainedGlassFaces.separateMedia(sameDye, 4, -16, 0, 0, dyes);
        StainedGlassFaces.separateMedia(exterior, 4, 0, 0, 0, dyes);
        assertEquals(15f, sameDye.getFloat(0));
        assertEquals(1f, exterior.getFloat(0));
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
