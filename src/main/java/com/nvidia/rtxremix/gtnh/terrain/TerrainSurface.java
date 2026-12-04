package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Vertex bytes owned by the terrain capture pipeline. Published arrays are read-only. */
record TerrainSurface(TerrainVertexFormat format, TerrainScene.Layer layer, byte[] data, boolean prepared,
                      TerrainMediaSnapshot media, ModLampColors.Fixture emission, boolean synthesized) {
    TerrainSurface(TerrainVertexFormat format, TerrainScene.Layer layer, byte[] data, boolean prepared,
            TerrainMediaSnapshot media, ModLampColors.Fixture emission) {
        this(format, layer, data, prepared, media, emission, false);
    }

    TerrainSurface(TerrainVertexFormat format, TerrainScene.Layer layer, byte[] data, boolean prepared,
            TerrainMediaSnapshot media, boolean synthesized) {
        this(format, layer, data, prepared, media, null, synthesized);
    }

    TerrainSurface(TerrainVertexFormat format, TerrainScene.Layer layer, byte[] data, boolean prepared,
            TerrainMediaSnapshot media) {
        this(format, layer, data, prepared, media, null, false);
    }

    TerrainSurface(TerrainVertexFormat format, TerrainScene.Layer layer, byte[] data) {
        this(format, layer, data, false, null, null, false);
    }

    int vertexCount() {
        return data.length / (prepared ? HardcodedVertex.STRIDE : format.stride);
    }

    void writeRemixVertices(ByteBuffer output) {
        if (prepared) output.put(data).flip();
        else format.transcode(ByteBuffer.wrap(data), output);
    }

    TerrainSurface prepare() {
        if (prepared || layer == TerrainScene.Layer.TRANSLUCENT_FALLBACK) return this;
        byte[] vertices = new byte[vertexCount() * HardcodedVertex.STRIDE];
        writeRemixVertices(ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder()));
        return new TerrainSurface(format, layer, vertices, true, media, emission, synthesized);
    }
}
