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

    @Test void handCheckpointIsNeitherBorrowedNorCopiedAgain() {
        var stats = new FramePathStats();
        stats.finalDepth(false, false);
        stats.finalDepth(true, true);
        stats.finalDepth(false, true);
        assertTrue(stats.status().contains("finalDepthCopies=1 borrowedDepth=1"));
    }
}
