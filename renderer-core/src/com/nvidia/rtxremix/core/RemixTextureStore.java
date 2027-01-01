package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFromMemoryInfo;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.function.ToLongFunction;

/** Owns native textures and their dependencies on the render thread. */
public final class RemixTextureStore {
    private final ToLongFunction<TextureFromMemoryInfo> createFromMemory;
    private final ToLongFunction<String> createFromFile;
    private final LongConsumer destroy;
    private final Map<Long, Texture> live = new LinkedHashMap<>();

    RemixTextureStore(RemixAPI api) {
        this(api::createTextureFromMemory, api::createTextureFromFile, api::destroyTexture);
    }

    RemixTextureStore(ToLongFunction<TextureFromMemoryInfo> createFromMemory,
            ToLongFunction<String> createFromFile, LongConsumer destroy) {
        this.createFromMemory = createFromMemory;
        this.createFromFile = createFromFile;
        this.destroy = destroy;
    }

    public long createFromMemory(TextureFromMemoryInfo description) {
        return register(createFromMemory.applyAsLong(description));
    }

    public long createFromFile(String path) {
        return register(createFromFile.applyAsLong(path));
    }

    private long register(long handle) {
        if (live.putIfAbsent(handle, new Texture()) != null) {
            throw new IllegalStateException("Texture handle is already owned by this scene");
        }
        return handle;
    }

    public void destroy(long handle) {
        var texture = live.get(handle);
        if (texture == null) return;
        if (texture.references != 0) throw new IllegalStateException("Texture is still referenced by scene assets");
        destroy.accept(handle);
        live.remove(handle);
    }

    public boolean isLive(long handle) {
        return live.containsKey(handle);
    }

    public int referenceCount(long handle) {
        var texture = live.get(handle);
        return texture == null ? 0 : texture.references;
    }

    void clear() {
        SceneCleanup.runAll(live.keySet().stream().map(handle -> (Runnable) () -> destroy(handle))
                .toArray(Runnable[]::new));
    }

    List<Texture> references(MaterialInfo material) {
        var references = new LinkedHashSet<Texture>();
        addReferences(references, material.albedoTexture, material.normalTexture,
                material.tangentTexture, material.emissiveTexture);
        var opaque = material.opaqueExt;
        if (opaque != null) {
            addReferences(references, opaque.roughnessTexture, opaque.metallicTexture, opaque.heightTexture);
            var scattering = opaque.subsurfaceExt;
            if (scattering != null) {
                addReferences(references, scattering.subsurfaceTransmittanceTexture, scattering.subsurfaceThicknessTexture,
                        scattering.subsurfaceSingleScatteringAlbedoTexture, scattering.subsurfaceRadiusTexture);
            }
        }
        var translucent = material.translucentExt;
        if (translucent != null) addReferences(references, translucent.transmittanceTexture);
        return List.copyOf(references);
    }

    private void addReferences(Set<Texture> references, long... handles) {
        for (long handle : handles) {
            if (handle != 0) references.add(reference(handle));
        }
    }

    Texture reference(long handle) {
        var texture = live.get(handle);
        if (texture == null) throw new IllegalArgumentException("Texture is outside this scene");
        return texture;
    }

    static final class Texture {
        private int references;

        void retain() { references++; }
        void release() { references--; }
    }
}
