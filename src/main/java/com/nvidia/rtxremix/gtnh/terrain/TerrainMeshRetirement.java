package com.nvidia.rtxremix.gtnh.terrain;

import java.util.ArrayDeque;
import java.util.function.LongConsumer;

/** Holds detached meshes through the next native frame boundary. Render thread only. */
final class TerrainMeshRetirement {
    private static final long MAX_PENDING_BYTES = 128L * 1024 * 1024;
    private static final int RELEASES_PER_FRAME = 16;

    private final LongConsumer destroyMesh;
    private final ArrayDeque<RetiredMesh> meshes = new ArrayDeque<>();
    private long presentedFrames;
    private long bytes;

    TerrainMeshRetirement(LongConsumer destroyMesh) {
        this.destroyMesh = destroyMesh;
    }

    void retire(long handle, long meshBytes) {
        meshes.addLast(new RetiredMesh(handle, meshBytes, presentedFrames + 1));
        bytes += meshBytes;
    }

    void framePresented() { presentedFrames++; }

    boolean needsFrame() {
        var last = meshes.peekLast();
        return last != null && last.eligibleFrame() > presentedFrames;
    }

    boolean hasUploadBudget() { return bytes < MAX_PENDING_BYTES; }

    int size() { return meshes.size(); }

    void releaseReady() {
        for (int i = 0; i < RELEASES_PER_FRAME; i++) {
            var mesh = meshes.peekFirst();
            if (mesh == null || mesh.eligibleFrame() > presentedFrames) return;
            releaseFirst(mesh);
        }
    }

    void releaseAll() {
        while (!meshes.isEmpty()) releaseFirst(meshes.getFirst());
    }

    private void releaseFirst(RetiredMesh mesh) {
        destroyMesh.accept(mesh.handle());
        meshes.removeFirst();
        bytes -= mesh.bytes();
    }

    private record RetiredMesh(long handle, long bytes, long eligibleFrame) {}
}
