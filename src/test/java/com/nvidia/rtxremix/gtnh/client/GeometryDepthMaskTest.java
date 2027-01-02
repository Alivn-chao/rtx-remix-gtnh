package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;

import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryDepthMaskTest {
    @Test
    void aSmallWindowBehindTheCameraDoesNotFillAnEntireSectionMask() {
        var frustum = forwardFrustum();
        var box = DepthBounds.read(FloatBuffer.wrap(new float[]{0, 0, 10, 1, 1, 11}));
        var window = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(1, 6, 0, 0, 0, 0, null, box);
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, 0, 0, -4));
        assertFalse(GeometryDepthMask.meshInFrustum(frustum, window, 0, 0, -4));
        assertTrue(GeometryDepthMask.meshInFrustum(frustum, window, 0, 0, -16));
    }

    private static Matrix4f forwardViewProjection() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 256f);
        var view = new Matrix4f().lookAt(0f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f);
        return projection.mul(view);
    }

    private static FrustumIntersection forwardFrustum() {
        return new FrustumIntersection(forwardViewProjection());
    }

    @Test
    void sectionInFrustumKeepsVisibleAndPaddedEdgeSectionsAndRejectsBehindCamera() {
        var frustum = forwardFrustum();
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -32f),
                "section directly in front of camera must stay visible");
        assertTrue(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -17f),
                "section within 2-block BOUNDS_PADDING of near plane must stay visible");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, 16f),
                "section completely behind camera must be frustum-culled");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, 128f, -8f, -32f),
                "section far outside the right frustum plane must be culled");
        assertFalse(GeometryDepthMask.sectionInFrustum(frustum, -8f, -8f, -320f),
                "section beyond the far plane must be culled");
    }

    @Test
    void boxInClipFrustumTracksLocalBoundsAndRejectsOffscreenParts() {
        var vp = forwardViewProjection();
        var bounds = DepthBounds.read(FloatBuffer.wrap(new float[] {
                0f, 0f, 0f,
                1f, 0f, 0f,
                0f, 1f, 1f
        }));
        assertTrue(bounds.valid());
        assertEquals(0f, bounds.minX());
        assertEquals(1f, bounds.maxZ());

        var inFront = new Matrix4f(vp).translate(-0.5f, -0.5f, -10f);
        assertTrue(GeometryDepthMask.boxInClipFrustum(inFront, bounds),
                "unit chest directly ahead of camera must be visible");

        var straddlingNear = new Matrix4f(vp).translate(-0.5f, -0.5f, -0.5f);
        assertTrue(GeometryDepthMask.boxInClipFrustum(straddlingNear, bounds),
                "part straddling the near plane must stay visible");

        var rotated = new Matrix4f(vp).translate(0f, 0f, -8f).rotateY((float) Math.toRadians(45.0));
        assertTrue(GeometryDepthMask.boxInClipFrustum(rotated, bounds),
                "rotated part in view must stay visible");

        var behind = new Matrix4f(vp).translate(-0.5f, -0.5f, 4f);
        assertFalse(GeometryDepthMask.boxInClipFrustum(behind, bounds),
                "part completely behind camera must be culled");

        var offRight = new Matrix4f(vp).translate(40f, 0f, -10f);
        assertFalse(GeometryDepthMask.boxInClipFrustum(offRight, bounds),
                "part outside right clip plane must be culled");

        var pastFar = new Matrix4f(vp).translate(-0.5f, -0.5f, -300f);
        assertFalse(GeometryDepthMask.boxInClipFrustum(pastFar, bounds),
                "part beyond far plane must be culled");

        assertTrue(GeometryDepthMask.boxInClipFrustum(behind, DepthBounds.UNBOUNDED),
                "unbounded fallback must never cull");
        assertFalse(DepthBounds.read(FloatBuffer.wrap(new float[] { Float.NaN, 0f, 0f })).valid(),
                "non-finite vertices must degrade to unbounded");
    }

    @Test
    void duplicateDepthPlacementsRequireTheSameLiveMeshAndExactPose() {
        var batch = new GeometryDepthMask.ShapeBatch();
        var mesh = new Object();
        var pose = new Matrix4f().translation(1, 2, 3);
        int slot = batch.add(mesh, 7, 6, pose, DepthBounds.UNBOUNDED);
        assertTrue(batch.matches(slot, mesh, new Matrix4f(pose)));
        assertFalse(batch.matches(slot, mesh, new Matrix4f(pose).m30(Math.nextUp(1f))));
        batch.clear();
        assertFalse(batch.matches(slot, mesh, pose));
        batch.add(new Object(), 7, 6, pose, DepthBounds.UNBOUNDED);
        assertFalse(batch.matches(slot, mesh, pose));
    }

    @Test
    void weatherOnlyBorrowsTheHandAttachmentWhenWorldDepthWasSavedSeparately() {
        assertTrue(TerrainComposite.RasterAccess.WEATHER.canBorrowDepth(true));
        assertFalse(TerrainComposite.RasterAccess.WEATHER.canBorrowDepth(false));
        assertFalse(TerrainComposite.RasterAccess.COPIES.canBorrowDepth(true));
        assertTrue(TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH.canBorrowDepth(false));
    }

    @Test
    void mixedRepairPolicyRespectsOptInDefaultAndAllReuseSwitches() {
        // Default off: simultaneous section + model changes stay on full redraw.
        assertFalse(GeometryDepthMask.canRepairShapes(true, false, true, true, false, false, true));
        // Section-only change still repairs when mixed flag is off.
        assertTrue(GeometryDepthMask.canRepairShapes(true, false, true, true, false, true, true));
        // Mixed opt-in enabled requires partialShapeDepth and reuseShapeDepthMasks.
        assertTrue(GeometryDepthMask.canRepairShapes(true, true, true, true, false, false, true));
        assertTrue(GeometryDepthMask.canRepairShapes(true, true, true, true, false, false, false));
        assertFalse(GeometryDepthMask.canRepairShapes(false, true, true, true, false, false, true));
        assertFalse(GeometryDepthMask.canRepairShapes(true, true, false, true, false, false, true));
    }

    @Test
    void recycledStandaloneBufferIsRejectedWhilePagedStorageAndDifferentBuffersPass() {
        var bounds = new DepthBounds(0, 0, 0, 16, 16, 16);
        var standaloneOld = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(
                7, 6, 0, 0, -16, 0, null, bounds);
        var standaloneSameId = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(
                7, 6, 0, 0, -16, 0, null, bounds);
        var standaloneNewId = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(
                8, 6, 0, 0, -16, 0, null, bounds);
        com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthStorage page = (first, count) -> {};
        var pagedOld = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(
                7, 6, 0, 0, -16, 0, page, bounds);
        var pagedNew = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(
                7, 6, 0, 0, -16, 6, page, bounds);

        assertFalse(GeometryDepthMask.recycledStandaloneBuffer(standaloneOld, standaloneOld));
        assertTrue(GeometryDepthMask.recycledStandaloneBuffer(standaloneOld, standaloneSameId));
        assertFalse(GeometryDepthMask.recycledStandaloneBuffer(standaloneOld, standaloneNewId));
        assertFalse(GeometryDepthMask.recycledStandaloneBuffer(pagedOld, pagedNew));

        com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthStorage otherPage = (first, count) -> {};
        var otherPagedSameId = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(
                7, 6, 0, 0, -16, 0, otherPage, bounds);
        assertTrue(GeometryDepthMask.recycledStandaloneBuffer(pagedOld, otherPagedSameId),
                "different DepthStorage pages sharing a GL buffer name must fall back");
        assertTrue(GeometryDepthMask.recycledStandaloneBuffer(pagedOld, standaloneSameId),
                "paged entry replaced by standalone entry with same GL buffer name must fall back");
        assertTrue(GeometryDepthMask.recycledStandaloneBuffer(standaloneSameId, pagedOld),
                "standalone entry replaced by paged entry with same GL buffer name must fall back");
    }

    @Test
    void crossLayerOpticsRecycledBufferCheckRejectsUnprovenReuseAndIgnoresSamePageOrUnchanged() {
        var bounds = new DepthBounds(0, 0, 0, 16, 16, 16);
        com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthStorage pageA = (first, count) -> {};
        com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthStorage pageB = (first, count) -> {};
        var waterOld = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(11, 6, 0, 0, -16, 0, null, bounds);
        var waterNew = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(12, 6, 0, 0, -16, 0, null, bounds);
        var glassOld = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(13, 6, 0, 0, -16, 0, null, bounds);
        var glassRecycled = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(11, 6, 0, 0, -16, 0, null, bounds);

        assertTrue(GeometryDepthMask.hasRecycledBufferBetween(
                java.util.List.of(waterOld), java.util.List.of(waterNew), 0, 1, 1,
                java.util.List.of(glassOld), java.util.List.of(glassRecycled), 0, 1, 1),
                "standalone GL buffer name recycled from water to glass must fall back");

        var pagedWaterOld = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(21, 6, 0, 0, -16, 0, pageA, bounds);
        var pagedGlassSame = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(21, 6, 0, 0, -16, 6, pageA, bounds);
        var pagedGlassOther = new com.nvidia.rtxremix.gtnh.terrain.TerrainScene.DepthGeometry(21, 6, 0, 0, -16, 6, pageB, bounds);
        assertFalse(GeometryDepthMask.hasRecycledBufferBetween(
                java.util.List.of(pagedWaterOld), java.util.List.of(waterNew), 0, 1, 1,
                java.util.List.of(glassOld), java.util.List.of(pagedGlassSame), 0, 1, 1),
                "same live DepthStorage page across layers is safe");
        assertTrue(GeometryDepthMask.hasRecycledBufferBetween(
                java.util.List.of(pagedWaterOld), java.util.List.of(waterNew), 0, 1, 1,
                java.util.List.of(glassOld), java.util.List.of(pagedGlassOther), 0, 1, 1),
                "different DepthStorage page reusing same GL buffer name across layers must fall back");
        assertFalse(GeometryDepthMask.hasRecycledBufferBetween(
                java.util.List.of(waterOld), java.util.List.of(waterOld), 0, 1, 1,
                java.util.List.of(glassOld), java.util.List.of(glassRecycled), 0, 1, 1),
                "unchanged water entry was not freed and cannot trigger cross-layer recycle");
    }

    @Test
    void shapeBatchCollectPartialHandlesBoundsChangeAndChangeCapAndCacheRecovery() {
        int width = 321, height = 137;
        var unit = new DepthBounds(-1, -1, 0, 1, 1, 0);
        var wider = new DepthBounds(-1, -1, 0, 1.5f, 1, 0);
        var mesh = new Object();
        var pose = new Matrix4f().translation(-0.6f, -0.5f, -0.5f).scale(0.05f, 0.1f, 1f);

        var previous = new GeometryDepthMask.ShapeBatch();
        var current = new GeometryDepthMask.ShapeBatch();
        previous.add(mesh, 10, 3, pose, unit);
        current.add(mesh, 10, 3, pose, wider);

        var replay = new GeometryDepthMask.ShapeBatch();
        var dirty = new ShapeDepthDamage();
        var scratch = new ShapeDepthRegion();
        dirty.reset(width, height);
        assertEquals(0, previous.commonPrefix(current), "bounds change must invalidate prefix match");
        assertTrue(current.collectPartial(previous, 0, replay, dirty, scratch, width, height, 36));
        assertEquals(1, replay.count());
        previous.replaceChanged(current, replay);
        assertEquals(1, previous.commonPrefix(current), "cache recovers cleanly after bounds update");

        // Changing bounds to UNBOUNDED must force conservative full redraw.
        var unbounded = new GeometryDepthMask.ShapeBatch();
        unbounded.add(mesh, 10, 3, pose, DepthBounds.UNBOUNDED);
        replay.clear();
        dirty.reset(width, height);
        assertFalse(unbounded.collectPartial(previous, 0, replay, dirty, scratch, width, height, 36));

        // Exceeding the 16-entry change cap must force full redraw.
        var manyOld = new GeometryDepthMask.ShapeBatch();
        var manyNew = new GeometryDepthMask.ShapeBatch();
        for (int i = 0; i < 32; i++) {
            float x = -0.9f + 0.05f * i;
            manyOld.add(mesh, 10, 3, new Matrix4f().translation(x, -0.5f, -0.5f).scale(0.01f, 0.02f, 1f), unit);
            float y = i < 17 ? -0.4f : -0.5f;
            manyNew.add(mesh, 10, 3, new Matrix4f().translation(x, y, -0.5f).scale(0.01f, 0.02f, 1f), unit);
        }
        replay.clear();
        dirty.reset(width, height);
        assertFalse(manyNew.collectPartial(manyOld, manyOld.commonPrefix(manyNew), replay, dirty, scratch,
                width, height, 32));
    }

    @Test
    void combinedSectionAndModelDamageReplaysUncoveredAndSpanningModelsOnceWithoutDuplicates() {
        int width = 321, height = 137;
        var unit = new DepthBounds(-1, -1, 0, 1, 1, 0);
        var mesh = new Object();
        var cached = new GeometryDepthMask.ShapeBatch();
        var next = new GeometryDepthMask.ShapeBatch();
        var replay = new GeometryDepthMask.ShapeBatch();
        var dirty = new ShapeDepthDamage();
        var scratch = new ShapeDepthRegion();

        // Model 0: sits in top-right (under a changed machine section); stays stationary.
        var underSection = new Matrix4f().translation(0.75f, 0.70f, -0.5f).scale(0.05f, 0.10f, 1f);
        // Model 1: wide unchanged bar spanning BOTH bottom-left and top-right dirty rects (must replay ONCE).
        var spanning = new Matrix4f().translation(0.0f, 0.0f, -0.2f).scale(0.85f, 0.85f, 1f);
        // Model 2: unrelated stationary model in top-left (outside all dirty rects; must be skipped).
        var untouched = new Matrix4f().translation(-0.80f, 0.75f, -0.5f).scale(0.05f, 0.10f, 1f);
        // Model 3: moving model in bottom-left (same mesh, different pose).
        var movingOld = new Matrix4f().translation(-0.80f, -0.75f, -0.8f).scale(0.05f, 0.10f, 1f);
        var movingNew = new Matrix4f().translation(-0.60f, -0.75f, -0.8f).scale(0.05f, 0.10f, 1f);

        cached.add(mesh, 10, 3, underSection, unit);
        cached.add(mesh, 10, 3, spanning, unit);
        cached.add(mesh, 10, 3, untouched, unit);
        cached.add(mesh, 10, 3, movingOld, unit);

        next.add(mesh, 10, 3, underSection, unit);
        next.add(mesh, 10, 3, spanning, unit);
        next.add(mesh, 10, 3, untouched, unit);
        next.add(mesh, 10, 3, movingNew, unit);

        // Pre-populate dirtyRegion with a disjoint changed machine section in top-right.
        dirty.reset(width, height);
        assertTrue(scratch.project(width, height, underSection, unit));
        dirty.include(scratch);

        int first = cached.commonPrefix(next);
        assertEquals(3, first);
        assertTrue(next.collectPartial(cached, first, replay, dirty, scratch, width, height, 36));
        assertTrue(dirty.count() >= 2, "disjoint section and model changes must stay split");
        // Expect exactly 3 replayed models (underSection, spanning ONCE, movingNew) — untouched skipped!
        assertEquals(3, replay.count());
        assertTrue(replay.matches(0, mesh, underSection));
        assertTrue(replay.matches(1, mesh, spanning));
        assertTrue(replay.matches(2, mesh, movingNew));

        // Advance cached snapshot and verify next identical frame hits commonPrefix == count.
        cached.replaceChanged(next, replay);
        assertEquals(next.count(), cached.commonPrefix(next));

        // Replacing model 3 with a DIFFERENT mesh reusing the SAME GL buffer 10 must veto partial repair.
        var recycled = new GeometryDepthMask.ShapeBatch();
        recycled.add(mesh, 10, 3, underSection, unit);
        recycled.add(mesh, 10, 3, spanning, unit);
        recycled.add(mesh, 10, 3, untouched, unit);
        recycled.add(new Object(), 10, 3, movingNew, unit);
        replay.clear();
        dirty.reset(width, height);
        assertFalse(recycled.collectPartial(cached, cached.commonPrefix(recycled), replay, dirty, scratch,
                width, height, 36), "recycled model GL buffer name with new mesh identity must fall back");

        // Shifted add/remove with section damage must advance cached snapshot cleanly via copyFrom.
        var shrunk = new GeometryDepthMask.ShapeBatch();
        shrunk.add(mesh, 10, 3, spanning, unit);
        shrunk.add(mesh, 10, 3, untouched, unit);
        shrunk.add(mesh, 10, 3, movingNew, unit);
        replay.clear();
        dirty.reset(width, height);
        assertTrue(scratch.project(width, height, underSection, unit));
        dirty.include(scratch);
        assertTrue(shrunk.collectPartial(cached, cached.commonPrefix(shrunk), replay, dirty, scratch,
                width, height, 36));
        cached.replaceChanged(shrunk, replay);
        assertEquals(shrunk.count(), cached.commonPrefix(shrunk));
        assertEquals(3, cached.count());
    }

    @Test
    void shapeBatchCollectPartialRejectsCrossSlotRecycledGlBufferName() {
        var unit = new DepthBounds(-1, -1, -1, 1, 1, 1);
        var p0 = new Matrix4f().translation(-0.8f, -0.7f, -0.5f).scale(0.05f, 0.1f, 1f);
        var p1 = new Matrix4f().translation(-0.5f, -0.7f, -0.5f).scale(0.05f, 0.1f, 1f);
        var p2 = new Matrix4f().translation(0.6f, 0.5f, -0.5f).scale(0.05f, 0.1f, 1f);

        var previous = new GeometryDepthMask.ShapeBatch();
        previous.add(new Object(), 10, 3, p0, unit);
        previous.add(new Object(), 20, 3, p1, unit);

        var current = new GeometryDepthMask.ShapeBatch();
        // Cross-slot recycled GL buffer name 20 moves from slot 1 to slot 0 under a different mesh token.
        current.add(new Object(), 20, 3, p2, unit);
        current.add(new Object(), 30, 3, p1, unit);

        var replay = new GeometryDepthMask.ShapeBatch();
        var dirty = new ShapeDepthDamage();
        var scratch = new ShapeDepthRegion();
        dirty.reset(512, 256);
        assertFalse(current.collectPartial(previous, previous.commonPrefix(current), replay, dirty, scratch,
                512, 256, 34), "cross-slot recycled GL buffer name must fall back conservatively");
    }
}
