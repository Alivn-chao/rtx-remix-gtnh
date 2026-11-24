package com.nvidia.rtxremix.gtnh.client;

/** Associates reusable depth textures with the render target and pass that populated them. */
final class CompositeDepthFrame {
    record Target(int framebuffer, int width, int height, int depthType, int depthName) {}

    private Target opaque;
    private Target translucent;

    void reset() {
        opaque = null;
        translucent = null;
    }

    void opaqueCaptured(Target target) {
        opaque = target;
        translucent = null;
    }

    boolean hasOpaque(Target target) { return opaque != null && opaque.equals(target); }

    void discardTranslucent() { translucent = null; }

    void translucentCaptured(Target target) {
        if (!hasOpaque(target)) throw new IllegalStateException("Translucent depth requires the current opaque depth");
        translucent = target;
    }

    boolean hasTranslucent(Target target) { return translucent != null && translucent.equals(target); }
}
