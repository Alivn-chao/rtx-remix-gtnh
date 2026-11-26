package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import org.junit.jupiter.api.Test;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RendererSceneTest {
    @Test
    void sceneClearsEntityPlacementsAndReleasesMeshesBeforeReloadingHostTextures() {
        var fixture = new Fixture(false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, memory -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, memory -> {});
            var submitter = fixture.scene.<String>attachEntities(uploader);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var owner = new Object();
            var pose = new Matrix4f();
            submitter.capture(owner, "texture", geometry, pose, 0, 0);
            submitter.publish(ignored -> true, key -> new RemixEntitySubmitter.SurfaceBinding(
                    fixture.scene.entityMaterials().create(new MaterialInfo()), 0), 0, 0);

            fixture.scene.clearWorld(fixture, false);
            assertEquals(List.of("create", "add", "finish frame", "remove"), fixture.calls);

            submitter.capture(owner, "texture", geometry, pose, 0, 0);
            submitter.publish(ignored -> true, key -> fail("World clear retains reusable meshes"), 0, 0);
            fixture.scene.reloadResources(fixture);
            assertEquals(List.of("add", "finish frame", "remove", "destroy mesh", "destroy material",
                    "release entity textures"), fixture.calls.subList(4, fixture.calls.size()));

            submitter.capture(owner, "texture", geometry, pose, 0, 0);
            assertEquals(1, submitter.publish(ignored -> true, key -> new RemixEntitySubmitter.SurfaceBinding(
                    fixture.scene.entityMaterials().create(new MaterialInfo()), 0), 0, 0));
            assertEquals(List.of("create", "add"), fixture.calls.subList(10, fixture.calls.size()));
            fixture.scene.close(fixture);
        }
    }

    @Test
    void chunksDropInFlightUploadAfterSceneReloadAndKeepTheNewCapture() {
        var fixture = new Fixture(false);
        var events = new ArrayList<String>();
        var section = new TerrainSection(0, 0, 0, new Object(), () -> false);
        class TerrainHost implements ChunkManager.Host<String, String, String> {
            ChunkManager<String, String, String> manager;

            @Override public boolean prepareMaterials(String frame) { return true; }
            @Override public List<String> splitSurfaces(List<String> surfaces) { return surfaces; }
            @Override public String buildSection(String frame, TerrainSection current, List<String> surfaces) {
                if (frame.equals("old atlas")) {
                    fixture.scene.reloadTerrain(() -> events.add("release old atlas"));
                    manager.accept(section, 2, 10, 20, () -> List.of("fresh"));
                }
                return surfaces.get(0);
            }
            @Override public void requestRebuild(String frame, TerrainSection current) { fail("No backpressure"); }
            @Override public void retireSection(String assets) { fail("No replaced resident"); }
            @Override public void discardSection(String assets) { events.add("discard " + assets); }
            @Override public void releaseHostSection(String assets) { events.add("release " + assets); }
            @Override public void sectionChanged(String previous, String replacement) { events.add("publish " + replacement); }
        }
        var host = new TerrainHost();
        var manager = fixture.scene.attachTerrain(host, false, value -> value);
        host.manager = manager;

        manager.accept(section, 1, 10, 20, () -> List.of("stale"));
        assertFalse(manager.update("old atlas", 0, 0, 0));
        assertEquals(0, manager.residentCount());
        assertEquals(1, manager.captureStatus().pending());

        assertTrue(manager.update("new atlas", 0, 0, 0));
        assertEquals(1, manager.residentCount());
        assertEquals(0, manager.captureStatus().pending());
        fixture.scene.clearTerrain();
        assertEquals(List.of("release old atlas", "discard stale", "publish fresh", "release fresh"), events);
    }

    @Test
    void retainedMeshKeepsMaterialThroughPresentationAndUpdatesOnlyWhenNeeded() {
        var fixture = new Fixture(true);
        var mesh = fixture.createMesh();
        var transform = new Transform();
        mesh.show(transform, 0, 10, 0, 0);
        mesh.show(transform, 0, 10, 0, 0);
        mesh.show(transform, 0, 10, 256, 0);
        mesh.show(transform, 0, 20, 256, 0);
        mesh.hide();
        mesh.show(transform, 0, 20, 256, 0);
        mesh.retire();
        mesh.retire();

        assertFalse(mesh.available());
        assertTrue(fixture.scene.terrain().needsRetirementFrame());
        fixture.scene.terrain().releaseReady();
        assertThrows(IllegalStateException.class, fixture.material::close);
        assertEquals(List.of("create", "add", "update", "update", "remove", "add", "remove"), fixture.calls);

        fixture.scene.terrain().framePresented();
        fixture.scene.terrain().releaseReady();
        fixture.material.close();
        assertEquals(List.of("create", "add", "update", "update", "remove", "add", "remove", "destroy mesh",
                "destroy material"), fixture.calls);
    }

    @Test
    void worldClearPreservesMaterialsAndAtlasReloadReleasesThemBeforeTextures() {
        var fixture = new Fixture(false);
        var mesh = fixture.createMesh();
        mesh.show(new Transform(), 0, 0, 0, 0);
        mesh.show(new Transform(), 0, 0, 0, 0);
        fixture.scene.clearTerrain();
        fixture.createMesh();
        fixture.scene.reloadTerrain(() -> {
            fixture.material.close();
            fixture.calls.add("destroy atlas");
        });
        assertEquals(List.of("create", "draw", "draw", "destroy mesh", "create", "destroy mesh",
                "destroy material", "destroy atlas"), fixture.calls);
    }

    @Test
    void failedMeshDestructionKeepsMaterialsLiveUntilRetried() {
        var fixture = new Fixture(true);
        fixture.createMesh().retire();
        fixture.failDestroy = true;
        assertThrows(IllegalStateException.class, () -> fixture.scene.reloadTerrain(fixture.material::close));
        assertThrows(IllegalStateException.class, fixture.material::close);
        assertEquals(1, fixture.scene.terrain().retirementCount());

        fixture.failDestroy = false;
        fixture.scene.closeTerrain(() -> fixture.calls.add("destroy atlas"), () -> fixture.calls.add("destroy water"));
        assertEquals(0, fixture.scene.terrain().retirementCount());
        assertEquals(List.of("create", "destroy mesh", "destroy mesh", "destroy material", "destroy atlas",
                "destroy water"), fixture.calls);
    }

    @Test
    void unpublishedMeshCanBeDiscardedWithoutWaitingForAFrame() {
        var fixture = new Fixture(true);
        fixture.createMesh().discard();
        assertFalse(fixture.scene.terrain().needsRetirementFrame());
        fixture.material.close();
        assertThrows(IllegalArgumentException.class, fixture::createMesh);
        assertEquals(List.of("create", "destroy mesh", "destroy material"), fixture.calls);
    }

    private static final class Fixture implements RemixMeshStore.Backend, RendererScene.HostResources {
        final List<String> calls = new ArrayList<>();
        final RendererScene scene;
        final RemixMaterialStore.Material material;
        boolean failDestroy;

        Fixture(boolean retained) {
            var materials = new RemixMaterialStore(info -> 1, handle -> calls.add("destroy material"));
            var terrainLights = new RemixLightStore(null, 1, info -> 1, handle -> {}, handle -> {});
            var skyLights = new RemixLightStore(null, 2, info -> 2, handle -> {}, handle -> {});
            scene = new RendererScene(materials, this, retained, terrainLights, skyLights, patch -> {});
            material = materials.create(new MaterialInfo());
        }

        RemixMeshStore.Mesh createMesh() {
            var mesh = new MeshInfo(2);
            mesh.surfaces = new MeshInfoSurfaceTriangles[]{new MeshInfoSurfaceTriangles(), new MeshInfoSurfaceTriangles()};
            return scene.terrain().create(mesh, List.of(material, material), 256);
        }

        @Override
        public long create(MeshInfo description) {
            for (var surface : description.surfaces) assertEquals(1, surface.material);
            calls.add("create");
            return 2;
        }

        @Override public void destroy(long mesh) {
            calls.add("destroy mesh");
            if (failDestroy) throw new IllegalStateException("Mesh destruction failed");
        }
        @Override public void draw(long mesh, Transform transform, int category, long blend) { calls.add("draw"); }
        @Override public long add(long mesh, Transform transform, int category, long blend) {
            calls.add("add");
            return 3;
        }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {
            calls.add("update");
        }
        @Override public void remove(long instance) { calls.add("remove"); }

        @Override public void finishPendingFrame() { calls.add("finish frame"); }
        @Override public void clearSpecialEntityPlacements() {}
        @Override public void releaseEntityTextures() { calls.add("release entity textures"); }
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
    }
}
