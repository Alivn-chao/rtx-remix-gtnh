package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;

/**
 * Generalized dielectric boundary separation for adjacent dissimilar physical translucent blocks
 * (for example, differently dyed stained glass, glass adjacent to water, glass adjacent to ice,
 * or industrial borosilicate glass adjacent to vanilla glass).
 *
 * <p>When two distinct dielectric blocks share a block plane, both emit coincident faces with
 * opposite normals. Pulling each face slightly inward by {@link #MEDIA_GAP} along the shared
 * axis prevents ray-triangle Z-fighting and lets RTX Remix cleanly exit the first medium before
 * entering the second.
 */
public final class TranslucentMediaBoundary {
    /**
     * Tolerance for matching vertices to block faces. Accounts for both floating-point rounding
     * and Celeritas COMPACT 16-bit fractional position quantization (1/65536 block step).
     */
    public static final float EDGE_TOLERANCE = 1f / 8192f;
    /** Inward inset applied to each side of a shared dissimilar dielectric interface. */
    public static final float MEDIA_GAP = 1f / 4096f;
    /** Medium id indicating air, opaque geometry, or non-physical fallback blocks. */
    public static final int NO_MEDIUM = 0;

    private TranslucentMediaBoundary() {}

    /**
     * Queries the optical medium identity at world block coordinates {@code (x, y, z)}.
     *
     * <p>Return {@link #NO_MEDIUM} ({@code 0}) for air, opaque blocks, and non-physical
     * translucent fallback blocks. Return distinct positive integers for media with different
     * refractive indices or transmittance properties (for example, distinct dye metadata,
     * water vs. glass, ice vs. glass, or different industrial glass blocks).
     */
    @FunctionalInterface
    public interface MediumAt {
        int mediumId(int worldX, int worldY, int worldZ);
    }

    /**
     * Separates coincident boundary faces between dissimilar translucent media inside a section's
     * Remix vertex buffer ({@link HardcodedVertex#STRIDE} bytes per vertex, 4 vertices per quad).
     *
     * @return number of vertices adjusted
     */
    public static int separateMedia(ByteBuffer vertices, int vertexCount,
            int sectionWorldX, int sectionWorldY, int sectionWorldZ, MediumAt mediumAt) {
        return separateMedia(vertices, vertexCount, sectionWorldX, sectionWorldY, sectionWorldZ, mediumAt, NO_MEDIUM);
    }

    /**
     * Separates coincident boundary faces between dissimilar translucent media inside a section's
     * Remix vertex buffer. When {@code expectedMedium != NO_MEDIUM}, inward-facing double-sided
     * quads (such as Minecraft water side backfaces) fall back to the {@code +normal} side so they
     * pull inward into their owning medium rather than into an adjacent dielectric.
     */
    public static int separateMedia(ByteBuffer vertices, int vertexCount,
            int sectionWorldX, int sectionWorldY, int sectionWorldZ, MediumAt mediumAt, int expectedMedium) {
        int adjustedVertices = 0;
        int quadBytes = 4 * HardcodedVertex.STRIDE;
        int limit = vertexCount * HardcodedVertex.STRIDE;
        for (int first = 0; first + quadBytes <= limit; first += quadBytes) {
            int localX = ownerCoordinate(vertices, first, 0, -1f);
            int localY = ownerCoordinate(vertices, first, 4, -1f);
            int localZ = ownerCoordinate(vertices, first, 8, -1f);
            int worldX = sectionWorldX + localX;
            int worldY = sectionWorldY + localY;
            int worldZ = sectionWorldZ + localZ;
            int medium = mediumAt.mediumId(worldX, worldY, worldZ);
            if (expectedMedium != NO_MEDIUM && medium != expectedMedium) {
                int oppX = ownerCoordinate(vertices, first, 0, 1f);
                int oppY = ownerCoordinate(vertices, first, 4, 1f);
                int oppZ = ownerCoordinate(vertices, first, 8, 1f);
                if (mediumAt.mediumId(sectionWorldX + oppX, sectionWorldY + oppY, sectionWorldZ + oppZ)
                        != expectedMedium) continue;
                localX = oppX;
                localY = oppY;
                localZ = oppZ;
                worldX = sectionWorldX + localX;
                worldY = sectionWorldY + localY;
                worldZ = sectionWorldZ + localZ;
                medium = expectedMedium;
            }
            if (medium == NO_MEDIUM) continue;

            adjustedVertices += separateAxis(vertices, first, 0, localX, medium,
                    mediumAt.mediumId(worldX - 1, worldY, worldZ),
                    mediumAt.mediumId(worldX + 1, worldY, worldZ));
            adjustedVertices += separateAxis(vertices, first, 4, localY, medium,
                    mediumAt.mediumId(worldX, worldY - 1, worldZ),
                    mediumAt.mediumId(worldX, worldY + 1, worldZ));
            adjustedVertices += separateAxis(vertices, first, 8, localZ, medium,
                    mediumAt.mediumId(worldX, worldY, worldZ - 1),
                    mediumAt.mediumId(worldX, worldY, worldZ + 1));
        }
        return adjustedVertices;
    }

    /**
     * Builds a collision-free positive medium key from a profile bucket index and sub-variant
     * (such as dye metadata 0..15 or biome water variant).
     */
    public static int encodeMediumId(int profileIndex, int variant) {
        if (profileIndex < 0 || variant < 0 || variant > 0xFFFF) {
            throw new IllegalArgumentException("Invalid medium key components: " + profileIndex + ", " + variant);
        }
        return ((profileIndex + 1) << 16) | variant;
    }

    /** Returns the block coordinate just inside a prepared quad along the given position axis. */
    public static int ownerCoordinate(ByteBuffer vertices, int first, int axisOffset) {
        return ownerCoordinate(vertices, first, axisOffset, -1f);
    }

    private static int ownerCoordinate(ByteBuffer vertices, int first, int axisOffset, float normalSign) {
        float center = 0f;
        for (int corner = 0; corner < 4; corner++) {
            center += vertices.getFloat(first + corner * HardcodedVertex.STRIDE + axisOffset);
        }
        float normal = vertices.getFloat(first + 12 + axisOffset);
        return (int) Math.floor(center * 0.25f + normalSign * normal / 256f);
    }

    private static int separateAxis(ByteBuffer vertices, int first, int axisOffset, int origin,
            int medium, int lowerMedium, int upperMedium) {
        boolean separateLower = lowerMedium != NO_MEDIUM && lowerMedium != medium;
        boolean separateUpper = upperMedium != NO_MEDIUM && upperMedium != medium;
        if (!separateLower && !separateUpper) return 0;

        int adjusted = 0;
        for (int corner = 0; corner < 4; corner++) {
            int offset = first + corner * HardcodedVertex.STRIDE + axisOffset;
            float value = vertices.getFloat(offset);
            if (separateLower && Math.abs(value - origin) <= EDGE_TOLERANCE) {
                vertices.putFloat(offset, value + MEDIA_GAP);
                adjusted++;
            } else if (separateUpper && Math.abs(value - (origin + 1f)) <= EDGE_TOLERANCE) {
                vertices.putFloat(offset, value - MEDIA_GAP);
                adjusted++;
            }
        }
        return adjusted;
    }
}
