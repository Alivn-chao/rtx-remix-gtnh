package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CompositeDepthFrameTest {
    private static final CompositeDepthFrame.Target MAIN = new CompositeDepthFrame.Target(1, 1920, 1080, 2, 3);

    @Test
    void differentFramebuffersResolutionsAndDepthAttachmentsCannotShareSnapshots() {
        var depth = new CompositeDepthFrame();
        depth.opaqueCaptured(MAIN);
        depth.beforeTranslucentCaptured(MAIN);
        depth.translucentCaptured(MAIN);
        assertTrue(depth.hasOpaque(MAIN));
        assertTrue(depth.hasTranslucent(MAIN));

        for (var different : new CompositeDepthFrame.Target[] {
                new CompositeDepthFrame.Target(4, 1920, 1080, 2, 3),
                new CompositeDepthFrame.Target(1, 1280, 720, 2, 3),
                new CompositeDepthFrame.Target(1, 1920, 1080, 1, 3),
                new CompositeDepthFrame.Target(1, 1920, 1080, 2, 7)}) {
            assertFalse(depth.hasOpaque(different));
            assertFalse(depth.hasTranslucent(different));
        }
    }

    @Test
    void reusedTexturesRequireFreshCapturesForEachPassAndFrame() {
        var depth = new CompositeDepthFrame();
        assertThrows(IllegalStateException.class, () -> depth.translucentCaptured(MAIN));
        depth.opaqueCaptured(MAIN);
        assertThrows(IllegalStateException.class, () -> depth.translucentCaptured(MAIN));
        depth.beforeTranslucentCaptured(MAIN);
        depth.translucentCaptured(MAIN);
        depth.discardTranslucent();
        assertTrue(depth.hasOpaque(MAIN));
        assertFalse(depth.hasTranslucent(MAIN));

        depth.beforeTranslucentCaptured(MAIN);
        depth.translucentCaptured(MAIN);
        depth.reset();
        assertFalse(depth.hasOpaque(MAIN));
        assertFalse(depth.hasTranslucent(MAIN));
        depth.opaqueCaptured(MAIN);
        assertFalse(depth.hasTranslucent(MAIN));
    }
}
