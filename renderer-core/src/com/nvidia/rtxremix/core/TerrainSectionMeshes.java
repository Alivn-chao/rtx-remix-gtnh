package com.nvidia.rtxremix.core;

import java.util.function.Consumer;

/** Native layers and host depth payloads published together for one resident section. */
public final class TerrainSectionMeshes<D, M> {
    final Layer<D> opaque;
    final Layer<D> leaves;
    final Layer<D> water;
    final M metadata;
    boolean solidLeaves;

    public TerrainSectionMeshes(Layer<D> opaque, Layer<D> leaves, Layer<D> water, M metadata) {
        this.opaque = opaque;
        this.leaves = leaves;
        this.water = water;
        this.metadata = metadata;
    }

    void retire(Consumer<D> releaseDepth) {
        SceneCleanup.runAll(
                () -> { if (opaque != null) opaque.retire(releaseDepth); },
                () -> { if (water != null) water.retire(releaseDepth); },
                () -> { if (leaves != null) leaves.retire(releaseDepth); });
    }

    void discard(Consumer<D> releaseDepth) {
        SceneCleanup.runAll(
                () -> { if (opaque != null) opaque.discard(releaseDepth); },
                () -> { if (water != null) water.discard(releaseDepth); },
                () -> { if (leaves != null) leaves.discard(releaseDepth); });
    }

    void releaseHostDepth(Consumer<D> releaseDepth) {
        SceneCleanup.runAll(
                () -> { if (opaque != null) opaque.releaseHostDepth(releaseDepth); },
                () -> { if (water != null) water.releaseHostDepth(releaseDepth); },
                () -> { if (leaves != null) leaves.releaseHostDepth(releaseDepth); });
    }

    public static final class Layer<D> {
        final RemixMeshStore.Mesh mesh;
        D depth;

        public Layer(RemixMeshStore.Mesh mesh, D depth) {
            this.mesh = mesh;
            this.depth = depth;
        }

        void retire(Consumer<D> releaseDepth) {
            mesh.retire();
            releaseHostDepth(releaseDepth);
        }

        /** Cancels an upload that failed before it could be published. */
        public void discard(Consumer<D> releaseDepth) {
            SceneCleanup.runAll(mesh::discard, () -> releaseHostDepth(releaseDepth));
        }

        void releaseHostDepth(Consumer<D> releaseDepth) {
            if (depth == null) return;
            releaseDepth.accept(depth);
            depth = null;
        }
    }
}
