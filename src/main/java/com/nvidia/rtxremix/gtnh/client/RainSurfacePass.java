/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.core.WetSurfaceMath;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Outdoor sky-exposed wet surface film, mirror puddles, and animated raindrop ripple
 * decal pass. Uses Minecraft's O(1) precipitation heightmap so indoor roofs and floors
 * stay completely dry while rain-exposed stone, brick, metal, and water surfaces
 * dynamically darken, form puddles, and shimmer with concentric RTX ripples.
 */
@Lwjgl3Aware
final class RainSurfacePass implements AutoCloseable {
    private static final int SCAN_RADIUS = 28;
    private static final int REBUILD_MOVE_THRESHOLD = 4;
    private static final int REBUILD_TICK_INTERVAL = 20;
    private static final int MAX_QUADS_PER_LAYER = 3200;
    private static final int WHITE_COLOR = 0xFFFFFFFF;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x4000L);

    private final RemixAPI api;
    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();

    private CompletableFuture<InitAssets> initTask;
    private float[] puddleDepthField;
    private byte[] puddleScratch;
    private boolean initFailed;

    private long wetFilmTexture;
    private long wetDenseRoughnessTexture;
    private long wetPorousFilmTexture;
    private long wetPorousRoughnessTexture;
    private long puddleTexture;
    private long rippleAlbedoTexture;
    private long rippleNormalTexture;
    private Material wetFilmMaterial;
    private Material wetPorousFilmMaterial;
    private Material puddleMaterial;
    private Material rippleMaterial;
    private InstanceInfoBlendEXT decalBlend;

    private float wetness;
    private int appliedWetLevel = -1;
    private int currentWetLevel;
    private boolean ripplesVisible;
    private long lastUpdateNanos;

    private int meshAnchorX = Integer.MIN_VALUE;
    private int meshAnchorZ = Integer.MIN_VALUE;
    private long lastBuildWorldTick = Long.MIN_VALUE;
    private int lastWorldHash;
    private Mesh wetFilmMesh;
    private Mesh wetPorousFilmMesh;
    private Mesh puddleMesh;
    private Mesh rippleMesh;
    private int wetFilmQuads;
    private int wetPorousQuads;
    private int puddleQuads;
    private int rippleQuads;

    private final int[] wetX = new int[MAX_QUADS_PER_LAYER];
    private final int[] wetY = new int[MAX_QUADS_PER_LAYER];
    private final int[] wetZ = new int[MAX_QUADS_PER_LAYER];
    private final int[] porousX = new int[MAX_QUADS_PER_LAYER];
    private final int[] porousY = new int[MAX_QUADS_PER_LAYER];
    private final int[] porousZ = new int[MAX_QUADS_PER_LAYER];
    private final int[] pudX = new int[MAX_QUADS_PER_LAYER];
    private final int[] pudY = new int[MAX_QUADS_PER_LAYER];
    private final int[] pudZ = new int[MAX_QUADS_PER_LAYER];
    private final int[] ripX = new int[MAX_QUADS_PER_LAYER];
    private final int[] ripY = new int[MAX_QUADS_PER_LAYER];
    private final int[] ripZ = new int[MAX_QUADS_PER_LAYER];
    private final float[] ripHeight = new float[MAX_QUADS_PER_LAYER];

    RainSurfacePass(RemixAPI api, MeshUploader uploader, RendererScene scene) {
        this.api = api;
        this.uploader = uploader;
        this.scene = scene;
        transform.setIdentity();
    }

    /** Advances wetness kinetics and submits active outdoor rain surface decals. */
    void updateAndDraw(World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ, float rainStrength, boolean enabled) {
        long now = System.nanoTime();
        float dt = lastUpdateNanos == 0L ? 0.016f : (now - lastUpdateNanos) * 1e-9f;
        lastUpdateNanos = now;

        if (!enabled || world == null || world.provider.hasNoSky || initFailed) {
            wetness = 0.0f;
            currentWetLevel = 0;
            ripplesVisible = false;
            retireMeshes();
            return;
        }

        int camX = (int) Math.floor(eyeX);
        int camZ = (int) Math.floor(eyeZ);
        float effectiveRain = canRainAt(world, camX, camZ) ? WetSurfaceMath.clamp01(rainStrength) : 0.0f;
        wetness = WetSurfaceMath.advanceWetness(wetness, effectiveRain, dt);
        currentWetLevel = WetSurfaceMath.quantizeLevel(wetness);
        ripplesVisible = effectiveRain > WetSurfaceMath.RIPPLE_SHOW_ABOVE;

        if (currentWetLevel <= 0 && !ripplesVisible) {
            retireMeshes();
            return;
        }

        if (!ensureAssetsReady()) return;

        if (appliedWetLevel != currentWetLevel) {
            patchDynamicWetTextures(currentWetLevel);
            appliedWetLevel = currentWetLevel;
        }

        int worldHash = System.identityHashCode(world);
        long tick = world.getTotalWorldTime();
        boolean needsRebuild = wetFilmMesh == null && wetPorousFilmMesh == null
                && puddleMesh == null && rippleMesh == null;
        if (!needsRebuild) {
            needsRebuild = worldHash != lastWorldHash
                    || Math.abs(camX - meshAnchorX) >= REBUILD_MOVE_THRESHOLD
                    || Math.abs(camZ - meshAnchorZ) >= REBUILD_MOVE_THRESHOLD
                    || Math.abs(tick - lastBuildWorldTick) >= REBUILD_TICK_INTERVAL;
        }
        if (needsRebuild) {
            rebuildMeshes(world, camX, (int) Math.floor(eyeY), camZ);
            lastWorldHash = worldHash;
            lastBuildWorldTick = tick;
        }

        transform.setIdentity();
        transform.matrix[3] = (float) (meshAnchorX - originX);
        transform.matrix[11] = (float) (meshAnchorZ - originZ);
        long blendPtr = decalBlend.nativePtr;
        int category = InstanceCategoryBit.DECAL_STATIC;

        if (currentWetLevel > 0 && wetFilmMesh != null && wetFilmMesh.available()) {
            wetFilmMesh.draw(transform, category, blendPtr);
        }
        if (currentWetLevel > 0 && wetPorousFilmMesh != null && wetPorousFilmMesh.available()) {
            wetPorousFilmMesh.draw(transform, category, blendPtr);
        }
        if (currentWetLevel > 0 && puddleMesh != null && puddleMesh.available()) {
            puddleMesh.draw(transform, category, blendPtr);
        }
        if (ripplesVisible && rippleMesh != null && rippleMesh.available()) {
            rippleMesh.draw(transform, category, blendPtr);
        }
    }

    boolean ripplesActive() {
        return ripplesVisible && rippleMesh != null && rippleQuads > 0;
    }

    int wetnessLevel() { return currentWetLevel; }
    int puddleQuadCount() { return currentWetLevel > 0 ? puddleQuads : 0; }
    int rippleQuadCount() { return ripplesVisible ? rippleQuads : 0; }

    void clearWorld() {
        wetness = 0.0f;
        currentWetLevel = 0;
        ripplesVisible = false;
        lastUpdateNanos = 0L;
        lastWorldHash = 0;
        lastBuildWorldTick = Long.MIN_VALUE;
        meshAnchorX = Integer.MIN_VALUE;
        meshAnchorZ = Integer.MIN_VALUE;
        retireMeshes();
    }

    void releaseTextures() {
        retireMeshes();
        wetFilmMaterial = null;
        wetPorousFilmMaterial = null;
        puddleMaterial = null;
        rippleMaterial = null;
        SceneCleanup.runAll(
                () -> {
                    if (wetFilmTexture != 0L) scene.textures().destroy(wetFilmTexture);
                    wetFilmTexture = 0L;
                },
                () -> {
                    if (wetDenseRoughnessTexture != 0L) scene.textures().destroy(wetDenseRoughnessTexture);
                    wetDenseRoughnessTexture = 0L;
                },
                () -> {
                    if (wetPorousFilmTexture != 0L) scene.textures().destroy(wetPorousFilmTexture);
                    wetPorousFilmTexture = 0L;
                },
                () -> {
                    if (wetPorousRoughnessTexture != 0L) scene.textures().destroy(wetPorousRoughnessTexture);
                    wetPorousRoughnessTexture = 0L;
                },
                () -> {
                    if (puddleTexture != 0L) scene.textures().destroy(puddleTexture);
                    puddleTexture = 0L;
                },
                () -> {
                    if (rippleAlbedoTexture != 0L) scene.textures().destroy(rippleAlbedoTexture);
                    rippleAlbedoTexture = 0L;
                },
                () -> {
                    if (rippleNormalTexture != 0L) scene.textures().destroy(rippleNormalTexture);
                    rippleNormalTexture = 0L;
                },
                () -> {
                    if (decalBlend != null) decalBlend.freeNative();
                    decalBlend = null;
                });
        appliedWetLevel = -1;
    }

    @Override
    public void close() {
        clearWorld();
        releaseTextures();
    }

    private void retireMeshes() {
        if (wetFilmMesh != null) {
            wetFilmMesh.retire();
            wetFilmMesh = null;
        }
        if (wetPorousFilmMesh != null) {
            wetPorousFilmMesh.retire();
            wetPorousFilmMesh = null;
        }
        if (puddleMesh != null) {
            puddleMesh.retire();
            puddleMesh = null;
        }
        if (rippleMesh != null) {
            rippleMesh.retire();
            rippleMesh = null;
        }
        wetFilmQuads = 0;
        wetPorousQuads = 0;
        puddleQuads = 0;
        rippleQuads = 0;
    }

    private static boolean canRainAt(World world, int x, int z) {
        BiomeGenBase biome = world.getBiomeGenForCoords(x, z);
        if (biome == null) return true;
        return biome.canSpawnLightningBolt() && !biome.getEnableSnow();
    }

    private boolean ensureAssetsReady() {
        if (puddleMaterial != null && rippleMaterial != null
                && wetFilmMaterial != null && wetPorousFilmMaterial != null) return true;
        if (initFailed) return false;
        if (initTask == null) {
            initTask = CompletableFuture.supplyAsync(() -> {
                float[] depth = WetSurfaceMath.generatePuddleDepthField();
                byte[] puddleRgba = new byte[WetSurfaceMath.PUDDLE_SIZE * WetSurfaceMath.PUDDLE_SIZE * 4];
                WetSurfaceMath.fillPuddleRgba(depth, 0, puddleRgba);
                var ripples = WetSurfaceMath.generateRippleSheets();
                return new InitAssets(depth, puddleRgba, ripples);
            });
            return false;
        }
        if (!initTask.isDone()) return false;
        try {
            InitAssets assets = initTask.join();
            puddleDepthField = assets.puddleDepthField();
            puddleScratch = assets.initialPuddleRgba();

            byte[] filmBytes = new byte[]{28, 32, 38, 0};
            byte[] porousFilmBytes = new byte[]{18, 20, 22, 0};
            byte[] denseRough = new byte[]{WetSurfaceMath.denseRoughnessByte(0)};
            byte[] porousRough = new byte[]{WetSurfaceMath.porousRoughnessByte(0)};
            wetFilmTexture = uploadMemoryTexture(1, 1, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR, filmBytes);
            wetDenseRoughnessTexture = uploadMemoryTexture(1, 1, TextureFormat.R8_UNORM, TexturePurpose.DATA, denseRough);
            wetPorousFilmTexture = uploadMemoryTexture(1, 1, TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR, porousFilmBytes);
            wetPorousRoughnessTexture = uploadMemoryTexture(1, 1, TextureFormat.R8_UNORM, TexturePurpose.DATA, porousRough);
            puddleTexture = uploadMemoryTexture(WetSurfaceMath.PUDDLE_SIZE, WetSurfaceMath.PUDDLE_SIZE,
                    TextureFormat.RGBA8_UNORM, TexturePurpose.COLOR, puddleScratch);
            rippleAlbedoTexture = uploadMemoryTexture(WetSurfaceMath.RIPPLE_SHEET_PIXELS,
                    WetSurfaceMath.RIPPLE_SHEET_PIXELS, TextureFormat.RGBA8_UNORM,
                    TexturePurpose.COLOR, assets.ripples().albedoRgba());
            rippleNormalTexture = uploadMemoryTexture(WetSurfaceMath.RIPPLE_SHEET_PIXELS,
                    WetSurfaceMath.RIPPLE_SHEET_PIXELS, TextureFormat.RG8_UNORM,
                    TexturePurpose.NORMAL_OTH, assets.ripples().normalOthRg());

            wetFilmMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(wetFilmTexture)
                    .filterMode(0)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder()
                            .albedoConstant(1f, 1f, 1f)
                            .roughnessTexture(wetDenseRoughnessTexture)
                            .metallicConstant(0.0f)
                            .blendEnabled(true)
                            .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                            .useDrawCallAlphaState(false)
                            .build())
                    .build());

            wetPorousFilmMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(wetPorousFilmTexture)
                    .filterMode(0)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder()
                            .albedoConstant(1f, 1f, 1f)
                            .roughnessTexture(wetPorousRoughnessTexture)
                            .metallicConstant(0.0f)
                            .blendEnabled(true)
                            .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                            .useDrawCallAlphaState(false)
                            .build())
                    .build());

            puddleMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(puddleTexture)
                    .filterMode(1)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder()
                            .albedoConstant(1f, 1f, 1f)
                            .roughnessConstant(0.015f)
                            .metallicConstant(0.0f)
                            .blendEnabled(true)
                            .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                            .useDrawCallAlphaState(false)
                            .build())
                    .build());

            rippleMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(rippleAlbedoTexture)
                    .normalTexture(rippleNormalTexture)
                    .filterMode(1)
                    .spriteSheetRow(WetSurfaceMath.RIPPLE_SHEET_SIDE)
                    .spriteSheetCol(WetSurfaceMath.RIPPLE_SHEET_SIDE)
                    .spriteSheetFps(WetSurfaceMath.RIPPLE_FPS)
                    .opaqueExt(MaterialInfoOpaqueEXT.builder()
                            .albedoConstant(1f, 1f, 1f)
                            .roughnessConstant(0.04f)
                            .metallicConstant(0.0f)
                            .blendEnabled(true)
                            .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA)
                            .useDrawCallAlphaState(false)
                            .build())
                    .build());

            decalBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(1);
            if (decalBlend.allocNative(0) == 0L) {
                throw new IllegalStateException("Unable to allocate rain decal blend state");
            }
            appliedWetLevel = 0;
            RemixClient.LOG.info("RTX Remix initialized rain wetness, puddles (512x512), and animated raindrop ripples (16 FPS).");
            return true;
        } catch (RuntimeException | LinkageError error) {
            initFailed = true;
            releaseTextures();
            RemixClient.LOG.warn("RTX Remix rain surface effects unavailable.", error);
            return false;
        } finally {
            initTask = null;
        }
    }

    private long uploadMemoryTexture(int width, int height, int format, int purpose, byte[] bytes) {
        ByteBuffer nativeBuf = MemoryUtil.memAlloc(bytes.length);
        try {
            nativeBuf.put(bytes).flip();
            return scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(width, height)
                    .format(format)
                    .purpose(purpose)
                    .pixelData(nativeBuf)
                    .build());
        } finally {
            MemoryUtil.memFree(nativeBuf);
        }
    }

    private void patchDynamicWetTextures(int level) {
        if (puddleDepthField == null || puddleTexture == 0L || wetFilmTexture == 0L
                || wetDenseRoughnessTexture == 0L || wetPorousFilmTexture == 0L
                || wetPorousRoughnessTexture == 0L) return;
        WetSurfaceMath.fillPuddleRgba(puddleDepthField, level, puddleScratch);
        ByteBuffer puddleBuf = MemoryUtil.memAlloc(puddleScratch.length);
        ByteBuffer filmBuf = MemoryUtil.memAlloc(4);
        ByteBuffer porousFilmBuf = MemoryUtil.memAlloc(4);
        ByteBuffer denseRoughBuf = MemoryUtil.memAlloc(1);
        ByteBuffer porousRoughBuf = MemoryUtil.memAlloc(1);
        try {
            puddleBuf.put(puddleScratch).flip();
            filmBuf.put((byte) 28).put((byte) 32).put((byte) 38)
                    .put((byte) WetSurfaceMath.denseFilmAlphaByte(level)).flip();
            porousFilmBuf.put((byte) 18).put((byte) 20).put((byte) 22)
                    .put((byte) WetSurfaceMath.porousFilmAlphaByte(level)).flip();
            denseRoughBuf.put(WetSurfaceMath.denseRoughnessByte(level)).flip();
            porousRoughBuf.put(WetSurfaceMath.porousRoughnessByte(level)).flip();

            var patchInfo = new TexturePatchInfo();
            patchInfo.entries = new TextureBatchEntry[]{
                    singlePatchEntry(puddleTexture, WetSurfaceMath.PUDDLE_SIZE, WetSurfaceMath.PUDDLE_SIZE,
                            WetSurfaceMath.PUDDLE_SIZE * 4, TextureFormat.RGBA8_UNORM, puddleBuf),
                    singlePatchEntry(wetFilmTexture, 1, 1, 4, TextureFormat.RGBA8_UNORM, filmBuf),
                    singlePatchEntry(wetDenseRoughnessTexture, 1, 1, 1, TextureFormat.R8_UNORM, denseRoughBuf),
                    singlePatchEntry(wetPorousFilmTexture, 1, 1, 4, TextureFormat.RGBA8_UNORM, porousFilmBuf),
                    singlePatchEntry(wetPorousRoughnessTexture, 1, 1, 1, TextureFormat.R8_UNORM, porousRoughBuf)
            };
            api.updateTextureFromMemory(patchInfo);
        } finally {
            MemoryUtil.memFree(puddleBuf);
            MemoryUtil.memFree(filmBuf);
            MemoryUtil.memFree(porousFilmBuf);
            MemoryUtil.memFree(denseRoughBuf);
            MemoryUtil.memFree(porousRoughBuf);
        }
    }

    private static TextureBatchEntry singlePatchEntry(long handle, int w, int h, int rowPitch,
            int format, ByteBuffer data) {
        var patch = new TexturePatch();
        patch.dstX = 0;
        patch.dstY = 0;
        patch.width = w;
        patch.height = h;
        patch.pixelData = data;
        patch.rowPitch = rowPitch;
        patch.format = format;
        var entry = new TextureBatchEntry();
        entry.handle = handle;
        entry.patches = new TexturePatch[]{patch};
        return entry;
    }

    private void rebuildMeshes(World world, int camX, int camY, int camZ) {
        retireMeshes();
        meshAnchorX = camX;
        meshAnchorZ = camZ;

        int wetCount = 0;
        int porousCount = 0;
        int pudCount = 0;
        int ripCount = 0;
        int minY = Math.max(1, camY - 24);
        int maxY = Math.min(254, camY + 24);

        for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
            int bz = camZ + dz;
            for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
                if (dx * dx + dz * dz > SCAN_RADIUS * SCAN_RADIUS) continue;
                int bx = camX + dx;
                if (!world.blockExists(bx, 64, bz)) continue;
                int topAirY = world.getPrecipitationHeight(bx, bz);
                int by = topAirY - 1;
                if (by < minY || by > maxY) continue;
                if (!world.canBlockSeeTheSky(bx, topAirY, bz)) continue;
                Block above = world.getBlock(bx, topAirY, bz);
                if (!above.isAir(world, bx, topAirY, bz)) continue;
                if (!canRainAt(world, bx, bz)) continue;

                Block block = world.getBlock(bx, by, bz);
                if (block == Blocks.water || block == Blocks.flowing_water) {
                    int meta = world.getBlockMetadata(bx, by, bz);
                    if (meta == 0 && ripCount < MAX_QUADS_PER_LAYER) {
                        ripX[ripCount] = bx;
                        ripY[ripCount] = by;
                        ripZ[ripCount] = bz;
                        ripHeight[ripCount] = 0.875f + WetSurfaceMath.RIPPLE_LIFT;
                        ripCount++;
                    }
                    continue;
                }
                if (!block.isOpaqueCube() || !block.renderAsNormalBlock()) continue;
                if (block.getBlockBoundsMaxY() < 0.999 || block.getBlockBoundsMinX() > 0.001
                        || block.getBlockBoundsMaxX() < 0.999 || block.getBlockBoundsMinZ() > 0.001
                        || block.getBlockBoundsMaxZ() < 0.999) continue;

                String name = Block.blockRegistry.getNameForObject(block);
                if (WetSurfaceMath.isPorousSurface(name)) {
                    if (porousCount < MAX_QUADS_PER_LAYER) {
                        porousX[porousCount] = bx;
                        porousY[porousCount] = by;
                        porousZ[porousCount] = bz;
                        porousCount++;
                    }
                } else if (wetCount < MAX_QUADS_PER_LAYER) {
                    wetX[wetCount] = bx;
                    wetY[wetCount] = by;
                    wetZ[wetCount] = bz;
                    wetCount++;
                }
                if (ripCount < MAX_QUADS_PER_LAYER) {
                    ripX[ripCount] = bx;
                    ripY[ripCount] = by;
                    ripZ[ripCount] = bz;
                    ripHeight[ripCount] = 1.0f + WetSurfaceMath.RIPPLE_LIFT;
                    ripCount++;
                }
                if (pudCount < MAX_QUADS_PER_LAYER && WetSurfaceMath.pools(name)) {
                    pudX[pudCount] = bx;
                    pudY[pudCount] = by;
                    pudZ[pudCount] = bz;
                    pudCount++;
                }
            }
        }

        if (wetCount > 0) {
            wetFilmMesh = buildDecalMesh(wetX, wetY, wetZ, null, wetCount,
                    1.0f + WetSurfaceMath.WET_FILM_LIFT, 1.0f, wetFilmMaterial);
            wetFilmQuads = wetFilmMesh != null ? wetCount : 0;
        }
        if (porousCount > 0) {
            wetPorousFilmMesh = buildDecalMesh(porousX, porousY, porousZ, null, porousCount,
                    1.0f + WetSurfaceMath.WET_FILM_LIFT, 1.0f, wetPorousFilmMaterial);
            wetPorousQuads = wetPorousFilmMesh != null ? porousCount : 0;
        }
        if (pudCount > 0) {
            puddleMesh = buildDecalMesh(pudX, pudY, pudZ, null, pudCount,
                    1.0f + WetSurfaceMath.PUDDLE_LIFT, WetSurfaceMath.PUDDLE_TILE_BLOCKS, puddleMaterial);
            puddleQuads = puddleMesh != null ? pudCount : 0;
        }
        if (ripCount > 0) {
            rippleMesh = buildDecalMesh(ripX, ripY, ripZ, ripHeight, ripCount,
                    0.0f, WetSurfaceMath.RIPPLE_TILE_BLOCKS, rippleMaterial);
            rippleQuads = rippleMesh != null ? ripCount : 0;
        }
    }

    private Mesh buildDecalMesh(int[] xs, int[] ys, int[] zs, float[] customHeights, int count,
            float fixedYOffset, float tileBlocks, Material material) {
        int vertices = count * 4;
        float invTile = 1.0f / tileBlocks;
        int anchorX = meshAnchorX;
        int anchorZ = meshAnchorZ;
        var source = new MeshUploader.Source(vertices, false, MeshUploader.Topology.QUADS, output -> {
            for (int i = 0; i < count; i++) {
                int bx = xs[i];
                int by = ys[i];
                int bz = zs[i];
                float x0 = bx - anchorX;
                float x1 = x0 + 1.0f;
                float y = by + (customHeights != null ? customHeights[i] : fixedYOffset);
                float z0 = bz - anchorZ;
                float z1 = z0 + 1.0f;
                float u0 = bx * invTile;
                float u1 = (bx + 1) * invTile;
                float v0 = bz * invTile;
                float v1 = (bz + 1) * invTile;

                writeVertex(output, x0, y, z0, u0, v0);
                writeVertex(output, x0, y, z1, u0, v1);
                writeVertex(output, x1, y, z1, u1, v1);
                writeVertex(output, x1, y, z0, u1, v0);
            }
            output.flip();
            return new MeshUploader.WrittenSurface(vertices, material);
        });
        return uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
    }

    private static void writeVertex(ByteBuffer out, float x, float y, float z, float u, float v) {
        int base = out.position();
        out.putFloat(base, x);
        out.putFloat(base + 4, y);
        out.putFloat(base + 8, z);
        out.putFloat(base + 12, 0.0f);
        out.putFloat(base + 16, 1.0f);
        out.putFloat(base + 20, 0.0f);
        out.putFloat(base + 24, u);
        out.putFloat(base + 28, v);
        out.putInt(base + 32, WHITE_COLOR);
        out.putInt(base + 36, 0);
        out.putInt(base + 40, 0);
        out.putInt(base + 44, 0);
        out.putInt(base + 48, 0);
        out.putInt(base + 52, 0);
        out.putInt(base + 56, 0);
        out.putInt(base + 60, 0);
        out.position(base + HardcodedVertex.STRIDE);
    }

    private record InitAssets(float[] puddleDepthField, byte[] initialPuddleRgba,
            WetSurfaceMath.RippleSheets ripples) {}
}
