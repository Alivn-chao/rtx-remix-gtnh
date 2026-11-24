package com.nvidia.rtxremix.gtnh.client;

/** Associates reusable depth textures with the render target and pass that populated them. */
final class CompositeDepthFrame {
    record Target(int framebuffer, int width, int height, int depthType, int depthName) {}

    private Target opaque;
    private Target beforeTranslucent;
    private Target translucent;

    void reset() {
        opaque = null;
        discardTranslucent();
    }

    void opaqueCaptured(Target target) {
        opaque = target;
        discardTranslucent();
    }

    boolean hasOpaque(Target target) { return opaque != null && opaque.equals(target); }

    void discardTranslucent() {
        beforeTranslucent = null;
        translucent = null;
    }

    void beforeTranslucentCaptured(Target target) {
        if (!hasOpaque(target)) throw new IllegalStateException("Translucent depth requires the current terrain depth");
        beforeTranslucent = target;
    }

    boolean hasBeforeTranslucent(Target target) { return beforeTranslucent != null && beforeTranslucent.equals(target); }

    void translucentCaptured(Target target) {
        if (!hasBeforeTranslucent(target)) throw new IllegalStateException("Translucent depth has no pre-pass snapshot");
        translucent = target;
    }

    boolean hasTranslucent(Target target) { return translucent != null && translucent.equals(target); }
}
