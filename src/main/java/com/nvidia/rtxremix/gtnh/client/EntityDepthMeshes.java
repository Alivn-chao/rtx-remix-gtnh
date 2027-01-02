package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.joml.Matrix4fc;

import java.lang.ref.WeakReference;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL45C.*;

/** Session-local position buffers for the late entity mask. RTX meshes keep their own materials. */
@Lwjgl3Aware
final class EntityDepthMeshes {
    // Cap the retained triangle coordinates at 4 MiB. Larger streams still get independent buffers.
    static final int MAX_COMPONENTS = (4 << 20) / Float.BYTES;
    private static final boolean REUSE = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.reuseEntityDepth", "true"));
    private static final int MAX_BATCH_CACHES = 4;
    private static final int INITIAL_TABLE_CAPACITY = 256;
    private static final int MAX_TABLE_CAPACITY = 8192;
    private static final int MAX_PROBE = 32;

    private static final BufferOps GL_BUFFERS = new BufferOps() {
        @Override public int create() { return glCreateBuffers(); }
        @Override public void upload(int buffer, FloatBuffer positions) { glNamedBufferData(buffer, positions, GL_STATIC_DRAW); }
        @Override public void delete(int buffer) { glDeleteBuffers(buffer); }
    };

    private final boolean reuse;
    private final int maxComponents;
    private final BufferOps buffers;
    private final Map<PositionsKey, Mesh> shared = new HashMap<>();
    private final PositionsLookup lookup = new PositionsLookup();
    private final BatchCache[] batchCaches = new BatchCache[MAX_BATCH_CACHES];
    private long batchTick;
    private int components;
    private long actualUploads, sharedUploads, duplicateDraws;

    EntityDepthMeshes() {
        this(REUSE, MAX_COMPONENTS, GL_BUFFERS);
    }

    EntityDepthMeshes(boolean reuse, int maxComponents, BufferOps buffers) {
        if (maxComponents < 0) throw new IllegalArgumentException("maxComponents must be non-negative");
        this.reuse = reuse;
        this.maxComponents = maxComponents;
        this.buffers = buffers;
    }

    Mesh retain(FloatBuffer positions) {
        if (positions == null) throw new IllegalArgumentException("Entity depth positions must not be null");
        int start = positions.position();
        int remaining = positions.remaining();
        var bounds = DepthBounds.read(positions);
        boolean cacheable = reuse && bounds.valid() && remaining % 3 == 0 && remaining <= maxComponents;
        boolean lookupCandidate = cacheable && remaining <= components;
        int lookupHash = 0;
        if (lookupCandidate) {
            lookup.set(positions, start, remaining);
            lookupHash = lookup.hash;
            try {
                var existing = shared.get(lookup);
                if (existing != null) {
                    existing.references++;
                    sharedUploads++;
                    return existing;
                }
            } finally {
                lookup.clear();
            }
        }
        boolean canStore = cacheable && remaining <= maxComponents - components;
        if (canStore && !lookupCandidate) {
            lookupHash = PositionsKey.hashBuffer(positions, start, remaining);
        }
        int buffer = buffers.create();
        if (buffer == 0) throw new IllegalStateException("Unable to allocate entity depth geometry");
        try {
            buffers.upload(buffer, positions);
            PositionsKey key = canStore ? new PositionsKey(positions, start, remaining, lookupHash) : null;
            var mesh = new Mesh(key, buffer, remaining / 3, bounds);
            if (key != null) {
                shared.put(key, mesh);
                components += key.bits.length;
            }
            actualUploads++;
            return mesh;
        } catch (RuntimeException | LinkageError error) {
            try {
                buffers.delete(buffer);
            } catch (RuntimeException | LinkageError cleanup) {
                if (cleanup != error) error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    void release(Object depth) {
        if (!(depth instanceof Mesh mesh) || mesh.references <= 0 || --mesh.references > 0) return;
        if (mesh.key != null && shared.remove(mesh.key, mesh)) {
            components -= mesh.key.bits.length;
        }
        buffers.delete(mesh.buffer);
    }

    void collect(GeometryDepthMask.ShapeBatch shapes, Mesh mesh, Matrix4fc transform) {
        if (reuse) {
            // Fast path for adjacent duplicates of the same mesh avoids hashing the transform.
            if (shapes.matches(mesh.lastSlot, mesh, transform)) {
                duplicateDraws++;
                return;
            }
            collectWithHash(shapes, mesh, transform, entryHash(mesh, transform));
            return;
        }
        if (GeometryDepthMask.boxInClipFrustum(transform, mesh.bounds)) {
            mesh.lastSlot = shapes.add(mesh, mesh.buffer, mesh.vertices, transform, mesh.bounds);
        }
    }

    // Package-private overload so tests can inject deterministic hash collisions.
    void collect(GeometryDepthMask.ShapeBatch shapes, Mesh mesh, Matrix4fc transform, int hash) {
        if (reuse) {
            if (shapes.matches(mesh.lastSlot, mesh, transform)) {
                duplicateDraws++;
                return;
            }
            collectWithHash(shapes, mesh, transform, hash);
            return;
        }
        if (GeometryDepthMask.boxInClipFrustum(transform, mesh.bounds)) {
            mesh.lastSlot = shapes.add(mesh, mesh.buffer, mesh.vertices, transform, mesh.bounds);
        }
    }

    private void collectWithHash(GeometryDepthMask.ShapeBatch shapes, Mesh mesh, Matrix4fc transform, int hash) {
        var cache = batchCache(shapes);
        if (cache.contains(shapes, mesh, transform, hash)) {
            duplicateDraws++;
            return;
        }
        if (GeometryDepthMask.boxInClipFrustum(transform, mesh.bounds)) {
            int slot = shapes.add(mesh, mesh.buffer, mesh.vertices, transform, mesh.bounds);
            mesh.lastSlot = slot;
            cache.record(slot, hash);
        }
    }

    private BatchCache batchCache(GeometryDepthMask.ShapeBatch shapes) {
        int hit = -1;
        int empty = -1;
        int lru = 0;
        long oldest = Long.MAX_VALUE;
        for (int i = 0; i < batchCaches.length; i++) {
            var cache = batchCaches[i];
            if (cache == null) {
                if (empty < 0) empty = i;
                continue;
            }
            var owner = cache.owner.get();
            if (owner == shapes) {
                hit = i;
                break;
            }
            if (owner == null && empty < 0) empty = i;
            if (cache.lastUsed < oldest) {
                oldest = cache.lastUsed;
                lru = i;
            }
        }
        long tick = ++batchTick;
        if (hit >= 0) {
            var cache = batchCaches[hit];
            cache.lastUsed = tick;
            return cache;
        }
        if (empty >= 0) {
            var cache = batchCaches[empty];
            if (cache == null) {
                cache = new BatchCache(shapes, tick);
                batchCaches[empty] = cache;
            } else {
                cache.rebind(shapes, tick);
            }
            return cache;
        }
        var cache = batchCaches[lru];
        cache.rebind(shapes, tick);
        return cache;
    }

    static int entryHash(Object mesh, Matrix4fc m) {
        int h = System.identityHashCode(mesh);
        h = h * 31 + Float.floatToIntBits(m.m00());
        h = h * 31 + Float.floatToIntBits(m.m01());
        h = h * 31 + Float.floatToIntBits(m.m02());
        h = h * 31 + Float.floatToIntBits(m.m03());
        h = h * 31 + Float.floatToIntBits(m.m10());
        h = h * 31 + Float.floatToIntBits(m.m11());
        h = h * 31 + Float.floatToIntBits(m.m12());
        h = h * 31 + Float.floatToIntBits(m.m13());
        h = h * 31 + Float.floatToIntBits(m.m20());
        h = h * 31 + Float.floatToIntBits(m.m21());
        h = h * 31 + Float.floatToIntBits(m.m22());
        h = h * 31 + Float.floatToIntBits(m.m23());
        h = h * 31 + Float.floatToIntBits(m.m30());
        h = h * 31 + Float.floatToIntBits(m.m31());
        h = h * 31 + Float.floatToIntBits(m.m32());
        h = h * 31 + Float.floatToIntBits(m.m33());
        return mix32(h);
    }

    private static int mix32(int h) {
        h ^= h >>> 16;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        h ^= h >>> 16;
        return h;
    }

    String stats() {
        return sharedUploads + " shared depth uploads, " + duplicateDraws + " duplicate depth parts omitted";
    }

    long actualUploads() { return actualUploads; }
    long sharedUploads() { return sharedUploads; }
    long duplicateDraws() { return duplicateDraws; }
    long retainedBytes() { return (long) components * Float.BYTES; }
    int retainedMeshes() { return shared.size(); }

    interface BufferOps {
        int create();
        void upload(int buffer, FloatBuffer positions);
        void delete(int buffer);
    }

    static final class Mesh {
        private final PositionsKey key;
        private final int buffer, vertices;
        private final DepthBounds bounds;
        private int references = 1;
        private int lastSlot = -1;

        private Mesh(PositionsKey key, int buffer, int vertices, DepthBounds bounds) {
            this.key = key;
            this.buffer = buffer;
            this.vertices = vertices;
            this.bounds = bounds;
        }

        int buffer() { return buffer; }
        int vertices() { return vertices; }
        int references() { return references; }
    }

    // Bounded open-addressed candidate slot cache per ShapeBatch. ShapeBatch.matches remains the
    // final exact oracle, and weak owner references avoid retaining cleared batches or meshes.
    private static final class BatchCache {
        private WeakReference<GeometryDepthMask.ShapeBatch> owner;
        private int[] hashes = new int[INITIAL_TABLE_CAPACITY];
        private int[] slots = new int[INITIAL_TABLE_CAPACITY];
        private int[] epochs = new int[INITIAL_TABLE_CAPACITY];
        private int epoch = 1;
        private int entries;
        private int lastSlot = -1;
        private long lastUsed;

        BatchCache(GeometryDepthMask.ShapeBatch batch, long tick) {
            this.owner = new WeakReference<>(batch);
            this.lastUsed = tick;
        }

        void rebind(GeometryDepthMask.ShapeBatch batch, long tick) {
            this.owner = new WeakReference<>(batch);
            this.lastUsed = tick;
            this.lastSlot = -1;
            nextEpoch();
        }

        private void nextEpoch() {
            if (++epoch == 0) {
                Arrays.fill(epochs, 0);
                epoch = 1;
            }
            entries = 0;
        }

        boolean contains(GeometryDepthMask.ShapeBatch shapes, Mesh mesh, Matrix4fc transform, int hash) {
            int mask = hashes.length - 1;
            int idx = hash & mask;
            for (int probe = 0; probe < MAX_PROBE; probe++) {
                int pos = (idx + probe) & mask;
                if (epochs[pos] != epoch) return false;
                if (hashes[pos] == hash && shapes.matches(slots[pos], mesh, transform)) {
                    return true;
                }
            }
            return false;
        }

        void record(int slot, int hash) {
            if (slot <= lastSlot) {
                // Caller cleared or truncated this ShapeBatch since the previous insert.
                nextEpoch();
            }
            lastSlot = slot;
            if (entries >= hashes.length >>> 1 && hashes.length < MAX_TABLE_CAPACITY) {
                grow();
            }
            int mask = hashes.length - 1;
            int idx = hash & mask;
            for (int probe = 0; probe < MAX_PROBE; probe++) {
                int pos = (idx + probe) & mask;
                if (epochs[pos] != epoch) {
                    hashes[pos] = hash;
                    slots[pos] = slot;
                    epochs[pos] = epoch;
                    entries++;
                    return;
                }
            }
        }

        private void grow() {
            int newCapacity = hashes.length << 1;
            int[] newHashes = new int[newCapacity];
            int[] newSlots = new int[newCapacity];
            int[] newEpochs = new int[newCapacity];
            int newMask = newCapacity - 1;
            int newEntries = 0;
            for (int i = 0; i < hashes.length; i++) {
                if (epochs[i] != epoch) continue;
                int h = hashes[i];
                int slot = slots[i];
                int idx = h & newMask;
                for (int probe = 0; probe < MAX_PROBE; probe++) {
                    int pos = (idx + probe) & newMask;
                    if (newEpochs[pos] != epoch) {
                        newHashes[pos] = h;
                        newSlots[pos] = slot;
                        newEpochs[pos] = epoch;
                        newEntries++;
                        break;
                    }
                }
            }
            hashes = newHashes;
            slots = newSlots;
            epochs = newEpochs;
            entries = newEntries;
        }
    }

    // Mutable lookup probe avoids allocating/copying the position array on cache hits or near-limit misses.
    private static final class PositionsLookup {
        private FloatBuffer source;
        private int start;
        private int length;
        private int hash;

        void set(FloatBuffer source, int start, int length) {
            this.source = source;
            this.start = start;
            this.length = length;
            this.hash = PositionsKey.hashBuffer(source, start, length);
        }

        void clear() {
            this.source = null;
            this.start = 0;
            this.length = 0;
            this.hash = 0;
        }

        boolean matches(int[] bits) {
            if (bits.length != length) return false;
            for (int i = 0; i < length; i++) {
                if (bits[i] != Float.floatToRawIntBits(source.get(start + i))) return false;
            }
            return true;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object other) {
            return other == this || (other instanceof PositionsKey p && hash == p.hash && matches(p.bits));
        }
    }

    // The source is transient scratch memory. Keep the exact triangle order and winding, not just a hash.
    private static final class PositionsKey {
        private final int[] bits;
        private final int hash;

        PositionsKey(FloatBuffer source, int start, int length, int hash) {
            bits = new int[length];
            for (int i = 0; i < length; i++) bits[i] = Float.floatToRawIntBits(source.get(start + i));
            this.hash = hash;
        }

        static int hashBuffer(FloatBuffer source, int start, int length) {
            int h = 1;
            for (int i = 0; i < length; i++) {
                h = 31 * h + Float.floatToRawIntBits(source.get(start + i));
            }
            return h;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object other) {
            if (other == this) return true;
            if (other instanceof PositionsKey p) return hash == p.hash && Arrays.equals(bits, p.bits);
            if (other instanceof PositionsLookup l) return hash == l.hash && l.matches(bits);
            return false;
        }
    }
}
