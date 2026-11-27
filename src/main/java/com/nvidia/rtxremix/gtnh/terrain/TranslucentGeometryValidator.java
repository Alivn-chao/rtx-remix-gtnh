package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;
import java.util.HashSet;

/**
 * Offline & unit-test geometry validator for physical translucent meshes across
 * Forge, Celeritas Compact, and Celeritas Vanilla-like vertex layouts.
 *
 * <p>Checks invariants required by NVIDIA RTX Remix's volumetric dielectric path tracer:
 * non-degenerate quads, finite unit normals, absence of exact duplicate coplanar faces,
 * and projected horizontal area conservation after connected-pane cap deduplication.
 */
public final class TranslucentGeometryValidator {
    private static final int STRIDE = HardcodedVertex.STRIDE;
    private static final int QUAD_BYTES = 4 * STRIDE;

    public record ValidationReport(
            int quadCount,
            int degenerateQuads,
            int duplicateFaces,
            int nonUnitNormals,
            double horizontalProjectedArea) {

        public boolean isClean() {
            return degenerateQuads == 0 && duplicateFaces == 0 && nonUnitNormals == 0;
        }
    }

    private TranslucentGeometryValidator() {}

    public static ValidationReport inspect(ByteBuffer remixVertices) {
        var view = remixVertices.slice().order(remixVertices.order());
        int quadCount = view.remaining() / QUAD_BYTES;
        int degenerate = 0;
        int duplicates = 0;
        int badNormals = 0;
        double horizontalArea = 0.0;
        var seenFaces = new HashSet<FaceSignature>(quadCount * 2);

        for (int first = 0; first + QUAD_BYTES <= view.limit(); first += QUAD_BYTES) {
            float x0 = view.getFloat(first), y0 = view.getFloat(first + 4), z0 = view.getFloat(first + 8);
            float x1 = view.getFloat(first + STRIDE), y1 = view.getFloat(first + STRIDE + 4), z1 = view.getFloat(first + STRIDE + 8);
            float x2 = view.getFloat(first + 2 * STRIDE), y2 = view.getFloat(first + 2 * STRIDE + 4), z2 = view.getFloat(first + 2 * STRIDE + 8);
            float x3 = view.getFloat(first + 3 * STRIDE), y3 = view.getFloat(first + 3 * STRIDE + 4), z3 = view.getFloat(first + 3 * STRIDE + 8);

            float dxA = x2 - x0, dyA = y2 - y0, dzA = z2 - z0;
            float dxB = x3 - x1, dyB = y3 - y1, dzB = z3 - z1;
            float cx = dyA * dzB - dzA * dyB;
            float cy = dzA * dxB - dxA * dzB;
            float cz = dxA * dyB - dyA * dxB;
            double area = 0.5 * Math.sqrt((double) cx * cx + (double) cy * cy + (double) cz * cz);
            if (!(area > 1e-7)) degenerate++;

            float nx = view.getFloat(first + 12);
            float ny = view.getFloat(first + 16);
            float nz = view.getFloat(first + 20);
            float normalLenSq = nx * nx + ny * ny + nz * nz;
            if (!Float.isFinite(normalLenSq) || Math.abs(normalLenSq - 1f) > 1e-2f) badNormals++;

            if (Math.abs(ny) > 0.99f) horizontalArea += area;

            var signature = FaceSignature.of(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3, nx, ny, nz);
            if (!seenFaces.add(signature)) duplicates++;
        }

        return new ValidationReport(quadCount, degenerate, duplicates, badNormals, horizontalArea);
    }

    /** Quantized center + bounding extent + normal direction to detect exact duplicate coplanar quads. */
    private record FaceSignature(int cx, int cy, int cz, int ex, int ey, int ez, int nx, int ny, int nz) {
        private static FaceSignature of(float x0, float y0, float z0, float x1, float y1, float z1,
                float x2, float y2, float z2, float x3, float y3, float z3, float nx, float ny, float nz) {
            float minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            float maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            float minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            float minZ = Math.min(Math.min(z0, z1), Math.min(z2, z3));
            float maxZ = Math.max(Math.max(z0, z1), Math.max(z2, z3));
            return new FaceSignature(
                    Math.round((minX + maxX) * 4096f),
                    Math.round((minY + maxY) * 4096f),
                    Math.round((minZ + maxZ) * 4096f),
                    Math.round((maxX - minX) * 4096f),
                    Math.round((maxY - minY) * 4096f),
                    Math.round((maxZ - minZ) * 4096f),
                    Math.round(nx * 16f),
                    Math.round(ny * 16f),
                    Math.round(nz * 16f));
        }
    }
}
