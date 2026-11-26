package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

class TerrainSectionPreparerTest {
    @Test
    void onlyPublishesTheCurrentSnapshotAfterClearingAWorld() {
        try (var preparer = new TerrainSectionPreparer<Integer>(value -> value * 2)) {
            preparer.queue(1, 192, List.of(10));
            preparer.clear();
            assertFalse(preparer.isReady(1));

            preparer.queue(1, 192, List.of(20));
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                while (!preparer.isReady(1) && !Thread.currentThread().isInterrupted()) {
                    LockSupport.parkNanos(1_000_000);
                }
            });
            assertEquals(List.of(40), preparer.take(1));
            assertEquals(0, preparer.size());
        }
    }

    @Test
    void anOversizedJobCanDrainAloneAndReleasesItsBudgetOnCancellation() {
        long oversized = 64L * 1024 * 1024;
        try (var preparer = new TerrainSectionPreparer<Integer>(value -> value)) {
            assertTrue(preparer.canQueue(oversized));
            preparer.queue(1, oversized, List.of());
            assertFalse(preparer.canQueue(1));
            preparer.cancel(1);
            assertTrue(preparer.canQueue(1));
        }
    }
}
