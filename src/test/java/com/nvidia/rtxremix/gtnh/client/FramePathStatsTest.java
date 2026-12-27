package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FramePathStatsTest {
    @Test void separatesConditionallySubmittedBatchesFromDepthOnlyAndFullColor() {
        var stats = new FramePathStats();
        stats.early(FramePathStats.Early.OPTICS);
        stats.early(FramePathStats.Early.CANDIDATE);
        stats.opaque(FramePathStats.Opaque.QUERY);
        stats.opaque(FramePathStats.Opaque.TILE_BACKGROUND);
        stats.opaque(FramePathStats.Opaque.DEPTH_ONLY);
        stats.opaque(FramePathStats.Opaque.DEPTH_ONLY);
        stats.late(true, true, false, false);
        String report = stats.status();
        assertTrue(report.contains("OPTICS=1"));
        assertTrue(report.contains("CANDIDATE=1"));
        assertTrue(report.contains("QUERY=1"));
        assertTrue(report.contains("TILE_BACKGROUND=1"));
        assertTrue(report.contains("DEPTH_ONLY=2"));
        assertTrue(report.contains("late checks=1 optics=1 models=1 host=0 weather=0"));
        assertFalse(report.contains("SKIPPED="));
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
        stats.proof(true, 0, 2, 2);
        stats.pass0Result(false);
        stats.proof(false, 2, 2, 2);
        var status = stats.status();
        assertTrue(status.contains("pass0WrittenSamples=0 pass0FallbackSamples=1"));
        assertTrue(status.contains("gpuProofEarlyPass=1 earlyReject=0 gpuProofLatePass=0 lateReject=1"));
    }

    @Test void mixedCountersSeparateIssuedChecksFromValidSamples() {
        var stats = new FramePathStats();
        for (int i = 0; i < 100; i++) stats.mixedCheck();
        stats.mixedProof(1, 2, 2);
        stats.mixedProof(0, 3, 3);
        stats.mixedProof(5, 5, 5);
        stats.mixedProof(Integer.MIN_VALUE, 2, 2);
        stats.mixedProof(0, 1, 2);
        stats.mixedProof(3, 2, 2);
        assertTrue(stats.status().contains("mixedChecks=100 mixedSamples=6 mixedInvalid=3 mixedDirectGroups=4 mixedTotalGroups=10"));
    }

    @Test void incompleteAndGloballyInvalidFramesNeverCountAsRegional() {
        var stats = new FramePathStats();
        stats.proof(false, 2, 6, 6);
        stats.proof(false, 1, 3, 3);
        stats.proof(false, 0, 5, 5);
        stats.proof(false, Integer.MIN_VALUE | 1, 4, 4);
        stats.proof(false, 2, 3, 4);
        stats.proof(false, 4, 4, 4);
        stats.proof(true, 1, 4, 4);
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
}
