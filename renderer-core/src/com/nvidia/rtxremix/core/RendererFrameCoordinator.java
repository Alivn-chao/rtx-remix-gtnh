package com.nvidia.rtxremix.core;

/** Orders the host's world hooks and bounds which passes may read the acquired Remix images. */
public final class RendererFrameCoordinator {
    public enum LatePass { ENTITIES, TRANSLUCENT }

    @FunctionalInterface
    public interface PassScope extends AutoCloseable {
        @Override void close();
    }

    private enum Phase { IDLE, OPEN, OPAQUE, COMPOSITED, DONE }

    private final boolean windowOwnsPresentation;
    private final Runnable releaseOffscreenFrame;
    private final PassScope opaqueScope = () -> finishOpaque(false, false);
    private final PassScope reader = this::closeReader;
    private Phase phase = Phase.IDLE;
    private boolean entities;
    private boolean translucent;
    private boolean reading;

    public RendererFrameCoordinator(boolean windowOwnsPresentation, Runnable releaseOffscreenFrame) {
        this.windowOwnsPresentation = windowOwnsPresentation;
        this.releaseOffscreenFrame = releaseOffscreenFrame;
    }

    public void beginWorld() {
        resetReaders();
        phase = Phase.OPEN;
    }

    public PassScope openOpaque() {
        if (phase != Phase.OPEN) return null;
        phase = Phase.OPAQUE;
        return opaqueScope;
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
        if (phase != Phase.COMPOSITED || reading) return null;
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
        if (stillOwnsFrame && !windowOwnsPresentation) releaseOffscreenFrame.run();
    }

    private void closeReader() {
        if (!reading) return;
        reading = false;
        releaseIfFinished();
    }

    private void releaseIfFinished() {
        if (entities || translucent || reading) return;
        phase = Phase.DONE;
        if (!windowOwnsPresentation) releaseOffscreenFrame.run();
    }

    private void resetReaders() {
        entities = false;
        translucent = false;
        reading = false;
    }
}
