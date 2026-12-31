package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.Matrix4fc;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL45C.*;

/** Session-local position buffers for the late entity mask. RTX meshes keep their own materials. */
@Lwjgl3Aware
final class EntityDepthMeshes {
    // Cap the retained triangle coordinates at 4 MiB. Larger streams still get independent buffers.
    private static final int MAX_COMPONENTS = (4 << 20) / Float.BYTES;
    private static final boolean REUSE = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseEntityDepth", "true"));
    private final Map<Positions, Mesh> shared = new HashMap<>();
    private int components;
    private long sharedUploads, duplicateDraws;

    Mesh retain(FloatBuffer positions) {
        var bounds = DepthBounds.read(positions);
        Positions key = null;
        if (REUSE && bounds.valid() && positions.remaining() <= MAX_COMPONENTS - components) {
            key = new Positions(positions);
            var existing = shared.get(key);
            if (existing != null) {
                existing.references++;
                sharedUploads++;
                return existing;
            }
        }
        int buffer = glCreateBuffers();
        if (buffer == 0) throw new IllegalStateException("Unable to allocate entity depth geometry");
        try {
            glNamedBufferData(buffer, positions, GL_STATIC_DRAW);
            var mesh = new Mesh(key, buffer, positions.remaining() / 3, bounds);
            if (key != null) {
                shared.put(key, mesh);
                components += key.bits.length;
            }
            return mesh;
        } catch (RuntimeException | LinkageError error) {
            try {
                glDeleteBuffers(buffer);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    void release(Object depth) {
        if (!(depth instanceof Mesh mesh) || --mesh.references > 0) return;
        if (mesh.key != null) {
            shared.remove(mesh.key);
            components -= mesh.key.bits.length;
        }
        glDeleteBuffers(mesh.buffer);
    }

    void collect(GeometryDepthMask.ShapeBatch shapes, Mesh mesh, Matrix4fc transform) {
        // The slot may be stale after a clear or sort. Only an exact match in this batch counts.
        if (REUSE && shapes.matches(mesh.lastSlot, mesh, transform)) {
            duplicateDraws++;
            return;
        }
        if (GeometryDepthMask.boxInClipFrustum(transform, mesh.bounds)) {
            mesh.lastSlot = shapes.add(mesh, mesh.buffer, mesh.vertices, transform, mesh.bounds);
        }
    }

    String stats() {
        return sharedUploads + " shared depth uploads, " + duplicateDraws + " duplicate depth parts omitted";
    }

    static final class Mesh {
        private final Positions key;
        private final int buffer, vertices;
        private final DepthBounds bounds;
        private int references = 1;
        private int lastSlot = -1;

        private Mesh(Positions key, int buffer, int vertices, DepthBounds bounds) {
            this.key = key;
            this.buffer = buffer;
            this.vertices = vertices;
            this.bounds = bounds;
        }
    }

    // The source is transient scratch memory. Keep the exact triangle order and winding, not just a hash.
    private static final class Positions {
        private final int[] bits;
        private final int hash;

        Positions(FloatBuffer source) {
            bits = new int[source.remaining()];
            for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(source.get(source.position() + i));
            hash = Arrays.hashCode(bits);
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object other) {
            return other == this || (other instanceof Positions p && Arrays.equals(bits, p.bits));
        }
    }
}
