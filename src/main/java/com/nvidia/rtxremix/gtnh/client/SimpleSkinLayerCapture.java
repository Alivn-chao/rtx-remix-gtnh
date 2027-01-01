package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.MeshUploader.Topology;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Caches transcoded 3D extruded skin-layer meshes compiled by SimpleSkinBackport
 * ({@code roadhog360.simpleskinbackport.client.SkinLayers}) keyed by their OpenGL display list ID.
 */
public final class SimpleSkinLayerCapture {
    private static final int FLOATS_PER_VERTEX = 8;
    private static final int FLOATS_PER_QUAD = FLOATS_PER_VERTEX * 4;
    private static final int MAX_CACHED_LISTS = 512;

    private static final Map<Integer, CapturedEntityGeometry> BY_DISPLAY_LIST =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Integer, CapturedEntityGeometry> eldest) {
                    return size() > MAX_CACHED_LISTS;
                }
            };

    private static Field verticesField;
    private static boolean verticesFieldFailed;
    private static CapturedEntityGeometry pendingGeometry;
    private static int capturedDraws;

    private SimpleSkinLayerCapture() {}

    public static void recordMesh(Object skinLayerMesh) {
        pendingGeometry = null;
        if (skinLayerMesh == null || verticesFieldFailed) return;
        try {
            Field field = verticesField;
            if (field == null) {
                field = skinLayerMesh.getClass().getDeclaredField("vertices");
                field.setAccessible(true);
                verticesField = field;
            }
            Object raw = field.get(skinLayerMesh);
            if (raw instanceof float[] vertices) {
                pendingGeometry = transcode(vertices);
            }
        } catch (RuntimeException | ReflectiveOperationException | LinkageError ignored) {
            verticesFieldFailed = true;
            pendingGeometry = null;
        }
    }

    public static void bindDisplayList(int displayList) {
        CapturedEntityGeometry geometry = pendingGeometry;
        pendingGeometry = null;
        if (displayList <= 0) return;
        if (geometry != null) {
            BY_DISPLAY_LIST.put(displayList, geometry);
        } else {
            BY_DISPLAY_LIST.remove(displayList);
        }
    }

    public static CapturedEntityGeometry lookup(int displayList) {
        return displayList > 0 ? BY_DISPLAY_LIST.get(displayList) : null;
    }

    public static void clear() {
        BY_DISPLAY_LIST.clear();
        pendingGeometry = null;
    }

    static void noteCapturedDraw() {
        capturedDraws++;
    }

    public static int capturedDraws() {
        return capturedDraws;
    }

    /**
     * Transcodes SimpleSkinBackport's 8-float quad vertex array
     * {@code (x, y, z, u, v, nx, ny, nz)} into native {@link HardcodedVertex} quads.
     */
    static CapturedEntityGeometry transcode(float[] vertices) {
        byte[] bytes = transcodeBytes(vertices);
        return bytes == null ? null : CapturedEntityGeometry.adopt(bytes, Topology.QUADS);
    }

    static byte[] transcodeBytes(float[] vertices) {
        if (vertices == null || vertices.length == 0 || vertices.length % FLOATS_PER_QUAD != 0) {
            return null;
        }
        int vertexCount = vertices.length / FLOATS_PER_VERTEX;
        if (vertexCount > CapturedEntityGeometry.MAX_VERTICES) return null;
        byte[] bytes = new byte[vertexCount * HardcodedVertex.STRIDE];
        ByteBuffer out = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        for (int vIdx = 0; vIdx < vertexCount; vIdx++) {
            int i = vIdx * FLOATS_PER_VERTEX;
            float x = vertices[i];
            float y = vertices[i + 1];
            float z = vertices[i + 2];
            float u = vertices[i + 3];
            float v = vertices[i + 4];
            float nx = vertices[i + 5];
            float ny = vertices[i + 6];
            float nz = vertices[i + 7];
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                    || !Float.isFinite(u) || !Float.isFinite(v)) {
                return null;
            }
            float lenSq = nx * nx + ny * ny + nz * nz;
            if (Float.isFinite(lenSq) && lenSq > 1.0e-12f) {
                float inv = 1.0f / (float) Math.sqrt(lenSq);
                nx *= inv;
                ny *= inv;
                nz *= inv;
            } else {
                nx = 0f;
                ny = 1f;
                nz = 0f;
            }
            int outOff = vIdx * HardcodedVertex.STRIDE;
            out.putFloat(outOff, x);
            out.putFloat(outOff + 4, y);
            out.putFloat(outOff + 8, z);
            out.putFloat(outOff + 12, nx);
            out.putFloat(outOff + 16, ny);
            out.putFloat(outOff + 20, nz);
            out.putFloat(outOff + 24, u);
            out.putFloat(outOff + 28, v);
            out.putInt(outOff + 32, -1);
        }
        return bytes;
    }
}
