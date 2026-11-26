package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Copies a completed 1.7.10 Tessellator batch into the shared vertex layout. */
final class LegacyEntityVertices {
    private static final int INTS_PER_VERTEX = 8;

    private LegacyEntityVertices() {}

    static ByteBuffer decode(int[] raw, int used, boolean hasColor, boolean hasNormals, Topology topology, int currentColor) {
        if (raw == null || used <= 0 || used > raw.length || used % (topology.verticesPerFace() * INTS_PER_VERTEX) != 0
                || used > CapturedEntityGeometry.MAX_VERTICES * INTS_PER_VERTEX) return null;

        var input = ByteBuffer.allocate(used * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < used; i += INTS_PER_VERTEX) {
            for (int f = 0; f < 5; f++) {
                if (!Float.isFinite(Float.intBitsToFloat(raw[i + f]))) return null;
                input.putInt(raw[i + f]);
            }
            input.putInt(hasColor ? raw[i + 5] : -1).putLong(0);
        }
        int count = used / INTS_PER_VERTEX;
        var output = ByteBuffer.allocate(count * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.FORGE.transcode(input.flip(), output, topology.verticesPerFace());
        for (int vertex = 0; vertex < count; vertex++) {
            int start = vertex * HardcodedVertex.STRIDE;
            int rawOffset = vertex * INTS_PER_VERTEX;
            if (hasColor) {
                // The terrain converter reserves alpha for terrain AO. Entity alpha belongs to the surface.
                int color = (output.getInt(start + 32) & 0x00ffffff) | (raw[rawOffset + 5] & 0xff000000);
                output.putInt(start + 32, color);
            } else output.putInt(start + 32, currentColor);
            if (hasNormals) {
                int packed = raw[rawOffset + 6];
                float x = (byte) packed;
                float y = (byte) (packed >>> 8);
                float z = (byte) (packed >>> 16);
                float lengthSquared = x * x + y * y + z * z;
                if (lengthSquared != 0) {
                    float inverse = 1f / (float) Math.sqrt(lengthSquared);
                    output.putFloat(start + 12, x * inverse).putFloat(start + 16, y * inverse)
                            .putFloat(start + 20, z * inverse);
                }
            }
        }
        return output;
    }
}
