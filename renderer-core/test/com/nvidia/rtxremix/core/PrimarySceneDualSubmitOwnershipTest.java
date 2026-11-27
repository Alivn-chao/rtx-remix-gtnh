package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reproducible core regressions auditing:
 * 1. {@code primaryScene} dual RTX submissions per host frame (2x submit, 2x present, 2x framePresented,
 *    identical CameraInfo, per-frame entity wipe+re-add, and CLEAR_CUTOUT <-> CLEAR_VOLUME flipping).
 * 2. Ownership transitions across chunk publish, translucent index re-sort (preserved mesh version),
 *    AE2/fallback {@code opaqueComplete = false}, and chunk unload ({@code isDisposed}).
 */
class PrimarySceneDualSubmitOwnershipTest {
    @Test
    void primaryScenePerformsTwoRtxSubmitsPresentsAndEntityClearCyclesPerSingleHostFrame() {
        var backend = new RecordingBackend();
        var submitCount = new AtomicInteger();
        var presentCalls = new ArrayList<Boolean>();
        var presentedCameras = new ArrayList<CameraInfo>();
        var framePresentedCount = new AtomicInteger();

        var textures = new RemixTextureStore(info -> 10, path -> 10, handle -> {});
        var materials = new RemixMaterialStore(info -> 1, handle -> {}, textures);
        var terrainLights = new RemixLightStore(null, 1, info -> 1, handle -> {}, handle -> {});
        var skyLights = new RemixLightStore(null, 2, info -> 2, handle -> {}, handle -> {});
        var scene = new RendererScene(materials, backend, true, terrainLights, skyLights, patch -> {});
        var material = materials.create(new MaterialInfo());

        var sectionOwner = new Object();
        var section = new TerrainSection(0, 64, 0, sectionOwner, () -> false, true, true);
        var clearCutoutHandle = new long[1];
        var clearVolumeHandle = new long[1];
        var chunks = scene.attachTerrain(new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection s, List<String> surfaces) {
                var opaque = new TerrainSectionMeshes.Layer<>(createMesh(scene, material), "opaqueDepth");
                var water = new TerrainSectionMeshes.Layer<>(createMesh(scene, material), "waterDepth");
                var clearCutout = new TerrainSectionMeshes.Layer<String>(createMesh(scene, material), null);
                clearCutoutHandle[0] = backend.lastCreatedMesh;
                var clearVolume = new TerrainSectionMeshes.Layer<>(createMesh(scene, material), "clearDepth");
                clearVolumeHandle[0] = backend.lastCreatedMesh;
                return new TerrainSectionMeshes<>(opaque, null, water, null,
                        new TerrainSectionMeshes.ClearGlass<>(clearCutout, clearVolume), null, "meta");
            }
            @Override public void requestRebuild(String frame, TerrainSection s) {}
            @Override public void releaseDepth(String depth) {}
            @Override public void sectionChanged(String previous, String replacement) {}
        }, false, s -> s);

        chunks.accept(section, 1, 16, 32, () -> List.of("initial"));
        assertTrue(chunks.update("frame", 8, 68, 8));

        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, mem -> {})) {
            var entities = scene.<String>attachEntities(new MeshUploader(indices, ByteBuffer::allocateDirect, mem -> {}));
            var entityOwner = new Object();
            var entityGeometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var entityBinding = new RemixEntitySubmitter.SurfaceBinding(
                    scene.entityMaterials().create(new MaterialInfo()), 0);

            // Seed one retained entity from previous host frame
            entities.capture(entityOwner, "entityTex", entityGeometry, new Matrix4f(), 0, 0);
            assertEquals(1, entities.publish(o -> true, k -> entityBinding, 0, 0));
            backend.events.clear();

            var nativeFrame = new RemixFrameState(submitCount::incrementAndGet, InteropInfo::new, info -> {},
                    (acquired, show) -> {
                        presentCalls.add(show);
                        scene.terrain().framePresented();
                        framePresentedCount.incrementAndGet();
                    });
            var coordinator = new RendererFrameCoordinator<>(true, nativeFrame, new CompositeDepthFrame<String>(),
                    () -> false, presentedCameras::add);

            var camera = new CameraInfo();
            var host = new RendererFrameCoordinator.PrimaryTerrainHost<String, String>() {
                @Override public String prepareTarget(String frame) { return "fbo0"; }
                @Override public CameraInfo captureCamera(String frame) { return camera; }
                @Override public boolean prepareTerrainCoverage(String frame, String target) { return true; }
                @Override public int publishPrimaryTerrain(String frame) {
                    // Mirrors RemixSession.publishPrimaryTerrain (L386-389):
                    // wipes retained entities and flips clear glass back to CLEAR_CUTOUT.
                    entities.clearWorld();
                    return chunks.draw(new ChunkManager.DrawState(8, 68, 8, 0, 0,
                            false, false, false, false, 0, 0), (m, a, o, l, w) -> {});
                }
                @Override public boolean compositePrimaryTerrain(String target, InteropInfo images) { return true; }
                @Override public int publishTerrain(String frame, boolean capturedTranslucency) {
                    return chunks.draw(new ChunkManager.DrawState(8, 68, 8, 0, 0,
                            true, false, true, false, 0, 0), (m, a, o, l, w) -> {});
                }
                @Override public int publishEntities(String frame) {
                    entities.capture(entityOwner, "entityTex", entityGeometry, new Matrix4f(), 0, 0);
                    return entities.publish(o -> true, k -> entityBinding, 0, 0);
                }
                @Override public void prepareEnvironment(String frame, String target) {}
                @Override public boolean hasTranslucentGeometry() { return true; }
                @Override public boolean compositeOpaque(String target, InteropInfo images, int terrainSections,
                        boolean keepHostDepth, boolean preserveLaterRaster) { return true; }
            };

            // Execute ONE single Minecraft host frame
            coordinator.beginWorld();
            assertTrue(coordinator.renderPrimaryTerrain(host, "mcFrame1", () -> chunks.coversOpaque(0, 64, 0, sectionOwner, 1)));
            assertTrue(coordinator.deferOpaqueCapture(() -> true));
            var tCap = coordinator.beginDeferredTranslucent("fbo0", () -> {});
            assertNotNull(tCap);
            assertTrue(coordinator.finishDeferredTranslucent(tCap, "fbo0", () -> {}));
            coordinator.submitLateCapturedOpaque();
            coordinator.endWorld();
            coordinator.presentWindow(true, () -> true);

            // Prove [OWN-DS-01]: ONE Minecraft frame caused 2 submits, 2 presents, 2 retirement ticks, identical CameraInfo
            assertEquals(2, submitCount.get(), "Single host frame issues 2 RTX api.submit() calls");
            assertEquals(List.of(false, true), presentCalls,
                    "Native window mode calls api.present() twice per host frame (skipSwapchain=1, then skipSwapchain=0)");
            assertEquals(2, framePresentedCount.get(), "Terrain retirement clock advances twice per single host frame");
            assertEquals(2, presentedCameras.size());
            assertSame(presentedCameras.get(0), presentedCameras.get(1),
                    "Both RTX submissions reuse the exact same CameraInfo (zero camera motion between divergent scenes)");

            // Prove per-frame entity wipe+re-add and CLEAR_CUTOUT <-> CLEAR_VOLUME toggling inside the same host frame
            assertTrue(backend.events.contains("remove"), "publishPrimaryTerrain destroys retained entity instances every frame");
            assertTrue(backend.events.contains("add:" + clearCutoutHandle[0])
                            && backend.events.contains("add:" + clearVolumeHandle[0]),
                    "Same host frame switches clear glass from CLEAR_CUTOUT (" + clearCutoutHandle[0]
                            + ") to CLEAR_VOLUME (" + clearVolumeHandle[0] + "): " + backend.events);
        }
    }

    @Test
    void chunkOwnershipTransitionsCoverPublishTranslucentResortFallbackAndUnload() {
        var backend = new RecordingBackend();
        var textures = new RemixTextureStore(info -> 10, path -> 10, handle -> {});
        var materials = new RemixMaterialStore(info -> 1, handle -> {}, textures);
        var terrainLights = new RemixLightStore(null, 1, info -> 1, handle -> {}, handle -> {});
        var skyLights = new RemixLightStore(null, 2, info -> 2, handle -> {}, handle -> {});
        var scene = new RendererScene(materials, backend, true, terrainLights, skyLights, patch -> {});
        var material = materials.create(new MaterialInfo());

        var disposed = new AtomicBoolean(false);
        var sectionOwner = new Object();
        var retiredDepths = new ArrayList<String>();

        var chunks = scene.attachTerrain(new ChunkManager.Host<String, String, String, String>() {
            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public TerrainSectionMeshes<String, String> buildSection(String frame, TerrainSection s, List<String> surfaces) {
                String tag = surfaces.get(0);
                return new TerrainSectionMeshes<>(
                        new TerrainSectionMeshes.Layer<>(createMesh(scene, material), tag + ":opaque"),
                        null,
                        new TerrainSectionMeshes.Layer<>(createMesh(scene, material), tag + ":water"),
                        new TerrainSectionMeshes.Layer<>(createMesh(scene, material), tag + ":ice"),
                        null, null, tag);
            }
            @Override public void requestRebuild(String frame, TerrainSection s) {}
            @Override public void releaseDepth(String depth) { retiredDepths.add(depth); }
            @Override public void sectionChanged(String previous, String replacement) {}
        }, false, s -> s);

        // 1. Publish clean section (buildTime = 10, opaqueComplete = true, translucentComplete = true)
        var cleanSection = new TerrainSection(0, 64, 0, sectionOwner, disposed::get, true, true);
        chunks.accept(cleanSection, 10, 16, 32, () -> List.of("v10"));
        assertTrue(chunks.update("frame", 8, 68, 8));
        assertTrue(chunks.coversOpaque(0, 64, 0, sectionOwner, 10));

        // 2. Angelica translucent index re-sort (ChunkSortOutput) keeps geometry version = 10 intact
        var build = new TerrainSection.Build(0, 64, 0, sectionOwner, 10);
        assertTrue(chunks.coversTranslucent(build), "Translucent index re-sort preserves geometry build version 10");

        // 3. AE2 Facade/TESR added -> rebuild buildTime = 11 with opaqueComplete = false forces host fallback
        var fallbackSection = new TerrainSection(0, 64, 0, sectionOwner, disposed::get, false, true);
        chunks.accept(fallbackSection, 11, 16, 32, () -> List.of("v11"));
        assertTrue(chunks.update("frame", 8, 68, 8));
        assertFalse(chunks.coversOpaque(0, 64, 0, sectionOwner, 11),
                "Section with AE2 HOST_FALLBACK must yield opaque ownership back to host");
        assertTrue(retiredDepths.contains("v10:opaque"), "Replaced build v10 depth must retire immediately");

        // 4. Chunk unload (isDisposed = true) retires v11 assets cleanly
        disposed.set(true);
        assertTrue(chunks.update("frame", 8, 68, 8));
        assertEquals(0, chunks.residentCount(), "Disposed section must be pruned from residents");
        assertTrue(retiredDepths.contains("v11:opaque") && retiredDepths.contains("v11:water")
                && retiredDepths.contains("v11:ice"), "Unloaded section must retire all host depth buffers");
    }

    private static RemixMeshStore.Mesh createMesh(RendererScene scene, RemixMaterialStore.Material material) {
        var mesh = new MeshInfo(1);
        mesh.surfaces = new MeshInfoSurfaceTriangles[]{new MeshInfoSurfaceTriangles()};
        return scene.terrain().create(mesh, List.of(material), 128);
    }

    private static final class RecordingBackend implements RemixMeshStore.Backend {
        final List<String> events = new ArrayList<>();
        private long nextMesh = 1001;
        private long nextInstance = 1;
        long lastCreatedMesh;

        @Override public long create(MeshInfo description) {
            lastCreatedMesh = nextMesh++;
            return lastCreatedMesh;
        }
        @Override public void destroy(long mesh) { events.add("destroy:" + mesh); }
        @Override public void draw(long mesh, Transform transform, int category, long blend) { events.add("draw:" + mesh); }
        @Override public long add(long mesh, Transform transform, int category, long blend) {
            events.add("add:" + mesh);
            return nextInstance++;
        }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {
            events.add("update:" + mesh);
        }
        @Override public void remove(long instance) { events.add("remove"); }
    }
}
