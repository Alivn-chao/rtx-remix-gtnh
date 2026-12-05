package com.nvidia.rtxremix.core;

import java.util.function.Consumer;

/** Native layers and host depth payloads published together for one resident section. */
public final class TerrainSectionMeshes<D, M> {
    final Layer<D> opaque;
    final Layer<D> decal;
    final Layer<D> leaves;
    final Layer<D> water;
    final Layer<D> glass;
    final ClearGlass<D> clearGlass;
    private D translucentFallback;
    final M metadata;
    boolean solidLeaves;

    public TerrainSectionMeshes(Layer<D> opaque, Layer<D> leaves, Layer<D> water, M metadata) {
        this(opaque, leaves, water, null, metadata);
    }

    public TerrainSectionMeshes(Layer<D> opaque, Layer<D> leaves, Layer<D> water, D translucentFallback, M metadata) {
        this(opaque, leaves, water, null, translucentFallback, metadata);
    }

    public TerrainSectionMeshes(Layer<D> opaque, Layer<D> leaves, Layer<D> water, Layer<D> glass,
            D translucentFallback, M metadata) {
        this(opaque, leaves, water, glass, null, translucentFallback, metadata);
    }

    public TerrainSectionMeshes(Layer<D> opaque, Layer<D> leaves, Layer<D> water, Layer<D> glass,
            ClearGlass<D> clearGlass, D translucentFallback, M metadata) {
        this(opaque, null, leaves, water, glass, clearGlass, translucentFallback, metadata);
    }

    public TerrainSectionMeshes(Layer<D> opaque, Layer<D> decal, Layer<D> leaves, Layer<D> water, Layer<D> glass,
            ClearGlass<D> clearGlass, D translucentFallback, M metadata) {
        this.opaque = opaque;
        this.decal = decal;
        this.leaves = leaves;
        this.water = water;
        this.glass = glass;
        this.clearGlass = clearGlass;
        this.translucentFallback = translucentFallback;
        this.metadata = metadata;
    }

    D translucentFallback() { return translucentFallback; }

    void hideInstances() {
        if (opaque != null) opaque.mesh.hide();
        if (decal != null) decal.mesh.hide();
        if (leaves != null) leaves.mesh.hide();
        if (water != null) water.mesh.hide();
        if (glass != null) glass.mesh.hide();
        if (clearGlass != null) {
            clearGlass.cutout().mesh.hide();
            if (clearGlass.translucent() != null) clearGlass.translucent().mesh.hide();
        }
    }

    void retire(Consumer<D> releaseDepth) {
        SceneCleanup.runAll(
                () -> { if (opaque != null) opaque.retire(releaseDepth); },
                () -> { if (decal != null) decal.retire(releaseDepth); },
                () -> { if (water != null) water.retire(releaseDepth); },
                () -> { if (glass != null) glass.retire(releaseDepth); },
                () -> { if (clearGlass != null) clearGlass.forEach(layer -> layer.retire(releaseDepth)); },
                () -> { if (leaves != null) leaves.retire(releaseDepth); },
                () -> releaseTranslucentFallback(releaseDepth));
    }

    void discard(Consumer<D> releaseDepth) {
        SceneCleanup.runAll(
                () -> { if (opaque != null) opaque.discard(releaseDepth); },
                () -> { if (decal != null) decal.discard(releaseDepth); },
                () -> { if (water != null) water.discard(releaseDepth); },
                () -> { if (glass != null) glass.discard(releaseDepth); },
                () -> { if (clearGlass != null) clearGlass.forEach(layer -> layer.discard(releaseDepth)); },
                () -> { if (leaves != null) leaves.discard(releaseDepth); },
                () -> releaseTranslucentFallback(releaseDepth));
    }

    void releaseHostDepth(Consumer<D> releaseDepth) {
        SceneCleanup.runAll(
                () -> { if (opaque != null) opaque.releaseHostDepth(releaseDepth); },
                () -> { if (decal != null) decal.releaseHostDepth(releaseDepth); },
                () -> { if (water != null) water.releaseHostDepth(releaseDepth); },
                () -> { if (glass != null) glass.releaseHostDepth(releaseDepth); },
                () -> { if (clearGlass != null) clearGlass.forEach(layer -> layer.releaseHostDepth(releaseDepth)); },
                () -> { if (leaves != null) leaves.releaseHostDepth(releaseDepth); },
                () -> releaseTranslucentFallback(releaseDepth));
    }

    private void releaseTranslucentFallback(Consumer<D> releaseDepth) {
        if (translucentFallback == null) return;
        releaseDepth.accept(translucentFallback);
        translucentFallback = null;
    }

    public record ClearGlass<D>(Layer<D> cutout, Layer<D> translucent) {
        private void forEach(Consumer<Layer<D>> operation) {
            SceneCleanup.runAll(() -> operation.accept(cutout),
                    () -> { if (translucent != null) operation.accept(translucent); });
        }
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
