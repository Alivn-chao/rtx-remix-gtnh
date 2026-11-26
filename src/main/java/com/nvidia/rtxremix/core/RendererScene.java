package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.RemixAPI;

/** Coordinates canonical native scene assets. Loader adapters own capture and host GL resources. */
public final class RendererScene {
    private final RemixMaterialStore materials;
    private final RemixMeshStore terrain;
    private final RemixMaterialStore entityMaterials;
    private final RemixMeshStore entities;

    public RendererScene(RemixAPI api, boolean retainedTerrain) {
        this(new RemixMaterialStore(api::createMaterial, api::destroyMaterial), new RemixMeshStore.NativeBackend(api),
                retainedTerrain);
    }

    RendererScene(RemixMaterialStore materials, RemixMeshStore.Backend backend, boolean retainedTerrain) {
        this.materials = materials;
        terrain = new RemixMeshStore(backend, materials, retainedTerrain);
        entityMaterials = materials.separateScope();
        entities = new RemixMeshStore(backend, entityMaterials, false);
    }

    public RemixMaterialStore materials() { return materials; }
    public RemixMeshStore terrain() { return terrain; }
    public RemixMaterialStore entityMaterials() { return entityMaterials; }
    public RemixMeshStore entities() { return entities; }

    /** Call after finishing the pending native frame. Materials can be reused in the next world. */
    public void clearTerrain() { terrain.clear(); }

    /** The adapter may release the atlas textures once its material references are closed. */
    public void reloadTerrain(Runnable releaseAtlas) {
        clearTerrain();
        releaseAtlas.run();
    }

    public void closeTerrain(Runnable releaseAtlas, Runnable releaseWater) {
        clearTerrain();
        materials.clear();
        SceneCleanup.runAll(releaseAtlas, releaseWater);
    }

    /** The host has finished the native frame and removed retained entity placements. */
    public void closeEntities(Runnable releaseTextures) {
        entities.clear();
        entityMaterials.clear();
        releaseTextures.run();
    }
}
