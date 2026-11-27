package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentFallbackPolicy;
import com.nvidia.rtxremix.core.TranslucentMaterialProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TranslucentMaterialRegistryTest {

    @Test
    void classifiesAllSixVanillaTranslucentMaterialFamilies() {
        var registry = TranslucentMaterialRegistry.defaults();

        // 1. Clear glass: pass 0, IOR 1.50, diffuse overlay without atlas transmittance
        var clearGlass = registry.resolve("minecraft:glass", 0);
        assertNotNull(clearGlass);
        assertTrue(clearGlass.isEligibleForNativeCapture());
        assertEquals(0, clearGlass.expectedRenderPass());
        assertEquals(TranslucentMaterialRegistry.GeometryKind.FULL_CUBE, clearGlass.geometryKind());
        assertEquals(1.50f, clearGlass.profile().surface().refractiveIndex());
        assertTrue(clearGlass.profile().isClearDiffuseOverlay());
        assertEquals(TranslucentFallbackPolicy.CUTOUT, clearGlass.fallbackPolicy());

        // 2. Clear glass pane: pass 0, connected pane
        var clearPane = registry.resolve("minecraft:glass_pane", 0);
        assertNotNull(clearPane);
        assertTrue(clearPane.isEligibleForNativeCapture());
        assertEquals(0, clearPane.expectedRenderPass());
        assertEquals(TranslucentMaterialRegistry.GeometryKind.CONNECTED_PANE, clearPane.geometryKind());
        assertTrue(clearPane.profile().isClearDiffuseOverlay());

        // 3 & 4. All 16 stained glass blocks and stained glass panes
        for (int dye = 0; dye < 16; dye++) {
            var block = registry.resolve("minecraft:stained_glass", dye);
            var pane = registry.resolve("minecraft:stained_glass_pane", dye);
            assertNotNull(block);
            assertNotNull(pane);
            assertTrue(block.isEligibleForNativeCapture());
            assertTrue(pane.isEligibleForNativeCapture());
            assertEquals(1, block.expectedRenderPass());
            assertEquals(1, pane.expectedRenderPass());
            assertEquals(1.50f, block.profile().surface().refractiveIndex());
            assertTrue(block.profile().sampleAtlasTransmittance());
            assertFalse(block.profile().surface().diffuseLayer());
            float[] linearDye = TranslucentMaterialRegistry.vanillaDyeTransmittance(dye);
            assertEquals(3, linearDye.length);
            for (float c : linearDye) assertTrue(c > 0f && c <= 1f);
        }

        // 5. Vanilla ice: IOR 1.31, pass 1
        var ice = registry.resolve("minecraft:ice", 0);
        assertNotNull(ice);
        assertTrue(ice.isEligibleForNativeCapture());
        assertEquals(1, ice.expectedRenderPass());
        assertEquals(1.31f, ice.profile().surface().refractiveIndex());
        assertTrue(ice.profile().sampleAtlasTransmittance());

        // 6. Vanilla water (still, flowing, and all 3 biome profiles aligned with WaterMaterial)
        var stillWater = registry.resolve("minecraft:water", 0);
        var flowingWater = registry.resolve("minecraft:flowing_water", 0);
        assertNotNull(stillWater);
        assertNotNull(flowingWater);
        assertEquals(TranslucentMaterialRegistry.GeometryKind.FLUID_SURFACE, stillWater.geometryKind());
        assertEquals(1.33f, stillWater.profile().surface().refractiveIndex());

        var normalWater = registry.waterProfile(TerrainScene.Layer.WATER);
        var coldWater = registry.waterProfile(TerrainScene.Layer.WATER_COLD);
        var swampWater = registry.waterProfile(TerrainScene.Layer.WATER_SWAMP);
        assertEquals(3.5f, normalWater.surface().measurementDistance());
        assertEquals(3.2f, coldWater.surface().measurementDistance());
        assertEquals(2.1f, swampWater.surface().measurementDistance());
        assertEquals(1, normalWater.filterMode());
        assertSame(normalWater, registry.resolveFluid("water"));
        assertNull(registry.resolveFluid("oil"));
    }

    @Test
    void classifiesVerifiedGtnh290IndustrialGlassAndExcludesGratesAndTesrTanks() {
        var registry = TranslucentMaterialRegistry.defaults();

        // gregtech:gt.blockglass1 metas 0..5, 7..10 are glass; meta 6 is Spinmatron_Chamber_Grate (CUTOUT)
        for (int meta = 0; meta <= 10; meta++) {
            var match = registry.resolve("gregtech:gt.blockglass1", meta);
            assertNotNull(match, "Expected rule for gt.blockglass1@" + meta);
            if (meta == 6) {
                assertEquals(MaterialClass.CUTOUT, match.materialClass());
                assertFalse(match.isEligibleForNativeCapture());
                assertEquals(TranslucentMaterialRegistry.GeometryKind.EXCLUDED_NON_TRANSLUCENT, match.geometryKind());
            } else {
                assertTrue(match.isEligibleForNativeCapture(), "Expected native translucent for gt.blockglass1@" + meta);
                assertEquals(1, match.expectedRenderPass());
            }
        }
        assertEquals("gtnh:gt_reinforced_glass", registry.resolve("gregtech:gt.blockglass1", 10).profile().id());

        // gregtech:gt.blocktintedglass 0..15
        for (int dye = 0; dye < 16; dye++) {
            var tinted = registry.resolve("gregtech:gt.blocktintedglass", dye);
            assertNotNull(tinted);
            assertTrue(tinted.isEligibleForNativeCapture());
            assertTrue(tinted.profile().sampleAtlasTransmittance());
        }

        // bartworks:BW_TieredGlass 0..10 (HV..UXV borosilicate glass)
        for (int tier = 0; tier <= 10; tier++) {
            var bw = registry.resolve("bartworks:BW_TieredGlass", tier);
            assertNotNull(bw);
            assertTrue(bw.isEligibleForNativeCapture());
            assertEquals(1, bw.expectedRenderPass());
        }
        assertEquals(TranslucentMaterialProfile.BOROSILICATE_IOR,
                registry.resolve("bartworks:BW_TieredGlass", 0).profile().surface().refractiveIndex());

        // bartworks:BW_ExtraGlass 0..5
        assertFalse(registry.resolve("bartworks:BW_ExtraGlass", 0).profile().isClearDiffuseOverlay());
        assertTrue(registry.resolve("bartworks:BW_ExtraGlass", 1).profile().isClearDiffuseOverlay());

        // IC2 reinforced glass is pass 0
        var ic2 = registry.resolve("IC2:blockAlloyGlass", 0);
        assertNotNull(ic2);
        assertTrue(ic2.isEligibleForNativeCapture());
        assertEquals(0, ic2.expectedRenderPass());

        // CTM / ISBRH / TESR containers stay safely in HOST_RASTER fallback
        for (String fallbackId : new String[]{
                "appliedenergistics2:tile.BlockQuartzGlass",
                "tectech:tile.quantumGlass",
                "EnderIO:blockFusedQuartz",
                "Railcraft:glass",
                "chisel:glass",
                "ae2fc:certus_quartz_tank",
                "OpenBlocks:tank",
                "BuildCraft|Factory:tankBlock",
                "TConstruct:LavaTank"
        }) {
            var match = registry.resolve(fallbackId, 0);
            assertNotNull(match, "Expected catalog entry for " + fallbackId);
            assertFalse(match.isEligibleForNativeCapture(), "Expected host fallback for " + fallbackId);
            assertTrue(match.requiresHostFallback());
        }

        // IronChest crystal chest is meta 5; other metas (iron/gold/diamond chests) are not translucent
        var crystalChest = registry.resolve("IronChest:BlockIronChest", 5);
        assertNotNull(crystalChest);
        assertTrue(crystalChest.requiresHostFallback());
        assertNull(registry.resolve("IronChest:BlockIronChest", 0));
    }

    @Test
    void loadsUserConfigOverridesHandlesHexColorsThinWallAndInvalidEntries(@TempDir Path tempDir) throws IOException {
        Path configDir = tempDir.resolve("config");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("rtxremixgtnh-translucent.properties"), """
                respectResourcePack=true
                thinWallGlassPanes=true
                profile.vanilla:ice.ior=1.32
                profile.custom:emerald_glass.ior=1.58
                profile.custom:emerald_glass.transmittanceColor=#40E080
                profile.custom:emerald_glass.measurementDistance=0.50
                profile.custom:emerald_glass.sampleAtlasTransmittance=false
                profile.broken:nan.ior=NaN
                rule.botania:manaGlass=custom:emerald_glass cube pass1
                rule.bartworks:BW_TieredGlass@0=host_raster
                rule.bad:unknown=nonexistent:profile
                fluid.oil=custom:emerald_glass
                """);

        var registry = TranslucentMaterialConfig.load(tempDir);
        assertTrue(registry.respectsResourcePack());
        assertTrue(registry.usesThinWallGlassPanes());

        // Thin-wall toggle converts glass panes to THIN_TRANSLUCENT
        var pane = registry.resolve("minecraft:stained_glass_pane", 14);
        assertEquals(MaterialClass.THIN_TRANSLUCENT, pane.materialClass());
        assertEquals(0.125f, pane.profile().surface().thinWallThickness());

        // Profile override took effect
        assertEquals(1.32f, registry.resolve("minecraft:ice", 0).profile().surface().refractiveIndex());

        // Custom mod glass rule + sRGB hex conversion to linear
        var manaGlass = registry.resolve("botania:manaGlass", 0);
        assertNotNull(manaGlass);
        assertTrue(manaGlass.isEligibleForNativeCapture());
        assertEquals(1.58f, manaGlass.profile().surface().refractiveIndex());
        assertEquals(TranslucentMaterialProfile.srgbToLinear(0x40 / 255f), manaGlass.profile().surface().red(), 1e-4f);
        assertEquals(TranslucentMaterialProfile.srgbToLinear(0xE0 / 255f), manaGlass.profile().surface().green(), 1e-4f);

        // Specific metadata override disables HV borosilicate glass while leaving EV (meta 1) active
        assertFalse(registry.resolve("bartworks:BW_TieredGlass", 0).isEligibleForNativeCapture());
        assertTrue(registry.resolve("bartworks:BW_TieredGlass", 1).isEligibleForNativeCapture());

        // Invalid entries were ignored gracefully
        assertNull(registry.profile("broken:nan"));
        assertNull(registry.resolve("bad:unknown", 0));

        // Custom fluid mapping works
        assertNotNull(registry.resolveFluid("oil"));
        assertEquals("custom:emerald_glass", registry.resolveFluid("oil").id());
    }

    @Test
    void disablingIndustrialGlassPreservesVanillaAndRoutesIndustrialToHostFallback() throws IOException {
        var registry = TranslucentMaterialConfig.parse(new StringReader("enableIndustrialGlass=false\n"));
        assertFalse(registry.isIndustrialGlassEnabled());
        assertTrue(registry.resolve("minecraft:glass", 0).isEligibleForNativeCapture());
        assertTrue(registry.resolve("minecraft:stained_glass", 3).isEligibleForNativeCapture());
        assertFalse(registry.resolve("gregtech:gt.blockglass1", 0).isEligibleForNativeCapture());
        assertFalse(registry.resolve("bartworks:BW_TieredGlass", 2).isEligibleForNativeCapture());
    }
}
