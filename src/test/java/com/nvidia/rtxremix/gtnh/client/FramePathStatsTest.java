package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FramePathStatsTest {
    @Test void separatesConditionallySubmittedBatchesFromDepthOnlyAndFullColor() {
        var stats = new FramePathStats();
        stats.early(FramePathStats.Early.OPTICS);
        stats.early(FramePathStats.Early.HAND);
        stats.early(FramePathStats.Early.PLAYER_SHADOW);
        stats.early(FramePathStats.Early.CANDIDATE);
        stats.opaque(FramePathStats.Opaque.QUERY);
        stats.opaque(FramePathStats.Opaque.TILE_BACKGROUND);
        stats.opaque(FramePathStats.Opaque.DEPTH_ONLY);
        stats.opaque(FramePathStats.Opaque.DEPTH_ONLY);
        stats.late(true, true, false, false);
        String report = stats.status();
        assertTrue(report.contains("OPTICS=1"));
        assertTrue(report.contains("HAND=1"));
        assertTrue(report.contains("PLAYER_SHADOW=1"));
        assertTrue(report.contains("CANDIDATE=1"));
        assertTrue(report.contains("QUERY=1"));
        assertTrue(report.contains("TILE_BACKGROUND=1"));
        assertTrue(report.contains("DEPTH_ONLY=2"));
        assertTrue(report.contains("late checks=1 optics=1 models=1 host=0 weather=0"));
        assertFalse(report.contains("SKIPPED="));
    }

    @Test void reportsHomogeneousDepthReuseSeparately() {
        var stats = new FramePathStats();
        stats.passDepthReused(DeferredTranslucentPass.DepthSource.WATER);
        stats.passDepthReused(DeferredTranslucentPass.DepthSource.GLASS);
        stats.passDepthReused(DeferredTranslucentPass.DepthSource.GLASS);
        stats.passDepthReused(DeferredTranslucentPass.DepthSource.WATER_WITH_CLEAR_GLASS);
        stats.passDepthReused(DeferredTranslucentPass.DepthSource.REPLAY);
        assertTrue(stats.status().contains("waterPassDepthFrames=1 glassPassDepthFrames=2 waterWithClearGlassFrames=1"));
        assertFalse(stats.status().contains("passDepthReplays="));
    }

    @Test void reportsProtectivePassDepthFallbacksWithoutInflatingReuseOrMixedStats() {
        var stats = new FramePathStats();
        stats.passDepthReused(DeferredTranslucentPass.DepthSource.WATER);
        stats.offscreenCutouts();
        stats.passDepthFallback(null, 1, false);
        stats.passDepthFallback(P0FOpticsDepthPolicy.FallbackReason.NONE, 1, false);
        stats.passDepthFallback(P0FOpticsDepthPolicy.FallbackReason.MIXED_WATER_AND_GLASS, 1, false);
        stats.passDepthFallback(P0FOpticsDepthPolicy.FallbackReason.GLASS_WITH_VISIBLE_CLEAR_GLASS, 4, false);
        stats.passDepthFallback(P0FOpticsDepthPolicy.FallbackReason.GLASS_WITH_VISIBLE_CLEAR_GLASS, 0, true);
        stats.passDepthFallback(P0FOpticsDepthPolicy.FallbackReason.CLEAR_GLASS_MASK_FAILED, 0, false);
        stats.passDepthFallback(P0FOpticsDepthPolicy.FallbackReason.WATER_WITH_CLEAR_GLASS_DISABLED, 0, true);
        String status = stats.status();
        assertTrue(status.contains("waterPassDepthFrames=1 glassPassDepthFrames=0 waterWithClearGlassFrames=0 offscreenCutoutFrames=1"), status);
        assertTrue(status.contains("passDepthFallbacks=5 passDepthReplays=2 passDepthReplayCalls=5 passDepthMaskHits=2"), status);
        assertTrue(status.contains("passDepthFallback_MIXED_WATER_AND_GLASS=1"), status);
        assertTrue(status.contains("passDepthFallback_GLASS_WITH_VISIBLE_CLEAR_GLASS=2"), status);
        assertTrue(status.contains("passDepthFallback_CLEAR_GLASS_MASK_FAILED=1"), status);
        assertTrue(status.contains("passDepthFallback_WATER_WITH_CLEAR_GLASS_DISABLED=1"), status);
        assertFalse(status.contains("passDepthFallback_NONE="), status);
        assertTrue(status.contains("mixedChecks=0 mixedSamples=0"), status);
    }

    @Test void proofAndDrawSamplesAdvanceIndependently() {
        var stats = new FramePathStats(3);
        assertTrue(stats.sampleDue());
        assertFalse(stats.sampleDue());
        assertTrue(stats.drawSampleDue());
        assertFalse(stats.sampleDue());
        assertTrue(stats.sampleDue());
        assertFalse(stats.drawSampleDue());
        assertFalse(stats.drawSampleDue());
        assertTrue(stats.drawSampleDue());
        stats.proof(FramePathStats.Proof.EARLY, 0, 2, 2);
        stats.pass0Result(false);
        stats.proof(FramePathStats.Proof.LATE, 2, 2, 2);
        var status = stats.status();
        assertTrue(status.contains("pass0WrittenSamples=0 pass0FallbackSamples=1"));
        assertTrue(status.contains("gpuProofEarlyPass=1 earlyReject=0 gpuProofLatePass=0 lateReject=1"));
    }

    @Test void plainTerrainReportsOnlyItsOwnSamplesAndCountsWholeFrameVetoes() {
        var stats = new FramePathStats(1);
        var path = FramePathStats.Proof.OPAQUE_TERRAIN;
        for (int i = 0; i < 10; i++) stats.check(path);
        stats.proof(path, 0, 3, 3);
        stats.proof(path, 1, 5, 5);
        stats.proof(path, 6, 6, 6);
        stats.proof(path, Integer.MIN_VALUE | 1, 4, 4);
        stats.proof(path, 0, 7, 8);
        stats.proof(path, 9, 2, 2);
        stats.proof(path, 0, 0, 0);
        for (var other : FramePathStats.Proof.values()) {
            if (other == path) continue;
            stats.check(other);
            stats.proof(other, 0, 100, 100);
        }
        assertTrue(stats.status().contains("terrainChecks=10 terrainFull=1 terrainPartial=1 terrainReject=5 "
                + "terrainDirectGroups=7 terrainGroups=28"), stats.status());
    }

    @Test void nativeHandChecksNeverClaimRawDirectOutput() {
        var stats = new FramePathStats(1);
        var hand = FramePathStats.Proof.HAND_CHECKPOINTS;
        for (int i = 0; i < 10; i++) stats.check(hand);
        stats.proof(hand, 2, 8, 8);
        stats.proof(hand, 0, 8, 8);
        stats.proof(hand, 8, 8, 8);
        stats.proof(hand, Integer.MIN_VALUE, 8, 8);
        stats.proof(hand, 0, 7, 8);
        stats.proof(hand, 9, 8, 8);
        String status = stats.status();
        assertTrue(status.contains("handChecks=10 handSamples=6 handInvalid=3 handVerifiedGroups=14 handTotalGroups=48"), status);
        assertTrue(status.contains("gpuProofLatePass=0 lateReject=0 regionalSamples=0 directGroups=0"), status);
    }

    @Test void hostOnlyRejectionsDoNotCountAsMixedOrAsFullFrameApprovals() {
        var stats = new FramePathStats(1);
        stats.check(FramePathStats.Proof.HOST_OPTICS);
        stats.check(FramePathStats.Proof.HOST_OPTICS);
        stats.proof(FramePathStats.Proof.HOST_OPTICS, 1, 4, 4);
        stats.proof(FramePathStats.Proof.HOST_OPTICS, Integer.MIN_VALUE, 4, 4);
        assertTrue(stats.status().contains("hostOnlyChecks=2 hostOnlySamples=2 hostOnlyInvalid=1 hostOnlyDirectGroups=3 hostOnlyTotalGroups=4"));
        assertTrue(stats.status().contains("mixedChecks=0 mixedSamples=0"));
        assertTrue(stats.status().contains("gpuProofLatePass=0 lateReject=1 regionalSamples=1"));
    }

    @Test void mixedCountersSeparateIssuedChecksFromValidSamples() {
        var stats = new FramePathStats();
        for (int i = 0; i < 100; i++) stats.check(FramePathStats.Proof.MIXED);
        stats.proof(FramePathStats.Proof.MIXED, 1, 2, 2);
        stats.proof(FramePathStats.Proof.MIXED, 0, 3, 3);
        stats.proof(FramePathStats.Proof.MIXED, 5, 5, 5);
        stats.proof(FramePathStats.Proof.MIXED, Integer.MIN_VALUE, 2, 2);
        stats.proof(FramePathStats.Proof.MIXED, 0, 1, 2);
        stats.proof(FramePathStats.Proof.MIXED, 3, 2, 2);
        assertTrue(stats.status().contains("mixedChecks=100 mixedSamples=6 mixedInvalid=3 mixedDirectGroups=4 mixedTotalGroups=10"));
    }

    @Test void incompleteAndGloballyInvalidFramesNeverCountAsRegional() {
        var stats = new FramePathStats();
        stats.proof(FramePathStats.Proof.LATE, 2, 6, 6);
        stats.proof(FramePathStats.Proof.LATE, 1, 3, 3);
        stats.proof(FramePathStats.Proof.LATE, 0, 5, 5);
        stats.proof(FramePathStats.Proof.LATE, Integer.MIN_VALUE | 1, 4, 4);
        stats.proof(FramePathStats.Proof.LATE, 2, 3, 4);
        stats.proof(FramePathStats.Proof.LATE, 4, 4, 4);
        stats.proof(FramePathStats.Proof.EARLY, 1, 4, 4);
        var status = stats.status();
        assertTrue(status.contains("gpuProofEarlyPass=0 earlyReject=1 gpuProofLatePass=1 lateReject=3"));
        assertTrue(status.contains("regionalSamples=2 directGroups=6 regionalGroups=9"));
    }

    @Test void handMaskCountersDoNotCountAsFinalWorldCopies() {
        var stats = new FramePathStats();
        stats.handDepth(true);
        stats.handDepth(false);
        stats.handDepth(true);
        assertTrue(stats.status().contains("finalDepthCopies=0 borrowedDepth=0 handDepthCopies=1 borrowedHandDepth=2"));
    }

    @Test void handCheckpointIsNeitherBorrowedNorCopiedAgain() {
        var stats = new FramePathStats();
        stats.finalDepth(false, false);
        stats.finalDepth(true, true);
        stats.finalDepth(false, true);
        assertTrue(stats.status().contains("finalDepthCopies=1 borrowedDepth=1"));
    }

    @Test
    void countsSnapshotsSeparatelyFromValidatedGpuSamples() {
        var stats = new FramePathStats(1);
        stats.finalColor(false);
        stats.finalColor(true);
        stats.finalColor(true);
        stats.colorTiles(0, 6, 6);
        stats.colorTiles(2, 6, 6);
        stats.colorTiles(4, 5, 6);
        stats.colorTiles(-1, 6, 6);
        stats.colorTiles(7, 6, 6);
        stats.colorTiles(0, 0, 0);
        assertTrue(stats.status().contains("finalColorCopies=1 tiledColorFrames=2 writtenColorTiles=2 sampledColorTiles=12"));
    }
}
