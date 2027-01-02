package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.Transform;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RemixEntitySubmitterTest {
    @Test
    void emptyCutoutCannotOccludeItsSiblingOrClaimHostDepth() {
        var materials = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(new RecordingBackend(), materials, false);
        var depth = new RemixEntitySubmitter.DepthHost<String>() {
            public boolean includeInDepth(String key) { return true; }
            public Object uploadDepth(FloatBuffer positions) { return new Object(); }
            public void releaseDepth(Object mesh) {}
        };
        try (var material = materials.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {});
            var submitter = new RemixEntitySubmitter<>(uploader, meshes, depth);
            var pixels = ByteBuffer.allocate(8).put(3, (byte) 255);
            var skin = new RemixEntitySubmitter.SurfaceBinding(material, 23,
                    new CapturedEntityGeometry.CutoutCoverage(pixels, 2, 1));
            var owner = new Object();
            var head = texturedQuad(0);
            var overlay = texturedQuad(0.5f);
            for (int i = 0; i < 2; i++) {
                var pose = new Matrix4f().rotateY(i * 0.3926991f);
                assertTrue(submitter.capture(owner, "skin", head, pose, 0, 0));
                assertTrue(submitter.capture(owner, "skin", overlay, pose, 0, 0));
                assertEquals(1, submitter.publish(o -> true, k -> skin, 0, 0));
                assertEquals(1, submitter.submittedDepth().size());
                assertTrue(submitter.hasResidentDepthMesh("skin", head));
                assertFalse(submitter.hasResidentDepthMesh("skin", overlay));
            }
            assertEquals(0, submitter.publish(o -> false, k -> skin, 0, 0));
            assertTrue(submitter.submittedDepth().isEmpty());
            submitter.clearWorld();
            meshes.clear();
            submitter.forgetMeshes();
        }
    }

    @Test
    void changingThePixelsOfAReusedTextureIdInvalidatesOnlyItsMeshes() {
        var backend = new RecordingBackend();
        var events = backend.calls;
        var textures = new RemixTextureStore(info -> 0, Long::parseLong, id -> events.add("texture " + id));
        var materials = new RemixMaterialStore(info -> info.albedoTexture, id -> events.add("material " + id), textures);
        var meshes = new RemixMeshStore(backend, materials, false);
        var depth = new RemixEntitySubmitter.DepthHost<String>() {
            public boolean includeInDepth(String key) { return true; }
            public Object uploadDepth(FloatBuffer positions) { return new Object(); }
            public void releaseDepth(Object mesh) { events.add("depth"); }
        };
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {});
            var submitter = new RemixEntitySubmitter<>(uploader, meshes, depth);
            var pixels = ByteBuffer.allocate(8).put(7, (byte) 255);
            var old = materials.create(MaterialInfo.builder().albedoTexture(textures.createFromFile("31")).build());
            var visible = new RemixEntitySubmitter.SurfaceBinding(old, 23,
                    new CapturedEntityGeometry.CutoutCoverage(pixels, 2, 1));
            var next = materials.create(MaterialInfo.builder().albedoTexture(textures.createFromFile("32")).build());
            var empty = new RemixEntitySubmitter.SurfaceBinding(next, 23,
                    new CapturedEntityGeometry.CutoutCoverage(ByteBuffer.allocate(8), 2, 1));
            var keep = new RemixEntitySubmitter.SurfaceBinding(materials.create(new MaterialInfo()), 23);
            var owner = new Object();
            var overlay = texturedQuad(0.5f);
            var pose = new Matrix4f();
            Runnable capture = () -> {
                assertTrue(submitter.capture(owner, "id", overlay, pose, 0, 0));
                assertTrue(submitter.capture(owner, "named", overlay, pose, 0, 0));
                assertTrue(submitter.capture(owner, "other", overlay, pose, 0, 0));
            };
            capture.run();
            assertEquals(3, submitter.publish(o -> true, k -> k.equals("other") ? keep : visible, 0, 0));
            var otherDepth = submitter.submittedDepth().get(2).geometry();
            events.clear();
            // Both the numeric GL key and the queued named surface resolve to the same old material.
            submitter.invalidateMaterials(Set.of(old), () -> textures.destroy(31));
            assertFalse(submitter.hasResidentDepthMesh("id", overlay));
            assertFalse(submitter.hasResidentDepthMesh("named", overlay));
            assertTrue(submitter.hasResidentDepthMesh("other", overlay));
            assertTrue(events.isEmpty(), "last frame still refers to these assets");
            capture.run();
            assertEquals(1, submitter.publish(o -> true, k -> k.equals("other") ? keep : empty, 0, 0));
            assertEquals(1, submitter.submittedDepth().size());
            assertSame(otherDepth, submitter.submittedDepth().get(0).geometry());
            assertEquals(2, Collections.frequency(events, "destroy"));
            assertEquals(2, Collections.frequency(events, "depth"));
            assertEquals(List.of("material 31", "texture 31"), events.subList(events.size() - 2, events.size()));
            assertFalse(events.contains("mesh"));
            // Restore opaque pixels under the same keys, then reload before another publish.
            submitter.invalidateMaterials(Set.of(next), () -> textures.destroy(32));
            capture.run();
            var restored = materials.create(MaterialInfo.builder().albedoTexture(textures.createFromFile("33")).build());
            var fresh = new RemixEntitySubmitter.SurfaceBinding(restored, 23, visible.coverage());
            assertEquals(3, submitter.publish(o -> true, k -> k.equals("other") ? keep : fresh, 0, 0));
            assertEquals(3, submitter.submittedDepth().size());
            assertSame(otherDepth, submitter.submittedDepth().get(2).geometry());
            assertEquals(2, Collections.frequency(events, "mesh"));
            assertTrue(events.contains("texture 32"));
            submitter.invalidateMaterials(Set.of(restored), () -> textures.destroy(33));
            submitter.clearWorld();
            assertTrue(submitter.submittedDepth().isEmpty());
            assertEquals(1, Collections.frequency(events, "texture 33"));
            meshes.clear();
            submitter.forgetMeshes();
            materials.clear();
            textures.clear();
        }
    }

    private static CapturedEntityGeometry texturedQuad(float u) {
        var data = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(java.nio.ByteOrder.nativeOrder());
        for (int i = 0; i < 4; i++) {
            int off = i * HardcodedVertex.STRIDE;
            float x = i == 1 || i == 2 ? 1 : 0, y = i >= 2 ? 1 : 0;
            data.putFloat(off, x).putFloat(off + 4, y).putFloat(off + 24, u + x / 2).putFloat(off + 28, y);
        }
        return new CapturedEntityGeometry(data);
    }

    @Test
    void failedResolutionLeavesTheNextFrameUsable() {
        var materials = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(new RecordingBackend(), materials, false);
        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {});
            var submitter = new RemixEntitySubmitter<String>(uploader, meshes);
            var vertices = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            assertTrue(submitter.capture(new Object(), "unavailable", vertices, new Matrix4f(), 0, 0));
            assertThrows(IllegalStateException.class, () -> submitter.publish(owner -> true, surface -> {
                throw new IllegalStateException("unavailable texture");
            }, 0, 0));
            assertTrue(submitter.submittedDepth().isEmpty());
            assertEquals(0, submitter.publish(owner -> true, key -> fail(), 0, 0));
        }
    }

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
    void tracksAndReleasesEntityDepthGeometryForOpaqueWorldPartsOnly() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        var uploaded = new ArrayList<String>();
        var released = new ArrayList<String>();
        var depthHost = new RemixEntitySubmitter.DepthHost<String>() {
            private int next = 1;

            @Override
            public boolean includeInDepth(String surface) {
                return !"blended".equals(surface);
            }

            @Override
            public Object uploadDepth(FloatBuffer positions) {
                assertEquals(18, positions.remaining());
                String token = "depth-" + next++;
                uploaded.add(token);
                return token;
            }

            @Override
            public void releaseDepth(Object depth) {
                released.add((String) depth);
            }
        };
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
            var surface = new RemixEntitySubmitter.SurfaceBinding(material, 23);
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
            var submitter = new RemixEntitySubmitter<>(uploader, meshes, depthHost);
            var geometry = new CapturedEntityGeometry(ByteBuffer.allocate(4 * HardcodedVertex.STRIDE));
            var world = new Object();
            var hand = new Object();
            var blended = new Object();

            assertFalse(submitter.hasResidentDepthMesh("opaque", geometry));
            assertTrue(submitter.hasCaptureRoom(geometry.vertexCount()));
            assertTrue(submitter.capture(world, "opaque", geometry, new Matrix4f().translation(3, 4, 5), 16, 32));
            assertTrue(submitter.capture(hand, "opaque", geometry, new Matrix4f(), 16, 32,
                    InstanceCategoryBit.VIEW_MODEL, null));
            assertTrue(submitter.capture(blended, "blended", geometry, new Matrix4f(), 16, 32));
            assertEquals(3, submitter.publish(owner -> true, key -> surface, 16, 32));
            assertTrue(submitter.hasResidentDepthMesh("opaque", geometry));
            assertFalse(submitter.hasResidentDepthMesh("blended", geometry));
            assertEquals(List.of("depth-1"), uploaded);
            assertEquals(1, submitter.submittedDepth().size());
            assertEquals("depth-1", submitter.submittedDepth().get(0).geometry());
            assertTrue(released.isEmpty());

            // Retiring unused meshes after 2 frames releases the depth geometry cleanly.
            assertEquals(0, submitter.publish(owner -> true, key -> surface, 16, 32));
            assertTrue(submitter.submittedDepth().isEmpty());
            assertTrue(released.isEmpty());
            assertEquals(0, submitter.publish(owner -> true, key -> surface, 16, 32));
            assertEquals(List.of("depth-1"), released);
            assertFalse(submitter.hasResidentDepthMesh("opaque", geometry));

            // Resource reload (forgetMeshes) also releases active depth geometry.
            assertTrue(submitter.capture(world, "opaque", geometry, new Matrix4f(), 0, 0));
            assertEquals(1, submitter.publish(owner -> true, key -> surface, 0, 0));
            assertTrue(submitter.hasResidentDepthMesh("opaque", geometry));
            assertEquals(List.of("depth-1", "depth-2"), uploaded);
            submitter.clearWorld();
            meshes.clear();
            submitter.forgetMeshes();
            assertFalse(submitter.hasResidentDepthMesh("opaque", geometry));
            assertTrue(submitter.submittedDepth().isEmpty());
            assertEquals(List.of("depth-1", "depth-2"), released);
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

    @Test
    void earlyAndHandMeshesPromoteDepthOnceWithOriginalWindingAndNoSecondNativeUpload() {
        for (var topology : MeshUploader.Topology.values()) {
            var backend = new RecordingBackend();
            backend.expectedVertices = topology.verticesPerFace();
            var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
            var meshes = new RemixMeshStore(backend, materialStore, false);
            var streams = new ArrayList<List<Float>>();
            var released = new ArrayList<Object>();
            var depthHost = new RemixEntitySubmitter.DepthHost<String>() {
                public boolean includeInDepth(String key) { return true; }
                public Object uploadDepth(FloatBuffer positions) {
                    var xs = new ArrayList<Float>();
                    while (positions.hasRemaining()) {
                        xs.add(positions.get());
                        assertEquals(2.5f, positions.get());
                        assertEquals(-7.25f, positions.get());
                    }
                    streams.add(xs);
                    return xs;
                }
                public void releaseDepth(Object mesh) { released.add(mesh); }
            };
            try (var material = materialStore.create(new MaterialInfo());
                 var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, buffer -> {})) {
                var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, buffer -> {});
                var submitter = new RemixEntitySubmitter<>(uploader, meshes, depthHost);
                var bytes = ByteBuffer.allocate(backend.expectedVertices * HardcodedVertex.STRIDE)
                        .order(java.nio.ByteOrder.nativeOrder());
                for (int i = 0; i < backend.expectedVertices; i++) {
                    int start = i * HardcodedVertex.STRIDE;
                    bytes.putFloat(start, i).putFloat(start + 4, 2.5f).putFloat(start + 8, -7.25f);
                }
                var geometry = new CapturedEntityGeometry(bytes, topology);
                var owner = new Object();
                var pose = new Matrix4f();
                assertTrue(submitter.capture(owner, "skin", geometry, pose, 0, 0, 0, false, null));
                assertTrue(submitter.capture(new Object(), "skin", geometry, pose, 0, 0,
                        InstanceCategoryBit.VIEW_MODEL, null));
                assertEquals(2, submitter.publish(o -> true,
                        key -> new RemixEntitySubmitter.SurfaceBinding(material, 23), 0, 0));
                assertTrue(streams.isEmpty());
                assertFalse(submitter.hasResidentDepthMesh("skin", geometry));
                assertEquals(1, submitter.deferredDepthMeshes());
                for (int i = 0; i < 2; i++) {
                    assertTrue(submitter.capture(owner, "skin", geometry, pose, 0, 0));
                    assertEquals(1, submitter.publish(o -> true, key -> fail("material already resolved"), 0, 0));
                    assertEquals(1, submitter.submittedDepth().size());
                    assertSame(streams.get(0), submitter.submittedDepth().get(0).geometry());
                }
                assertEquals(1, Collections.frequency(backend.calls, "mesh"));
                assertEquals(1, submitter.promotedDepthMeshes());
                assertEquals(1, streams.size());
                assertEquals(topology == MeshUploader.Topology.QUADS
                        ? List.of(0f, 2f, 1f, 2f, 0f, 3f) : List.of(0f, 2f, 1f), streams.get(0));
                submitter.clearWorld();
                meshes.clear();
                submitter.forgetMeshes();
                assertEquals(streams, released);
            }
        }
    }

    @Test
    void partialAlphaCutoutUploadsOnlyOpaqueDepthRegionOnImmediateAndDeferredPromotion() {
        var backend = new RecordingBackend();
        var materialStore = new RemixMaterialStore(info -> 1, handle -> {});
        var meshes = new RemixMeshStore(backend, materialStore, false);
        var uploaded = new ArrayList<float[]>();
        var depthHost = new RemixEntitySubmitter.DepthHost<String>() {
            @Override public boolean includeInDepth(String key) { return true; }
            @Override public Object uploadDepth(FloatBuffer positions) {
                float[] copy = new float[positions.remaining()];
                positions.get(copy);
                uploaded.add(copy);
                return copy;
            }
            @Override public void releaseDepth(Object mesh) {}
        };
        try (var material = materialStore.create(new MaterialInfo());
                var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {})) {
            var uploader = new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {});
            var submitter = new RemixEntitySubmitter<>(uploader, meshes, depthHost);
            // 4x2 texture: columns 0..1 opaque, columns 2..3 transparent.
            var rgba = ByteBuffer.allocate(4 * 2 * 4);
            for (int y = 0; y < 2; y++) {
                for (int x = 0; x < 2; x++) rgba.put((y * 4 + x) * 4 + 3, (byte) 255);
            }
            var coverage = new CapturedEntityGeometry.CutoutCoverage(rgba, 4, 2);
            var binding = new RemixEntitySubmitter.SurfaceBinding(material, 23, coverage, 26);

            var data = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(java.nio.ByteOrder.nativeOrder());
            for (int i = 0; i < 4; i++) {
                int off = i * HardcodedVertex.STRIDE;
                float x = (i == 1 || i == 2) ? 1f : 0f;
                float y = i >= 2 ? 1f : 0f;
                data.putFloat(off, x).putFloat(off + 4, y).putFloat(off + 24, x).putFloat(off + 28, y);
            }
            var hat = new CapturedEntityGeometry(data);
            var owner = new Object();

            // Immediate world upload with depth.
            assertTrue(submitter.capture(owner, "hat-immediate", hat, new Matrix4f(), 0, 0));
            assertEquals(1, submitter.publish(o -> true, k -> binding, 0, 0));
            assertEquals(1, uploaded.size());
            assertEquals(18, uploaded.get(0).length);
            for (int i = 0; i < uploaded.get(0).length; i += 3) {
                assertTrue(uploaded.get(0)[i] <= 0.5001f, "Depth triangle leaked into transparent half: x=" + uploaded.get(0)[i]);
            }

            // Deferred depth upload (shadow/view-model first, world depth second) must use the same opaque cutout!
            assertTrue(submitter.capture(owner, "hat-deferred", hat, new Matrix4f(), 0, 0, 0, false, null));
            assertEquals(1, submitter.publish(o -> true, k -> binding, 0, 0));
            assertEquals(1, uploaded.size());
            assertTrue(submitter.capture(owner, "hat-deferred", hat, new Matrix4f(), 0, 0, 0, true, null));
            assertEquals(1, submitter.publish(o -> true, k -> fail("material already cached"), 0, 0));
            assertEquals(2, uploaded.size());
            assertArrayEquals(uploaded.get(0), uploaded.get(1), 1e-6f);

            submitter.clearWorld();
            meshes.clear();
            submitter.forgetMeshes();
        }
    }
}
