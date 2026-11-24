package com.nvidia.rtxremix.core;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Owns a render-thread scratch buffer for meshes that use consecutive quad vertices. */
@Lwjgl3Aware
public final class QuadIndexBuffer implements AutoCloseable {
    private ByteBuffer indices;

    public static int indexCount(int vertices) { return vertices / 4 * 6; }

    /** Must run before borrowing any prefixes for an upload. Growing invalidates all previous views. */
    public void reserve(int vertices) {
        int bytes = indexCount(vertices) * Integer.BYTES;
        if (bytes == 0 || (indices != null && indices.capacity() >= bytes)) return;

        int capacity = indices == null ? bytes : Math.max(bytes, indices.capacity() * 2);
        var expanded = MemoryUtil.memAlloc(capacity).order(ByteOrder.nativeOrder());
        writeIndexOrder(expanded);
        MemoryUtil.memFree(indices);
        indices = expanded;
    }

    public ByteBuffer prefix(int vertices) {
        int bytes = indexCount(vertices) * Integer.BYTES;
        return indices.slice(0, bytes).asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }

    static void writeIndexOrder(ByteBuffer output) {
        int base = 0;
        while (output.hasRemaining()) {
            // Minecraft's quads are counter-clockwise. Remix's front faces are clockwise.
            output.putInt(base).putInt(base + 2).putInt(base + 1)
                    .putInt(base + 2).putInt(base).putInt(base + 3);
            base += 4;
        }
        output.flip();
    }

    @Override
    public void close() {
        MemoryUtil.memFree(indices);
        indices = null;
    }
}
