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

    /** Base-level coverage of a point-sampled, standalone cutout texture or item atlas. */
    public static final class CutoutCoverage {
        private static final int MAX_FACE_TEXEL_SIDE = 256;
        private static final float UV_EPS = 1.0e-5f;
        private static final int MAX_DEPTH_FLOATS = MAX_VERTICES * 6 * 9;

        private final int width, height;
        private final BitSet visible;
        // Binary rows cost a single bit per pixel. Keep exact bytes only on rows
        // with intermediate alpha or animated coverage, including on large atlases.
        private final byte[][] alpha;
        private BitSet varying;
        private int minAlpha = 255;

        public CutoutCoverage(ByteBuffer rgba, int width, int height) {
            if (width <= 0 || height <= 0 || width > rgba.remaining() / 4 / height) {
                throw new IllegalArgumentException("Incomplete RGBA texture");
            }
            this.width = width;
            this.height = height;
            visible = new BitSet(width * height);
            alpha = new byte[height][];
            int offset = rgba.position() + 3;
            for (int y = 0; y < height; y++) {
                boolean partial = false;
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    int a = rgba.get(offset + (row + x) * 4) & 255;
                    if (a != 0) visible.set(row + x);
                    if (a != 0 && a != 255) partial = true;
                    minAlpha = Math.min(minAlpha, a);
                }
                if (partial) {
                    byte[] exact = alpha[y] = new byte[width];
                    for (int x = 0; x < width; x++) exact[x] = rgba.get(offset + (row + x) * 4);
                }
            }
        }

        /** Called while building the atlas, before publishing any cached mesh.
         * Keep possibly visible colors, but only write depth shared by every frame.
         * Missing host frame bytes make that sprite uncertain, not the whole atlas. */
        public void includeFrame(int x, int y, int w, int h, int[] argb) {
            if (x < 0 || y < 0 || w <= 0 || h <= 0 || x > width - w || y > height - h) return;
            boolean unknown = argb == null || argb.length < w * h;
            for (int row = y; row < y + h; row++) {
                int start = row * width;
                for (int col = x; col < x + w; col++) {
                    int index = start + col;
                    int old = minimum(col, row);
                    int a = unknown ? 0 : argb[(row - y) * w + col - x] >>> 24;
                    if (!unknown && old == a) continue;
                    if (varying == null) varying = new BitSet();
                    varying.set(index);
                    if (alpha[row] == null) {
                        byte[] exact = alpha[row] = new byte[width];
                        for (int i = 0; i < width; i++) if (visible.get(start + i)) exact[i] = (byte) 255;
                    }
                    alpha[row][col] = (byte) Math.min(old, a);
                    minAlpha = Math.min(minAlpha, a);
                    if (unknown || a != 0) visible.set(index);
                }
            }
        }

        private int minimum(int x, int y) {
            byte[] row = alpha[y];
            if (row != null) return row[x] & 255;
            return visible.get(y * width + x) ? 255 : 0;
        }

        private boolean isOpaqueTexel(int x, int y, int alphaRef) {
            return minimum(x, y) > alphaRef;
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

        /** True when no texel inside the UV envelope passes {@code alpha > alphaRef}. */
        public boolean empty(CapturedEntityGeometry geometry, int alphaRef) {
            if (alphaRef <= 0) return empty(geometry);
            if (minAlpha > alphaRef) return false;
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
            int left = Math.max(0, Math.min(width - 1, (int) Math.floor(minU * width + UV_EPS)));
            int right = Math.max(left + 1, Math.min(width, (int) Math.ceil(maxU * width - UV_EPS)));
            int top = Math.max(0, Math.min(height - 1, (int) Math.floor(minV * height + UV_EPS)));
            int bottom = Math.max(top + 1, Math.min(height, (int) Math.ceil(maxV * height - UV_EPS)));
            for (int row = top; row < bottom; row++) {
                int start = row * width;
                for (int i = visible.nextSetBit(start + left); i >= 0 && i < start + right;
                        i = visible.nextSetBit(i + 1)) {
                    if (varying != null && varying.get(i)) return false;
                    if (minimum(i - start, row) > alphaRef) return false;
                }
            }
            return true;
        }

        /**
         * Returns true when any face of {@code geometry} covers at least one texel failing
         * {@code alpha > alphaRef} (or uses unverified out-of-range UVs on a texture containing holes).
         */
        public boolean hasTransparentHoles(CapturedEntityGeometry geometry, int alphaRef) {
            if (alphaRef < 0 || minAlpha > alphaRef) return false;
            var data = ByteBuffer.wrap(geometry.vertices).order(ByteOrder.nativeOrder());
            int faceVerts = geometry.topology.verticesPerFace();
            int faceBytes = faceVerts * HardcodedVertex.STRIDE;
            for (int face = 0; face < data.limit(); face += faceBytes) {
                float minU = 1, minV = 1, maxU = 0, maxV = 0;
                for (int v = 0; v < faceVerts; v++) {
                    int off = face + v * HardcodedVertex.STRIDE + 24;
                    float u = data.getFloat(off), w = data.getFloat(off + 4);
                    if (!(u >= 0 && u <= 1 && w >= 0 && w <= 1)) return true;
                    minU = Math.min(minU, u);
                    minV = Math.min(minV, w);
                    maxU = Math.max(maxU, u);
                    maxV = Math.max(maxV, w);
                }
                boolean constU = maxU - minU <= UV_EPS;
                boolean constV = maxV - minV <= UV_EPS;
                int left = constU
                        ? Math.max(0, Math.min(width - 1, (int) Math.floor(minU * width)))
                        : Math.max(0, Math.min(width - 1, (int) Math.floor(minU * width + UV_EPS)));
                int right = constU
                        ? left + 1
                        : Math.max(left + 1, Math.min(width, (int) Math.ceil(maxU * width - UV_EPS)));
                int top = constV
                        ? Math.max(0, Math.min(height - 1, (int) Math.floor(minV * height)))
                        : Math.max(0, Math.min(height - 1, (int) Math.floor(minV * height + UV_EPS)));
                int bottom = constV
                        ? top + 1
                        : Math.max(top + 1, Math.min(height, (int) Math.ceil(maxV * height - UV_EPS)));
                if (right - left > MAX_FACE_TEXEL_SIDE || bottom - top > MAX_FACE_TEXEL_SIDE) return true;
                for (int row = top; row < bottom; row++) {
                    for (int col = left; col < right; col++) {
                        if (!isOpaqueTexel(col, row, alphaRef)) return true;
                    }
                }
            }
            return false;
        }

        /**
         * Builds greedy-merged opaque-only triangle positions (in {@link MeshUploader.DepthWinding#REMIX}
         * order) for a partially transparent cutout quad mesh (including 2D faces and 1D extruded item
         * side slices) so the position-only host shape depth buffer matches hardware alpha-testing
         * without occluding inner geometry through transparent holes.
         *
         * @return packed {@code (x, y, z)} triangle positions, or {@code null} if exact cutout meshing is unsupported
         */
        public float[] buildOpaqueDepthPositions(CapturedEntityGeometry geometry, int alphaRef) {
            if (alphaRef < 0 || geometry.topology != Topology.QUADS) return null;
            var data = ByteBuffer.wrap(geometry.vertices).order(ByteOrder.nativeOrder());
            int stride = HardcodedVertex.STRIDE;
            int quadBytes = 4 * stride;
            float[] out = new float[Math.max(18, Math.min(4096, (data.limit() / quadBytes) * 36))];
            int used = 0;

            for (int base = 0; base < data.limit(); base += quadBytes) {
                float x0 = data.getFloat(base), y0 = data.getFloat(base + 4), z0 = data.getFloat(base + 8);
                float u0 = data.getFloat(base + 24), v0 = data.getFloat(base + 28);
                int o1 = base + stride;
                float x1 = data.getFloat(o1), y1 = data.getFloat(o1 + 4), z1 = data.getFloat(o1 + 8);
                float u1 = data.getFloat(o1 + 24), v1 = data.getFloat(o1 + 28);
                int o2 = base + 2 * stride;
                float x2 = data.getFloat(o2), y2 = data.getFloat(o2 + 4), z2 = data.getFloat(o2 + 8);
                float u2 = data.getFloat(o2 + 24), v2 = data.getFloat(o2 + 28);
                int o3 = base + 3 * stride;
                float x3 = data.getFloat(o3), y3 = data.getFloat(o3 + 4), z3 = data.getFloat(o3 + 8);
                float u3 = data.getFloat(o3 + 24), v3 = data.getFloat(o3 + 28);

                if (!(u0 >= 0 && u0 <= 1 && v0 >= 0 && v0 <= 1
                        && u1 >= 0 && u1 <= 1 && v1 >= 0 && v1 <= 1
                        && u2 >= 0 && u2 <= 1 && v2 >= 0 && v2 <= 1
                        && u3 >= 0 && u3 <= 1 && v3 >= 0 && v3 <= 1)) {
                    return null;
                }
                float du1 = u1 - u0, dv1 = v1 - v0;
                float du2 = u3 - u0, dv2 = v3 - v0;
                if (Math.abs((u2 - u0) - (du1 + du2)) > 1.0e-3f
                        || Math.abs((v2 - v0) - (dv1 + dv2)) > 1.0e-3f) {
                    return null;
                }
                boolean zeroDu1 = Math.abs(du1) <= UV_EPS;
                boolean zeroDv1 = Math.abs(dv1) <= UV_EPS;
                boolean zeroDu2 = Math.abs(du2) <= UV_EPS;
                boolean zeroDv2 = Math.abs(dv2) <= UV_EPS;

                // 0D: single-texel quad (all 4 corners at one point)
                if (zeroDu1 && zeroDv1 && zeroDu2 && zeroDv2) {
                    int tx = Math.max(0, Math.min(width - 1, (int) Math.floor(u0 * width)));
                    int ty = Math.max(0, Math.min(height - 1, (int) Math.floor(v0 * height)));
                    if (isOpaqueTexel(tx, ty, alphaRef)) {
                        if (used + 18 > MAX_DEPTH_FLOATS) return null;
                        out = ensureCapacity(out, used + 18);
                        used = appendRemixQuad(out, used, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3);
                    }
                    continue;
                }

                // 1D: constant-U or constant-V strip quad (e.g. extruded Item2D side slices)
                if ((zeroDu1 && zeroDu2) || (zeroDv1 && zeroDv2)) {
                    boolean alongU = zeroDv1 && zeroDv2;
                    boolean alongS;
                    float spanStart, spanDelta;
                    if (alongU) {
                        if (!zeroDu1 && zeroDu2) { alongS = true; spanStart = u0; spanDelta = du1; }
                        else if (zeroDu1 && !zeroDu2) { alongS = false; spanStart = u0; spanDelta = du2; }
                        else return null;
                    } else {
                        if (!zeroDv1 && zeroDv2) { alongS = true; spanStart = v0; spanDelta = dv1; }
                        else if (zeroDv1 && !zeroDv2) { alongS = false; spanStart = v0; spanDelta = dv2; }
                        else return null;
                    }
                    int fixedIdx = alongU
                            ? Math.max(0, Math.min(height - 1, (int) Math.floor(v0 * height)))
                            : Math.max(0, Math.min(width - 1, (int) Math.floor(u0 * width)));
                    int dim = alongU ? width : height;
                    float minC = Math.min(spanStart, spanStart + spanDelta);
                    float maxC = Math.max(spanStart, spanStart + spanDelta);
                    int lo = Math.max(0, Math.min(dim - 1, (int) Math.floor(minC * dim + UV_EPS)));
                    int hi = Math.max(lo + 1, Math.min(dim, (int) Math.ceil(maxC * dim - UV_EPS)));
                    if (hi - lo > MAX_FACE_TEXEL_SIDE) return null;
                    float invDim = 1.0f / dim;
                    int runStart = -1;
                    for (int k = lo; k <= hi; k++) {
                        boolean op = k < hi && (alongU
                                ? isOpaqueTexel(k, fixedIdx, alphaRef)
                                : isOpaqueTexel(fixedIdx, k, alphaRef));
                        if (op) {
                            if (runStart < 0) runStart = k;
                        } else if (runStart >= 0) {
                            float ca = runStart * invDim;
                            float cb = k * invDim;
                            float pa = (ca - spanStart) / spanDelta;
                            float pb = (cb - spanStart) / spanDelta;
                            float p0 = clamp01(Math.min(pa, pb));
                            float p1 = clamp01(Math.max(pa, pb));
                            runStart = -1;
                            if (!(p1 > p0)) continue;
                            float s0 = alongS ? p0 : 0f, s1 = alongS ? p1 : 1f;
                            float t0 = alongS ? 0f : p0, t1 = alongS ? 1f : p1;
                            if (used + 18 > MAX_DEPTH_FLOATS) return null;
                            out = ensureCapacity(out, used + 18);
                            used = appendBilerpSubQuad(out, used, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                                    s0, s1, t0, t1);
                        }
                    }
                    continue;
                }

                // 2D: rectilinear UV quad
                boolean normalAxis = zeroDv1 && zeroDu2 && !zeroDu1 && !zeroDv2;
                boolean rotatedAxis = !normalAxis && zeroDu1 && zeroDv2 && !zeroDv1 && !zeroDu2;
                if (!normalAxis && !rotatedAxis) return null;

                float minU = Math.min(Math.min(u0, u1), Math.min(u2, u3));
                float maxU = Math.max(Math.max(u0, u1), Math.max(u2, u3));
                float minV = Math.min(Math.min(v0, v1), Math.min(v2, v3));
                float maxV = Math.max(Math.max(v0, v1), Math.max(v2, v3));
                int left = Math.max(0, Math.min(width - 1, (int) Math.floor(minU * width + UV_EPS)));
                int right = Math.max(left + 1, Math.min(width, (int) Math.ceil(maxU * width - UV_EPS)));
                int top = Math.max(0, Math.min(height - 1, (int) Math.floor(minV * height + UV_EPS)));
                int bottom = Math.max(top + 1, Math.min(height, (int) Math.ceil(maxV * height - UV_EPS)));
                int cols = right - left;
                int rows = bottom - top;
                if (cols > MAX_FACE_TEXEL_SIDE || rows > MAX_FACE_TEXEL_SIDE) return null;
                boolean[] opaque = new boolean[rows * cols];
                int opaqueCount = 0;
                for (int r = 0; r < rows; r++) {
                    int dstRow = r * cols;
                    for (int c = 0; c < cols; c++) {
                        if (isOpaqueTexel(left + c, top + r, alphaRef)) {
                            opaque[dstRow + c] = true;
                            opaqueCount++;
                        }
                    }
                }
                if (opaqueCount == 0) continue;
                if (opaqueCount == rows * cols) {
                    if (used + 18 > MAX_DEPTH_FLOATS) return null;
                    out = ensureCapacity(out, used + 18);
                    used = appendRemixQuad(out, used, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3);
                    continue;
                }
                float invW = 1.0f / width;
                float invH = 1.0f / height;
                for (int r = 0; r < rows; r++) {
                    int dstRow = r * cols;
                    for (int c = 0; c < cols; c++) {
                        if (!opaque[dstRow + c]) continue;
                        int c1 = c + 1;
                        while (c1 < cols && opaque[dstRow + c1]) c1++;
                        int r1 = r + 1;
                        outer:
                        while (r1 < rows) {
                            int nextRow = r1 * cols;
                            for (int cc = c; cc < c1; cc++) {
                                if (!opaque[nextRow + cc]) break outer;
                            }
                            r1++;
                        }
                        for (int rr = r; rr < r1; rr++) {
                            int clearRow = rr * cols;
                            for (int cc = c; cc < c1; cc++) opaque[clearRow + cc] = false;
                        }
                        float ru0 = (left + c) * invW;
                        float ru1 = (left + c1) * invW;
                        float rv0 = (top + r) * invH;
                        float rv1 = (top + r1) * invH;
                        float sa, sb, ta, tb;
                        if (normalAxis) {
                            sa = (ru0 - u0) / du1;
                            sb = (ru1 - u0) / du1;
                            ta = (rv0 - v0) / dv2;
                            tb = (rv1 - v0) / dv2;
                        } else {
                            sa = (rv0 - v0) / dv1;
                            sb = (rv1 - v0) / dv1;
                            ta = (ru0 - u0) / du2;
                            tb = (ru1 - u0) / du2;
                        }
                        float s0 = clamp01(Math.min(sa, sb));
                        float s1 = clamp01(Math.max(sa, sb));
                        float t0 = clamp01(Math.min(ta, tb));
                        float t1 = clamp01(Math.max(ta, tb));
                        if (!(s1 > s0 && t1 > t0)) continue;
                        if (used + 18 > MAX_DEPTH_FLOATS) return null;
                        out = ensureCapacity(out, used + 18);
                        used = appendBilerpSubQuad(out, used, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                                s0, s1, t0, t1);
                    }
                }
            }
            return used == out.length ? out : Arrays.copyOf(out, used);
        }

        private static int appendBilerpSubQuad(float[] out, int used,
                float x0, float y0, float z0, float x1, float y1, float z1,
                float x2, float y2, float z2, float x3, float y3, float z3,
                float s0, float s1, float t0, float t1) {
            float q0x = bilerp(x0, x1, x2, x3, s0, t0);
            float q0y = bilerp(y0, y1, y2, y3, s0, t0);
            float q0z = bilerp(z0, z1, z2, z3, s0, t0);
            float q1x = bilerp(x0, x1, x2, x3, s1, t0);
            float q1y = bilerp(y0, y1, y2, y3, s1, t0);
            float q1z = bilerp(z0, z1, z2, z3, s1, t0);
            float q2x = bilerp(x0, x1, x2, x3, s1, t1);
            float q2y = bilerp(y0, y1, y2, y3, s1, t1);
            float q2z = bilerp(z0, z1, z2, z3, s1, t1);
            float q3x = bilerp(x0, x1, x2, x3, s0, t1);
            float q3y = bilerp(y0, y1, y2, y3, s0, t1);
            float q3z = bilerp(z0, z1, z2, z3, s0, t1);
            return appendRemixQuad(out, used, q0x, q0y, q0z, q1x, q1y, q1z, q2x, q2y, q2z, q3x, q3y, q3z);
        }

        private static float clamp01(float v) {
            return v < 0f ? 0f : (v > 1f ? 1f : v);
        }

        private static float bilerp(float p0, float p1, float p2, float p3, float s, float t) {
            float a = p0 + (p1 - p0) * s;
            float b = p3 + (p2 - p3) * s;
            return a + (b - a) * t;
        }

        private static float[] ensureCapacity(float[] buf, int needed) {
            if (needed <= buf.length) return buf;
            return Arrays.copyOf(buf, Math.max(needed, buf.length * 2));
        }

        private static int appendRemixQuad(float[] out, int idx,
                float x0, float y0, float z0, float x1, float y1, float z1,
                float x2, float y2, float z2, float x3, float y3, float z3) {
            // Matches QuadIndexBuffer + MeshUploader.DepthWinding.REMIX: (0, 2, 1) and (2, 0, 3).
            out[idx] = x0; out[idx + 1] = y0; out[idx + 2] = z0;
            out[idx + 3] = x2; out[idx + 4] = y2; out[idx + 5] = z2;
            out[idx + 6] = x1; out[idx + 7] = y1; out[idx + 8] = z1;
            out[idx + 9] = x2; out[idx + 10] = y2; out[idx + 11] = z2;
            out[idx + 12] = x0; out[idx + 13] = y0; out[idx + 14] = z0;
            out[idx + 15] = x3; out[idx + 16] = y3; out[idx + 17] = z3;
            return idx + 18;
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
