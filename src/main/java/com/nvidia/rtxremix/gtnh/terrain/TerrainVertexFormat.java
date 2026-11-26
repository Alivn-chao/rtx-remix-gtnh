package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decodes Celeritas 2.5.14-GTNH terrain buffers into the Remix vertex layout. */
public enum TerrainVertexFormat {
    COMPACT(24, 8), VANILLA_LIKE(32, 12), FORGE(32, 20);

    final int stride;
    private final int colorOffset;

    TerrainVertexFormat(int stride, int colorOffset) {
        this.stride = stride;
        this.colorOffset = colorOffset;
    }

    public void transcode(ByteBuffer input, ByteBuffer output) {
        transcode(input, output, 4);
    }

    public void transcode(ByteBuffer input, ByteBuffer output, int verticesPerFace) {
        if (verticesPerFace != 3 && verticesPerFace != 4) throw new IllegalArgumentException("Expected triangles or quads");
        input.order(ByteOrder.LITTLE_ENDIAN);
        var positions = new Vector3f[] { new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f() };
        var normal = new Vector3f();
        var diagonal = new Vector3f();
        for (int offset = 0; offset < input.limit(); offset += stride * verticesPerFace) {
            for (int i = 0; i < verticesPerFace; i++) readPosition(input, offset + i * stride, positions[i]);
            if (verticesPerFace == 4) {
                positions[2].sub(positions[0], normal);
                positions[3].sub(positions[1], diagonal);
            } else {
                positions[1].sub(positions[0], normal);
                positions[2].sub(positions[0], diagonal);
            }
            normal.cross(diagonal);
            if (normal.lengthSquared() > 1e-12f) normal.normalize();
            else normal.set(0, 1, 0);

            for (int i = 0; i < verticesPerFace; i++) {
                int vertex = offset + i * stride;
                var position = positions[i];
                int start = output.position();
                output.putFloat(position.x).putFloat(position.y).putFloat(position.z);
                output.putFloat(normal.x).putFloat(normal.y).putFloat(normal.z);
                output.putFloat(readUv(input, vertex, 0)).putFloat(readUv(input, vertex, 1));
                // Terrain AO is packed into vertex alpha; material opacity comes from the atlas.
                int rgba = input.getInt(vertex + colorOffset);
                int argb = 0xff000000 | ((rgba & 255) << 16) | (rgba & 0xff00) | ((rgba >>> 16) & 255);
                output.putInt(argb);
                while (output.position() < start + HardcodedVertex.STRIDE) output.putInt(0);
            }
        }
        output.flip();
    }

    void readPosition(ByteBuffer input, int offset, Vector3f result) {
        if (this != COMPACT) {
            result.set(input.getFloat(offset), input.getFloat(offset + 4), input.getFloat(offset + 8));
            return;
        }
        int low = Short.toUnsignedInt(input.getShort(offset + 6));
        result.set(decodePosition(input.getShort(offset), low),
                decodePosition(input.getShort(offset + 2), low >>> 5),
                decodePosition(input.getShort(offset + 4), low >>> 10));
    }

    private static float decodePosition(short high, int low) {
        return ((Short.toUnsignedInt(high) << 5) | (low & 31)) / 65536f - 8f;
    }

    float readUv(ByteBuffer input, int offset, int axis) {
        if (this == FORGE) return input.getFloat(offset + 12 + axis * 4);
        if (this == VANILLA_LIKE) return input.getFloat(offset + 16 + axis * 4);
        int high = Short.toUnsignedInt(input.getShort(offset + 12 + axis * 2));
        int drawParameters = Short.toUnsignedInt(input.getShort(offset + 16));
        return ((high << 2) | ((drawParameters >>> (4 + axis * 2)) & 3)) / 131072f;
    }
}
