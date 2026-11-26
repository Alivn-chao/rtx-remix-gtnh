package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CompositeDepthFrameTest {
    private static final CompositeDepthFrame.Target MAIN = new CompositeDepthFrame.Target(1, 1920, 1080, 2, 3);

    @Test
    void differentFramebuffersResolutionsAndDepthAttachmentsCannotShareSnapshots() {
        var depth = new CompositeDepthFrame<CompositeDepthFrame.Target>();
        depth.opaqueCaptured(MAIN);
        depth.finishTranslucent(depth.beginTranslucent(MAIN, () -> {}));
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
        var depth = new CompositeDepthFrame<CompositeDepthFrame.Target>();
        assertNull(depth.beginTranslucent(MAIN, () -> fail("No current opaque depth")));
        depth.opaqueCaptured(MAIN);
        depth.finishTranslucent(depth.beginTranslucent(MAIN, () -> {}));
        depth.discardTranslucent();
        assertTrue(depth.hasOpaque(MAIN));
        assertFalse(depth.hasTranslucent(MAIN));

        var stale = depth.beginTranslucent(MAIN, () -> {});
        depth.finishTranslucent(stale);
        depth.reset();
        assertFalse(depth.hasOpaque(MAIN));
        assertFalse(depth.hasTranslucent(MAIN));
        depth.opaqueCaptured(MAIN);
        var current = depth.beginTranslucent(MAIN, () -> {});
        depth.finishTranslucent(stale);
        assertFalse(depth.hasTranslucent(MAIN));
        depth.finishTranslucent(current);
        assertTrue(depth.hasTranslucent(MAIN));
    }

    @Test
    void sceneInvalidationDuringHostDepthCopyDiscardsTheCapture() {
        var depth = new CompositeDepthFrame<CompositeDepthFrame.Target>();
        depth.opaqueCaptured(MAIN);
        assertNull(depth.beginTranslucent(MAIN, depth::reset));
        assertFalse(depth.hasOpaque(MAIN));
        assertFalse(depth.hasTranslucent(MAIN));
    }
}
