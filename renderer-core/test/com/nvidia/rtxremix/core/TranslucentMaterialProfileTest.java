package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentMaterialProfileTest {

    @Test
    void buildsClearGlassDiffuseOverlayWithoutAtlasTransmittance() {
        var surface = new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.97f, 0.97f, 0.97f, 0.35f, 0f, true);
        var profile = new TranslucentMaterialProfile("vanilla:clear_glass", MaterialClass.PHYSICAL_TRANSLUCENT,
                surface, false, true, false, 0f, 0, TranslucentFallbackPolicy.CUTOUT);

        assertTrue(profile.isClearDiffuseOverlay());
        var info = profile.toMaterialInfo(100L, 42L, 43L, 44L, 100f);
        assertEquals(100L, info.hash);
        assertEquals(42L, info.albedoTexture);
        assertEquals(43L, info.normalTexture);
        assertEquals(0L, info.emissiveTexture);
        assertEquals(0, info.filterMode);
        assertNotNull(info.translucentExt);
        assertEquals(0L, info.translucentExt.transmittanceTexture);
        assertEquals(1.50f, info.translucentExt.refractiveIndex);
        assertEquals(1, info.translucentExt.useDiffuseLayer);
        assertEquals(0, info.translucentExt.thinWallThickness_hasvalue);
    }

    @Test
    void buildsStainedAndEmissiveGlassAndThinWallVariant() {
        var surface = new TranslucentSurface(TranslucentMaterialProfile.GLASS_IOR, 0.97f, 0.97f, 0.97f, 0.35f, 0f, false);
        var stained = new TranslucentMaterialProfile("vanilla:stained_glass", MaterialClass.PHYSICAL_TRANSLUCENT,
                surface, true, true, true, 0.1f, 0, TranslucentFallbackPolicy.HOST_RASTER);

        assertFalse(stained.isClearDiffuseOverlay());
        assertFalse(stained.appliesRoughness(TranslucentRuntimeCapabilities.current()));

        var info = stained.toMaterialInfo(200L, 50L, 51L, 52L, 80f);
        assertEquals(50L, info.translucentExt.transmittanceTexture);
        assertEquals(51L, info.normalTexture);
        assertEquals(52L, info.emissiveTexture);
        assertEquals(80f, info.emissiveIntensity);
        assertEquals(0, info.translucentExt.useDiffuseLayer);
        assertEquals(0, info.translucentExt.thinWallThickness_hasvalue);

        var thinPane = stained.asThinWall("vanilla:stained_glass_pane_thin", 0.125f);
        assertEquals(MaterialClass.THIN_TRANSLUCENT, thinPane.materialClass());
        var thinInfo = thinPane.toMaterialInfo(201L, 50L, 51L, 0L, 0f);
        assertEquals(1, thinInfo.translucentExt.thinWallThickness_hasvalue);
        assertEquals(0.125f, thinInfo.translucentExt.thinWallThickness_value);
    }

    @Test
    void rejectsInconsistentMaterialClassAndThinWallParameters() {
        var volSurface = new TranslucentSurface(1.50f, 0.97f, 0.97f, 0.97f, 0.35f, 0f, false);
        var thinSurface = new TranslucentSurface(1.50f, 0.97f, 0.97f, 0.97f, 0.35f, 0.0625f, false);

        assertThrows(IllegalArgumentException.class, () -> new TranslucentMaterialProfile(
                "bad:opaque", MaterialClass.OPAQUE, volSurface, false, false, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));
        assertThrows(IllegalArgumentException.class, () -> new TranslucentMaterialProfile(
                "bad:thin_zero", MaterialClass.THIN_TRANSLUCENT, volSurface, false, false, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));
        assertThrows(IllegalArgumentException.class, () -> new TranslucentMaterialProfile(
                "bad:vol_nonzero", MaterialClass.PHYSICAL_TRANSLUCENT, thinSurface, false, false, false, 0f, 0, TranslucentFallbackPolicy.HOST_RASTER));
        assertThrows(IllegalArgumentException.class, () -> new TranslucentMaterialProfile(
                "bad:rough", MaterialClass.PHYSICAL_TRANSLUCENT, volSurface, false, false, false, 1.5f, 0, TranslucentFallbackPolicy.HOST_RASTER));
    }

    @Test
    void verifiesBeerLambertSingleAndMultiLayerAbsorptionPhysics() {
        // One block of red glass (high red transmission, strong green/blue absorption)
        float tR1 = TranslucentMaterialProfile.beerLambert(0.90f, 1.0f, 1.0f);
        float tG1 = TranslucentMaterialProfile.beerLambert(0.20f, 1.0f, 1.0f);
        float tR2 = TranslucentMaterialProfile.beerLambert(0.90f, 1.0f, 2.0f);
        float tG2 = TranslucentMaterialProfile.beerLambert(0.20f, 1.0f, 2.0f);

        assertEquals(0.90f, tR1, 1e-5f);
        assertEquals(0.20f, tG1, 1e-5f);
        // Two layers of identical glass obey T(2d) == T(d)^2
        assertEquals(tR1 * tR1, tR2, 1e-5f);
        assertEquals(tG1 * tG1, tG2, 1e-5f);

        // Heterochromatic stack: red glass followed by blue glass attenuates all channels strongly
        float redGlassRed = TranslucentMaterialProfile.beerLambert(0.90f, 0.35f, 1.0f);
        float redGlassBlue = TranslucentMaterialProfile.beerLambert(0.15f, 0.35f, 1.0f);
        float blueGlassRed = TranslucentMaterialProfile.beerLambert(0.15f, 0.35f, 1.0f);
        float blueGlassBlue = TranslucentMaterialProfile.beerLambert(0.90f, 0.35f, 1.0f);
        float combinedRed = redGlassRed * blueGlassRed;
        float combinedBlue = redGlassBlue * blueGlassBlue;
        assertTrue(combinedRed < 0.01f && combinedBlue < 0.01f);
    }

    @Test
    void verifiesFresnelReflectanceAndCriticalAnglesForGlassWaterAndIce() {
        // Normal incidence: F0 = ((n - 1) / (n + 1))^2
        assertEquals(0.04f, TranslucentMaterialProfile.fresnelDielectric(1.0f, 1.50f, 1.0f), 1e-4f);
        assertEquals(0.02006f, TranslucentMaterialProfile.fresnelDielectric(1.0f, 1.33f, 1.0f), 1e-4f);
        assertEquals(0.01800f, TranslucentMaterialProfile.fresnelDielectric(1.0f, 1.31f, 1.0f), 1e-4f);

        // Grazing incidence approaches 100% reflection
        assertEquals(1.0f, TranslucentMaterialProfile.fresnelDielectric(1.0f, 1.50f, 0.0f), 1e-5f);
        assertTrue(TranslucentMaterialProfile.fresnelDielectric(1.0f, 1.50f, 0.1f) > 0.55f);

        // Glass-water interface has much weaker reflection than glass-air: ((1.5-1.33)/(1.5+1.33))^2 ~= 0.0036
        assertEquals(0.00361f, TranslucentMaterialProfile.fresnelDielectric(1.50f, 1.33f, 1.0f), 1e-4f);

        // Total internal reflection critical angles
        assertEquals(41.81f, TranslucentMaterialProfile.criticalAngleDegrees(1.50f, 1.00f), 0.05f);
        assertEquals(48.75f, TranslucentMaterialProfile.criticalAngleDegrees(1.33f, 1.00f), 0.05f);
        assertEquals(49.76f, TranslucentMaterialProfile.criticalAngleDegrees(1.31f, 1.00f), 0.05f);
        assertEquals(62.46f, TranslucentMaterialProfile.criticalAngleDegrees(1.50f, 1.33f), 0.05f);
        assertTrue(Float.isNaN(TranslucentMaterialProfile.criticalAngleDegrees(1.00f, 1.50f)));

        // Beyond critical angle (glass -> air at 45 deg, cos = 0.7071): TIR = 1.0
        assertEquals(1.0f, TranslucentMaterialProfile.fresnelDielectric(1.50f, 1.00f, 0.7071f), 1e-5f);
    }

    @Test
    void roundTripsSrgbAndLinearColorSpace() {
        for (float sample : new float[]{0f, 0.02f, 0.1f, 0.25f, 0.5f, 0.75f, 1f}) {
            float linear = TranslucentMaterialProfile.srgbToLinear(sample);
            assertEquals(sample, TranslucentMaterialProfile.linearToSrgb(linear), 1e-5f);
        }
        // Mid-sRGB 0.5 corresponds to ~0.214 linear
        assertEquals(0.21404f, TranslucentMaterialProfile.srgbToLinear(0.5f), 1e-4f);
    }
}
