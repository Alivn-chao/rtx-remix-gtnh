package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GtnhModLightCatalogTest {

    @Test
    void classifiesVerifiedGtnhTileEntities() {
        assertEquals(GtnhModLightCatalog.Kind.DE_ENERGY_STORAGE_CORE,
                GtnhModLightCatalog.classifyTileEntity(
                        "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyStorageCore"));
        assertEquals(GtnhModLightCatalog.Kind.DE_REACTOR_CORE,
                GtnhModLightCatalog.classifyTileEntity(
                        "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorCore"));
        assertEquals(GtnhModLightCatalog.Kind.TC_NODE,
                GtnhModLightCatalog.classifyTileEntity("thaumcraft.common.tiles.TileNode"));
        assertEquals(GtnhModLightCatalog.Kind.TC_NODE_ENERGIZED,
                GtnhModLightCatalog.classifyTileEntity("thaumcraft.common.tiles.TileNodeEnergized"));
        assertEquals(GtnhModLightCatalog.Kind.BOTANIA_PYLON,
                GtnhModLightCatalog.classifyTileEntity("vazkii.botania.common.block.tile.TilePylon"));
        assertEquals(GtnhModLightCatalog.Kind.BOTANIA_POOL,
                GtnhModLightCatalog.classifyTileEntity("vazkii.botania.common.block.tile.mana.TilePool"));
        assertEquals(GtnhModLightCatalog.Kind.GT_LASER,
                GtnhModLightCatalog.classifyTileEntity("gregtech.common.tileentities.render.RenderingTileEntityLaser"));
        assertEquals(GtnhModLightCatalog.Kind.GT_MACHINE_CONTROLLER,
                GtnhModLightCatalog.classifyTileEntity("gregtech.api.metatileentity.BaseMetaTileEntity"));
        assertEquals(GtnhModLightCatalog.Kind.NONE,
                GtnhModLightCatalog.classifyTileEntity("net.minecraft.tileentity.TileEntityChest"));
    }

    @Test
    void resolvesActiveGtControllersAndSkipsBrickedBlastFurnace() {
        assertNull(GtnhModLightCatalog.gtActiveControllerProfile(
                "gregtech.common.tileentities.machines.multi.MTEBrickedBlastFurnace", 0, 0, -1));
        var fusion = GtnhModLightCatalog.gtActiveControllerProfile(
                "gregtech.common.tileentities.machines.multi.MTEFusionComputer2", 1, 0, 0);
        assertNotNull(fusion);
        assertTrue(fusion.b() > fusion.r());
        assertEquals(1.08f, fusion.offsetX(), 1e-4f);

        var ebf = GtnhModLightCatalog.gtActiveControllerProfile(
                "gregtech.common.tileentities.machines.multi.MTEElectricBlastFurnace", 0, 0, 1);
        assertNotNull(ebf);
        assertTrue(ebf.r() > ebf.b());
        assertEquals(1.08f, ebf.offsetZ(), 1e-4f);
    }

    @Test
    void resolvesBotaniaPylonVariantsAndPoolManaScaling() {
        var mana = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BOTANIA_PYLON, 0, true, 0f, -1, 0);
        var natura = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BOTANIA_PYLON, 1, true, 0f, -1, 0);
        var gaia = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BOTANIA_PYLON, 2, true, 0f, -1, 0);
        assertNotNull(mana);
        assertNotNull(natura);
        assertNotNull(gaia);
        assertTrue(mana.b() > mana.r());
        assertTrue(natura.g() > natura.r());
        assertTrue(gaia.r() > gaia.g());

        assertNull(GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BOTANIA_POOL, 0, true, 0f, -1, 0));
        var halfPool = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BOTANIA_POOL, 0, true, 0.5f, -1, 0);
        var fullPool = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BOTANIA_POOL, 0, true, 1.0f, -1, 0);
        assertNotNull(halfPool);
        assertNotNull(fullPool);
        assertTrue(fullPool.radiance() > halfPool.radiance());
    }

    @Test
    void resolvesDraconicCoreAndThaumcraftNodeOrbs() {
        assertNull(GtnhModLightCatalog.resolveTileProfile(
                GtnhModLightCatalog.Kind.DE_ENERGY_STORAGE_CORE, 0, false, 7f, -1, 0));
        var t7 = GtnhModLightCatalog.resolveTileProfile(
                GtnhModLightCatalog.Kind.DE_ENERGY_STORAGE_CORE, 0, true, 7f, -1, 0);
        assertNotNull(t7);
        assertTrue(t7.radius() > 1.5f);

        var node = GtnhModLightCatalog.resolveTileProfile(
                GtnhModLightCatalog.Kind.TC_NODE, 0, true, 0f, 0xFF8822, 0);
        assertNotNull(node);
        assertEquals(GtnhModLightCatalog.OrbPalette.NONE, node.orbPalette());
        assertEquals(1.0f, node.r(), 1e-3f);
    }

    @Test
    void matchesVerifiedModEmissiveTextures() {
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("tectech", "iconsets/EM_CANDY_ACTIVE"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("gregtech", "iconsets/LARGETURBINE_TU_ACTIVE3"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("miscutils",
                "iconsets/OVERLAY_FRONT_ELECTRIC_BLAST_FURNACE_ANIMATED_ACTIVE"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("botania", "seaLamp"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("etfuturum", "shroomlight"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("vendingmachine", "vending_machine_overlay_active_0"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("vendingmachine", "vending_machine_front_on_glow"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("vendingmachine", "vending_uplink_machine_overlay_active"));
        assertFalse(GtnhModLightCatalog.isVerifiedModEmissiveTexture("vendingmachine", "vending_machine_casing"));
        assertFalse(GtnhModLightCatalog.isVerifiedModEmissiveTexture("minecraft", "stone"));
    }
}
