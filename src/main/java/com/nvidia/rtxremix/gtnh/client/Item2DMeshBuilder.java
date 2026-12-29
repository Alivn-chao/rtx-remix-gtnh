package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader.Topology;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds and caches deterministic extruded 2D-item geometry matching MC 1.7.10
 * {@code ItemRenderer.renderItemIn2D} so held tools/items are captured reliably
 * even when Angelica's {@code ItemRenderListManager} replays a cached VBO
 * instead of invoking {@code Tessellator.draw()}.
 */
final class Item2DMeshBuilder {
    static final int MAX_SLICE_SUBDIVISION = 64;
    static final float LAYER_OFFSET = 0.0005f;
    static final int MAX_LAYER_INDEX = 16;
    private static final int CACHE_CAPACITY = 128;

    private final Map<Key, CapturedEntityGeometry> cache = new LinkedHashMap<>(CACHE_CAPACITY, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, CapturedEntityGeometry> eldest) {
            return size() > CACHE_CAPACITY;
        }
    };

    CapturedEntityGeometry getOrBuild(float u1, float v1, float u2, float v2,
            int iconWidth, int iconHeight, float thickness) {
        return getOrBuild(u1, v1, u2, v2, iconWidth, iconHeight, thickness, 0);
    }

    CapturedEntityGeometry getOrBuild(float u1, float v1, float u2, float v2,
            int iconWidth, int iconHeight, float thickness, int layerIndex) {
        if (!Float.isFinite(u1) || !Float.isFinite(v1) || !Float.isFinite(u2) || !Float.isFinite(v2)
                || !Float.isFinite(thickness) || iconWidth <= 0 || iconHeight <= 0) {
            return null;
        }
        int stepsX = Math.min(iconWidth, MAX_SLICE_SUBDIVISION);
        int stepsY = Math.min(iconHeight, MAX_SLICE_SUBDIVISION);
        int clampedLayer = Math.max(0, Math.min(MAX_LAYER_INDEX, layerIndex));
        var key = new Key(Float.floatToIntBits(u1), Float.floatToIntBits(v1),
                Float.floatToIntBits(u2), Float.floatToIntBits(v2),
                stepsX, stepsY, Float.floatToIntBits(thickness), clampedLayer);
        var existing = cache.get(key);
        if (existing != null) return existing;
        var built = build(u1, v1, u2, v2, stepsX, stepsY, thickness, clampedLayer);
        cache.put(key, built);
        return built;
    }

    void clear() { cache.clear(); }

    /** Builds the exact front, back, and extruded side quads of {@code ItemRenderer.renderItemIn2D}. */
    static CapturedEntityGeometry build(float u1, float v1, float u2, float v2,
            int stepsX, int stepsY, float thickness) {
        return build(u1, v1, u2, v2, stepsX, stepsY, thickness, 0);
    }

    static CapturedEntityGeometry build(float u1, float v1, float u2, float v2,
            int stepsX, int stepsY, float thickness, int layerIndex) {
        return CapturedEntityGeometry.adopt(buildBytes(u1, v1, u2, v2, stepsX, stepsY, thickness, layerIndex),
                Topology.QUADS);
    }

    static byte[] buildBytes(float u1, float v1, float u2, float v2,
            int stepsX, int stepsY, float thickness) {
        return buildBytes(u1, v1, u2, v2, stepsX, stepsY, thickness, 0);
    }

    static byte[] buildBytes(float u1, float v1, float u2, float v2,
            int stepsX, int stepsY, float thickness, int layerIndex) {
        int quadCount = 2 + 2 * stepsX + 2 * stepsY;
        int vertexCount = quadCount * 4;
        byte[] bytes = new byte[vertexCount * HardcodedVertex.STRIDE];
        ByteBuffer out = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        int cursor = 0;

        // Inflate subsequent coplanar renderItemIn2D passes (e.g. GT Prospector/tools & multi-pass items)
        // outward along each face normal so later layers stay strictly in front in RTX BVH traversal.
        float inflate = Math.max(0, Math.min(MAX_LAYER_INDEX, layerIndex)) * LAYER_OFFSET;
        float zFront = inflate;
        float zBack = -thickness - inflate;

        // Front face (z = +inflate, normal = +Z)
        cursor = putQuad(out, cursor,
                0f, 0f, zFront, u1, v2,
                1f, 0f, zFront, u2, v2,
                1f, 1f, zFront, u2, v1,
                0f, 1f, zFront, u1, v1,
                0f, 0f, 1f);

        // Back face (z = -thickness - inflate, normal = -Z)
        cursor = putQuad(out, cursor,
                0f, 1f, zBack, u1, v1,
                1f, 1f, zBack, u2, v1,
                1f, 0f, zBack, u2, v2,
                0f, 0f, zBack, u1, v2,
                0f, 0f, -1f);

        float halfTexelU = 0.5f * (u1 - u2) / stepsX;
        float halfTexelV = 0.5f * (v2 - v1) / stepsY;

        // Left-facing side slices (normal = -X)
        for (int k = 0; k < stepsX; k++) {
            float x = (float) k / stepsX;
            float u = u1 + (u2 - u1) * x - halfTexelU;
            float xOut = x - inflate;
            cursor = putQuad(out, cursor,
                    xOut, 0f, zBack, u, v2,
                    xOut, 0f, zFront, u, v2,
                    xOut, 1f, zFront, u, v1,
                    xOut, 1f, zBack, u, v1,
                    -1f, 0f, 0f);
        }

        // Right-facing side slices (normal = +X)
        for (int k = 0; k < stepsX; k++) {
            float x = (float) k / stepsX;
            float u = u1 + (u2 - u1) * x - halfTexelU;
            float xNext = x + 1f / stepsX + inflate;
            cursor = putQuad(out, cursor,
                    xNext, 1f, zBack, u, v1,
                    xNext, 1f, zFront, u, v1,
                    xNext, 0f, zFront, u, v2,
                    xNext, 0f, zBack, u, v2,
                    1f, 0f, 0f);
        }

        // Top-facing side slices (normal = +Y)
        for (int k = 0; k < stepsY; k++) {
            float y = (float) k / stepsY;
            float v = v2 + (v1 - v2) * y - halfTexelV;
            float yNext = y + 1f / stepsY + inflate;
            cursor = putQuad(out, cursor,
                    0f, yNext, zFront, u1, v,
                    1f, yNext, zFront, u2, v,
                    1f, yNext, zBack, u2, v,
                    0f, yNext, zBack, u1, v,
                    0f, 1f, 0f);
        }

        // Bottom-facing side slices (normal = -Y)
        for (int k = 0; k < stepsY; k++) {
            float y = (float) k / stepsY;
            float v = v2 + (v1 - v2) * y - halfTexelV;
            float yOut = y - inflate;
            putQuad(out, cursor,
                    1f, yOut, zFront, u2, v,
                    0f, yOut, zFront, u1, v,
                    0f, yOut, zBack, u1, v,
                    1f, yOut, zBack, u2, v,
                    0f, -1f, 0f);
            cursor += 4 * HardcodedVertex.STRIDE;
        }

        return bytes;
    }

    private static int putQuad(ByteBuffer out, int offset,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            float nx, float ny, float nz) {
        putVertex(out, offset, x0, y0, z0, nx, ny, nz, u0, v0);
        putVertex(out, offset + HardcodedVertex.STRIDE, x1, y1, z1, nx, ny, nz, u1, v1);
        putVertex(out, offset + HardcodedVertex.STRIDE * 2, x2, y2, z2, nx, ny, nz, u2, v2);
        putVertex(out, offset + HardcodedVertex.STRIDE * 3, x3, y3, z3, nx, ny, nz, u3, v3);
        return offset + HardcodedVertex.STRIDE * 4;
    }

    private static void putVertex(ByteBuffer out, int offset,
            float x, float y, float z, float nx, float ny, float nz, float u, float v) {
        out.putFloat(offset, x);
        out.putFloat(offset + 4, y);
        out.putFloat(offset + 8, z);
        out.putFloat(offset + 12, nx);
        out.putFloat(offset + 16, ny);
        out.putFloat(offset + 20, nz);
        out.putFloat(offset + 24, u);
        out.putFloat(offset + 28, v);
        out.putInt(offset + 32, 0xFFFFFFFF);
    }

    private record Key(int u1, int v1, int u2, int v2, int stepsX, int stepsY, int thickness, int layerIndex) {}
}
