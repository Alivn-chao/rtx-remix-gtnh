package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RemixParticleBatchTest {
    @Test
    void submitsDoubleSidedBucketsWithCategoryBlendAndOriginOffsetAndRetiresWhenEmpty() {
        var backend = new RecordingBackend();
        var materials = new RemixMaterialStore(info -> 7L, handle -> {});
        var particleMat = materials.create(new MaterialInfo());
        var terrainMat = materials.create(new MaterialInfo());
        var meshes = new RemixMeshStore(backend, materials, false);

        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {});
             var batch = new RemixParticleBatch(
                     new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {}),
                     meshes, ByteBuffer::allocateDirect, ignored -> {}, 101L, 202L)) {
            batch.beginCapture(1024, 0);
            for (int i = 0; i < RemixParticleBatch.INITIAL_CAPACITY + 5; i++) {
                assertTrue(batch.addQuad(RemixParticleBatch.Sheet.PARTICLE,
                        0, 0, 0, 0, 1,
                        1, 0, 0, 1, 1,
                        1, 1, 0, 1, 0,
                        0, 1, 0, 0, 0,
                        0, 0, -1, 0xFFFFFFFF, 1, 2));
            }
            assertTrue(batch.addQuad(RemixParticleBatch.Sheet.TERRAIN,
                    2, 3, 4, 0, 1,
                    3, 3, 4, 1, 1,
                    3, 4, 4, 1, 0,
                    2, 4, 4, 0, 0,
                    0, 0, -1, 0xFF808080, 3, 4));

            int submitted = batch.publish(2048, 0, sheet -> switch (sheet) {
                case PARTICLE -> particleMat;
                case TERRAIN -> terrainMat;
                case ITEM -> null;
            });
            assertEquals(RemixParticleBatch.INITIAL_CAPACITY + 6, submitted);
            assertEquals(2, batch.lastSubmittedBuckets());
            assertEquals(2, backend.draws.size());

            var particleDraw = backend.draws.get(0);
            assertEquals(InstanceCategoryBit.PARTICLE, particleDraw.category);
            assertEquals(1, particleDraw.doubleSided);
            assertEquals(101L, particleDraw.blend);
            assertEquals(-1024f, particleDraw.tx, 1e-4f);
            assertEquals(MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS, backend.surfaceFlags.get(0));

            var terrainDraw = backend.draws.get(1);
            assertEquals(0, terrainDraw.category);
            assertEquals(1, terrainDraw.doubleSided);
            assertEquals(202L, terrainDraw.blend);

            // Next empty frame retires both previous meshes cleanly.
            batch.beginCapture(2048, 0);
            assertEquals(0, batch.publish(2048, 0, sheet -> particleMat));
            assertEquals(2, backend.destroyed);

            particleMat.close();
            terrainMat.close();
        }
    }

    private record DrawCall(long mesh, int category, int doubleSided, long blend, float tx, float tz) {}

    private static final class RecordingBackend implements RemixMeshStore.Backend {
        long nextMesh = 1;
        int destroyed;
        final List<DrawCall> draws = new ArrayList<>();
        final List<Integer> surfaceFlags = new ArrayList<>();

        @Override
        public long create(MeshInfo description) {
            surfaceFlags.add(description.surfaces[0].flags);
            return nextMesh++;
        }

        @Override
        public void destroy(long mesh) {
            destroyed++;
        }

        @Override
        public void draw(long mesh, Transform transform, int category, long blend) {
            draw(mesh, transform, category, 0, blend);
        }

        @Override
        public void draw(long mesh, Transform transform, int category, int doubleSided, long blend) {
            draws.add(new DrawCall(mesh, category, doubleSided, blend, transform.matrix[3], transform.matrix[11]));
        }

        @Override public long add(long mesh, Transform transform, int category, long blend) { return 1; }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {}
        @Override public void remove(long instance) {}
    }
}
