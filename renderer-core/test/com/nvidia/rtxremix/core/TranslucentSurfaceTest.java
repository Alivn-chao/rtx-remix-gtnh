package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentSurfaceTest {
    @Test
    void mapsVolumeAndThinWallToThePinnedNativeAbi() {
        var glass = new TranslucentSurface(1.5f, 0.8f, 0.5f, 0.4f, 0.35f, 0f, false).nativeExtension(43);
        assertEquals(1.5f, glass.refractiveIndex);
        assertEquals(0.5f, glass.transmittanceColor.y);
        assertEquals(0.35f, glass.transmittanceMeasurementDistance);
        assertEquals(43, glass.transmittanceTexture);
        assertEquals(0, glass.thinWallThickness_hasvalue);

        var pane = new TranslucentSurface(1.5f, 1f, 1f, 1f, 0.35f, 0.0625f, true).nativeExtension(0);
        assertEquals(1, pane.thinWallThickness_hasvalue);
        assertEquals(0.0625f, pane.thinWallThickness_value);
        assertEquals(1, pane.useDiffuseLayer);
        assertThrows(IllegalArgumentException.class, () -> new TranslucentSurface(1.5f, 1f, 1f, 1f, 0f, 0f, false));
        assertThrows(IllegalArgumentException.class, () -> new TranslucentSurface(Float.NaN, 1f, 1f, 1f, 1f, 0f, false));
    }
}
