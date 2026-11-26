package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.core.RemixTextureStore.Texture;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.function.ToLongFunction;

/** Owns native materials and their mesh references on the render thread. */
public final class RemixMaterialStore {
    private final ToLongFunction<MaterialInfo> createMaterial;
    private final LongConsumer destroyMaterial;
    private final RemixTextureStore textures;
    private final Set<Material> live = new LinkedHashSet<>();

    RemixMaterialStore(ToLongFunction<MaterialInfo> createMaterial, LongConsumer destroyMaterial) {
        this(createMaterial, destroyMaterial, null);
    }

    RemixMaterialStore(RemixAPI api) {
        this(api::createMaterial, api::destroyMaterial, new RemixTextureStore(api));
    }

    private RemixMaterialStore(ToLongFunction<MaterialInfo> createMaterial, LongConsumer destroyMaterial,
            RemixTextureStore textures) {
        this.createMaterial = createMaterial;
        this.destroyMaterial = destroyMaterial;
        this.textures = textures;
    }

    RemixMaterialStore separateScope() {
        return new RemixMaterialStore(createMaterial, destroyMaterial, textures);
    }

    RemixTextureStore textures() { return textures; }

    public Material create(MaterialInfo description) {
        var references = textures == null ? List.<Texture>of() : textures.references(description);
        var material = new Material(createMaterial.applyAsLong(description), references);
        references.forEach(Texture::retain);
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
        private final List<Texture> textures;
        private int references;

        private Material(long handle, List<Texture> textures) {
            this.handle = handle;
            this.textures = textures;
        }

        void retain() { references++; }
        void release() { references--; }

        @Override
        public void close() {
            if (!live.contains(this)) return;
            if (references != 0) throw new IllegalStateException("Material is still referenced by scene meshes");
            destroyMaterial.accept(handle);
            live.remove(this);
            textures.forEach(Texture::release);
        }
    }
}
