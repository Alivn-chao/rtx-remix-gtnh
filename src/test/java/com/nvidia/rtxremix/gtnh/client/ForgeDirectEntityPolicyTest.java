package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.nvidia.rtxremix.gtnh.client.ForgeDirectEntityPolicy.CaptureOutcome.*;
import static org.junit.jupiter.api.Assertions.*;

class ForgeDirectEntityPolicyTest {
    @Test
    void verifiesDirectBatchAcceptanceForNativeAndScaledDepth() {
        assertTrue(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.EMPTY, true));
        assertTrue(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.DEPTH_WRITING, true));
        assertTrue(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.BLENDED_DEPTH_WRITING, true));
        assertFalse(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.BLENDED, true));
        assertTrue(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.BLENDED, false));
        assertFalse(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.NONE, false));
        assertFalse(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.NONE, true));
        assertFalse(ForgeDirectEntityPolicy.acceptsDirectBatch(WorldEntityCapture.BatchCapture.OVER_BUDGET, false));
    }

    @Test
    void requiresAtLeastOneCapturedPartAndZeroUncapturedDraws() {
        assertEquals(COMPLETE, ForgeDirectEntityPolicy.captureOutcome(true, 1, 0, false));
        assertEquals(COMPLETE, ForgeDirectEntityPolicy.captureOutcome(true, 6, 0, false));
        assertEquals(INCOMPLETE, ForgeDirectEntityPolicy.captureOutcome(true, 0, 0, false));
        assertEquals(INCOMPLETE, ForgeDirectEntityPolicy.captureOutcome(true, 3, 1, false));
        assertEquals(INCOMPLETE, ForgeDirectEntityPolicy.captureOutcome(false, 6, 0, false));
    }

    @Test
    void exhaustedFrameBudgetIsRetryableEvenAfterSomePartsWereCaptured() {
        assertEquals(OVER_BUDGET, ForgeDirectEntityPolicy.captureOutcome(true, 0, 0, true));
        assertEquals(OVER_BUDGET, ForgeDirectEntityPolicy.captureOutcome(true, 3, 0, true));
        assertEquals(COMPLETE, ForgeDirectEntityPolicy.captureOutcome(true, 6, 0, false));
    }

    @Test
    void selectsClosestOffFrustumCandidatesWithinRangeAndCap() {
        record Candidate(String name, double distSq) {}
        var all = List.of(
                new Candidate("far", 200.0 * 200.0),
                new Candidate("mid", 40.0 * 40.0),
                new Candidate("near", 5.0 * 5.0),
                new Candidate("edge", 112.0 * 112.0),
                new Candidate("second", 12.0 * 12.0),
                new Candidate("nan", Double.NaN));

        var selected = ForgeDirectEntityPolicy.selectClosest(all, Candidate::distSq,
                ForgeDirectEntityPolicy.OFF_FRUSTUM_CULL_DIST_SQ, 2);
        assertEquals(List.of("near", "second"), selected.stream().map(Candidate::name).toList());

        var uncapped = ForgeDirectEntityPolicy.selectClosest(all, Candidate::distSq,
                ForgeDirectEntityPolicy.OFF_FRUSTUM_CULL_DIST_SQ, 8);
        assertEquals(List.of("mid", "near", "edge", "second"), uncapped.stream().map(Candidate::name).toList());
    }

    @Test
    void tracksInPlaceAndDirectOwnedEntityIdsPerFrame() {
        var policy = new ForgeDirectEntityPolicy();
        policy.recordInPlace(42);
        policy.markDirectOwned(42);
        assertTrue(policy.wasCapturedInPlace(42));
        assertTrue(policy.isDirectOwned(42));
        assertFalse(policy.wasCapturedInPlace(7));
        assertFalse(policy.isDirectOwned(7));

        policy.beginFrame();
        assertFalse(policy.wasCapturedInPlace(42));
        assertFalse(policy.isDirectOwned(42));
    }

    @Test
    void transientSurfaceFailureRecoversAfterCleanHybridFrame() {
        var policy = new ForgeDirectEntityPolicy();
        policy.markSurfaceBindFailedClass(String.class);
        assertTrue(policy.isClassUnsupported(String.class));

        // Failed recovery capture keeps class blocked.
        policy.beginFrame();
        policy.recordRecoveryClass(String.class, false);
        policy.finishRecoveryFrame();
        assertTrue(policy.isClassUnsupported(String.class));

        // Mixed capture success + publish drop keeps class blocked.
        policy.beginFrame();
        policy.recordRecoveryClass(String.class, true);
        policy.markSurfaceBindFailedClass(String.class);
        policy.finishRecoveryFrame();
        assertTrue(policy.isClassUnsupported(String.class));

        // Clean hybrid frame with complete capture and zero drops restores direct eligibility.
        policy.beginFrame();
        policy.recordRecoveryClass(String.class, true);
        policy.finishRecoveryFrame();
        assertFalse(policy.isClassUnsupported(String.class));
    }
}
