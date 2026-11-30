package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.InteropInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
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

    @Test
    void defersNativePublicationUntilTheCurrentEntitiesHaveBeenCaptured() {
        var host = new OpaqueHost();
        var nativeFrame = new RemixFrameState(() -> host.calls.add("submit"), InteropInfo::new, images -> {},
                (acquired, show) -> host.calls.add("release"));
        var frame = new RendererFrameCoordinator<>(false, nativeFrame, new CompositeDepthFrame<String>(), () -> false,
                camera -> assertSame(host.camera, camera));

        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        frame.beginOpaqueCapture(host, "world");
        assertEquals(List.of("camera"), host.calls);
        host.capturedParts = 2;
        frame.submitCapturedOpaque();
        frame.submitCapturedOpaque();
        assertEquals(List.of("camera", "terrain", "entities 2", "environment", "submit", "composite", "release"),
                host.calls);
        assertNull(frame.openReader(ENTITIES));
    }

    @Test
    void lateScenePublishesBothEntityPassesAndReleasesWithoutWaitingForRasterReaders() {
        var host = new OpaqueHost();
        host.translucent = true;
        var nativeFrame = new RemixFrameState(() -> host.calls.add("submit"), InteropInfo::new, images -> {},
                (acquired, show) -> host.calls.add("release"));
        var frame = new RendererFrameCoordinator<>(false, nativeFrame, new CompositeDepthFrame<String>(), () -> false,
                camera -> assertSame(host.camera, camera));
        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        host.capturedParts = 1;
        assertTrue(frame.deferOpaqueCapture(() -> host.calls.add("checkpoint")));
        frame.submitCapturedOpaque();
        assertNull(frame.openReader(TRANSLUCENT));
        assertEquals(List.of("camera", "checkpoint"), host.calls);

        host.capturedParts++;
        frame.submitLateCapturedOpaque();
        frame.submitLateCapturedOpaque();
        frame.endWorld();
        assertEquals(List.of("camera", "checkpoint", "terrain", "entities 2", "environment", "submit",
                "preserve raster", "release"), host.calls);
        assertFalse(frame.hasPendingNativeFrame());
    }

    @Test
    void deferredTranslucencyBelongsToTheCurrentTargetAndEntersTheSingleLateSubmission() {
        var host = new OpaqueHost();
        var nativeFrame = new RemixFrameState(() -> host.calls.add("submit"), InteropInfo::new, images -> {},
                (acquired, show) -> host.calls.add("release"));
        var frame = new RendererFrameCoordinator<>(false, nativeFrame, new CompositeDepthFrame<String>(), () -> false,
                camera -> {});
        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        assertNull(frame.beginDeferredTranslucent(host.target, () -> fail("not deferred yet")));
        assertTrue(frame.deferOpaqueCapture(() -> host.calls.add("checkpoint")));
        assertNull(frame.beginDeferredTranslucent("other", () -> fail("unexpected framebuffer")));
        var capture = frame.beginDeferredTranslucent(host.target, () -> host.calls.add("before translucent"));
        assertNotNull(capture);
        host.calls.add("raster translucent draw");
        assertFalse(frame.finishDeferredTranslucent(capture, "other", () -> fail("changed framebuffer")));
        assertTrue(frame.finishDeferredTranslucent(capture, host.target, () -> host.calls.add("after translucent")));
        host.capturedParts = 2;
        frame.submitLateCapturedOpaque();
        assertNull(frame.openReader(TRANSLUCENT));
        assertEquals(List.of("camera", "checkpoint", "before translucent", "raster translucent draw",
                "after translucent", "terrain with captured translucency", "entities 2", "environment", "submit",
                "preserve raster", "release"), host.calls);

        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        assertTrue(frame.deferOpaqueCapture(() -> true));
        assertFalse(frame.finishDeferredTranslucent(capture, host.target, () -> fail("stale capture")));
        var next = frame.beginDeferredTranslucent(host.target, () -> {});
        assertNotNull(next);
        assertFalse(frame.finishDeferredTranslucent(next, host.target, frame::invalidate));
        assertFalse(frame.hasLateOpaqueCapture());
    }

    @Test
    void rejectedCheckpointKeepsTheEarlyPathAndInvalidatedCheckpointCannotSubmit() {
        var host = new OpaqueHost();
        var releases = new AtomicInteger();
        var frame = coordinator(false, releases::incrementAndGet);
        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        assertFalse(frame.deferOpaqueCapture(() -> false));
        frame.submitLateCapturedOpaque();
        assertEquals(List.of("camera"), host.calls);
        frame.submitCapturedOpaque();
        assertEquals(1, releases.get());

        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        assertFalse(frame.deferOpaqueCapture(() -> {
            frame.invalidate();
            return true;
        }));
        frame.submitCapturedOpaque();
        frame.submitLateCapturedOpaque();
        assertEquals(1, releases.get());
    }

    @Test
    void changedTargetOrMissingLateHookCannotPublishDeferredGeometry() {
        var host = new OpaqueHost();
        var frame = coordinator(false, () -> fail("deferred frame was submitted"));
        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        assertTrue(frame.deferOpaqueCapture(() -> true));
        host.target = "replacement framebuffer";
        frame.submitLateCapturedOpaque();
        assertEquals(List.of("camera"), host.calls);

        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        assertTrue(frame.deferOpaqueCapture(() -> true));
        frame.endWorld();
        frame.beginWorld();
        frame.submitLateCapturedOpaque();
        assertEquals(List.of("camera", "camera"), host.calls);
    }

    @Test
    void discardsUnsubmittedCaptureWhenTheTargetOrWorldChanges() {
        var frame = coordinator(false, () -> fail("captured opaque was presented"));
        var host = new OpaqueHost();
        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        host.target = "different framebuffer";
        frame.submitCapturedOpaque();
        assertEquals(List.of("camera"), host.calls);

        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        frame.invalidate();
        frame.submitCapturedOpaque();
        assertEquals(List.of("camera", "camera"), host.calls);

        frame.beginWorld();
        frame.beginOpaqueCapture(host, "world");
        frame.endWorld();
        frame.beginWorld();
        frame.submitCapturedOpaque();
        assertEquals(List.of("camera", "camera", "camera"), host.calls);
    }

    @Test
    void successfulCompositePublishesHostDepthOnlyUntilTheWorldIsInvalidated() {
        var host = new OpaqueHost();
        host.translucent = true;
        var frame = coordinator(false, () -> {});
        frame.beginWorld();
        frame.renderOpaque(host, "world");
        assertTrue(frame.hasHostDepth(host.target));
        assertFalse(frame.hasHostDepth("different framebuffer"));
        try (var reader = frame.openReader(TRANSLUCENT)) {
            assertNotNull(reader);
            frame.discardPendingFrame();
        }
        assertFalse(frame.hasHostDepth(host.target));
    }

    @Test
    void primaryTerrainContinuesWithCurrentEntitiesAndTranslucencyInTheSameHostFrame() {
        var host = new OpaqueHost();
        var nativeFrame = new RemixFrameState(() -> host.calls.add("submit"), InteropInfo::new,
                images -> host.calls.add("acquire"), (acquired, show) -> host.calls.add("release"));
        var frame = new RendererFrameCoordinator<>(false, nativeFrame, new CompositeDepthFrame<String>(), () -> false,
                camera -> assertSame(host.camera, camera));
        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> host.calls.add("covered")));
        assertFalse(frame.hasPendingNativeFrame());
        assertTrue(frame.hasOpaqueCapture(host.target));
        assertFalse(frame.hasOpaqueCapture("different framebuffer"));
        frame.beginOpaqueCapture(host, "world");
        assertTrue(frame.deferOpaqueCapture(() -> host.calls.add("checkpoint")));
        var capture = frame.beginDeferredTranslucent(host.target, () -> host.calls.add("before water"));
        assertNotNull(capture);
        assertTrue(frame.finishDeferredTranslucent(capture, host.target, () -> host.calls.add("after water")));
        host.capturedParts = 3;
        frame.submitLateCapturedOpaque();
        frame.submitLateCapturedOpaque();
        assertNull(frame.openReader(TRANSLUCENT));
        assertEquals(List.of("camera", "prepare coverage", "covered", "checkpoint", "before water", "after water",
                "terrain with captured translucency", "entities 3", "environment", "submit", "acquire",
                "preserve raster", "release"), host.calls);
    }

    @Test
    void nativeWindowOnlyPresentsTheCompleteSceneAfterPrimaryTerrain() {
        var host = new OpaqueHost();
        var presented = new ArrayList<Boolean>();
        var nativeFrame = new RemixFrameState(() -> {}, InteropInfo::new, images -> {},
                (acquired, show) -> presented.add(show));
        var frame = new RendererFrameCoordinator<>(true, nativeFrame, new CompositeDepthFrame<String>(), () -> false,
                camera -> {});
        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
        assertTrue(presented.isEmpty());
        frame.submitCapturedOpaque();
        frame.endWorld();
        assertTrue(frame.hasPendingNativeFrame());
        frame.presentWindow(true, () -> true);
        assertEquals(List.of(true), presented);
    }

    @Test
    void invalidationAfterPrimaryAssessmentCancelsCaptureWithoutAcquiringImages() {
        var host = new OpaqueHost();
        var releases = new AtomicInteger();
        var frame = coordinator(false, releases::incrementAndGet);
        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
        frame.invalidate();
        frame.submitCapturedOpaque();
        assertEquals(0, releases.get());
        assertFalse(frame.hasPendingNativeFrame());
        assertFalse(frame.hasOpaqueCapture());
    }

    @Test
    void incompleteOrChangedCoverageKeepsTheRasterLayerAndAllowsHybridSubmission() {
        var host = new OpaqueHost();
        var frame = coordinator(false, () -> {});
        frame.beginWorld();
        assertFalse(frame.beginPrimaryTerrainCapture(host, "world", () -> false));
        assertEquals(List.of("camera", "prepare coverage"), host.calls);
        frame.renderOpaque(host, "world");
        assertEquals(List.of("camera", "prepare coverage", "camera", "terrain", "entities 0", "environment",
                "composite"), host.calls);

        frame.beginWorld();
        host.calls.clear();
        assertFalse(frame.beginPrimaryTerrainCapture(host, "world", () -> {
            host.target = "replaced target";
            return true;
        }));
        assertEquals(List.of("camera", "prepare coverage"), host.calls);
    }

    @Test
    void latePrimaryCompositeFailureReleasesTheOnlyNativeFrame() {
        var host = new OpaqueHost();
        host.compositeSucceeds = false;
        var releases = new AtomicInteger();
        var frame = coordinator(false, releases::incrementAndGet);
        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
        assertEquals(List.of("camera", "prepare coverage"), host.calls);
        assertEquals(0, releases.get());
        assertFalse(frame.hasPendingNativeFrame());
        assertTrue(frame.hasOpaqueCapture());
        frame.submitCapturedOpaque();
        assertEquals(List.of("camera", "prepare coverage", "terrain", "entities 0", "environment", "composite"), host.calls);
        assertEquals(1, releases.get());
    }

    @Test
    void coveredOpaqueLayerCanSkipHostDrawOnlyWhenItsOneSubmissionComposites() {
        var host = new OpaqueHost();
        var releases = new AtomicInteger();
        var frame = coordinator(false, releases::incrementAndGet);
        for (boolean outputReady : List.of(false, true)) {
            host.calls.clear();
            host.compositeSucceeds = outputReady;
            frame.beginWorld();
            assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
            assertEquals(outputReady, frame.submitCapturedOpaque());
            assertFalse(frame.submitCapturedOpaque());
            frame.beginOpaqueCapture(host, "world");
            frame.submitLateCapturedOpaque();
            assertEquals(List.of("camera", "prepare coverage", "terrain", "entities 0", "environment", "composite"),
                    host.calls);
            assertEquals(1, frame.nativeSubmitsThisWorldFrame());
        }
        assertEquals(2, releases.get());
    }

    @Test
    void abortedEntityPublishUsesZeroNativeSubmitsAndRecoveryUsesAtMostOne() {
        var host = new OpaqueHost();
        var submits = new AtomicInteger();
        var releases = new AtomicInteger();
        var nativeFrame = new RemixFrameState(submits::incrementAndGet, InteropInfo::new, frame -> {},
                (acquired, show) -> releases.incrementAndGet());
        var frame = new RendererFrameCoordinator<>(false, nativeFrame, new CompositeDepthFrame<String>(),
                () -> false, camera -> {});
        host.onPublishEntities = frame::invalidate;

        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
        assertFalse(frame.submitCapturedOpaque());
        assertFalse(frame.submitCapturedOpaque());
        frame.submitLateCapturedOpaque();
        assertEquals(0, frame.nativeSubmitsThisWorldFrame());
        assertEquals(0, submits.get());
        assertEquals(0, releases.get());
        frame.endWorld();

        host.onPublishEntities = null;
        host.compositeSucceeds = false;
        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
        assertFalse(frame.submitCapturedOpaque());
        assertFalse(frame.submitCapturedOpaque());
        assertEquals(1, frame.nativeSubmitsThisWorldFrame());
        assertEquals(1, submits.get());
        assertEquals(1, releases.get());
        frame.endWorld();

        host.compositeSucceeds = true;
        frame.beginWorld();
        assertTrue(frame.beginPrimaryTerrainCapture(host, "world", () -> true));
        assertTrue(frame.submitCapturedOpaque());
        assertEquals(1, frame.nativeSubmitsThisWorldFrame());
        assertEquals(2, submits.get());
        assertEquals(2, releases.get());
        frame.endWorld();
    }

    private static final class OpaqueHost implements RendererFrameCoordinator.PrimaryTerrainHost<String, String> {
        final List<String> calls = new ArrayList<>();
        final CameraInfo camera = new CameraInfo();
        String target = "framebuffer";
        int capturedParts;
        boolean translucent;
        boolean compositeSucceeds = true;
        Runnable onPublishEntities;

        @Override public String prepareTarget(String frame) { return target; }
        @Override public CameraInfo captureCamera(String frame) {
            calls.add("camera");
            return camera;
        }
        @Override public int publishTerrain(String frame, boolean capturedTranslucency) {
            calls.add(capturedTranslucency ? "terrain with captured translucency" : "terrain");
            return 1;
        }
        @Override public int publishEntities(String frame) {
            calls.add("entities " + capturedParts);
            if (onPublishEntities != null) onPublishEntities.run();
            return capturedParts;
        }
        @Override public void prepareEnvironment(String frame, String target) { calls.add("environment"); }
        @Override public boolean hasTranslucentGeometry() { return translucent; }
        @Override public boolean prepareTerrainCoverage(String frame, String target) {
            calls.add("prepare coverage");
            return true;
        }
        @Override public boolean compositeOpaque(String target, InteropInfo images, int terrainSections,
                boolean keepHostDepth, boolean preserveLaterRaster) {
            assertEquals(translucent && !preserveLaterRaster, keepHostDepth);
            calls.add(preserveLaterRaster ? "preserve raster" : "composite");
            return compositeSucceeds;
        }
    }

    private static RendererFrameCoordinator<String> coordinator(boolean window, Runnable onPresent) {
        var nativeFrame = new RemixFrameState(() -> {}, InteropInfo::new, frame -> {},
                (acquired, show) -> onPresent.run());
        return new RendererFrameCoordinator<>(window, nativeFrame, new CompositeDepthFrame<>(), () -> false, camera -> {});
    }
}
