package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class Item2DMeshBuilderTest {
    @Test
    void buildsExpectedQuadCountAndCachesIdenticalItems() {
        var builder = new Item2DMeshBuilder();
        var sword = builder.getOrBuild(0.125f, 0.25f, 0.0625f, 0.3125f, 16, 16, 0.0625f);
        assertNotNull(sword);
        // 2 front/back faces + 2*16 left/right + 2*16 top/bottom = 66 quads = 264 vertices
        assertEquals(66 * 4, sword.vertexCount());
        assertSame(sword, builder.getOrBuild(0.125f, 0.25f, 0.0625f, 0.3125f, 16, 16, 0.0625f));

        // Verify front face normal (+Z) and back face normal (-Z)
        var bytes = Item2DMeshBuilder.buildBytes(0.125f, 0.25f, 0.0625f, 0.3125f, 16, 16, 0.0625f);
        var buf = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        assertEquals(1f, buf.getFloat(20), 1e-5f);
        assertEquals(-1f, buf.getFloat(4 * HardcodedVertex.STRIDE + 20), 1e-5f);
        assertEquals(-0.0625f, buf.getFloat(4 * HardcodedVertex.STRIDE + 8), 1e-5f);
    }

    @Test
    void clampsHighResolutionIconsToStayWithinEntityVertexBudget() {
        var builder = new Item2DMeshBuilder();
        var hdIcon = builder.getOrBuild(1f, 0f, 0f, 1f, 256, 256, 0.0625f);
        assertNotNull(hdIcon);
        int expectedQuads = 2 + 4 * Item2DMeshBuilder.MAX_SLICE_SUBDIVISION;
        assertEquals(expectedQuads * 4, hdIcon.vertexCount());
        assertTrue(hdIcon.vertexCount() <= com.nvidia.rtxremix.core.CapturedEntityGeometry.MAX_VERTICES);
    }

    @Test
    void rejectsNonFiniteOrZeroDimensionInputs() {
        var builder = new Item2DMeshBuilder();
        assertNull(builder.getOrBuild(Float.NaN, 0f, 1f, 1f, 16, 16, 0.0625f));
        assertNull(builder.getOrBuild(0f, 0f, 1f, 1f, 0, 16, 0.0625f));
    }
}
