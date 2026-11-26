package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class QuadIndexBufferTest {
    @Test
    void writesClockwiseTrianglesAndEachWholeQuadIsAValidPrefix() {
        int count = QuadIndexBuffer.indexCount(8);
        var buffer = ByteBuffer.allocate(count * Integer.BYTES).order(ByteOrder.nativeOrder());
        QuadIndexBuffer.writeIndexOrder(buffer);
        int[] indices = new int[count];
        buffer.asIntBuffer().get(indices);
        assertArrayEquals(new int[] {0, 2, 1, 2, 0, 3, 4, 6, 5, 6, 4, 7}, indices);

        int firstQuad = QuadIndexBuffer.indexCount(4);
        var prefix = buffer.slice(0, firstQuad * Integer.BYTES).order(ByteOrder.nativeOrder());
        int[] prefixIndices = new int[firstQuad];
        prefix.asIntBuffer().get(prefixIndices);
        assertArrayEquals(new int[] {0, 2, 1, 2, 0, 3}, prefixIndices);
    }
}
