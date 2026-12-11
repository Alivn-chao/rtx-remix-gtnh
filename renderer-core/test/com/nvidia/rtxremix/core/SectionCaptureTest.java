package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class SectionCaptureTest {
    @Test
    void reservesBudgetBeforeCopyAndRecapturesOnlyWhenUploadCanProgress() {
        try (var capture = new SectionCapture<Integer>(true, UnaryOperator.identity())) {
            var near = section(0);
            var far = section(16);
            capture.accept(near, 1, 96L << 20, 16, () -> List.of(1));
            capture.accept(far, 5, 16, 16, () -> fail("Overflow must not copy vertex buffers"));
            assertTrue(capture.hasNewerBuild(far, 4));
            assertFalse(capture.hasNewerBuild(section(16), 4));
            assertEquals(1, capture.pendingCount());
            assertEquals(1, capture.deferredCount());

            capture.drainRecaptures(true, value -> fail("Pending capture has not drained"));
            capture.clear();
            assertEquals(0, capture.pendingBytes());
            assertEquals(0, capture.deferredCount());
        }
    }

    @Test
    void uploadsNearestFirstAndRetainsSnapshotWhenPublicationFails() {
        try (var capture = new SectionCapture<Integer>(false, UnaryOperator.identity())) {
            for (int i = 4; i >= 0; i--) {
                int index = i;
                capture.accept(section(i * 16), 1, 16, 16, () -> List.of(index));
            }
            var disposed = new TerrainSection(96, 0, 0, new Object(), () -> true);
            capture.accept(disposed, 1, 16, 16, () -> List.of(6));
            capture.pruneDisposed();
            assertThrows(IllegalStateException.class, () -> capture.upload(8, 8, 8, () -> true,
                    UnaryOperator.identity(), (snapshot, surfaces) -> { throw new IllegalStateException("GPU error"); }));
            assertEquals(5, capture.pendingCount());
            assertEquals(80, capture.pendingBytes());

            var uploaded = new ArrayList<Integer>();
            capture.beginFrame();
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(),
                    (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3), uploaded);
            assertEquals(1, capture.pendingCount());
            assertEquals(16, capture.pendingBytes());
        }
    }

    @Test
    void coverageAndPublicationShareTheUploadBudget() {
        try (var capture = new SectionCapture<Integer>(false, UnaryOperator.identity())) {
            capture.beginFrame();
            var uploaded = new ArrayList<Integer>();
            for (int i = 0; i < 2; i++) {
                int index = i;
                capture.accept(section(i * 16), 1, 16, 16, () -> List.of(index));
            }
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1), uploaded);

            for (int i = 2; i < 7; i++) {
                int index = i;
                capture.accept(section(i * 16), 1, 16, 16, () -> List.of(index));
            }
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3), uploaded);
            assertEquals(3, capture.pendingCount());

            capture.beginFrame();
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(), (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3, 4, 5, 6), uploaded);
            assertEquals(0, capture.pendingCount());
        }
    }

    @Test
    void repeatedPreparationOnlyQueuesFourSectionsInTheSameFrame() {
        try (var capture = new SectionCapture<Integer>(true, UnaryOperator.identity())) {
            for (int i = 0; i < 6; i++) capture.accept(section(i * 16), 1, 16, 16, () -> List.of(1));
            capture.beginFrame();
            capture.upload(8, 8, 8, () -> false, UnaryOperator.identity(), (snapshot, surfaces) -> fail("Upload disabled"));
            capture.upload(8, 8, 8, () -> false, UnaryOperator.identity(), (snapshot, surfaces) -> fail("Upload disabled"));
            assertEquals(4, capture.preparingCount());

            capture.beginFrame();
            capture.upload(8, 8, 8, () -> false, UnaryOperator.identity(), (snapshot, surfaces) -> fail("Upload disabled"));
            assertEquals(6, capture.preparingCount());
        }
    }

    @Test
    void deferredRecapturesShareTheFrameBudget() {
        var pressure = new TerrainCapturePressure();
        for (int i = 0; i < 6; i++) pressure.defer(section(i * 16), 1);
        var rebuilt = new ArrayList<TerrainSection>();
        pressure.beginFrame();
        pressure.drain(0, 0, true, rebuilt::add);
        pressure.drain(0, 0, true, rebuilt::add);
        assertEquals(4, rebuilt.size());
        assertEquals(2, pressure.size());

        pressure.beginFrame();
        pressure.drain(0, 0, true, rebuilt::add);
        assertEquals(6, rebuilt.size());
        assertEquals(0, pressure.size());
    }

    private static TerrainSection section(int x) {
        return new TerrainSection(x, 0, 0, new Object(), () -> false);
    }
}
