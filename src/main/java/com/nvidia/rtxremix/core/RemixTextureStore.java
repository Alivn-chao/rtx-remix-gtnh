package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureFromMemoryInfo;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Owns native material textures and their dependencies on the render thread. */
public final class RemixTextureStore {
    private final RemixAPI api;
    private final Map<Long, Texture> live = new LinkedHashMap<>();

    RemixTextureStore(RemixAPI api) { this.api = api; }

    public long createFromMemory(TextureFromMemoryInfo description) {
        return register(api.createTextureFromMemory(description));
    }

    public long createFromFile(String path) {
        return register(api.createTextureFromFile(path));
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
        if (texture.references != 0) throw new IllegalStateException("Texture is still referenced by scene materials");
        api.destroyTexture(handle);
        live.remove(handle);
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
            if (handle == 0) continue;
            var texture = live.get(handle);
            if (texture == null) throw new IllegalArgumentException("Material references a texture outside this scene");
            references.add(texture);
        }
    }

    static final class Texture {
        private int references;

        void retain() { references++; }
        void release() { references--; }
    }
}
