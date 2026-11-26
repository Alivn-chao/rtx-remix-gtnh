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
            capture.upload(8, 8, 8, () -> true, UnaryOperator.identity(),
                    (snapshot, surfaces) -> uploaded.addAll(surfaces));
            assertEquals(List.of(0, 1, 2, 3), uploaded);
            assertEquals(1, capture.pendingCount());
            assertEquals(16, capture.pendingBytes());
        }
    }

    private static TerrainSection section(int x) {
        return new TerrainSection(x, 0, 0, new Object(), () -> false);
    }
}
