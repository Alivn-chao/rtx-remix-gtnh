package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.Transform;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RemixEntitySubmitterTest {
    @Test
    void submitsCapturedTriangleWithRemixWinding() {
        var backend = new RecordingBackend();
        backend.expectedVertices = 3;
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var material = materialStore.create(new MaterialInfo());
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(3 * HardcodedVertex.STRIDE),
                    MeshUploader.Topology.TRIANGLES);
            assertTrue(submitter.capture(new Object(), "opaque", geometry, new Matrix4f(), 0, 0));
            assertEquals(1, submitter.publish(owner -> true, key -> new RemixEntitySubmitter.SurfaceBinding(material, 23), 0, 0));
            assertEquals(List.of("mesh", "add 100 at 0.0"), backend.calls);
            submitter.clearWorld();
            meshes.clear();
            material.close();
        }
    }

    @Test
    void sharesGeometryWhileKeepingOwnerPosesAndRetiringMissingParts() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var material = materialStore.create(new MaterialInfo());
        var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var first = new Object();
            var second = new Object();
            var vertices = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE);
            var geometry = new CapturedEntityGeometry(vertices);
            var pose = new Matrix4f().translation(12, 5, 2);

            submitter.capture(first, "cutout", geometry, pose, 1024, 0);
            submitter.capture(second, "cutout", new CapturedEntityGeometry(vertices), new Matrix4f(), 2048, 0);
            vertices.put(0, (byte) 1);
            pose.translation(100, 0, 0);
            assertEquals(2, submitter.publish(owner -> true, key -> surface, 2048, 0));
            assertEquals(List.of("mesh", "add 100 at -1012.0", "add 101 at 0.0"), backend.calls);

            var published = new ArrayList<Object>();
            assertTrue(submitter.capture(first, "cutout", geometry, pose, 2048, 0, () -> published.add(first)));
            assertTrue(submitter.capture(second, "cutout", geometry, pose, 2048, 0, () -> published.add(second)));
            assertTrue(published.isEmpty());
            assertEquals(1, submitter.publish(owner -> owner == first, key -> surface, 2048, 0));
            assertEquals(List.of(first), published);
            assertEquals(List.of("update 100 at 100.0", "remove 101"), backend.calls.subList(3, 5));

            assertEquals(0, submitter.publish(owner -> true, key -> surface, 2048, 0));
            assertEquals(0, submitter.publish(owner -> true, key -> surface, 2048, 0));
            assertEquals(List.of("remove 100", "destroy"), backend.calls.subList(5, 7));
            material.close();
        }
    }

    @Test
    void submitsViewModelAndWorldInstancesWithTheSameMesh() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var world = new Object();
            var hand = new Object();
            var pose = new Matrix4f();

            assertTrue(submitter.capture(world, "opaque", geometry, pose, 0, 0));
            assertTrue(submitter.capture(hand, "opaque", geometry, pose, 0, 0, InstanceCategoryBit.VIEW_MODEL, null));
            assertEquals(2, submitter.publish(owner -> true, key -> surface, 0, 0));
            assertEquals(List.of("mesh", "add 100 at 0.0", "add 101 at 0.0"), backend.calls);
            assertEquals(List.of(0, InstanceCategoryBit.VIEW_MODEL), backend.categories);

            pose.translation(1, 0, 0);
            assertTrue(submitter.capture(world, "opaque", geometry, pose, 0, 0));
            assertEquals(1, submitter.publish(owner -> true, key -> surface, 0, 0));
            assertEquals(List.of("update 100 at 1.0", "remove 101"), backend.calls.subList(3, 5));
            submitter.clearWorld();
            meshes.clear();
        }
    }

    @Test
    void discardsSingleOwnerAndReportsUnboundSurfaces() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var supported = new Object();
            var partial = new Object();
            var missingTexture = new Object();
            var pose = new Matrix4f();

            assertTrue(submitter.capture(supported, "pig", geometry, pose, 0, 0));
            assertTrue(submitter.capture(partial, "pig", geometry, pose, 0, 0));
            assertTrue(submitter.capture(partial, "pig", geometry, pose, 0, 0));
            assertTrue(submitter.capture(missingTexture, "missing", geometry, pose, 0, 0));
            submitter.discardOwner(partial);

            var dropped = new ArrayList<Object>();
            assertEquals(1, submitter.publish(owner -> true,
                    key -> "missing".equals(key) ? null : surface, 0, 0, dropped::add));
            assertEquals(List.of(missingTexture), dropped);
            assertEquals(List.of("mesh", "add 100 at 0.0"), backend.calls);
            submitter.clearWorld();
            meshes.clear();
        }
    }

    @Test
    void dropsAllPartsOfOwnerAtomicallyWhenOnePartFailsSurfaceBinding() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var partialPig = new Object();
            var validItem = new Object();
            var pose = new Matrix4f();

            assertTrue(submitter.capture(partialPig, "ok-head", geometry, pose, 0, 0));
            assertTrue(submitter.capture(partialPig, "ok-body", geometry, pose, 0, 0));
            assertTrue(submitter.capture(partialPig, "missing-leg", geometry, pose, 0, 0));
            assertTrue(submitter.capture(validItem, "ok-item", geometry, pose, 0, 0));
            assertTrue(submitter.capture(validItem, "ok-item", geometry, pose, 0, 0));

            var dropped = new ArrayList<Object>();
            assertEquals(2, submitter.publish(owner -> true,
                    key -> "missing-leg".equals(key) ? null : surface, 0, 0, dropped::add));
            assertEquals(List.of(partialPig), dropped);
            assertEquals(2, backend.calls.stream().filter(call -> call.startsWith("add ")).count());

            // Once the missing texture recovers, all three parts of the pig publish cleanly.
            dropped.clear();
            assertTrue(submitter.capture(partialPig, "ok-head", geometry, pose, 0, 0));
            assertTrue(submitter.capture(partialPig, "ok-body", geometry, pose, 0, 0));
            assertTrue(submitter.capture(partialPig, "missing-leg", geometry, pose, 0, 0));
            assertEquals(3, submitter.publish(owner -> true, key -> surface, 0, 0, dropped::add));
            assertTrue(dropped.isEmpty());
            submitter.clearWorld();
            meshes.clear();
        }
    }

    private static final class RecordingBackend implements RemixMeshStore.Backend {
        private final List<String> calls = new ArrayList<>();
        private final List<Integer> categories = new ArrayList<>();
        private long nextInstance = 100;
        private int expectedVertices = 4;

        @Override public long create(MeshInfo description) {
            var surface = description.surfaces[0];
            assertEquals(expectedVertices, surface.vertexCount);
            assertEquals(0, surface.vertexBuffer.get(0));
            var indices = surface.indexBuffer.asIntBuffer();
            assertEquals(expectedVertices == 3 ? 3 : 6, surface.indexCount);
            assertEquals(0, indices.get(0));
            assertEquals(2, indices.get(1));
            assertEquals(1, indices.get(2));
            calls.add("mesh");
            return 2;
        }

        @Override public void destroy(long mesh) { calls.add("destroy"); }
        @Override public void draw(long mesh, Transform transform, int category, long blend) { fail("Expected retained part"); }
        @Override public long add(long mesh, Transform transform, int category, long blend) {
            assertEquals(23, blend);
            categories.add(category);
            long instance = nextInstance++;
            calls.add("add " + instance + " at " + transform.matrix[3]);
            return instance;
        }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {
            assertEquals(23, blend);
            calls.add("update " + instance + " at " + transform.matrix[3]);
        }
        @Override public void remove(long instance) { calls.add("remove " + instance); }
    }
}
