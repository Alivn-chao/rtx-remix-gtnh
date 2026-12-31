package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.BitSet;

/** Owned, native-layout entity vertices shared between capture and scene submission. */
public final class CapturedEntityGeometry {
    public static final int MAX_VERTICES = 16384;

    private final byte[] vertices;
    private final Topology topology;
    private final int hash;

    public CapturedEntityGeometry(ByteBuffer source) {
        this(source, Topology.QUADS);
    }

    public CapturedEntityGeometry(ByteBuffer source, Topology topology) {
        this(copyVertices(source, topology), topology);
    }

    /** Adopts a newly created, unshared vertex byte array without making a defensive copy. */
    public static CapturedEntityGeometry adopt(byte[] vertices, Topology topology) {
        int bytes = vertices.length;
        if (bytes == 0 || bytes % (topology.verticesPerFace() * HardcodedVertex.STRIDE) != 0
                || bytes > MAX_VERTICES * HardcodedVertex.STRIDE) {
            throw new IllegalArgumentException("Entity geometry requires a bounded number of complete faces");
        }
        return new CapturedEntityGeometry(vertices, topology);
    }

    private CapturedEntityGeometry(byte[] vertices, Topology topology) {
        this.vertices = vertices;
        this.topology = topology;
        hash = 31 * Arrays.hashCode(vertices) + topology.hashCode();
    }

    private static byte[] copyVertices(ByteBuffer source, Topology topology) {
        int bytes = source.remaining();
        if (bytes == 0 || bytes % (topology.verticesPerFace() * HardcodedVertex.STRIDE) != 0
                || bytes > MAX_VERTICES * HardcodedVertex.STRIDE) {
            throw new IllegalArgumentException("Entity geometry requires a bounded number of complete faces");
        }
        var vertices = new byte[bytes];
        source.duplicate().get(vertices);
        return vertices;
    }

    public int vertexCount() { return vertices.length / HardcodedVertex.STRIDE; }
    Topology topology() { return topology; }

    /** Base-level coverage of a point-sampled, standalone cutout texture. */
    public static final class CutoutCoverage {
        private final int width, height;
        private final BitSet visible;

        public CutoutCoverage(ByteBuffer rgba, int width, int height) {
            if (width <= 0 || height <= 0 || width > rgba.remaining() / 4 / height) {
                throw new IllegalArgumentException("Incomplete RGBA texture");
            }
            this.width = width;
            this.height = height;
            visible = new BitSet(width * height);
            int alpha = rgba.position() + 3;
            for (int i = 0; i < width * height; i++) {
                if (rgba.get(alpha + 4 * i) != 0) visible.set(i);
            }
        }

        /** A single nonzero texel anywhere in the UV envelope keeps the entire part.
         * Wrapped, projected outside the image, or degenerate UVs are never culled. */
        public boolean empty(CapturedEntityGeometry geometry) {
            var data = ByteBuffer.wrap(geometry.vertices).order(ByteOrder.nativeOrder());
            float minU = 1, minV = 1, maxU = 0, maxV = 0;
            for (int i = 24; i < data.limit(); i += HardcodedVertex.STRIDE) {
                float u = data.getFloat(i), v = data.getFloat(i + 4);
                if (!(u >= 0 && u <= 1 && v >= 0 && v <= 1)) return false;
                minU = Math.min(minU, u);
                minV = Math.min(minV, v);
                maxU = Math.max(maxU, u);
                maxV = Math.max(maxV, v);
            }
            if (minU >= maxU || minV >= maxV) return false;
            int left = (int) (minU * width), right = (int) Math.ceil(maxU * width);
            int bottom = (int) Math.ceil(maxV * height);
            for (int row = (int) (minV * height); row < bottom; row++) {
                int first = visible.nextSetBit(row * width + left);
                if (first < 0) break;
                if (first < row * width + right) return false;
            }
            return true;
        }
    }

    /** Applies a fixed-function color to a model whose vertices have no color array. */
    public CapturedEntityGeometry withUniformColor(int color) {
        var tinted = vertices.clone();
        var output = ByteBuffer.wrap(tinted).order(ByteOrder.nativeOrder());
        for (int offset = 0; offset < tinted.length; offset += HardcodedVertex.STRIDE) output.putInt(offset + 32, color);
        return new CapturedEntityGeometry(tinted, topology);
    }

    /** Apply the current fixed-function UV transform without modifying a cached pose-independent mesh. */
    public CapturedEntityGeometry withTextureTransform(Matrix4fc matrix) {
        if (matrix.m03() != 0f || matrix.m13() != 0f || matrix.m33() != 1f) return null;
        var transformed = vertices.clone();
        var data = ByteBuffer.wrap(transformed).order(ByteOrder.nativeOrder());
        for (int offset = 24; offset < transformed.length; offset += HardcodedVertex.STRIDE) {
            float u = data.getFloat(offset), v = data.getFloat(offset + 4);
            float x = matrix.m00() * u + matrix.m10() * v + matrix.m30();
            float y = matrix.m01() * u + matrix.m11() * v + matrix.m31();
            if (!Float.isFinite(x) || !Float.isFinite(y)) return null;
            data.putFloat(offset, x).putFloat(offset + 4, y);
        }
        return new CapturedEntityGeometry(transformed, topology);
    }

    /** Reverses face winding order for negative-determinant mirrored poses (e.g., Backhand offhand). */
    public CapturedEntityGeometry withFlippedWinding() {
        var flipped = vertices.clone();
        int stride = HardcodedVertex.STRIDE;
        int faceVerts = topology.verticesPerFace();
        int faceBytes = faceVerts * stride;
        int swapA = stride;
        int swapB = (faceVerts - 1) * stride;
        for (int offset = 0; offset < flipped.length; offset += faceBytes) {
            System.arraycopy(vertices, offset + swapB, flipped, offset + swapA, stride);
            System.arraycopy(vertices, offset + swapA, flipped, offset + swapB, stride);
        }
        return new CapturedEntityGeometry(flipped, topology);
    }

    /**
     * Reconditions local vertex coordinates and normals when a negative-determinant pose
     * preserves standard CCW world-space winding (for example, Storage Drawers' flat 2D GUI
     * transform {@code glScalef(0.0625, 0.0625, -0.0001)}).
     *
     * <p>When pose column {@code axis} is scaled by {@code columnScale < 0} to produce a
     * right-handed, well-conditioned pose {@code L' = L * D_axis(columnScale)}, dividing
     * position coordinate {@code axis} by {@code columnScale} keeps world positions exact,
     * while mapping normals by {@code n'_axis = |columnScale| * n_axis} and
     * {@code n'_other = -n_other} aligns {@code (L')^-T * n'} with the outward world
     * geometric normal {@code -L^-T * n}.
     */
    public CapturedEntityGeometry withAxisReconditioned(int axis, float columnScale) {
        if (axis < 0 || axis > 2 || !(columnScale < 0f) || !Float.isFinite(columnScale)) {
            throw new IllegalArgumentException("Axis must be 0..2 and columnScale must be finite negative");
        }
        var transformed = vertices.clone();
        var data = ByteBuffer.wrap(transformed).order(ByteOrder.nativeOrder());
        float invScale = 1.0f / columnScale;
        float absScale = -columnScale;
        int posOff = axis * Float.BYTES;
        for (int offset = 0; offset < transformed.length; offset += HardcodedVertex.STRIDE) {
            float coord = data.getFloat(offset + posOff);
            if (coord != 0f) {
                float scaled = coord * invScale;
                data.putFloat(offset + posOff, scaled == 0f ? 0f : scaled);
            }
            float nx = data.getFloat(offset + 12);
            float ny = data.getFloat(offset + 16);
            float nz = data.getFloat(offset + 20);
            float rnx = axis == 0 ? nx * absScale : -nx;
            float rny = axis == 1 ? ny * absScale : -ny;
            float rnz = axis == 2 ? nz * absScale : -nz;
            float lenSq = rnx * rnx + rny * rny + rnz * rnz;
            if (lenSq > 1.0e-20f) {
                float invLen = 1.0f / (float) Math.sqrt(lenSq);
                rnx *= invLen;
                rny *= invLen;
                rnz *= invLen;
            }
            data.putFloat(offset + 12, rnx == 0f ? 0f : rnx);
            data.putFloat(offset + 16, rny == 0f ? 0f : rny);
            data.putFloat(offset + 20, rnz == 0f ? 0f : rnz);
        }
        return Arrays.equals(vertices, transformed) ? this : new CapturedEntityGeometry(transformed, topology);
    }

    /** Offsets every vertex along its unit normal to prevent BVH Z-fighting on GL_EQUAL glint overlays. */
    public CapturedEntityGeometry withNormalOffset(float offset) {
        if (offset == 0.0f || !Float.isFinite(offset) || vertices.length == 0) return this;
        var shifted = vertices.clone();
        var data = ByteBuffer.wrap(shifted).order(ByteOrder.nativeOrder());
        for (int base = 0; base < shifted.length; base += HardcodedVertex.STRIDE) {
            float nx = data.getFloat(base + 12);
            float ny = data.getFloat(base + 16);
            float nz = data.getFloat(base + 20);
            float lenSq = nx * nx + ny * ny + nz * nz;
            if (lenSq > 1.0e-12f) {
                float scale = offset / (float) Math.sqrt(lenSq);
                data.putFloat(base, data.getFloat(base) + nx * scale);
                data.putFloat(base + 4, data.getFloat(base + 4) + ny * scale);
                data.putFloat(base + 8, data.getFloat(base + 8) + nz * scale);
            }
        }
        return new CapturedEntityGeometry(shifted, topology);
    }

    /** Hashes the spatial plane and first-vertex normal of a single-quad mesh for coplanar overlay separation. */
    public long singleQuadPlaneKey() {
        if (topology != Topology.QUADS || vertices.length != 4 * HardcodedVertex.STRIDE) return 0L;
        var data = ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder());
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int v = 0; v < 4; v++) {
            int off = v * HardcodedVertex.STRIDE;
            float x = data.getFloat(off), y = data.getFloat(off + 4), z = data.getFloat(off + 8);
            if (x < minX) minX = x; if (x > maxX) maxX = x;
            if (y < minY) minY = y; if (y > maxY) maxY = y;
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
        }
        long h = 1469598103934665603L;
        h = (h ^ Math.round(minX * 1024f)) * 1099511628211L;
        h = (h ^ Math.round(minY * 1024f)) * 1099511628211L;
        h = (h ^ Math.round(minZ * 1024f)) * 1099511628211L;
        h = (h ^ Math.round(maxX * 1024f)) * 1099511628211L;
        h = (h ^ Math.round(maxY * 1024f)) * 1099511628211L;
        h = (h ^ Math.round(maxZ * 1024f)) * 1099511628211L;
        h = (h ^ Math.round(data.getFloat(12) * 64f)) * 1099511628211L;
        h = (h ^ Math.round(data.getFloat(16) * 64f)) * 1099511628211L;
        h = (h ^ Math.round(data.getFloat(20) * 64f)) * 1099511628211L;
        return h;
    }

    /** Computes the normalized world-space geometric normal {@code (L(v1-v0)) x (L(v2-v0))} of the first face. */
    public boolean firstFaceWorldNormal(Matrix4fc pose, float[] out) {
        if (vertices.length < 3 * HardcodedVertex.STRIDE || out == null || out.length < 3) return false;
        var data = ByteBuffer.wrap(vertices).order(ByteOrder.nativeOrder());
        int stride = HardcodedVertex.STRIDE;
        float x0 = data.getFloat(0), y0 = data.getFloat(4), z0 = data.getFloat(8);
        float e1x = data.getFloat(stride) - x0;
        float e1y = data.getFloat(stride + 4) - y0;
        float e1z = data.getFloat(stride + 8) - z0;
        float e2x = data.getFloat(stride * 2) - x0;
        float e2y = data.getFloat(stride * 2 + 4) - y0;
        float e2z = data.getFloat(stride * 2 + 8) - z0;
        float w1x = pose.m00() * e1x + pose.m10() * e1y + pose.m20() * e1z;
        float w1y = pose.m01() * e1x + pose.m11() * e1y + pose.m21() * e1z;
        float w1z = pose.m02() * e1x + pose.m12() * e1y + pose.m22() * e1z;
        float w2x = pose.m00() * e2x + pose.m10() * e2y + pose.m20() * e2z;
        float w2y = pose.m01() * e2x + pose.m11() * e2y + pose.m21() * e2z;
        float w2z = pose.m02() * e2x + pose.m12() * e2y + pose.m22() * e2z;
        float nx = w1y * w2z - w1z * w2y;
        float ny = w1z * w2x - w1x * w2z;
        float nz = w1x * w2y - w1y * w2x;
        float lenSq = nx * nx + ny * ny + nz * nz;
        if (!(lenSq > 1.0e-18f)) return false;
        float invLen = 1.0f / (float) Math.sqrt(lenSq);
        out[0] = nx * invLen;
        out[1] = ny * invLen;
        out[2] = nz * invLen;
        return true;
    }

    void write(ByteBuffer destination) { destination.put(vertices).flip(); }

    ByteBuffer vertexView() {
        return ByteBuffer.wrap(vertices).asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CapturedEntityGeometry geometry && topology == geometry.topology
                && hash == geometry.hash
                && Arrays.equals(vertices, geometry.vertices);
    }

    @Override
    public int hashCode() { return hash; }
}
