package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Owned, native-layout quad vertices shared between capture and scene submission. */
public final class CapturedEntityGeometry {
    public static final int MAX_VERTICES = 4096;

    private final byte[] vertices;
    private final int hash;

    public CapturedEntityGeometry(ByteBuffer source) {
        int bytes = source.remaining();
        if (bytes == 0 || bytes % (4 * HardcodedVertex.STRIDE) != 0
                || bytes > MAX_VERTICES * HardcodedVertex.STRIDE) {
            throw new IllegalArgumentException("Entity geometry requires a bounded number of complete quads");
        }
        vertices = new byte[bytes];
        source.duplicate().get(vertices);
        hash = Arrays.hashCode(vertices);
    }

    public int vertexCount() { return vertices.length / HardcodedVertex.STRIDE; }

    void write(ByteBuffer destination) { destination.put(vertices).flip(); }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CapturedEntityGeometry geometry && hash == geometry.hash
                && Arrays.equals(vertices, geometry.vertices);
    }

    @Override
    public int hashCode() { return hash; }
}
