package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import com.nvidia.rtxremix.gtnh.terrain.TranslucentMaterialRegistry.GeometryKind;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.*;

class TerrainOpticsTest {
    @Test
    void cameraMediumFollowsWaterSurfaceAndExcludesOilAndHostRasterWater() throws IOException {
        var water = new Block(Material.water) {};
        var flow = new Block(Material.water) {};
        var oil = new Block(Material.water) {};
        var air = new Block(Material.air) {};
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null, oil, water, flow);
        CeleritasTranslucentCapture.BlockAt surface = (x, y, z) -> y == 0 ? (x <= 0 ? water : flow) : air;
        CeleritasTranslucentCapture.MetaAt metadata = (x, y, z) -> x <= 0 ? 0 : 7;
        assertTrue(optics.isWaterAtCamera(surface, metadata, 0.1, 0.85, 0.25));
        assertFalse(optics.isWaterAtCamera(surface, metadata, 0.9, 0.85, 0.25));
        assertFalse(optics.isWaterAtCamera(surface, metadata, -0.5, 0.95, 0.5));
        assertTrue(optics.isWaterAtCamera((x, y, z) -> y <= 1 ? water : air, metadata, -0.5, 0.99, 0.5));
        assertFalse(optics.isWaterAtCamera((x, y, z) -> oil, metadata, 0.5, 0.3, 0.5));

        var hostWater = TranslucentMaterialConfig.parse(new StringReader("rule.minecraft:water=host_raster"));
        var disabled = new TerrainOptics(hostWater, null, null, null, oil, water, flow);
        assertFalse(disabled.isWaterAtCamera(surface, metadata, -0.5, 0.3, 0.5));
    }

    @Test
    void buildCraftOilUsesNativeVolumeAndHonorsOptOut() throws IOException {
        var oil = new Block(Material.water) {};
        var otherFluid = new Block(Material.water) {};
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null, oil);
        assertEquals(Layer.BUILDCRAFT_OIL, optics.modFluidLayer(oil));
        assertNull(optics.modFluidLayer(otherFluid));
        var oilMaterial = optics.volumeProfile(Layer.BUILDCRAFT_OIL).toMaterialInfo(1L, 2L, 3L, 4L, 100f);
        var nativeOil = oilMaterial.translucentExt;
        assertEquals(1.55f, nativeOil.refractiveIndex);
        assertEquals(0.02f, nativeOil.transmittanceColor.x);
        assertEquals(0.016f, nativeOil.transmittanceColor.y);
        assertEquals(0.012f, nativeOil.transmittanceColor.z);
        assertEquals(0.12f, nativeOil.transmittanceMeasurementDistance);
        assertEquals(0, nativeOil.thinWallThickness_hasvalue);
        assertEquals(0, nativeOil.useDiffuseLayer);
        assertEquals(0L, nativeOil.transmittanceTexture);
        assertEquals(0L, oilMaterial.normalTexture);
        assertEquals(0L, oilMaterial.emissiveTexture);
        assertEquals(1, oilMaterial.filterMode);
        assertEquals(TerrainMediaSnapshot.mediumFor(oil, 0, optics, true),
                TerrainMediaSnapshot.mediumFor(oil, 7, optics, true));
        assertNotEquals(TerrainMediaSnapshot.mediumId(Layer.WATER, 0),
                TerrainMediaSnapshot.mediumFor(oil, 0, optics, true));

        var disabled = TranslucentMaterialConfig.parse(new StringReader("fluid.oil=host_raster"));
        assertNull(new TerrainOptics(disabled, null, null, null, oil).modFluidLayer(oil));
    }

    @Test
    void oilTouchingVanillaWaterRequiresEveryTouchingWaterNeighborToBeRtxEnabled() throws IOException {
        var oil = new Block(Material.water) {};
        var water = new Block(Material.water) {};
        var flowingWater = new Block(Material.water) {};
        var air = new Block(Material.air) {};
        CeleritasTranslucentCapture.BlockAt touchingStill = (x, y, z) ->
                (x == 1 && y == 0 && z == 0) ? water : (x == 0 && y == 0 && z == 0) ? oil : air;
        CeleritasTranslucentCapture.BlockAt touchingFlowing = (x, y, z) ->
                (x == 0 && y == 1 && z == 0) ? flowingWater : (x == 0 && y == 0 && z == 0) ? oil : air;
        CeleritasTranslucentCapture.MetaAt zeroMeta = (x, y, z) -> 0;

        var defaults = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null, oil, water, flowingWater);
        assertFalse(defaults.touchesUnsupportedVanillaWater(touchingStill, zeroMeta, true, 0, 0, 0));
        assertFalse(defaults.touchesUnsupportedVanillaWater(touchingFlowing, zeroMeta, true, 0, 0, 0));
        assertTrue(defaults.touchesUnsupportedVanillaWater(touchingStill, zeroMeta, false, 0, 0, 0));
        assertTrue(defaults.touchesUnsupportedVanillaWater(touchingFlowing, zeroMeta, false, 0, 0, 0));

        var noStillWater = new TerrainOptics(TranslucentMaterialConfig.parse(
                new StringReader("rule.minecraft:water=host_raster")), null, null, null, oil, water, flowingWater);
        assertTrue(noStillWater.touchesUnsupportedVanillaWater(touchingStill, zeroMeta, true, 0, 0, 0));
        assertFalse(noStillWater.touchesUnsupportedVanillaWater(touchingFlowing, zeroMeta, true, 0, 0, 0));

        var noFlowingWater = new TerrainOptics(TranslucentMaterialConfig.parse(
                new StringReader("rule.minecraft:flowing_water=host_raster")), null, null, null, oil, water, flowingWater);
        assertFalse(noFlowingWater.touchesUnsupportedVanillaWater(touchingStill, zeroMeta, true, 0, 0, 0));
        assertTrue(noFlowingWater.touchesUnsupportedVanillaWater(touchingFlowing, zeroMeta, true, 0, 0, 0));
    }

    @Test
    void buildCraftOilPreservesUserConfigOverridesAndLeavesWaterAndGlassDefaultsIntact() throws IOException {
        var oil = new Block(Material.water) {};
        var overridden = TranslucentMaterialConfig.parse(new StringReader("""
                profile.gtnh:buildcraft_oil.ior=1.48
                profile.gtnh:buildcraft_oil.transmittanceColor=0.10,0.08,0.06
                profile.gtnh:buildcraft_oil.measurementDistance=0.40
                profile.gtnh:buildcraft_oil.sampleAtlasNormal=true
                """));
        var optics = new TerrainOptics(overridden, null, null, null, oil);
        var nativeInfo = optics.volumeProfile(Layer.BUILDCRAFT_OIL).toMaterialInfo(1L, 2L, 33L, 0L, 0f);
        assertEquals(1.48f, nativeInfo.translucentExt.refractiveIndex);
        assertEquals(0.10f, nativeInfo.translucentExt.transmittanceColor.x);
        assertEquals(0.08f, nativeInfo.translucentExt.transmittanceColor.y);
        assertEquals(0.06f, nativeInfo.translucentExt.transmittanceColor.z);
        assertEquals(0.40f, nativeInfo.translucentExt.transmittanceMeasurementDistance);
        assertEquals(33L, nativeInfo.normalTexture);
        assertEquals(0L, nativeInfo.translucentExt.transmittanceTexture);
        assertEquals(0, nativeInfo.translucentExt.thinWallThickness_hasvalue);

        // Oil overrides are independent of the upstream water defaults and the glass profiles.
        assertEquals(1.33f, overridden.waterProfile(Layer.WATER).surface().refractiveIndex());
        assertEquals(1f, overridden.waterProfile(Layer.WATER).surface().measurementDistance());
        assertEquals(1.50f, optics.volumeProfile(Layer.CLEAR_GLASS).surface().refractiveIndex());
        assertEquals(1.40f, optics.volumeProfile(Layer.STAINED_GLASS).surface().measurementDistance());
        assertEquals(0.35f, optics.volumeProfile(Layer.STAINED_GLASS_PANE).surface().measurementDistance());

        // Custom fluid profile remapping flows through TerrainOptics.volumeProfile.
        var remapped = TranslucentMaterialConfig.parse(new StringReader("""
                profile.custom:tar.ior=1.60
                profile.custom:tar.transmittanceColor=#181410
                profile.custom:tar.measurementDistance=0.10
                profile.custom:tar.sampleAtlasTransmittance=false
                profile.custom:tar.sampleAtlasNormal=false
                fluid.oil=custom:tar
                """));
        var remappedOptics = new TerrainOptics(remapped, null, null, null, oil);
        assertEquals(Layer.BUILDCRAFT_OIL, remappedOptics.modFluidLayer(oil));
        var tarSurface = remappedOptics.volumeProfile(Layer.BUILDCRAFT_OIL).surface();
        assertEquals(1.60f, tarSurface.refractiveIndex());
        assertEquals(0.10f, tarSurface.measurementDistance());
        assertEquals(com.nvidia.rtxremix.core.TranslucentMaterialProfile.srgbToLinear(0x18 / 255f),
                tarSurface.red(), 1e-4f);

        // Invalid user oil values are rejected without breaking the tuned built-in defaults.
        var invalid = TranslucentMaterialConfig.parse(new StringReader("""
                profile.gtnh:buildcraft_oil.ior=0.50
                profile.gtnh:buildcraft_oil.measurementDistance=0
                """));
        var fallbackSurface = new TerrainOptics(invalid, null, null, null, oil)
                .volumeProfile(Layer.BUILDCRAFT_OIL).surface();
        assertEquals(1.55f, fallbackSurface.refractiveIndex());
        assertEquals(0.12f, fallbackSurface.measurementDistance());
    }

    @Test
    void hostRulesOnlyDisableTheirMatchingBlockAndMetadata() throws IOException {
        var optics = new TerrainOptics(TranslucentMaterialConfig.parse(new StringReader("""
                rule.minecraft:ice=host_raster
                rule.minecraft:stained_glass@2=host_raster
                rule.minecraft:glass_pane=host_raster
                """)));
        assertFalse(optics.supports("minecraft:ice", 0, Layer.ICE, GeometryKind.FULL_CUBE, 1));
        assertFalse(optics.supports("minecraft:packed_ice", 0, Layer.ICE, GeometryKind.FULL_CUBE, 1));
        assertFalse(optics.supports("chisel:ice", 0, Layer.ICE, GeometryKind.FULL_CUBE, 1));
        assertFalse(optics.supports("minecraft:stained_glass", 2, Layer.STAINED_GLASS, GeometryKind.FULL_CUBE, 1));
        assertTrue(optics.supports("minecraft:stained_glass", 3, Layer.STAINED_GLASS, GeometryKind.FULL_CUBE, 1));
        assertFalse(optics.supports("minecraft:glass_pane", 0, Layer.CLEAR_GLASS_PANE, GeometryKind.CONNECTED_PANE, 0));
        assertTrue(optics.supports("minecraft:glass", 0, Layer.CLEAR_GLASS, GeometryKind.FULL_CUBE, 0));
    }

    @Test
    void volumetricMeshKeepsItsOpticsWithBothThinWallSettings() throws IOException {
        var optics = new TerrainOptics(TranslucentMaterialConfig.parse(new StringReader("""
                thinWallGlassPanes=true
                profile.vanilla:stained_glass_pane.thinWallThickness=0.0625
                profile.vanilla:stained_glass_pane.ior=1.45
                """)));
        assertTrue(optics.supports("minecraft:glass_pane", 0, Layer.CLEAR_GLASS_PANE, GeometryKind.CONNECTED_PANE, 0));
        assertTrue(optics.supports("minecraft:stained_glass_pane", 4, Layer.STAINED_GLASS_PANE, GeometryKind.CONNECTED_PANE, 1));
        var plain = optics.volumeProfile(Layer.CLEAR_GLASS_PANE);
        var stained = optics.volumeProfile(Layer.STAINED_GLASS_PANE);
        assertEquals(MaterialClass.PHYSICAL_TRANSLUCENT, plain.materialClass());
        assertEquals(MaterialClass.PHYSICAL_TRANSLUCENT, stained.materialClass());
        assertEquals(0f, plain.surface().thinWallThickness());
        assertEquals(0f, stained.surface().thinWallThickness());
        assertEquals(1.45f, stained.surface().refractiveIndex());
        assertEquals(1.31f, optics.volumeProfile(Layer.ICE).surface().refractiveIndex());
    }
}
