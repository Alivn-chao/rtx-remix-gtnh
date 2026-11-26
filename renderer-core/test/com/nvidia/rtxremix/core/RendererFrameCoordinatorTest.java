package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InteropInfo;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static com.nvidia.rtxremix.core.RendererFrameCoordinator.LatePass.*;
import static org.junit.jupiter.api.Assertions.*;

class RendererFrameCoordinatorTest {
    @Test
    void releasesAnOffscreenFrameAfterTheLastEligibleReader() {
        var releases = new AtomicInteger();
        var frame = coordinator(false, releases::incrementAndGet);
        frame.beginWorld();
        assertNull(frame.openReader(ENTITIES));
        assertNotNull(frame.openOpaque());
        assertNull(frame.openOpaque());
        frame.submitOpaqueFrame();
        frame.finishOpaque(true, true);

        try (var entities = frame.openReader(ENTITIES)) {
            assertNotNull(entities);
            assertNull(frame.openReader(TRANSLUCENT));
        }
        assertNull(frame.openReader(ENTITIES));
        assertEquals(0, releases.get());
        try (var water = frame.openReader(TRANSLUCENT)) {
            assertNotNull(water);
        }
        frame.endWorld();
        assertEquals(1, releases.get());
    }

    @Test
    void absentHooksAndAbortedOpaqueProcessingDoNotPinTheOffscreenFrame() {
        var releases = new AtomicInteger();
        var frame = coordinator(false, releases::incrementAndGet);
        frame.beginWorld();
        assertNotNull(frame.openOpaque());
        frame.submitOpaqueFrame();
        frame.finishOpaque(false, true);
        frame.endWorld();
        assertEquals(1, releases.get());
        assertNull(frame.openReader(TRANSLUCENT));

        frame.beginWorld();
        try (var opaque = frame.openOpaque()) {
            assertNotNull(opaque);
            frame.submitOpaqueFrame();
        }
        frame.endWorld();
        assertEquals(2, releases.get());
    }

    @Test
    void nativePresentationKeepsOwnershipAfterWorldReadersAndInvalidationStopsLatePasses() {
        var frame = coordinator(true, () -> fail("window owns presentation"));
        frame.beginWorld();
        assertNotNull(frame.openOpaque());
        frame.submitOpaqueFrame();
        frame.finishOpaque(true, true);
        try (var reader = frame.openReader(ENTITIES)) {
            assertNotNull(reader);
            frame.invalidate();
            assertNull(frame.openReader(TRANSLUCENT));
        }
        frame.endWorld();
        frame.beginWorld();
        assertNotNull(frame.openOpaque());
        frame.finishOpaque(false, false);
        frame.endWorld();
    }

    private static RendererFrameCoordinator coordinator(boolean window, Runnable onPresent) {
        var nativeFrame = new RemixFrameState(() -> {}, InteropInfo::new, frame -> {},
                (acquired, show) -> onPresent.run());
        return new RendererFrameCoordinator(window, nativeFrame, () -> {}, () -> false, camera -> {});
    }
}
