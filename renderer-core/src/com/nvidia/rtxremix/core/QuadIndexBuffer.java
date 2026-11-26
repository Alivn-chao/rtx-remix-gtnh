package com.nvidia.rtxremix.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** Owns a render-thread scratch buffer for meshes that use consecutive quad vertices. */
public final class QuadIndexBuffer implements AutoCloseable {
    private final IntFunction<ByteBuffer> allocate;
    private final Consumer<ByteBuffer> free;
    private ByteBuffer indices;

    public QuadIndexBuffer(IntFunction<ByteBuffer> allocate, Consumer<ByteBuffer> free) {
        this.allocate = allocate;
        this.free = free;
    }

    public static int indexCount(int vertices) { return vertices / 4 * 6; }

    /** Must run before borrowing any prefixes for an upload. Growing invalidates all previous views. */
    public void reserve(int vertices) {
        int bytes = indexCount(vertices) * Integer.BYTES;
        if (bytes == 0 || (indices != null && indices.capacity() >= bytes)) return;

        int capacity = indices == null ? bytes : Math.max(bytes, indices.capacity() * 2);
        var expanded = allocate.apply(capacity).order(ByteOrder.nativeOrder());
        writeIndexOrder(expanded);
        if (indices != null) free.accept(indices);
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
        if (indices != null) free.accept(indices);
        indices = null;
    }
}
