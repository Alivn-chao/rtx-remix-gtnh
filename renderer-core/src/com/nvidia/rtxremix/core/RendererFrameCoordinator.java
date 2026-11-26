package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.RemixAPI;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Orders the host's world hooks and bounds which passes may read the acquired Remix images. */
public final class RendererFrameCoordinator {
    public enum LatePass { ENTITIES, TRANSLUCENT }

    @FunctionalInterface
    public interface PassScope extends AutoCloseable {
        @Override void close();
    }

    @FunctionalInterface
    public interface Presenter {
        void present(boolean interopAcquired, boolean showWindow);
    }

    private enum Phase { IDLE, OPEN, OPAQUE, COMPOSITED, DONE }

    private final boolean windowOwnsPresentation;
    private final RemixFrameState nativeFrame;
    private final Runnable resetHostDepth;
    private final BooleanSupplier needsRetirementFrame;
    private final PassScope opaqueScope = () -> finishOpaque(false, false);
    private final PassScope reader = this::closeReader;
    private Phase phase = Phase.IDLE;
    private boolean entities;
    private boolean translucent;
    private boolean reading;

    public RendererFrameCoordinator(RemixAPI api, boolean windowOwnsPresentation, Consumer<InteropInfo> acquireInterop,
            Presenter presenter, Runnable resetHostDepth, RemixMeshStore terrain) {
        this(windowOwnsPresentation, new RemixFrameState(api, acquireInterop, (acquired, show) -> {
            presenter.present(acquired, show);
            terrain.framePresented();
        }), resetHostDepth, terrain::needsRetirementFrame);
    }

    RendererFrameCoordinator(boolean windowOwnsPresentation, RemixFrameState nativeFrame, Runnable resetHostDepth,
            BooleanSupplier needsRetirementFrame) {
        this.windowOwnsPresentation = windowOwnsPresentation;
        this.nativeFrame = nativeFrame;
        this.resetHostDepth = resetHostDepth;
        this.needsRetirementFrame = needsRetirementFrame;
    }

    public void beginWorld() {
        resetReaders();
        phase = Phase.OPEN;
        resetHostDepth.run();
    }

    public PassScope openOpaque() {
        if (phase != Phase.OPEN) return null;
        phase = Phase.OPAQUE;
        return opaqueScope;
    }

    /** Releases a previous frame before the host starts publishing the new scene. */
    public void releasePreviousFrame() {
        if (phase != Phase.OPAQUE) throw new IllegalStateException("Opaque frame is not open");
        releaseNativeFrame();
    }

    public InteropInfo submitOpaqueFrame() {
        if (phase != Phase.OPAQUE) throw new IllegalStateException("Opaque frame is not open");
        return nativeFrame.submitAndAcquire();
    }

    /** Detached meshes still need to advance the native frame when the offscreen scene is empty. */
    public void submitRetirementFrame() {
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
            resetHostDepth.run();
        }
    }

    /** Completes opaque processing or aborts it with no eligible late readers. */
    public void finishOpaque(boolean needsEntities, boolean needsTranslucent) {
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
        resetReaders();
        if (phase != Phase.IDLE) phase = Phase.DONE;
    }

    public void endWorld() {
        boolean stillOwnsFrame = phase == Phase.OPAQUE || phase == Phase.COMPOSITED;
        resetReaders();
        phase = Phase.IDLE;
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
            resetHostDepth.run();
        }
    }

    private void resetReaders() {
        entities = false;
        translucent = false;
        reading = false;
    }
}
