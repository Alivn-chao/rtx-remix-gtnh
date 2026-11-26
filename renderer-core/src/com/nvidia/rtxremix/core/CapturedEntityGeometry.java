package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MeshUploader.Topology;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Owned, native-layout entity vertices shared between capture and scene submission. */
public final class CapturedEntityGeometry {
    public static final int MAX_VERTICES = 4096;

    private final byte[] vertices;
    private final Topology topology;
    private final int hash;

    public CapturedEntityGeometry(ByteBuffer source) {
        this(source, Topology.QUADS);
    }

    public CapturedEntityGeometry(ByteBuffer source, Topology topology) {
        int bytes = source.remaining();
        if (bytes == 0 || bytes % (topology.verticesPerFace() * HardcodedVertex.STRIDE) != 0
                || bytes > MAX_VERTICES * HardcodedVertex.STRIDE) {
            throw new IllegalArgumentException("Entity geometry requires a bounded number of complete faces");
        }
        this.topology = topology;
        vertices = new byte[bytes];
        source.duplicate().get(vertices);
        hash = 31 * Arrays.hashCode(vertices) + topology.hashCode();
    }

    public int vertexCount() { return vertices.length / HardcodedVertex.STRIDE; }
    Topology topology() { return topology; }

    void write(ByteBuffer destination) { destination.put(vertices).flip(); }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CapturedEntityGeometry geometry && topology == geometry.topology
                && hash == geometry.hash
                && Arrays.equals(vertices, geometry.vertices);
    }

    @Override
    public int hashCode() { return hash; }
}
