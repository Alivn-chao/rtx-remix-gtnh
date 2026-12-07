package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AngelicaTemplateCaptureTest {
    @Test
    void acceptsOpaqueDepthWritingMaterialsAndRejectsIncompatibleFlags() {
        assertTrue(AngelicaTemplateCapture.canUseDepthOnly(false, false, false, true, true, true, 0f));
        assertTrue(AngelicaTemplateCapture.canUseDepthOnly(false, false, false, true, true, true, 0.1f));

        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(true, false, false, true, true, true, 0f),
                "already depth-only material must not be rebuilt");
        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(false, true, false, true, true, true, 0f),
                "noDepthWrite is mutually exclusive with depthOnly");
        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(false, false, true, true, true, true, 0f),
                "depthEqual decals are mutually exclusive with depthOnly");
        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(false, false, false, false, true, true, 0f),
                "translucent/additive/glint materials must keep normal host rendering");
        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(false, false, false, true, false, true, 0f),
                "special render passes (glint/beacon) must keep normal host rendering");
        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(false, false, false, true, true, false, 0f),
                "custom TESR shaders must keep normal host rendering");
        assertFalse(AngelicaTemplateCapture.canUseDepthOnly(false, false, false, true, true, true, Float.NaN),
                "non-finite cutout threshold must be rejected");
    }
}
