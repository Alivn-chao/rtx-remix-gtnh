package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.SceneCamera;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class P0BEntityDepthTest {
    private static final float[] TRI_A = {
            -0.15f, -0.6f, 0f,
             0.15f, -0.6f, 0f,
             0.0f,   0.6f, 0f
    };
    private static final float[] TRI_B = {
            -0.25f, -0.5f, 0.1f,
             0.25f, -0.5f, 0.1f,
             0.0f,   0.5f, 0.1f
    };

    private static FloatBuffer triBuffer(float[] data, int padBefore, int padAfter) {
        FloatBuffer buf = FloatBuffer.allocate(padBefore + data.length + padAfter);
        buf.position(padBefore);
        buf.put(data);
        buf.position(padBefore);
        buf.limit(padBefore + data.length);
        return buf;
    }

    private static FloatBuffer triBuffer(float[] data) {
        return FloatBuffer.wrap(data.clone());
    }

    private static final class FakeBuffers implements EntityDepthMeshes.BufferOps {
        int nextId = 1;
        final Deque<Integer> recycled = new ArrayDeque<>();
        final Set<Integer> live = new HashSet<>();
        int created;
        int uploaded;
        int deleted;
        boolean failCreate;
        boolean failUpload;
        boolean recycleIds;
        int lastCreatedId;
        int lastDeletedId;

        @Override
        public int create() {
            if (failCreate) return 0;
            int id = (recycleIds && !recycled.isEmpty()) ? recycled.removeFirst() : nextId++;
            live.add(id);
            created++;
            lastCreatedId = id;
            return id;
        }

        @Override
        public void upload(int buffer, FloatBuffer positions) {
            if (failUpload) throw new IllegalStateException("simulated upload failure");
            assertTrue(live.contains(buffer), "upload on dead buffer " + buffer);
            uploaded++;
        }

        @Override
        public void delete(int buffer) {
            assertTrue(live.remove(buffer), "double delete or unknown buffer " + buffer);
            deleted++;
            lastDeletedId = buffer;
            if (recycleIds) recycled.addFirst(buffer);
        }
    }

    @Test
    void eliminatesNonAdjacentDuplicatesAndPreservesFirstAppearanceOrder() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var mesh = store.retain(triBuffer(TRI_A));
        var a = new Matrix4f().translation(-0.5f, 0f, 0f);
        var b = new Matrix4f().translation(0.5f, 0f, 0f);
        var c = new Matrix4f().translation(0f, 0.3f, 0f);

        var ab = new GeometryDepthMask.ShapeBatch();
        store.collect(ab, mesh, a);
        store.collect(ab, mesh, b);
        assertTrue(ab.matches(0, mesh, a));
        assertTrue(ab.matches(1, mesh, b));
        assertFalse(ab.matches(2, mesh, a));
        assertEquals(0, store.duplicateDraws());

        var aab = new GeometryDepthMask.ShapeBatch();
        store.collect(aab, mesh, a);
        store.collect(aab, mesh, a);
        store.collect(aab, mesh, b);
        assertTrue(aab.matches(0, mesh, a));
        assertTrue(aab.matches(1, mesh, b));
        assertFalse(aab.matches(2, mesh, b));
        assertEquals(1, store.duplicateDraws());

        var aba = new GeometryDepthMask.ShapeBatch();
        store.collect(aba, mesh, a);
        store.collect(aba, mesh, b);
        store.collect(aba, mesh, a);
        assertTrue(aba.matches(0, mesh, a));
        assertTrue(aba.matches(1, mesh, b));
        assertFalse(aba.matches(2, mesh, a));
        assertEquals(2, store.duplicateDraws());

        var abcba = new GeometryDepthMask.ShapeBatch();
        store.collect(abcba, mesh, a);
        store.collect(abcba, mesh, b);
        store.collect(abcba, mesh, c);
        store.collect(abcba, mesh, b);
        store.collect(abcba, mesh, a);
        assertTrue(abcba.matches(0, mesh, a));
        assertTrue(abcba.matches(1, mesh, b));
        assertTrue(abcba.matches(2, mesh, c));
        assertFalse(abcba.matches(3, mesh, b));
        assertEquals(4, store.duplicateDraws());

        store.release(mesh);
        assertEquals(0, store.retainedBytes());
        assertTrue(fake.live.isEmpty());
    }

    @Test
    void reuseDisabledKeepsAllDrawsAndDisablesKeySharing() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(false, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var buf = triBuffer(TRI_A);
        var m1 = store.retain(buf);
        var m2 = store.retain(buf);
        assertNotSame(m1, m2);
        assertEquals(2, store.actualUploads());
        assertEquals(0, store.sharedUploads());
        assertEquals(0, store.retainedBytes());

        var a = new Matrix4f().translation(-0.5f, 0f, 0f);
        var b = new Matrix4f().translation(0.5f, 0f, 0f);
        var aba = new GeometryDepthMask.ShapeBatch();
        store.collect(aba, m1, a);
        store.collect(aba, m1, b);
        store.collect(aba, m1, a);
        assertTrue(aba.matches(0, m1, a));
        assertTrue(aba.matches(1, m1, b));
        assertTrue(aba.matches(2, m1, a));
        assertEquals(0, store.duplicateDraws());

        store.release(m1);
        store.release(m2);
        assertTrue(fake.live.isEmpty());
    }

    @Test
    void hitsExistingKeyNearBudgetWithoutEnlargingCapOrCopyingNewNearLimitMiss() {
        var fake = new FakeBuffers();
        int cap = 18; // Room for exactly two 9-float triangles
        var store = new EntityDepthMeshes(true, cap, fake);
        var bufA = triBuffer(TRI_A, 3, 5);
        var bufB = triBuffer(TRI_B, 2, 4);
        var bufC = triBuffer(new float[] { 0f, 0f, 0f, 0.2f, 0f, 0f, 0f, 0.2f, 0f });

        var a = store.retain(bufA);
        assertEquals(3, bufA.position());
        assertEquals(12, bufA.limit());
        var b = store.retain(bufB);
        assertEquals(cap * Float.BYTES, store.retainedBytes());
        assertEquals(2, store.retainedMeshes());
        assertEquals(2, store.actualUploads());

        // Cache is completely FULL (0 floats remaining), yet existing keys MUST still hit.
        var aHit = store.retain(bufA);
        var bHit = store.retain(bufB);
        assertSame(a, aHit);
        assertSame(b, bHit);
        assertEquals(3, bufA.position());
        assertEquals(12, bufA.limit());
        assertEquals(2, bufB.position());
        assertEquals(11, bufB.limit());
        assertEquals(2, store.actualUploads());
        assertEquals(2, store.sharedUploads());
        assertEquals(cap * Float.BYTES, store.retainedBytes());

        // New key near limit uploads independently without enlarging the cap.
        var c = store.retain(bufC);
        assertNotSame(a, c);
        assertEquals(3, store.actualUploads());
        assertEquals(2, store.retainedMeshes());
        assertEquals(cap * Float.BYTES, store.retainedBytes());

        // Releasing original refs keeps hot refs alive and valid.
        store.release(a);
        store.release(b);
        assertEquals(2, store.retainedMeshes());
        assertEquals(cap * Float.BYTES, store.retainedBytes());
        assertEquals(1, aHit.references());
        assertEquals(1, bHit.references());
        assertTrue(fake.live.contains(aHit.buffer()));

        store.release(aHit);
        store.release(bHit);
        store.release(c);
        assertEquals(0, store.retainedMeshes());
        assertEquals(0, store.retainedBytes());
        assertTrue(fake.live.isEmpty());
    }

    @Test
    void oversizedAndInvalidInputsStayConservativeAndPreserveBufferState() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, 12, fake);

        assertThrows(IllegalArgumentException.class, () -> store.retain(null));

        // Oversized (> maxComponents)
        var huge = triBuffer(new float[15], 4, 3);
        var mHuge1 = store.retain(huge);
        var mHuge2 = store.retain(huge);
        assertNotSame(mHuge1, mHuge2);
        assertEquals(0, store.retainedBytes());
        assertEquals(4, huge.position());
        assertEquals(19, huge.limit());

        // Not a multiple of 3 floats
        var badStride = triBuffer(new float[] { 0, 0, 0, 1 }, 1, 2);
        var mBad1 = store.retain(badStride);
        var mBad2 = store.retain(badStride);
        assertNotSame(mBad1, mBad2);
        assertEquals(0, store.retainedBytes());
        assertEquals(1, badStride.position());
        assertEquals(5, badStride.limit());

        // Non-finite coordinates (NaN and Infinity)
        var nanBuf = triBuffer(new float[] { Float.NaN, 0, 0, 1, 0, 0, 0, 1, 0 }, 2, 1);
        var mNan1 = store.retain(nanBuf);
        var mNan2 = store.retain(nanBuf);
        assertNotSame(mNan1, mNan2);
        assertEquals(0, store.retainedBytes());
        assertEquals(2, nanBuf.position());
        assertEquals(11, nanBuf.limit());

        var infBuf = triBuffer(new float[] { Float.POSITIVE_INFINITY, 0, 0, 1, 0, 0, 0, 1, 0 });
        var mInf = store.retain(infBuf);
        assertEquals(0, store.retainedBytes());

        // Direct buffer position and limit preservation
        FloatBuffer direct = BufferUtils.createFloatBuffer(15);
        direct.position(3).put(TRI_A).position(3).limit(12);
        var d1 = store.retain(direct);
        var d2 = store.retain(direct);
        assertSame(d1, d2);
        assertEquals(3, direct.position());
        assertEquals(12, direct.limit());

        // Read-only buffer support
        FloatBuffer ro = direct.asReadOnlyBuffer();
        var d3 = store.retain(ro);
        assertSame(d1, d3);
        assertEquals(3, ro.position());
        assertEquals(12, ro.limit());

        store.release(mHuge1);
        store.release(mHuge2);
        store.release(mBad1);
        store.release(mBad2);
        store.release(mNan1);
        store.release(mNan2);
        store.release(mInf);
        store.release(d1);
        store.release(d2);
        store.release(d3);
        assertTrue(fake.live.isEmpty());
    }

    @Test
    void handlesHashCollisionsWithoutFalseMergesOrLostDedup() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var m1 = store.retain(triBuffer(TRI_A));
        var m2 = store.retain(triBuffer(TRI_B));
        var batch = new GeometryDepthMask.ShapeBatch();

        Matrix4f[] poses = new Matrix4f[16];
        for (int i = 0; i < poses.length; i++) {
            poses[i] = new Matrix4f().translation(i * 0.1f - 0.8f, 0f, 0f);
        }
        int forcedHash = 42;
        // Insert 16 distinct poses of m1 and 16 of m2 ALL with the exact same forced hash.
        for (int i = 0; i < poses.length; i++) {
            store.collect(batch, m1, poses[i], forcedHash);
        }
        for (int i = 0; i < poses.length; i++) {
            store.collect(batch, m2, poses[i], forcedHash);
        }
        assertEquals(0, store.duplicateDraws());
        // Now re-submit all 32 in reverse order — every single one must be deduped despite 100% collision.
        for (int i = poses.length - 1; i >= 0; i--) {
            store.collect(batch, m1, poses[i], forcedHash);
            store.collect(batch, m2, poses[i], forcedHash);
        }
        assertEquals(32, store.duplicateDraws());
        assertFalse(batch.matches(32, m1, poses[0]));

        store.release(m1);
        store.release(m2);
    }

    @Test
    void interleavedMultiBatchesBatchClearAndMutableTransformReuseWorkCorrectly() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var mesh = store.retain(triBuffer(TRI_A));
        var b1 = new GeometryDepthMask.ShapeBatch();
        var b2 = new GeometryDepthMask.ShapeBatch();
        var scratch = new Matrix4f();

        scratch.translation(-0.5f, 0f, 0f);
        store.collect(b1, mesh, scratch);
        scratch.translation(0.5f, 0f, 0f);
        store.collect(b2, mesh, scratch);
        scratch.translation(0.25f, 0f, 0f);
        store.collect(b1, mesh, scratch);
        scratch.translation(-0.5f, 0f, 0f);
        store.collect(b1, mesh, scratch); // duplicate in b1
        store.collect(b2, mesh, scratch); // NEW in b2!
        assertEquals(1, store.duplicateDraws());
        assertTrue(b1.matches(0, mesh, new Matrix4f().translation(-0.5f, 0f, 0f)));
        assertTrue(b1.matches(1, mesh, new Matrix4f().translation(0.25f, 0f, 0f)));
        assertFalse(b1.matches(2, mesh, new Matrix4f().translation(-0.5f, 0f, 0f)));
        assertTrue(b2.matches(0, mesh, new Matrix4f().translation(0.5f, 0f, 0f)));
        assertTrue(b2.matches(1, mesh, new Matrix4f().translation(-0.5f, 0f, 0f)));

        // Cross-frame clear of b1 must not suppress identical pose in next frame of b1.
        b1.clear();
        scratch.translation(0.25f, 0f, 0f);
        store.collect(b1, mesh, scratch);
        assertEquals(1, store.duplicateDraws());
        assertTrue(b1.matches(0, mesh, new Matrix4f().translation(0.25f, 0f, 0f)));

        // Single-element clear + re-add
        b1.clear();
        scratch.translation(0.25f, 0f, 0f);
        store.collect(b1, mesh, scratch);
        assertEquals(1, store.duplicateDraws());
        scratch.translation(-0.25f, 0f, 0f);
        store.collect(b1, mesh, scratch);
        scratch.translation(0.25f, 0f, 0f);
        store.collect(b1, mesh, scratch);
        assertEquals(2, store.duplicateDraws());

        // > 4 interleaved batches evicts LRU cleanly with zero false merges.
        var extra = new GeometryDepthMask.ShapeBatch[6];
        for (int i = 0; i < extra.length; i++) {
            extra[i] = new GeometryDepthMask.ShapeBatch();
            store.collect(extra[i], mesh, new Matrix4f().translation(i * 0.1f, 0f, 0f));
        }
        for (int i = 0; i < extra.length; i++) {
            assertTrue(extra[i].matches(0, mesh, new Matrix4f().translation(i * 0.1f, 0f, 0f)));
        }
        store.release(mesh);
    }

    @Test
    void sceneOriginShiftAndNegativeZeroStayDistinct() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var mesh = store.retain(triBuffer(TRI_A));
        var camera = new SceneCamera();
        var proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 256f);
        camera.update(new Matrix4f(), proj, 0, 0, 0);
        var batch = new GeometryDepthMask.ShapeBatch();
        var pose = new Matrix4f().translation(0f, 0f, -2f);
        var clip1 = new Matrix4f();
        var clip2 = new Matrix4f();
        camera.modelToRaster(pose, 0, 0, clip1);
        camera.modelToRaster(pose, 1, 0, clip2);
        assertNotEquals(clip1, clip2);
        store.collect(batch, mesh, clip1);
        store.collect(batch, mesh, clip2);
        store.collect(batch, mesh, clip1);
        assertEquals(1, store.duplicateDraws());
        assertTrue(batch.matches(0, mesh, clip1));
        assertTrue(batch.matches(1, mesh, clip2));
        assertFalse(batch.matches(2, mesh, clip1));

        // JOML Matrix4f.equals treats -0.0f and +0.0f as distinct bits; verify we agree.
        var posZero = new Matrix4f().translation(0.0f, 0f, 0f);
        var negZero = new Matrix4f().translation(-0.0f, 0f, 0f);
        assertNotEquals(posZero, negZero);
        var zBatch = new GeometryDepthMask.ShapeBatch();
        store.collect(zBatch, mesh, posZero);
        store.collect(zBatch, mesh, negZero);
        assertEquals(1, store.duplicateDraws());
        assertTrue(zBatch.matches(0, mesh, posZero));
        assertTrue(zBatch.matches(1, mesh, negZero));

        store.release(mesh);
    }

    @Test
    void recycledBufferIdAndMidUploadFailureNeverCorruptLiveMeshes() {
        var fake = new FakeBuffers();
        fake.recycleIds = true;
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);

        var bufA = triBuffer(TRI_A);
        var bufB = triBuffer(TRI_B);
        var oldMesh = store.retain(bufA);
        int idA = oldMesh.buffer();
        var batch = new GeometryDepthMask.ShapeBatch();
        var pose = new Matrix4f().translation(0f, 0f, 0f);
        store.collect(batch, oldMesh, pose);
        store.release(oldMesh);
        assertFalse(fake.live.contains(idA));

        // New mesh receives the exact same recycled buffer ID.
        var newMesh = store.retain(bufB);
        assertEquals(idA, newMesh.buffer());
        assertNotSame(oldMesh, newMesh);
        store.collect(batch, newMesh, pose);
        // Must NOT be falsely deduped against oldMesh!
        assertEquals(0, store.duplicateDraws());
        assertTrue(batch.matches(0, oldMesh, pose));
        assertTrue(batch.matches(1, newMesh, pose));

        // Mid-upload failure must NOT delete live newMesh or disturb retainedBytes.
        long bytesBefore = store.retainedBytes();
        int liveBefore = fake.live.size();
        fake.failUpload = true;
        var bufC = triBuffer(new float[] { 0, 0, 0, 0.3f, 0, 0, 0, 0.3f, 0 });
        bufC.position(0).limit(9);
        assertThrows(IllegalStateException.class, () -> store.retain(bufC));
        assertEquals(0, bufC.position());
        assertEquals(9, bufC.limit());
        assertEquals(bytesBefore, store.retainedBytes());
        assertEquals(liveBefore, fake.live.size());
        assertTrue(fake.live.contains(newMesh.buffer()));

        // create() returning 0 fails cleanly without deleting live meshes.
        fake.failUpload = false;
        fake.failCreate = true;
        assertThrows(IllegalStateException.class, () -> store.retain(bufC));
        assertEquals(bytesBefore, store.retainedBytes());
        assertTrue(fake.live.contains(newMesh.buffer()));

        // Recovery after failure succeeds.
        fake.failCreate = false;
        var recovered = store.retain(bufC);
        assertNotNull(recovered);
        assertEquals(bytesBefore + 9L * Float.BYTES, store.retainedBytes());

        // Double release is a safe no-op.
        store.release(newMesh);
        store.release(newMesh);
        store.release(recovered);
        assertEquals(0, store.retainedBytes());
        assertEquals(0, store.retainedMeshes());
        assertTrue(fake.live.isEmpty());
    }

    @Test
    void scalesTo1024UniqueAndDuplicatePartsWithoutQuadraticGrowth() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var mesh = store.retain(triBuffer(TRI_A));
        var dupBatch = new GeometryDepthMask.ShapeBatch();
        var uniqBatch = new GeometryDepthMask.ShapeBatch();
        var a = new Matrix4f().translation(-0.4f, 0f, 0f);
        var b = new Matrix4f().translation(0.4f, 0f, 0f);

        for (int i = 0; i < 1024; i++) {
            store.collect(dupBatch, mesh, (i & 1) == 0 ? a : b);
        }
        assertTrue(dupBatch.matches(0, mesh, a));
        assertTrue(dupBatch.matches(1, mesh, b));
        assertFalse(dupBatch.matches(2, mesh, a));
        assertEquals(1022, store.duplicateDraws());

        for (int i = 0; i < 1024; i++) {
            store.collect(uniqBatch, mesh, new Matrix4f().translation((i - 512) * 0.001f, 0f, 0f));
        }
        assertEquals(1022, store.duplicateDraws());
        assertTrue(uniqBatch.matches(0, mesh, new Matrix4f().translation(-512 * 0.001f, 0f, 0f)));
        assertTrue(uniqBatch.matches(1023, mesh, new Matrix4f().translation(511 * 0.001f, 0f, 0f)));

        // Re-submit all 1024 unique poses in reverse order: all 1024 must be omitted.
        for (int i = 1023; i >= 0; i--) {
            store.collect(uniqBatch, mesh, new Matrix4f().translation((i - 512) * 0.001f, 0f, 0f));
        }
        assertEquals(2046, store.duplicateDraws());
        store.release(mesh);
    }

    @Test
    void cutoutDifferencesProduceSeparateDepthKeys() {
        var fake = new FakeBuffers();
        var store = new EntityDepthMeshes(true, EntityDepthMeshes.MAX_COMPONENTS, fake);
        var solid = store.retain(triBuffer(TRI_A));
        var holeCutout = store.retain(triBuffer(TRI_B));
        assertNotSame(solid, holeCutout);
        assertEquals(2, store.actualUploads());
        assertEquals(2, store.retainedMeshes());

        // Cutout difference: same pose, distinct depth meshes (cutout hole vs solid) must NEVER be merged.
        var batch = new GeometryDepthMask.ShapeBatch();
        var pose = new Matrix4f().translation(0f, 0f, 0f);
        store.collect(batch, solid, pose);
        store.collect(batch, holeCutout, pose);
        assertEquals(0, store.duplicateDraws());
        assertTrue(batch.matches(0, solid, pose));
        assertTrue(batch.matches(1, holeCutout, pose));

        store.release(solid);
        store.release(holeCutout);
        assertTrue(fake.live.isEmpty());
    }

    @Test
    void nearLimitGiantBufferLookupDoesNotCopyPositionArray() {
        var fake = new FakeBuffers();
        int cap = EntityDepthMeshes.MAX_COMPONENTS;
        var store = new EntityDepthMeshes(true, cap, fake);
        int giantFloats = ((cap - 9) / 3) * 3;
        var giant = BufferUtils.createFloatBuffer(giantFloats);
        giant.put(0, 1.0f);
        var resident = store.retain(giant);

        // Second buffer differs only at index 0, same length, cannot fit in remaining budget (<= 9 floats).
        var nearMiss = BufferUtils.createFloatBuffer(giantFloats);
        nearMiss.put(0, 2.0f);

        // Verify both hit and miss near the 4 MiB cap allocate far less than the ~4 MiB array size.
        var bean = java.lang.management.ManagementFactory.getThreadMXBean();
        if (bean instanceof com.sun.management.ThreadMXBean sunBean && sunBean.isThreadAllocatedMemorySupported()) {
            @SuppressWarnings("deprecation")
            long tid = Thread.currentThread().getId();
            long beforeHit = sunBean.getThreadAllocatedBytes(tid);
            var hit = store.retain(giant);
            long hitAlloc = sunBean.getThreadAllocatedBytes(tid) - beforeHit;
            assertSame(resident, hit);
            assertTrue(hitAlloc < 65536, "near-limit hit copied giant array: allocated " + hitAlloc + " bytes");

            long beforeMiss = sunBean.getThreadAllocatedBytes(tid);
            var miss = store.retain(nearMiss);
            long missAlloc = sunBean.getThreadAllocatedBytes(tid) - beforeMiss;
            assertNotSame(resident, miss);
            assertTrue(missAlloc < 65536, "near-limit miss copied giant array: allocated " + missAlloc + " bytes");
            assertEquals(giantFloats * (long) Float.BYTES, store.retainedBytes());
            store.release(hit);
            store.release(miss);
        } else {
            var hit = store.retain(giant);
            var miss = store.retain(nearMiss);
            assertSame(resident, hit);
            assertNotSame(resident, miss);
            store.release(hit);
            store.release(miss);
        }
        assertEquals(0, giant.position());
        assertEquals(giantFloats, giant.limit());
        assertEquals(0, nearMiss.position());
        assertEquals(giantFloats, nearMiss.limit());
        store.release(resident);
        assertEquals(0, store.retainedBytes());
        assertTrue(fake.live.isEmpty());
    }
}
