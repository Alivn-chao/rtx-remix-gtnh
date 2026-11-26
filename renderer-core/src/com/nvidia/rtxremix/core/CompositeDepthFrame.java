package com.nvidia.rtxremix.core;

/** Associates host depth copies with the frame, target and pass that produced them. */
public final class CompositeDepthFrame<T> {
    public record Target(int framebuffer, int width, int height, int depthType, int depthName) {}
    public record Capture<T>(T target) {}

    private T opaque;
    private Capture<T> beforeTranslucent;
    private Capture<T> translucent;

    void reset() {
        opaque = null;
        discardTranslucent();
    }

    void opaqueCaptured(T target) {
        opaque = target;
        discardTranslucent();
    }

    public boolean hasOpaque(T target) { return opaque != null && opaque.equals(target); }

    public void discardTranslucent() {
        beforeTranslucent = null;
        translucent = null;
    }

    public Capture<T> beginTranslucent(T target, Runnable copyDepth) {
        discardTranslucent();
        if (!hasOpaque(target)) return null;
        return beginCapture(target, copyDepth);
    }

    Capture<T> beginDeferredTranslucent(T target, Runnable copyDepth) {
        discardTranslucent();
        return beginCapture(target, copyDepth);
    }

    private Capture<T> beginCapture(T target, Runnable copyDepth) {
        var capture = new Capture<>(target);
        beforeTranslucent = capture;
        try {
            copyDepth.run();
        } catch (RuntimeException | LinkageError error) {
            if (canFinishTranslucent(capture)) discardTranslucent();
            throw error;
        }
        return canFinishTranslucent(capture) ? capture : null;
    }

    public boolean canFinishTranslucent(Capture<T> capture) {
        return capture != null && capture == beforeTranslucent;
    }

    public void finishTranslucent(Capture<T> capture) {
        if (canFinishTranslucent(capture)) translucent = capture;
    }

    public boolean hasTranslucent(T target) { return translucent != null && translucent.target().equals(target); }
}
