package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.function.ToLongFunction;

/** Owns native materials and their mesh references on the render thread. */
public final class RemixMaterialStore {
    private final ToLongFunction<MaterialInfo> createMaterial;
    private final LongConsumer destroyMaterial;
    private final Set<Material> live = new LinkedHashSet<>();

    RemixMaterialStore(ToLongFunction<MaterialInfo> createMaterial, LongConsumer destroyMaterial) {
        this.createMaterial = createMaterial;
        this.destroyMaterial = destroyMaterial;
    }

    RemixMaterialStore separateScope() {
        return new RemixMaterialStore(createMaterial, destroyMaterial);
    }

    public Material create(MaterialInfo description) {
        var material = new Material(createMaterial.applyAsLong(description));
        live.add(material);
        return material;
    }

    long handleOf(Material material) {
        if (!live.contains(material)) throw new IllegalArgumentException("Material is outside this scene");
        return material.handle;
    }

    void clear() {
        SceneCleanup.runAll(live.stream()
                .map(material -> (Runnable) material::close).toArray(Runnable[]::new));
    }

    public final class Material implements AutoCloseable {
        private final long handle;
        private int references;

        private Material(long handle) { this.handle = handle; }

        void retain() { references++; }
        void release() { references--; }

        @Override
        public void close() {
            if (!live.contains(this)) return;
            if (references != 0) throw new IllegalStateException("Material is still referenced by scene meshes");
            destroyMaterial.accept(handle);
            live.remove(this);
        }
    }
}
