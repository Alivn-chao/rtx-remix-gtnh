/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link PersistentTextures}, ported from upstream PR #172 ({@code aca09af})
 * {@code PersistentTexturesTest} and {@code BlockTextureManagerAtlasLifetimeTest} and extended for
 * GTNH's per-scene {@link RendererScene} reload, explicit suspension, reference safety, and shutdown.
 */
class PersistentTexturesTest {
    private static final int RGBA_UNORM = TextureFormat.RGBA8_UNORM;
    private static final int RGBA_SRGB = TextureFormat.RGBA8_SRGB;
    private static final int RG8 = TextureFormat.RG8_UNORM;
    private static final int R8 = TextureFormat.R8_UNORM;
    private static final int COLOR = TexturePurpose.COLOR;
    private static final int DATA = TexturePurpose.DATA;
    private static final int NORMAL_OTH = TexturePurpose.NORMAL_OTH;
    private static final int HEIGHTMAP = TexturePurpose.HEIGHTMAP;

    private static ByteBuffer directBytes(int length, byte fill) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(length);
        for (int i = 0; i < length; i++) {
            buffer.put(i, fill);
        }
        return buffer;
    }

    private static final class MockUploader implements PersistentTextures.Uploader {
        final List<String> createdNames = new ArrayList<>();
        final List<Long> overwrittenHandles = new ArrayList<>();
        final List<Long> destroyedHandles = new ArrayList<>();
        final Set<Long> live = new LinkedHashSet<>();
        final Map<Long, Integer> refs = new LinkedHashMap<>();
        long nextHandle = 100L;
        boolean failOverwrite;
        boolean failCreate;
        int failCreateAboveWidth = Integer.MAX_VALUE;
        int lastFormat;
        int lastPurpose;
        int lastWidth;
        int lastHeight;

        @Override
        public long create(String name, ByteBuffer pixels, int width, int height, long hash, int format, int purpose) {
            if (failCreate || width > failCreateAboveWidth) {
                throw new IllegalStateException("create failed for " + name + " (" + width + "x" + height + ")");
            }
            long handle = nextHandle++;
            live.add(handle);
            createdNames.add(name);
            lastFormat = format;
            lastPurpose = purpose;
            lastWidth = width;
            lastHeight = height;
            return handle;
        }

        @Override
        public void overwrite(long handle, ByteBuffer pixels, int width, int height, int format) {
            if (failOverwrite) {
                throw new IllegalStateException("overwrite refused");
            }
            assertTrue(live.contains(handle), "overwrite must only target live handles");
            assertEquals(0, referenceCount(handle), "overwrite must not run while handle is still referenced");
            overwrittenHandles.add(handle);
            lastFormat = format;
            lastWidth = width;
            lastHeight = height;
        }

        @Override
        public void destroy(long handle) {
            assertTrue(live.contains(handle), "must not double-destroy handle " + handle);
            if (referenceCount(handle) != 0) {
                throw new IllegalStateException("Texture is still referenced: " + handle);
            }
            live.remove(handle);
            destroyedHandles.add(handle);
        }

        @Override
        public boolean isLive(long handle) {
            return live.contains(handle);
        }

        @Override
        public int referenceCount(long handle) {
            return refs.getOrDefault(handle, 0);
        }
    }

    @Test
    void consecutiveSameAtlasReloadsOverwriteInPlaceWithoutCreatingOrDestroying() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);
        var hash = new AtomicLong(1);

        slots.beginReload();
        long albedo1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 1),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        long normal1 = slots.upload(PersistentTextures.ATLAS_NORMAL, directBytes(16 * 16 * 2, (byte) 2),
                16, 16, hash.getAndIncrement(), RG8, NORMAL_OTH);
        long height1 = slots.upload(PersistentTextures.ATLAS_HEIGHT, directBytes(16 * 16, (byte) 3),
                16, 16, hash.getAndIncrement(), R8, HEIGHTMAP);
        slots.releaseUnclaimed();

        for (int reload = 0; reload < 3; reload++) {
            slots.beginReload();
            long albedo = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) (reload + 10)),
                    16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
            long normal = slots.upload(PersistentTextures.ATLAS_NORMAL, directBytes(16 * 16 * 2, (byte) (reload + 20)),
                    16, 16, hash.getAndIncrement(), RG8, NORMAL_OTH);
            long height = slots.upload(PersistentTextures.ATLAS_HEIGHT, directBytes(16 * 16, (byte) (reload + 30)),
                    16, 16, hash.getAndIncrement(), R8, HEIGHTMAP);
            slots.releaseUnclaimed();

            assertEquals(albedo1, albedo);
            assertEquals(normal1, normal);
            assertEquals(height1, height);
        }

        assertEquals(3, slots.slotCount());
        assertEquals(3, slots.createdCount());
        assertEquals(9, slots.overwrittenCount());
        assertEquals(0, slots.fallbackCreateCount());
        assertEquals(0, slots.destroyedCount());
        assertTrue(runtime.destroyedHandles.isEmpty());
    }

    @Test
    void channelDisappearingIsDestroyedAndReappearingCreatesAFreshTexture() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);
        var hash = new AtomicLong(1);

        slots.beginReload();
        long albedo1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 1),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        long emissive1 = slots.upload(PersistentTextures.ATLAS_EMISSIVE, directBytes(16 * 16 * 4, (byte) 2),
                16, 16, hash.getAndIncrement(), RGBA_SRGB, COLOR);
        long sss1 = slots.upload(PersistentTextures.ATLAS_SSS, directBytes(16 * 16 * 4, (byte) 3),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, DATA);
        slots.releaseUnclaimed();

        // Reload 2: emissive and sss disappear (e.g. pack swap or AutoPBR toggled off).
        slots.beginReload();
        long albedo2 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 4),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        assertEquals(albedo1, albedo2);
        assertTrue(runtime.isLive(albedo1));
        assertFalse(runtime.isLive(emissive1));
        assertFalse(runtime.isLive(sss1));
        assertEquals(List.of(emissive1, sss1), runtime.destroyedHandles);
        assertEquals(1, slots.slotCount());

        // Reload 3: emissive returns; albedo still overwrites in place while emissive is created fresh.
        slots.beginReload();
        long albedo3 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 5),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        long emissive3 = slots.upload(PersistentTextures.ATLAS_EMISSIVE, directBytes(16 * 16 * 4, (byte) 6),
                16, 16, hash.getAndIncrement(), RGBA_SRGB, COLOR);
        slots.releaseUnclaimed();

        assertEquals(albedo1, albedo3);
        assertNotEquals(emissive1, emissive3);
        assertTrue(runtime.isLive(emissive3));
        assertEquals(2, slots.slotCount());
        assertEquals(4, slots.createdCount());
        assertEquals(2, slots.overwrittenCount());
    }

    @Test
    void sizeFormatOrPurposeChangeReplacesTextureAndDestroysPreviousHandle() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);
        var hash = new AtomicLong(1);

        long h1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 1),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        // Size change: 16x16 -> 32x16.
        long h2 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(32 * 16 * 4, (byte) 2),
                32, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();
        assertNotEquals(h1, h2);
        assertFalse(runtime.isLive(h1));

        // Format change: RGBA8_UNORM (Angelica) -> RGBA8_SRGB (Forge).
        long h3 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(32 * 16 * 4, (byte) 3),
                32, 16, hash.getAndIncrement(), RGBA_SRGB, COLOR);
        slots.releaseUnclaimed();
        assertNotEquals(h2, h3);
        assertFalse(runtime.isLive(h2));

        // Purpose change: DATA -> HEIGHTMAP on height slot.
        long p1 = slots.upload(PersistentTextures.ATLAS_HEIGHT, directBytes(16 * 16, (byte) 4),
                16, 16, hash.getAndIncrement(), R8, DATA);
        long p2 = slots.upload(PersistentTextures.ATLAS_HEIGHT, directBytes(16 * 16, (byte) 5),
                16, 16, hash.getAndIncrement(), R8, HEIGHTMAP);
        slots.releaseUnclaimed();
        assertNotEquals(p1, p2);
        assertFalse(runtime.isLive(p1));
        assertEquals(3, slots.fallbackCreateCount());
        assertEquals(0, slots.overwrittenCount());
    }

    @Test
    void directXAndOpenGlNormalsAreNeverOverwrittenWhileOctahedralNormalsOverwriteInPlace() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);
        var hash = new AtomicLong(1);

        long dx1 = slots.upload("dx_normal", directBytes(16 * 16 * 4, (byte) 1),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, TexturePurpose.NORMAL_DX);
        long dx2 = slots.upload("dx_normal", directBytes(16 * 16 * 4, (byte) 2),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, TexturePurpose.NORMAL_DX);
        assertNotEquals(dx1, dx2);
        assertFalse(runtime.isLive(dx1));

        long ogl1 = slots.upload("ogl_normal", directBytes(16 * 16 * 4, (byte) 3),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, TexturePurpose.NORMAL_OGL);
        long ogl2 = slots.upload("ogl_normal", directBytes(16 * 16 * 4, (byte) 4),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, TexturePurpose.NORMAL_OGL);
        assertNotEquals(ogl1, ogl2);
        assertFalse(runtime.isLive(ogl1));
        assertTrue(runtime.overwrittenHandles.isEmpty());

        long oth1 = slots.upload(PersistentTextures.ATLAS_NORMAL, directBytes(16 * 16 * 2, (byte) 5),
                16, 16, hash.getAndIncrement(), RG8, NORMAL_OTH);
        slots.releaseUnclaimed();
        long oth2 = slots.upload(PersistentTextures.ATLAS_NORMAL, directBytes(16 * 16 * 2, (byte) 6),
                16, 16, hash.getAndIncrement(), RG8, NORMAL_OTH);
        assertEquals(oth1, oth2);
        assertEquals(List.of(oth1), runtime.overwrittenHandles);
    }

    @Test
    void refusedOverwriteLogsWarningDestroysOldHandleAndFallsBackToCreate() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);
        var warnings = new ArrayList<String>();
        slots.setWarningListener((msg, err) -> warnings.add(msg));
        var hash = new AtomicLong(1);

        long h1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 1),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        runtime.failOverwrite = true;
        long h2 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 2),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        assertNotEquals(h1, h2);
        assertFalse(runtime.isLive(h1));
        assertTrue(runtime.isLive(h2));
        assertEquals(1, slots.overwriteFailureCount());
        assertEquals(1, slots.fallbackCreateCount());
        assertEquals(1, warnings.size());
    }

    @Test
    void failedOversizeProbePreservesExistingDownsampledSlotForInPlaceOverwrite() {
        var runtime = new MockUploader();
        runtime.failCreateAboveWidth = 16;
        var slots = new PersistentTextures(runtime);
        var hash = new AtomicLong(1);

        // Reload 1 falls back from 32x32 to 16x16.
        slots.beginReload();
        assertThrows(IllegalStateException.class, () -> slots.upload(PersistentTextures.ATLAS_ALBEDO,
                directBytes(32 * 32 * 4, (byte) 1), 32, 32, hash.getAndIncrement(), RGBA_UNORM, COLOR));
        long downsampled1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 2),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        // Reload 2 probes 32x32 (fails), then falls back to 16x16 and overwrites the existing 16x16 handle in place.
        slots.beginReload();
        assertThrows(IllegalStateException.class, () -> slots.upload(PersistentTextures.ATLAS_ALBEDO,
                directBytes(32 * 32 * 4, (byte) 3), 32, 32, hash.getAndIncrement(), RGBA_UNORM, COLOR));
        long downsampled2 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 4),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        assertEquals(downsampled1, downsampled2);
        assertEquals(1, slots.createdCount());
        assertEquals(1, slots.overwrittenCount());
        assertTrue(runtime.destroyedHandles.isEmpty());
    }

    @Test
    void stillReferencedHandleRefusesOverwriteRetiresSafelyAndDestroysOnceUnreferenced() {
        var patches = new ArrayList<TexturePatch>();
        var destroyCounts = new LinkedHashMap<Long, Integer>();
        var nextTex = new AtomicLong(500);
        var textures = new RemixTextureStore(
                info -> nextTex.getAndIncrement(),
                path -> nextTex.getAndIncrement(),
                handle -> destroyCounts.merge(handle, 1, Integer::sum));
        var materials = new RemixMaterialStore(info -> 1L, handle -> {}, textures);
        var slots = PersistentTextures.forScene(textures, info -> {
            for (var entry : info.entries) {
                patches.addAll(List.of(entry.patches));
            }
        });
        var warnings = new ArrayList<String>();
        slots.setWarningListener((msg, err) -> warnings.add(msg));

        slots.beginReload();
        long h1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 8 * 4, (byte) 7),
                8, 8, 1L, RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        // A live material still holds a reference to h1 during the reload attempt.
        var strayMaterial = materials.create(MaterialInfo.builder().albedoTexture(h1).build());
        assertEquals(1, textures.referenceCount(h1));

        slots.beginReload();
        long h2 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 8 * 4, (byte) 9),
                8, 8, 2L, RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        assertNotEquals(h1, h2);
        assertTrue(patches.isEmpty(), "must not overwrite a still-referenced texture in place");
        assertTrue(textures.isLive(h1), "must not destroy a still-referenced texture prematurely");
        assertTrue(textures.isLive(h2));
        assertEquals(1, slots.refusedReferencedCount());
        assertEquals(1, slots.retiredCount());
        assertEquals(1, warnings.size());

        // Once the stray material releases its reference, the next drain/release destroys h1 exactly once.
        strayMaterial.close();
        assertEquals(0, textures.referenceCount(h1));
        slots.drainRetired();
        assertFalse(textures.isLive(h1));
        assertEquals(0, slots.retiredCount());
        assertEquals(1, destroyCounts.get(h1));

        slots.destroyAll();
        slots.destroyAll();
        assertEquals(Map.of(h1, 1, h2, 1), destroyCounts);
    }

    @Test
    void abortedReloadRollsBackNewlyCreatedChannelsAndClearsStaleClaims() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);
        var hash = new AtomicLong(1);

        // Reload 1 commits albedo + normal.
        slots.beginReload();
        long albedo1 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 1),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        long normal1 = slots.upload(PersistentTextures.ATLAS_NORMAL, directBytes(16 * 16 * 2, (byte) 2),
                16, 16, hash.getAndIncrement(), RG8, NORMAL_OTH);
        slots.releaseUnclaimed();

        // Reload 2 overwrites normal, creates brand-new height, then aborts before committing.
        slots.beginReload();
        long normal2 = slots.upload(PersistentTextures.ATLAS_NORMAL, directBytes(16 * 16 * 2, (byte) 3),
                16, 16, hash.getAndIncrement(), RG8, NORMAL_OTH);
        assertEquals(normal1, normal2);
        long abortedHeight = slots.upload(PersistentTextures.ATLAS_HEIGHT, directBytes(16 * 16, (byte) 4),
                16, 16, hash.getAndIncrement(), R8, HEIGHTMAP);
        slots.abortReload();

        assertFalse(runtime.isLive(abortedHeight), "brand-new channel from aborted reload must be destroyed");
        assertTrue(runtime.isLive(albedo1));
        assertTrue(runtime.isLive(normal1));
        assertEquals(2, slots.slotCount());

        // Reload 3 uploads ONLY albedo; normal's aborted claim must NOT prevent releaseUnclaimed from destroying it.
        slots.beginReload();
        long albedo3 = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 5),
                16, 16, hash.getAndIncrement(), RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();

        assertEquals(albedo1, albedo3);
        assertTrue(runtime.isLive(albedo1));
        assertFalse(runtime.isLive(normal1), "unclaimed channel must be destroyed after earlier aborted claim");
        assertEquals(1, slots.slotCount());
    }

    @Test
    void releaseUnclaimedWithoutPriorUploadKeepsExistingSlots() {
        var runtime = new MockUploader();
        var slots = new PersistentTextures(runtime);

        long albedo = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 1),
                16, 16, 1L, RGBA_UNORM, COLOR);
        slots.releaseUnclaimed();
        slots.releaseUnclaimed();
        long again = slots.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(16 * 16 * 4, (byte) 2),
                16, 16, 2L, RGBA_UNORM, COLOR);

        assertEquals(albedo, again);
        assertTrue(runtime.isLive(albedo));
        assertTrue(runtime.destroyedHandles.isEmpty());
    }

    @Test
    void sceneReloadOverwritesExactRowPitchesAndFinalCloseDestroysEachHandleExactlyOnce() {
        var nextTex = new AtomicLong(1000);
        var destroyCounts = new LinkedHashMap<Long, Integer>();
        var liveTextures = new LinkedHashSet<Long>();
        var patches = new ArrayList<TexturePatch>();
        var textures = new RemixTextureStore(
                info -> {
                    long h = nextTex.getAndIncrement();
                    liveTextures.add(h);
                    return h;
                },
                path -> {
                    long h = nextTex.getAndIncrement();
                    liveTextures.add(h);
                    return h;
                },
                handle -> {
                    assertTrue(liveTextures.remove(handle), "double destroy of handle " + handle);
                    destroyCounts.merge(handle, 1, Integer::sum);
                });
        var nextMat = new AtomicLong(1);
        var materials = new RemixMaterialStore(info -> nextMat.getAndIncrement(), handle -> {}, textures);
        var backend = new RemixMeshStore.Backend() {
            @Override public long create(MeshInfo description) { return 1L; }
            @Override public void destroy(long mesh) {}
            @Override public void draw(long mesh, Transform transform, int category, long blend) {}
            @Override public long add(long mesh, Transform transform, int category, long blend) { return 1L; }
            @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {}
            @Override public void remove(long instance) {}
        };
        var terrainLights = new RemixLightStore(textures, 1L << 59, info -> 1L, h -> {}, h -> {});
        var skyLights = new RemixLightStore(textures, 1L << 60, info -> 1L, h -> {}, h -> {});
        var scene = new RendererScene(materials, backend, false, terrainLights, skyLights, info -> {
            for (var entry : info.entries) {
                patches.addAll(List.of(entry.patches));
            }
        });

        var persistent = scene.blockAtlasTextures();
        assertNotNull(persistent);
        var terrainMats = new ArrayList<RemixMaterialStore.Material>();
        var host = new RendererScene.HostResources() {
            @Override public void finishPendingFrame() {}
            @Override public void clearSpecialEntityPlacements() {}
            @Override public void releaseEntityTextures() {}
            @Override public void resetTerrainState() {}
            @Override public void releaseBlockAtlas() {
                for (var m : terrainMats) m.close();
                terrainMats.clear();
            }
            @Override public void releaseWaterMaterials() {}
            @Override public void closeTerrainHostResources() {}
            @Override public void clearCloudShadows() {}
            @Override public void closeCloudShadows() {}
            @Override public void resetSkyLightState() {}
            @Override public void resetWorldState() {}
            @Override public void resetWorldCoverage() {}
            @Override public void closeHostResources() {}
        };

        // Initial atlas build (albedo RGBA8_UNORM + normal RG8_UNORM + roughness R8_UNORM).
        persistent.beginReload();
        long albedo = persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 1),
                8, 4, 1L, RGBA_UNORM, COLOR);
        long normal = persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 2),
                8, 4, 2L, RG8, NORMAL_OTH);
        long rough = persistent.upload(PersistentTextures.ATLAS_ROUGHNESS, directBytes(8 * 4, (byte) 3),
                8, 4, 3L, R8, DATA);
        terrainMats.add(scene.materials().create(MaterialInfo.builder()
                .albedoTexture(albedo).normalTexture(normal).build()));
        scene.entityMaterials().create(MaterialInfo.builder().albedoTexture(albedo).build());
        persistent.releaseUnclaimed();

        // Reload releases entity + terrain materials, then re-uploads with identical handles via full-texture patches.
        scene.reloadResources(host);
        assertEquals(0, textures.referenceCount(albedo));
        assertEquals(0, textures.referenceCount(normal));

        persistent.beginReload();
        assertEquals(albedo, persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 4),
                8, 4, 4L, RGBA_UNORM, COLOR));
        assertEquals(normal, persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 5),
                8, 4, 5L, RG8, NORMAL_OTH));
        assertEquals(rough, persistent.upload(PersistentTextures.ATLAS_ROUGHNESS, directBytes(8 * 4, (byte) 6),
                8, 4, 6L, R8, DATA));
        terrainMats.add(scene.materials().create(MaterialInfo.builder()
                .albedoTexture(albedo).normalTexture(normal).build()));
        persistent.releaseUnclaimed();

        assertEquals(3, patches.size());
        assertEquals(8 * 4, patches.get(0).rowPitch);
        assertEquals(RGBA_UNORM, patches.get(0).format);
        assertEquals(8 * 2, patches.get(1).rowPitch);
        assertEquals(RG8, patches.get(1).format);
        assertEquals(8, patches.get(2).rowPitch);
        assertEquals(R8, patches.get(2).format);
        assertTrue(destroyCounts.isEmpty(), "reload must not destroy reused block-atlas textures");

        // Final scene close (and redundant calls) must destroy every handle exactly once.
        scene.close(host);
        persistent.destroyAll();
        scene.close(host);

        assertTrue(liveTextures.isEmpty());
        assertEquals(0, persistent.slotCount());
        assertEquals(0, persistent.retiredCount());
        assertEquals(Map.of(albedo, 1, normal, 1, rough, 1), destroyCounts);
    }

    @Test
    void reloadReusesHandlesWhileExplicitSuspendReleasesAndAllowsCleanReenableAndClose() {
        var nextTex = new AtomicLong(2000);
        var destroyCounts = new LinkedHashMap<Long, Integer>();
        var liveTextures = new LinkedHashSet<Long>();
        var patches = new ArrayList<TexturePatch>();
        var textures = new RemixTextureStore(
                info -> {
                    long h = nextTex.getAndIncrement();
                    liveTextures.add(h);
                    return h;
                },
                path -> {
                    long h = nextTex.getAndIncrement();
                    liveTextures.add(h);
                    return h;
                },
                handle -> {
                    assertTrue(liveTextures.remove(handle), "double destroy of handle " + handle);
                    destroyCounts.merge(handle, 1, Integer::sum);
                });
        var nextMat = new AtomicLong(1);
        var materials = new RemixMaterialStore(info -> nextMat.getAndIncrement(), handle -> {}, textures);
        var backend = new RemixMeshStore.Backend() {
            @Override public long create(MeshInfo description) { return 1L; }
            @Override public void destroy(long mesh) {}
            @Override public void draw(long mesh, Transform transform, int category, long blend) {}
            @Override public long add(long mesh, Transform transform, int category, long blend) { return 1L; }
            @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {}
            @Override public void remove(long instance) {}
        };
        var terrainLights = new RemixLightStore(textures, 1L << 59, info -> 1L, h -> {}, h -> {});
        var skyLights = new RemixLightStore(textures, 1L << 60, info -> 1L, h -> {}, h -> {});
        var scene = new RendererScene(materials, backend, false, terrainLights, skyLights, info -> {
            for (var entry : info.entries) {
                patches.addAll(List.of(entry.patches));
            }
        });

        var persistent = scene.blockAtlasTextures();
        assertNotNull(persistent);
        var terrainMats = new ArrayList<RemixMaterialStore.Material>();
        var host = new RendererScene.HostResources() {
            @Override public void finishPendingFrame() {}
            @Override public void clearSpecialEntityPlacements() {}
            @Override public void releaseEntityTextures() {}
            @Override public void resetTerrainState() {}
            @Override public void releaseBlockAtlas() {
                for (var m : terrainMats) m.close();
                terrainMats.clear();
            }
            @Override public void releaseWaterMaterials() {}
            @Override public void closeTerrainHostResources() {}
            @Override public void clearCloudShadows() {}
            @Override public void closeCloudShadows() {}
            @Override public void resetSkyLightState() {}
            @Override public void resetWorldState() {}
            @Override public void resetWorldCoverage() {}
            @Override public void closeHostResources() {}
        };

        // 1. Initial upload (albedo + normal + roughness) and bind terrain + entity materials.
        persistent.beginReload();
        long albedo1 = persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 1),
                8, 4, 1L, RGBA_UNORM, COLOR);
        long normal1 = persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 2),
                8, 4, 2L, RG8, NORMAL_OTH);
        long rough1 = persistent.upload(PersistentTextures.ATLAS_ROUGHNESS, directBytes(8 * 4, (byte) 3),
                8, 4, 3L, R8, DATA);
        terrainMats.add(scene.materials().create(MaterialInfo.builder()
                .albedoTexture(albedo1).normalTexture(normal1).build()));
        scene.entityMaterials().create(MaterialInfo.builder().albedoTexture(albedo1).build());
        persistent.releaseUnclaimed();

        // 2. Normal world switch (clearWorld(..., false)) keeps block atlas and materials intact.
        scene.clearWorld(host, false);
        assertEquals(3, persistent.slotCount());
        assertEquals(Set.of(albedo1, normal1, rough1), liveTextures);
        assertTrue(destroyCounts.isEmpty());

        // 3. F3+T resource reload (reloadResources) reuses the exact same handles via in-place overwrite.
        scene.reloadResources(host);
        assertEquals(3, persistent.slotCount());
        assertTrue(destroyCounts.isEmpty(), "reloadResources must retain persistent slots for overwrite");
        persistent.beginReload();
        assertEquals(albedo1, persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 4),
                8, 4, 4L, RGBA_UNORM, COLOR));
        assertEquals(normal1, persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 5),
                8, 4, 5L, RG8, NORMAL_OTH));
        assertEquals(rough1, persistent.upload(PersistentTextures.ATLAS_ROUGHNESS, directBytes(8 * 4, (byte) 6),
                8, 4, 6L, R8, DATA));
        terrainMats.add(scene.materials().create(MaterialInfo.builder()
                .albedoTexture(albedo1).normalTexture(normal1).build()));
        scene.entityMaterials().create(MaterialInfo.builder().albedoTexture(albedo1).build());
        persistent.releaseUnclaimed();
        assertEquals(3, persistent.createdCount());
        assertEquals(3, persistent.overwrittenCount());
        assertEquals(3, patches.size());
        assertTrue(destroyCounts.isEmpty());

        // 4. Explicit suspension (/rtxremix off -> clearWorld(..., true)) releases unreferenced block-atlas
        //    handles immediately while keeping the scene/device open. Repeated suspend is a safe no-op.
        scene.clearWorld(host, true);
        scene.clearWorld(host, true);
        assertEquals(0, persistent.slotCount());
        assertEquals(0, persistent.retiredCount());
        assertTrue(liveTextures.isEmpty(), "explicit suspend must not keep holding previous block atlas");
        assertEquals(Map.of(albedo1, 1, normal1, 1, rough1, 1), destroyCounts);

        // 5. Re-enable (/rtxremix on) creates fresh handles, and a subsequent F3+T reload overwrites them.
        persistent.beginReload();
        long albedo2 = persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 7),
                8, 4, 7L, RGBA_UNORM, COLOR);
        long normal2 = persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 8),
                8, 4, 8L, RG8, NORMAL_OTH);
        long rough2 = persistent.upload(PersistentTextures.ATLAS_ROUGHNESS, directBytes(8 * 4, (byte) 9),
                8, 4, 9L, R8, DATA);
        assertNotEquals(albedo1, albedo2);
        assertNotEquals(normal1, normal2);
        assertNotEquals(rough1, rough2);
        terrainMats.add(scene.materials().create(MaterialInfo.builder()
                .albedoTexture(albedo2).normalTexture(normal2).build()));
        persistent.releaseUnclaimed();

        scene.reloadResources(host);
        persistent.beginReload();
        assertEquals(albedo2, persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 10),
                8, 4, 10L, RGBA_UNORM, COLOR));
        assertEquals(normal2, persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 11),
                8, 4, 11L, RG8, NORMAL_OTH));
        assertEquals(rough2, persistent.upload(PersistentTextures.ATLAS_ROUGHNESS, directBytes(8 * 4, (byte) 12),
                8, 4, 12L, R8, DATA));
        terrainMats.add(scene.materials().create(MaterialInfo.builder()
                .albedoTexture(albedo2).normalTexture(normal2).build()));
        persistent.releaseUnclaimed();
        assertEquals(6, persistent.createdCount());
        assertEquals(6, persistent.overwrittenCount());
        assertEquals(6, patches.size());

        // 6. Final shutdown (after suspend or directly) destroys every handle across both sessions once.
        scene.clearWorld(host, true);
        assertTrue(liveTextures.isEmpty());
        scene.close(host);
        scene.close(host);
        assertEquals(0, persistent.slotCount());
        assertEquals(0, persistent.retiredCount());
        assertEquals(Map.of(albedo1, 1, normal1, 1, rough1, 1, albedo2, 1, normal2, 1, rough2, 1), destroyCounts);
        assertEquals(6, persistent.destroyedCount());
    }

    @Test
    void explicitSuspendDoesNotPrematurelyDestroyStillReferencedPersistentHandles() {
        var nextTex = new AtomicLong(3000);
        var destroyCounts = new LinkedHashMap<Long, Integer>();
        var liveTextures = new LinkedHashSet<Long>();
        var textures = new RemixTextureStore(
                info -> {
                    long h = nextTex.getAndIncrement();
                    liveTextures.add(h);
                    return h;
                },
                path -> {
                    long h = nextTex.getAndIncrement();
                    liveTextures.add(h);
                    return h;
                },
                handle -> {
                    assertTrue(liveTextures.remove(handle), "double destroy of handle " + handle);
                    destroyCounts.merge(handle, 1, Integer::sum);
                });
        var nextMat = new AtomicLong(1);
        var materials = new RemixMaterialStore(info -> nextMat.getAndIncrement(), handle -> {}, textures);
        var backend = new RemixMeshStore.Backend() {
            @Override public long create(MeshInfo description) { return 1L; }
            @Override public void destroy(long mesh) {}
            @Override public void draw(long mesh, Transform transform, int category, long blend) {}
            @Override public long add(long mesh, Transform transform, int category, long blend) { return 1L; }
            @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {}
            @Override public void remove(long instance) {}
        };
        var terrainLights = new RemixLightStore(textures, 1L << 59, info -> 1L, h -> {}, h -> {});
        var skyLights = new RemixLightStore(textures, 1L << 60, info -> 1L, h -> {}, h -> {});
        var scene = new RendererScene(materials, backend, false, terrainLights, skyLights, patch -> {});
        var persistent = scene.blockAtlasTextures();
        var warnings = new ArrayList<String>();
        persistent.setWarningListener((msg, err) -> warnings.add(msg));

        var host = new RendererScene.HostResources() {
            @Override public void finishPendingFrame() {}
            @Override public void clearSpecialEntityPlacements() {}
            @Override public void releaseEntityTextures() {}
            @Override public void resetTerrainState() {}
            @Override public void releaseBlockAtlas() {}
            @Override public void releaseWaterMaterials() {}
            @Override public void closeTerrainHostResources() {}
            @Override public void clearCloudShadows() {}
            @Override public void closeCloudShadows() {}
            @Override public void resetSkyLightState() {}
            @Override public void resetWorldState() {}
            @Override public void resetWorldCoverage() {}
            @Override public void closeHostResources() {}
        };

        persistent.beginReload();
        long albedo1 = persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 1),
                8, 4, 1L, RGBA_UNORM, COLOR);
        long normal1 = persistent.upload(PersistentTextures.ATLAS_NORMAL, directBytes(8 * 4 * 2, (byte) 2),
                8, 4, 2L, RG8, NORMAL_OTH);
        persistent.releaseUnclaimed();

        // A stray material in scene.materials() still holds a reference to albedo1 during suspend.
        var stray = scene.materials().create(MaterialInfo.builder().albedoTexture(albedo1).build());

        scene.clearWorld(host, true);
        assertFalse(textures.isLive(normal1), "unreferenced channel must be released on suspend");
        assertTrue(textures.isLive(albedo1), "still-referenced channel must NOT be destroyed early on suspend");
        assertEquals(0, persistent.slotCount());
        assertEquals(1, persistent.retiredCount());
        assertEquals(1, warnings.size());
        assertEquals(Map.of(normal1, 1), destroyCounts);

        // Repeated suspend while still referenced stays safe; re-enabling allocates a fresh handle.
        scene.clearWorld(host, true);
        assertTrue(textures.isLive(albedo1));
        persistent.beginReload();
        long albedo2 = persistent.upload(PersistentTextures.ATLAS_ALBEDO, directBytes(8 * 4 * 4, (byte) 3),
                8, 4, 3L, RGBA_UNORM, COLOR);
        persistent.releaseUnclaimed();
        assertNotEquals(albedo1, albedo2);

        // Closing the stray material lets suspend or final scene.close destroy albedo1 cleanly once.
        stray.close();
        scene.close(host);
        assertTrue(liveTextures.isEmpty());
        assertEquals(Map.of(normal1, 1, albedo1, 1, albedo2, 1), destroyCounts);
    }
}
