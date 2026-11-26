package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;

/** Builds native meshes and optional host depth geometry from canonical quad vertices. */
public final class QuadMeshUploader {
    @FunctionalInterface
    public interface VertexWriter {
        WrittenSurface write(ByteBuffer vertices);
    }

    public record Source(int maxVertices, boolean includeInDepth, VertexWriter writer) {}
    public record WrittenSurface(int vertexCount, Material material) {}
    public record Upload<D>(Mesh mesh, D depthGeometry) {}

    public enum DepthWinding { REMIX, REVERSED }

    private final QuadIndexBuffer indices;
    private final IntFunction<ByteBuffer> allocate;
    private final Consumer<ByteBuffer> free;

    public QuadMeshUploader(QuadIndexBuffer indices, IntFunction<ByteBuffer> allocate, Consumer<ByteBuffer> free) {
        this.indices = indices;
        this.allocate = allocate;
        this.free = free;
    }

    /** The writer leaves exactly the submitted vertices readable. The host copies depth vertices before returning. */
    public <D> Upload<D> upload(RemixMeshStore store, List<Source> sources, DepthWinding winding,
            Function<FloatBuffer, D> uploadDepth) {
        if (sources.isEmpty()) throw new IllegalArgumentException("A mesh requires at least one surface");
        int maxVertices = 0;
        for (var source : sources) {
            if (source.maxVertices() <= 0 || source.maxVertices() % 4 != 0) {
                throw new IllegalArgumentException("Quad surface capacity must contain whole quads");
            }
            maxVertices = Math.max(maxVertices, source.maxVertices());
        }
        var surfaces = new ArrayList<MeshInfoSurfaceTriangles>(sources.size());
        var materials = new ArrayList<Material>(sources.size());
        var depthSurfaces = new ArrayList<MeshInfoSurfaceTriangles>();
        long meshBytes = 0;
        try {
            for (var source : sources) {
                var surface = new MeshInfoSurfaceTriangles();
                surfaces.add(surface);
                int capacity = Math.multiplyExact(source.maxVertices(), HardcodedVertex.STRIDE);
                surface.vertexBuffer = allocate.apply(capacity).order(ByteOrder.nativeOrder());
                var result = source.writer().write(surface.vertexBuffer);
                int count = result.vertexCount();
                if (count <= 0 || count % 4 != 0 || count > source.maxVertices()
                        || surface.vertexBuffer.position() != 0
                        || surface.vertexBuffer.remaining() != count * HardcodedVertex.STRIDE) {
                    throw new IllegalArgumentException("Quad writer returned inconsistent vertex data");
                }
                surface.vertexCount = count;
                surface.indexCount = QuadIndexBuffer.indexCount(count);
                materials.add(result.material());
                if (source.includeInDepth()) depthSurfaces.add(surface);
            }
            // Host vertex preparation can enter other adapters. Borrow index views only after it returns.
            indices.reserve(maxVertices);
            for (var surface : surfaces) {
                surface.indexBuffer = indices.prefix(surface.vertexCount);
                meshBytes += (long) surface.vertexBuffer.remaining() + surface.indexBuffer.remaining();
            }
            var info = MeshInfo.builder().surfaces(surfaces.toArray(MeshInfoSurfaceTriangles[]::new)).build();
            var mesh = store.create(info, materials, meshBytes);
            try {
                return new Upload<>(mesh, depthSurfaces.isEmpty() ? null : buildDepth(depthSurfaces, winding, uploadDepth));
            } catch (RuntimeException | LinkageError error) {
                try {
                    mesh.discard();
                } catch (RuntimeException | LinkageError cleanup) {
                    if (cleanup != error) error.addSuppressed(cleanup);
                }
                throw error;
            }
        } finally {
            for (var surface : surfaces) {
                if (surface.vertexBuffer != null) free.accept(surface.vertexBuffer);
            }
        }
    }

    private <D> D buildDepth(List<MeshInfoSurfaceTriangles> surfaces, DepthWinding winding,
            Function<FloatBuffer, D> uploadDepth) {
        int count = 0;
        for (var surface : surfaces) count = Math.addExact(count, surface.indexCount);
        var buffer = allocate.apply(Math.multiplyExact(count, 3 * Float.BYTES)).order(ByteOrder.nativeOrder());
        try {
            var positions = buffer.asFloatBuffer();
            int second = winding == DepthWinding.REVERSED ? 2 : 1;
            int third = 3 - second;
            for (var surface : surfaces) {
                var indices = surface.indexBuffer.asIntBuffer();
                for (int triangle = 0; triangle < surface.indexCount; triangle += 3) {
                    appendPosition(positions, surface.vertexBuffer, indices.get(triangle));
                    appendPosition(positions, surface.vertexBuffer, indices.get(triangle + second));
                    appendPosition(positions, surface.vertexBuffer, indices.get(triangle + third));
                }
            }
            return uploadDepth.apply(positions.flip());
        } finally {
            free.accept(buffer);
        }
    }

    private static void appendPosition(FloatBuffer target, ByteBuffer vertices, int vertex) {
        int offset = vertices.position() + vertex * HardcodedVertex.STRIDE;
        target.put(vertices.getFloat(offset)).put(vertices.getFloat(offset + 4)).put(vertices.getFloat(offset + 8));
    }
}
