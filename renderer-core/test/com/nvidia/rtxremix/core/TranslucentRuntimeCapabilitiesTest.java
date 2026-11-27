package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentRuntimeCapabilitiesTest {

    @Test
    void accuratelyReportsPinnedCapi0161SupportWithoutFabricatedFeatures() {
        var caps = TranslucentRuntimeCapabilities.current();
        assertEquals("0.16.1", caps.apiVersionString());
        assertTrue(caps.refractiveIndex());
        assertTrue(caps.transmittanceColor());
        assertTrue(caps.transmittanceMeasurementDistance());
        assertTrue(caps.transmittanceTexture());
        assertTrue(caps.thinWalledMode());
        assertTrue(caps.diffuseOverlayLayer());
        assertTrue(caps.surfaceNormalMap());
        assertTrue(caps.emissiveOverlay());
        // Verified absent from pinned remix_c.h remixapi_MaterialInfoTranslucentEXT
        assertFalse(caps.roughTransmission());
    }
}
