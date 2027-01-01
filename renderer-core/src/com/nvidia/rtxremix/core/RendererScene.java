package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TexturePatchInfo;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Coordinates canonical native scene assets. Loader adapters own capture and host GL resources. */
public final class RendererScene {
    public interface HostResources {
        void finishPendingFrame();
        void clearSpecialEntityPlacements();
        void releaseEntityTextures();
        void resetTerrainState();
        void releaseBlockAtlas();
        void releaseWaterMaterials();
        void closeTerrainHostResources();
        void clearCloudShadows();
        void closeCloudShadows();
        void resetSkyLightState();
        void resetWorldState();
        void resetWorldCoverage();
        void closeHostResources();
    }

    private final RemixMaterialStore materials;
    private final RemixMeshStore terrain;
    private final RemixMaterialStore entityMaterials;
    private final RemixMeshStore entities;
    private final RemixMaterialStore cloudMaterials;
    private final RemixMeshStore clouds;
    private final RemixLightStore terrainLights;
    private final RemixLightStore skyLights;
    private final RemixDomeLight skyDome;
    private final PersistentTextures blockAtlasTextures;
    private ChunkManager<?, ?, ?, ?> chunks;
    private RemixEntitySubmitter<?> worldEntities;
    private boolean closed;

    public RendererScene(RemixAPI api, boolean retainedTerrain) {
        this(api, new RemixMaterialStore(api), retainedTerrain);
    }

    private RendererScene(RemixAPI api, RemixMaterialStore materials, boolean retainedTerrain) {
        this(materials, new RemixMeshStore.NativeBackend(api), retainedTerrain,
                new RemixLightStore(api, materials.textures(), 1L << 59),
                new RemixLightStore(api, materials.textures(), 1L << 60), api::updateTextureFromMemory);
    }

    RendererScene(RemixMaterialStore materials, RemixMeshStore.Backend backend, boolean retainedTerrain,
            RemixLightStore terrainLights, RemixLightStore skyLights, Consumer<TexturePatchInfo> patchTexture) {
        this.materials = materials;
        this.terrainLights = terrainLights;
        this.skyLights = skyLights;
        skyDome = new RemixDomeLight(patchTexture, materials.textures(), skyLights);
        blockAtlasTextures = materials.textures() == null || patchTexture == null
                ? null : PersistentTextures.forScene(materials.textures(), patchTexture);
        terrain = new RemixMeshStore(backend, materials, retainedTerrain);
        entityMaterials = materials.separateScope();
        entities = new RemixMeshStore(backend, entityMaterials, false);
        cloudMaterials = materials.separateScope();
        clouds = new RemixMeshStore(backend, cloudMaterials, false);
    }

    public RemixMaterialStore materials() { return materials; }
    public RemixMeshStore terrain() { return terrain; }
    public RemixMaterialStore entityMaterials() { return entityMaterials; }
    public RemixMeshStore entities() { return entities; }
    public RemixMaterialStore cloudMaterials() { return cloudMaterials; }
    public RemixMeshStore clouds() { return clouds; }
    public RemixTextureStore textures() { return materials.textures(); }
    public PersistentTextures blockAtlasTextures() { return blockAtlasTextures; }
    public RemixLightStore terrainLights() { return terrainLights; }
    public RemixLightStore skyLights() { return skyLights; }
    public RemixDomeLight skyDome() { return skyDome; }

    public <F, S, D, M> ChunkManager<F, S, D, M> attachTerrain(ChunkManager.Host<F, S, D, M> host, boolean asynchronous,
            UnaryOperator<S> prepare) {
        if (closed || chunks != null) throw new IllegalStateException("Terrain can only attach once to an open scene");
        var manager = new ChunkManager<>(terrain, host, asynchronous, prepare);
        chunks = manager;
        return manager;
    }

    public <S> RemixEntitySubmitter<S> attachEntities(MeshUploader uploader) {
        return attachEntities(uploader, null);
    }

    public <S> RemixEntitySubmitter<S> attachEntities(MeshUploader uploader, RemixEntitySubmitter.DepthHost<S> depthHost) {
        if (closed || worldEntities != null) throw new IllegalStateException("Entities can only attach once to an open scene");
        var submitter = new RemixEntitySubmitter<S>(uploader, entities, depthHost);
        worldEntities = submitter;
        return submitter;
    }

    /**
     * Clears world placements after the host releases shared images. Explicit suspension
     * ({@code releaseAtlas == true}) also unbinds terrain/entity materials and releases unreferenced
     * persistent block-atlas textures while keeping the session and native device open.
     */
    public void clearWorld(HostResources host, boolean releaseAtlas) {
        if (closed) return;
        host.finishPendingFrame();
        Runnable clearEntities = releaseAtlas ? () -> releaseEntities(host) : () -> clearEntityPlacements(host);
        SceneCleanup.runAll(clearEntities, () -> clearWorldTerrain(host, releaseAtlas),
                () -> {
                    if (releaseAtlas && blockAtlasTextures != null) {
                        blockAtlasTextures.releaseUnreferenced();
                    }
                },
                host::clearCloudShadows, () -> clearSkyLights(host), host::resetWorldState);
    }

    /** Removes assets that may be bound to the old host textures before the reload completes. */
    public void reloadResources(HostResources host) {
        if (closed) return;
        host.finishPendingFrame();
        SceneCleanup.runAll(() -> releaseEntities(host), () -> clearWorldTerrain(host, true),
                host::resetWorldCoverage);
    }

    /** Invalidates entity assets when a texture used only by entities is restitched. */
    public void reloadEntityResources(HostResources host) {
        if (closed) return;
        host.finishPendingFrame();
        releaseEntities(host);
    }

    /** Closes the canonical scene before relinquishing the host's presentation resources. */
    public void close(HostResources host) {
        if (closed) return;
        closed = true;
        SceneCleanup.runAll(host::finishPendingFrame, () -> releaseEntities(host), host::closeCloudShadows,
                () -> closeTerrain(host::releaseBlockAtlas, host::releaseWaterMaterials),
                this::closeTerrainCapture, host::closeTerrainHostResources,
                () -> { if (blockAtlasTextures != null) blockAtlasTextures.destroyAll(); },
                () -> clearSkyLights(host), this::closeTextures,
                host::closeHostResources);
    }

    private void clearWorldTerrain(HostResources host, boolean releaseAtlas) {
        Runnable releaseTerrain = releaseAtlas ? () -> reloadTerrain(host::releaseBlockAtlas) : this::clearTerrain;
        SceneCleanup.runAll(releaseTerrain, host::resetTerrainState);
    }

    private void releaseEntities(HostResources host) {
        SceneCleanup.runAll(() -> clearEntityPlacements(host), () -> {
            entities.clear();
            if (worldEntities != null) worldEntities.forgetMeshes();
            entityMaterials.clear();
            host.releaseEntityTextures();
        });
    }

    private void clearEntityPlacements(HostResources host) {
        SceneCleanup.runAll(host::clearSpecialEntityPlacements, () -> {
            if (worldEntities != null) worldEntities.clearWorld();
        });
    }

    private void closeTextures() {
        var textures = textures();
        if (textures != null) textures.clear();
    }

    private void clearSkyLights(HostResources host) {
        SceneCleanup.runAll(skyLights::clear, skyDome::close, host::resetSkyLightState);
    }

    /** Call after finishing the pending native frame. Materials can be reused in the next world. */
    void clearTerrain() {
        if (chunks != null) chunks.discardCapture();
        SceneCleanup.runAll(terrain::clear, terrainLights::clear, () -> {
            if (chunks != null) chunks.releaseResidents();
        });
    }

    private void closeTerrainCapture() {
        if (chunks != null) chunks.closeCapture();
    }

    /** The adapter may release the atlas textures once its material references are closed. */
    void reloadTerrain(Runnable releaseAtlas) {
        clearTerrain();
        releaseAtlas.run();
    }

    void closeTerrain(Runnable releaseAtlas, Runnable releaseWater) {
        clearTerrain();
        materials.clear();
        SceneCleanup.runAll(releaseAtlas, releaseWater);
    }

    /** The host has finished the pending frame and invalidated the cloud tile snapshots. */
    public void clearClouds() { clouds.clear(); }

    public void closeClouds() {
        clearClouds();
        cloudMaterials.clear();
    }
}
