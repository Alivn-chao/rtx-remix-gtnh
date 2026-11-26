package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.gtnh.terrain.TerrainVertexFormat;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Copies a completed 1.7.10 Tessellator batch into the shared vertex layout. */
final class LegacyEntityVertices {
    private static final int INTS_PER_VERTEX = 8;

    private LegacyEntityVertices() {}

    static ByteBuffer decode(int[] raw, int used, boolean hasColor, boolean hasNormals, Topology topology, int currentColor) {
        return decode(raw, used, hasColor, hasNormals, topology, currentColor, -1, null);
    }

    /** Angelica's TemplateBuffer uses the same eight words per vertex as the legacy Tessellator. */
    static ByteBuffer decodeTemplate(int[] raw, int vertices, Topology topology, int tint, Matrix4fc textureMatrix) {
        if (vertices <= 0 || vertices > CapturedEntityGeometry.MAX_VERTICES) return null;
        return decode(raw, vertices * INTS_PER_VERTEX, true, true, topology, -1, tint, textureMatrix);
    }

    private static ByteBuffer decode(int[] raw, int used, boolean hasColor, boolean hasNormals, Topology topology,
            int currentColor, int tint, Matrix4fc textureMatrix) {
        if (raw == null || used <= 0 || used > raw.length || used % (topology.verticesPerFace() * INTS_PER_VERTEX) != 0
                || used > CapturedEntityGeometry.MAX_VERTICES * INTS_PER_VERTEX) return null;

        var input = ByteBuffer.allocate(used * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < used; i += INTS_PER_VERTEX) {
            for (int f = 0; f < 3; f++) {
                if (!Float.isFinite(Float.intBitsToFloat(raw[i + f]))) return null;
                input.putInt(raw[i + f]);
            }
            float u = Float.intBitsToFloat(raw[i + 3]);
            float v = Float.intBitsToFloat(raw[i + 4]);
            if (textureMatrix != null) {
                float transformedU = textureMatrix.m00() * u + textureMatrix.m10() * v + textureMatrix.m30();
                v = textureMatrix.m01() * u + textureMatrix.m11() * v + textureMatrix.m31();
                u = transformedU;
            }
            if (!Float.isFinite(u) || !Float.isFinite(v)) return null;
            int color = hasColor ? raw[i + 5] : -1;
            if (tint != -1) color = multiplyColor(color, tint);
            input.putFloat(u).putFloat(v).putInt(color).putLong(0);
        }
        int count = used / INTS_PER_VERTEX;
        var output = ByteBuffer.allocate(count * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.FORGE.transcode(input.flip(), output, topology.verticesPerFace());
        for (int vertex = 0; vertex < count; vertex++) {
            int start = vertex * HardcodedVertex.STRIDE;
            int rawOffset = vertex * INTS_PER_VERTEX;
            if (hasColor) {
                // The terrain converter reserves alpha for terrain AO. Entity alpha belongs to the surface.
                int color = (output.getInt(start + 32) & 0x00ffffff)
                        | (input.getInt(rawOffset * Integer.BYTES + 5 * Integer.BYTES) & 0xff000000);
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

    private static int multiplyColor(int color, int tint) {
        return multiplyChannel(color, tint, 0) | multiplyChannel(color, tint, 8)
                | multiplyChannel(color, tint, 16) | multiplyChannel(color, tint, 24);
    }

    private static int multiplyChannel(int color, int tint, int shift) {
        int channel = ((color >>> shift) & 255) * ((tint >>> shift) & 255);
        return ((channel + 127) / 255) << shift;
    }
}
