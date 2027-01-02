package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

final class SimpleSkinLayerCaptureTest {
    @Test
    void transcodesEightFloatSkinLayerQuadsIntoNormalizedHardcodedVertices() {
        float[] quad = new float[] {
                0f, 0f, 0f, 0.5f, 0.125f, 0f, 0f, 2f,
                1f, 0f, 0f, 0.625f, 0.125f, 0f, 0f, 2f,
                1f, 1f, 0f, 0.625f, 0.25f, 0f, 0f, 2f,
                0f, 1f, 0f, 0.5f, 0.25f, 0f, 0f, 2f
        };
        var geometry = SimpleSkinLayerCapture.transcode(quad);
        assertNotNull(geometry);
        assertEquals(4, geometry.vertexCount());

        byte[] raw = SimpleSkinLayerCapture.transcodeBytes(quad);
        assertNotNull(raw);
        var out = ByteBuffer.wrap(raw).order(ByteOrder.nativeOrder());
        assertEquals(1f, out.getFloat(HardcodedVertex.STRIDE), 1e-6f);
        assertEquals(0f, out.getFloat(12), 1e-6f);
        assertEquals(0f, out.getFloat(16), 1e-6f);
        assertEquals(1f, out.getFloat(20), 1e-6f);
        assertEquals(0.5f, out.getFloat(24), 1e-6f);
        assertEquals(0.125f, out.getFloat(28), 1e-6f);
        assertEquals(-1, out.getInt(32));
    }

    @Test
    void rejectsMalformedOrNonFiniteSkinLayerVertices() {
        assertNull(SimpleSkinLayerCapture.transcode(null));
        assertNull(SimpleSkinLayerCapture.transcode(new float[0]));
        assertNull(SimpleSkinLayerCapture.transcode(new float[24])); // only 3 vertices
        float[] nanQuad = new float[32];
        nanQuad[0] = Float.NaN;
        assertNull(SimpleSkinLayerCapture.transcode(nanQuad));
    }

    @Test
    void cachesAndClearsBoundDisplayLists() {
        SimpleSkinLayerCapture.clear();
        try {
            var fakeMesh = new Object() {
                @SuppressWarnings("unused")
                final float[] vertices = new float[] {
                        0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f,
                        1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f,
                        1f, 0f, 1f, 1f, 1f, 0f, 1f, 0f,
                        0f, 0f, 1f, 0f, 1f, 0f, 1f, 0f
                };
            };
            SimpleSkinLayerCapture.recordMesh(fakeMesh);
            SimpleSkinLayerCapture.bindDisplayList(42);
            var cached = SimpleSkinLayerCapture.lookup(42);
            assertNotNull(cached);
            assertEquals(4, cached.vertexCount());
            SimpleSkinLayerCapture.clear();
            assertNull(SimpleSkinLayerCapture.lookup(42));
        } finally {
            SimpleSkinLayerCapture.clear();
        }
    }
}
