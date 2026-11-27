package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.RemixAPI;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Orders the host's world hooks and bounds which passes may read the acquired Remix images. */
public final class RendererFrameCoordinator<T> {
    public enum LatePass { ENTITIES, TRANSLUCENT }

    @FunctionalInterface
    public interface PassScope extends AutoCloseable {
        @Override void close();
    }

    @FunctionalInterface
    public interface Presenter {
        void present(boolean interopAcquired, boolean showWindow);
    }

    /** Translates game state and draws into a host-owned framebuffer. */
    public interface OpaqueHost<F, T> {
        T prepareTarget(F frame);
        CameraInfo captureCamera(F frame);
        int publishTerrain(F frame, boolean capturedTranslucency);
        int publishEntities(F frame);
        void prepareEnvironment(F frame, T target);
        boolean hasTranslucentGeometry();
        boolean compositeOpaque(T target, InteropInfo images, int terrainSections, boolean keepHostDepth,
                boolean preserveLaterRaster);
    }

    public interface PrimaryTerrainHost<F, T> extends OpaqueHost<F, T> {
        boolean prepareTerrainCoverage(F frame, T target);
        int publishPrimaryTerrain(F frame);
        boolean compositePrimaryTerrain(T target, InteropInfo images);
    }

    private enum Phase { IDLE, OPEN, ASSESSING_PRIMARY, CAPTURING, CAPTURING_LATE, OPAQUE, COMPOSITED, DONE }

    private final boolean windowOwnsPresentation;
    private final RemixFrameState nativeFrame;
    private final CompositeDepthFrame<T> hostDepth;
    private final BooleanSupplier needsRetirementFrame;
    private final Consumer<CameraInfo> setupCamera;
    private final PassScope opaqueScope = () -> finishOpaque(false, false);
    private final PassScope primaryScope = this::finishPrimaryTerrain;
    private final PassScope reader = this::closeReader;
    private Phase phase = Phase.IDLE;
    private Consumer<Boolean> capturedOpaque;
    private T captureTarget;
    private boolean entities;
    private boolean translucent;
    private boolean reading;

    public RendererFrameCoordinator(RemixAPI api, boolean windowOwnsPresentation, Consumer<InteropInfo> acquireInterop,
            Presenter presenter, CompositeDepthFrame<T> hostDepth, RemixMeshStore terrain) {
        this(windowOwnsPresentation, new RemixFrameState(api, acquireInterop, (acquired, show) -> {
            presenter.present(acquired, show);
            terrain.framePresented();
        }), hostDepth, terrain::needsRetirementFrame, api::setupCamera);
    }

    RendererFrameCoordinator(boolean windowOwnsPresentation, RemixFrameState nativeFrame, CompositeDepthFrame<T> hostDepth,
            BooleanSupplier needsRetirementFrame, Consumer<CameraInfo> setupCamera) {
        this.windowOwnsPresentation = windowOwnsPresentation;
        this.nativeFrame = nativeFrame;
        this.hostDepth = hostDepth;
        this.needsRetirementFrame = needsRetirementFrame;
        this.setupCamera = setupCamera;
    }

    public void beginWorld() {
        resetReaders();
        capturedOpaque = null;
        captureTarget = null;
        phase = Phase.OPEN;
        hostDepth.reset();
    }

    public <F> void renderOpaque(OpaqueHost<F, T> host, F frame) {
        var pass = openOpaque();
        if (pass == null) return;
        try (pass) {
            T target = host.prepareTarget(frame);
            if (target == null || phase != Phase.OPAQUE) return;
            releaseNativeFrame();
            if (phase != Phase.OPAQUE) return;
            var camera = host.captureCamera(frame);
            if (phase != Phase.OPAQUE) return;
            renderScene(host, frame, target, camera, true, false);
        }
    }

    /** Seeds host color and depth for a covered terrain layer, then captures the rest of the same world frame. */
    public <F> boolean renderPrimaryTerrain(PrimaryTerrainHost<F, T> host, F frame, BooleanSupplier covered) {
        if (phase != Phase.OPEN) return false;
        phase = Phase.ASSESSING_PRIMARY;
        try {
            T target = host.prepareTarget(frame);
            if (target == null || phase != Phase.ASSESSING_PRIMARY) return false;
            releaseNativeFrame();
            if (phase != Phase.ASSESSING_PRIMARY) return false;
            var camera = host.captureCamera(frame);
            if (phase != Phase.ASSESSING_PRIMARY || !host.prepareTerrainCoverage(frame, target)
                    || phase != Phase.ASSESSING_PRIMARY || !covered.getAsBoolean()
                    || phase != Phase.ASSESSING_PRIMARY || !Objects.equals(target, host.prepareTarget(frame))
                    || phase != Phase.ASSESSING_PRIMARY) return false;
            phase = Phase.OPAQUE;
            try (var pass = primaryScope) {
                setupCamera.accept(camera);
                if (phase != Phase.OPAQUE || host.publishPrimaryTerrain(frame) == 0 || phase != Phase.OPAQUE) return false;
                host.prepareEnvironment(frame, target);
                if (phase != Phase.OPAQUE) return false;
                var images = submitOpaqueFrame();
                if (phase != Phase.OPAQUE || !host.compositePrimaryTerrain(target, images) || phase != Phase.OPAQUE) {
                    return false;
                }
            }
            if (phase != Phase.OPEN) return false;
            stageOpaqueCapture(host, frame, target, camera);
            return true;
        } finally {
            // An incomplete scene may still use the normal hybrid path after the host draws.
            if (phase == Phase.ASSESSING_PRIMARY) phase = Phase.OPEN;
        }
    }

    private void finishPrimaryTerrain() {
        releaseNativeFrame();
        if (phase == Phase.OPAQUE) phase = Phase.OPEN;
    }

    /** Captures the camera at the opaque hook, then lets the host capture the current world's entities. */
    public <F> void beginOpaqueCapture(OpaqueHost<F, T> host, F frame) {
        if (phase != Phase.OPEN) return;
        phase = Phase.CAPTURING;
        try {
            T target = host.prepareTarget(frame);
            if (target == null || phase != Phase.CAPTURING) return;
            releaseNativeFrame();
            if (phase != Phase.CAPTURING) return;
            CameraInfo camera = host.captureCamera(frame);
            if (phase != Phase.CAPTURING) return;
            stageOpaqueCapture(host, frame, target, camera);
        } finally {
            if (phase == Phase.CAPTURING && capturedOpaque == null) phase = Phase.DONE;
        }
    }

    private <F> void stageOpaqueCapture(OpaqueHost<F, T> host, F frame, T target, CameraInfo camera) {
        captureTarget = target;
        capturedOpaque = preserveLaterRaster -> {
            if (Objects.equals(target, host.prepareTarget(frame)) && phase == Phase.OPAQUE) {
                renderScene(host, frame, target, camera, false, preserveLaterRaster);
            }
        };
        phase = Phase.CAPTURING;
    }

    public boolean hasOpaqueCapture() { return phase == Phase.CAPTURING && capturedOpaque != null; }

    /** Keeps capture open if the host can preserve the raster passes that run before late submission. */
    public boolean deferOpaqueCapture(BooleanSupplier checkpoint) {
        if (!hasOpaqueCapture()) return false;
        var capture = capturedOpaque;
        if (!checkpoint.getAsBoolean() || phase != Phase.CAPTURING || capturedOpaque != capture) return false;
        phase = Phase.CAPTURING_LATE;
        return true;
    }

    public void submitCapturedOpaque() {
        if (hasOpaqueCapture()) submitCapture(false);
    }

    public boolean hasLateOpaqueCapture() { return phase == Phase.CAPTURING_LATE; }

    /** The host may snapshot its one translucent draw before the native scene is submitted. */
    public CompositeDepthFrame.Capture<T> beginDeferredTranslucent(T target, Runnable snapshot) {
        if (!hasLateOpaqueCapture() || !Objects.equals(captureTarget, target)) return null;
        return hostDepth.beginDeferredTranslucent(target, snapshot);
    }

    public boolean finishDeferredTranslucent(CompositeDepthFrame.Capture<T> capture, T target, Runnable snapshot) {
        if (!hasLateOpaqueCapture() || !Objects.equals(captureTarget, target)
                || !hostDepth.canFinishTranslucent(capture)) return false;
        snapshot.run();
        if (!hasLateOpaqueCapture() || !hostDepth.canFinishTranslucent(capture)) return false;
        hostDepth.finishTranslucent(capture);
        return true;
    }

    public void submitLateCapturedOpaque() {
        if (hasLateOpaqueCapture()) submitCapture(true);
    }

    private void submitCapture(boolean preserveLaterRaster) {
        var submit = capturedOpaque;
        capturedOpaque = null;
        captureTarget = null;
        phase = Phase.OPAQUE;
        try (var pass = opaqueScope) {
            submit.accept(preserveLaterRaster);
        }
    }

    private <F> void renderScene(OpaqueHost<F, T> host, F frame, T target, CameraInfo camera,
            boolean entitiesDrawLater, boolean preserveLaterRaster) {
        setupCamera.accept(camera);
        if (phase != Phase.OPAQUE) return;
        int terrainSections = host.publishTerrain(frame, preserveLaterRaster && hostDepth.hasTranslucent(target));
        if (phase != Phase.OPAQUE) return;
        int entityParts = host.publishEntities(frame);
        if (phase != Phase.OPAQUE) return;
        if (terrainSections == 0 && entityParts == 0) {
            submitRetirementFrame();
            return;
        }
        host.prepareEnvironment(frame, target);
        if (phase != Phase.OPAQUE) return;
        var images = submitOpaqueFrame();
        if (phase != Phase.OPAQUE) return;
        boolean lateEntities = entitiesDrawLater && entityParts != 0;
        boolean hasTranslucency = !preserveLaterRaster && host.hasTranslucentGeometry();
        boolean keepHostDepth = lateEntities || hasTranslucency;
        if (host.compositeOpaque(target, images, terrainSections, keepHostDepth, preserveLaterRaster)
                && phase == Phase.OPAQUE) {
            if (keepHostDepth) hostDepth.opaqueCaptured(target);
            finishOpaque(lateEntities, hasTranslucency);
        }
    }

    public boolean hasHostDepth(T target) { return hostDepth.hasOpaque(target); }

    PassScope openOpaque() {
        if (phase != Phase.OPEN) return null;
        phase = Phase.OPAQUE;
        return opaqueScope;
    }

    InteropInfo submitOpaqueFrame() {
        if (phase != Phase.OPAQUE) throw new IllegalStateException("Opaque frame is not open");
        return nativeFrame.submitAndAcquire();
    }

    /** Detached meshes still need to advance the native frame when the offscreen scene is empty. */
    private void submitRetirementFrame() {
        if (!windowOwnsPresentation && needsRetirementFrame.getAsBoolean()) submitOpaqueFrame();
    }

    public boolean hasPendingNativeFrame() { return nativeFrame.isPending(); }

    public void discardPendingFrame() {
        invalidate();
        releaseNativeFrame();
    }

    /** Called after the host has drawn its complete window framebuffer. */
    public void presentWindow(boolean targetReady, BooleanSupplier transferHostFramebuffer) {
        if (!windowOwnsPresentation) return;
        invalidate();
        if (!targetReady) {
            releaseNativeFrame();
            return;
        }
        try {
            nativeFrame.transferAndPresent(transferHostFramebuffer);
        } finally {
            hostDepth.reset();
        }
    }

    /** Completes opaque processing or aborts it with no eligible late readers. */
    void finishOpaque(boolean needsEntities, boolean needsTranslucent) {
        if (phase != Phase.OPAQUE) return;
        phase = Phase.COMPOSITED;
        entities = needsEntities;
        translucent = needsTranslucent;
        releaseIfFinished();
    }

    public PassScope openReader(LatePass pass) {
        if (phase != Phase.COMPOSITED || reading || !nativeFrame.isAcquired()) return null;
        switch (pass) {
            case ENTITIES -> {
                if (!entities) return null;
                entities = false;
            }
            case TRANSLUCENT -> {
                if (!translucent) return null;
                translucent = false;
            }
        }
        reading = true;
        return reader;
    }

    public void invalidate() {
        hostDepth.reset();
        resetReaders();
        capturedOpaque = null;
        captureTarget = null;
        if (phase != Phase.IDLE) phase = Phase.DONE;
    }

    public void endWorld() {
        boolean stillOwnsFrame = phase == Phase.OPAQUE || phase == Phase.COMPOSITED;
        resetReaders();
        capturedOpaque = null;
        captureTarget = null;
        phase = Phase.IDLE;
        hostDepth.reset();
        if (stillOwnsFrame && !windowOwnsPresentation) releaseNativeFrame();
    }

    private void closeReader() {
        if (!reading) return;
        reading = false;
        releaseIfFinished();
    }

    private void releaseIfFinished() {
        if (entities || translucent || reading) return;
        phase = Phase.DONE;
        if (!windowOwnsPresentation) releaseNativeFrame();
    }

    private void releaseNativeFrame() {
        try {
            nativeFrame.finish(false);
        } finally {
            hostDepth.reset();
        }
    }

    private void resetReaders() {
        entities = false;
        translucent = false;
        reading = false;
    }
}
