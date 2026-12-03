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
    void buildCraftOilUsesNativeVolumeAndHonorsOptOut() throws IOException {
        var oil = new Block(Material.water) {};
        var otherFluid = new Block(Material.water) {};
        var optics = new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null, oil);
        assertEquals(Layer.BUILDCRAFT_OIL, optics.modFluidLayer(oil));
        assertNull(optics.modFluidLayer(otherFluid));
        var nativeOil = optics.volumeProfile(Layer.BUILDCRAFT_OIL).toMaterialInfo(1L, 2L, 0L, 0L, 0f).translucentExt;
        assertEquals(1.46f, nativeOil.refractiveIndex);
        assertEquals(0, nativeOil.thinWallThickness_hasvalue);
        assertEquals(0L, nativeOil.transmittanceTexture);
        assertEquals(TerrainMediaSnapshot.mediumFor(oil, 0, optics, true),
                TerrainMediaSnapshot.mediumFor(oil, 7, optics, true));
        assertNotEquals(TerrainMediaSnapshot.mediumId(Layer.WATER, 0),
                TerrainMediaSnapshot.mediumFor(oil, 0, optics, true));

        var disabled = TranslucentMaterialConfig.parse(new StringReader("fluid.oil=host_raster"));
        assertNull(new TerrainOptics(disabled, null, null, null, oil).modFluidLayer(oil));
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
