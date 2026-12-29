/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Consumer;

/**
 * Growable per-sheet dynamic particle mesh submitter for {@link RendererScene}.
 *
 * <p>Mirrors NVIDIA's {@code RemixParticleRenderer} ({@code aca09afafe}):
 * particle-sheet quads submit with {@link InstanceCategoryBit#PARTICLE} and
 * alpha blending ({@code alphaTestRef = 10}), terrain/item-sheet fragment quads
 * submit with alpha-test cutout ({@code alphaTestRef = 128}), and all particle
 * meshes are drawn double-sided with {@link MeshInfoSurfaceTriangles#TEXCOORD_BOUNDS}.</p>
 */
public final class RemixParticleBatch implements AutoCloseable {
    public enum Sheet {
        PARTICLE(InstanceCategoryBit.PARTICLE, false),
        TERRAIN(0, true),
        ITEM(0, true);

        private final int categoryFlags;
        private final boolean alphaCutout;

        Sheet(int categoryFlags, boolean alphaCutout) {
            this.categoryFlags = categoryFlags;
            this.alphaCutout = alphaCutout;
        }

        public int categoryFlags() { return categoryFlags; }
        public boolean alphaCutout() { return alphaCutout; }
    }

    public static final int INITIAL_CAPACITY = 256;
    public static final int MAX_CAPACITY = 4096;

    private final MeshUploader uploader;
    private final RemixMeshStore store;
    private final IntFunction<ByteBuffer> allocate;
    private final Consumer<ByteBuffer> free;
    private final EnumMap<Sheet, Bucket> buckets = new EnumMap<>(Sheet.class);
    private final Transform transform = new Transform();
    private InstanceInfoBlendEXT particleBlend;
    private InstanceInfoBlendEXT cutoutBlend;
    private long particleBlendPtr;
    private long cutoutBlendPtr;
    private boolean blendAllocated;
    private int captureOriginX;
    private int captureOriginZ;
    private int lastSubmittedQuads;
    private int lastSubmittedBuckets;

    public RemixParticleBatch(MeshUploader uploader, RemixMeshStore store,
            IntFunction<ByteBuffer> allocate, Consumer<ByteBuffer> free) {
        this.uploader = uploader;
        this.store = store;
        this.allocate = allocate;
        this.free = free;
        transform.setIdentity();
        for (Sheet sheet : Sheet.values()) {
            buckets.put(sheet, new Bucket(sheet));
        }
    }

    /** Package-private constructor for unit tests with pre-bound blend handles (no native JNI needed). */
    RemixParticleBatch(MeshUploader uploader, RemixMeshStore store,
            IntFunction<ByteBuffer> allocate, Consumer<ByteBuffer> free,
            long particleBlendPtr, long cutoutBlendPtr) {
        this(uploader, store, allocate, free);
        this.particleBlendPtr = particleBlendPtr;
        this.cutoutBlendPtr = cutoutBlendPtr;
        this.blendAllocated = true;
    }

    public void beginCapture(int originX, int originZ) {
        captureOriginX = originX;
        captureOriginZ = originZ;
        for (Bucket bucket : buckets.values()) {
            bucket.count = 0;
        }
    }

    public boolean addQuad(
            Sheet sheet,
            double x0, double y0, double z0, float u0, float v0,
            double x1, double y1, double z1, float u1, float v1,
            double x2, double y2, double z2, float u2, float v2,
            double x3, double y3, double z3, float u3, float v3,
            float nx, float ny, float nz,
            int color,
            int boundsMin, int boundsMax) {
        Bucket bucket = buckets.get(sheet);
        if (!bucket.ensureRoom(allocate, free)) return false;
        ParticleQuadWriter.writeQuad(
                bucket.vertices, bucket.count,
                x0, y0, z0, u0, v0,
                x1, y1, z1, u1, v1,
                x2, y2, z2, u2, v2,
                x3, y3, z3, u3, v3,
                nx, ny, nz,
                color, boundsMin, boundsMax);
        bucket.count++;
        return true;
    }

    public int capturedCount() {
        int total = 0;
        for (Bucket bucket : buckets.values()) total += bucket.count;
        return total;
    }

    public int capturedCount(Sheet sheet) {
        return buckets.get(sheet).count;
    }

    public int publish(int originX, int originZ, Function<Sheet, Material> resolveMaterial) {
        lastSubmittedQuads = 0;
        lastSubmittedBuckets = 0;
        int total = capturedCount();
        if (total > 0) ensureBlends();
        int dx = captureOriginX - originX;
        int dz = captureOriginZ - originZ;
        transform.setIdentity();
        transform.matrix[3] = dx;
        transform.matrix[11] = dz;

        for (Bucket bucket : buckets.values()) {
            int count = bucket.count;
            bucket.count = 0;
            if (count == 0) {
                bucket.retireMesh();
                continue;
            }
            Material material = resolveMaterial.apply(bucket.sheet);
            if (material == null) {
                bucket.retireMesh();
                continue;
            }
            int vertexCount = count * ParticleQuadWriter.VERTICES_PER_PARTICLE;
            int byteCount = count * ParticleQuadWriter.VERTEX_BYTES_PER_PARTICLE;
            int flags = bucket.sheet == Sheet.PARTICLE ? MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS : MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS;
            var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, output -> {
                ByteBuffer src = bucket.vertices.duplicate();
                src.position(0).limit(byteCount);
                output.put(src).flip();
                return new MeshUploader.WrittenSurface(vertexCount, material, flags);
            });
            Mesh next = uploader.upload(store, List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
            long blendPtr = bucket.sheet.alphaCutout() ? cutoutBlendPtr : particleBlendPtr;
            next.drawDoubleSided(transform, bucket.sheet.categoryFlags(), blendPtr);
            bucket.replaceMesh(next);
            lastSubmittedQuads += count;
            lastSubmittedBuckets++;
        }
        return lastSubmittedQuads;
    }

    public void discardCapture() {
        for (Bucket bucket : buckets.values()) bucket.count = 0;
    }

    public void clearWorld() {
        discardCapture();
        lastSubmittedQuads = 0;
        lastSubmittedBuckets = 0;
        for (Bucket bucket : buckets.values()) bucket.retireMesh();
    }

    public void forgetMeshes() {
        discardCapture();
        lastSubmittedQuads = 0;
        lastSubmittedBuckets = 0;
        for (Bucket bucket : buckets.values()) bucket.mesh = null;
    }

    public int lastSubmittedQuads() { return lastSubmittedQuads; }
    public int lastSubmittedBuckets() { return lastSubmittedBuckets; }

    @Override
    public void close() {
        clearWorld();
        for (Bucket bucket : buckets.values()) {
            bucket.freeBuffer(free);
        }
        if (particleBlend != null) {
            particleBlend.freeNative();
            particleBlend = null;
        }
        if (cutoutBlend != null) {
            cutoutBlend.freeNative();
            cutoutBlend = null;
        }
        particleBlendPtr = 0;
        cutoutBlendPtr = 0;
        blendAllocated = false;
    }

    private void ensureBlends() {
        if (blendAllocated) return;
        particleBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(10);
        cutoutBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaTest(128);
        particleBlendPtr = particleBlend.allocNative(0);
        cutoutBlendPtr = cutoutBlend.allocNative(0);
        if (particleBlendPtr == 0 || cutoutBlendPtr == 0) {
            if (particleBlend != null) { particleBlend.freeNative(); particleBlend = null; }
            if (cutoutBlend != null) { cutoutBlend.freeNative(); cutoutBlend = null; }
            particleBlendPtr = 0;
            cutoutBlendPtr = 0;
            throw new IllegalStateException("Unable to allocate particle blend states");
        }
        blendAllocated = true;
    }

    private static final class Bucket {
        final Sheet sheet;
        ByteBuffer vertices;
        int capacity;
        int count;
        Mesh mesh;

        Bucket(Sheet sheet) {
            this.sheet = sheet;
        }

        boolean ensureRoom(IntFunction<ByteBuffer> allocate, Consumer<ByteBuffer> free) {
            if (count < capacity) return true;
            if (capacity >= MAX_CAPACITY) return false;
            int nextCapacity = capacity == 0 ? INITIAL_CAPACITY : Math.min(capacity * 2, MAX_CAPACITY);
            ByteBuffer next = allocate.apply(nextCapacity * ParticleQuadWriter.VERTEX_BYTES_PER_PARTICLE)
                    .order(ByteOrder.nativeOrder());
            if (vertices != null) {
                if (count > 0) {
                    ByteBuffer existing = vertices.duplicate();
                    existing.position(0).limit(count * ParticleQuadWriter.VERTEX_BYTES_PER_PARTICLE);
                    next.position(0);
                    next.put(existing);
                }
                free.accept(vertices);
            }
            vertices = next;
            capacity = nextCapacity;
            return true;
        }

        void replaceMesh(Mesh next) {
            Mesh previous = mesh;
            mesh = next;
            if (previous != null && previous.available()) {
                previous.retire();
            }
        }

        void retireMesh() {
            Mesh previous = mesh;
            mesh = null;
            if (previous != null && previous.available()) {
                previous.retire();
            }
        }

        void freeBuffer(Consumer<ByteBuffer> free) {
            if (vertices != null) {
                free.accept(vertices);
                vertices = null;
            }
            capacity = 0;
        }
    }
}
