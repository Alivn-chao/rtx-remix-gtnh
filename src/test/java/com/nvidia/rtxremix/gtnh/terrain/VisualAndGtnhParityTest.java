/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.AutoPbrClassifier;
import com.nvidia.rtxremix.core.GtnhModLightCatalog;
import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.WetSurfaceMath;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class VisualAndGtnhParityTest {
    @Test
    void gtnhModFluidsResolveToDistinctNonCollidingPhysicalMedia() {
        var registry = TranslucentMaterialRegistry.defaults();
        String[] fluids = {
                "oil", "spring_water", "hot_spring_water", "ic2distilledwater", "ic2coolant",
                "honey", "for.honey", "poison", "blood", "hell_blood", "life essence",
                "xpjuice", "liquid_xp", "slime.blue", "glue", "creosote", "fuel", "diesel"
        };
        for (String name : fluids) {
            var profile = registry.resolveFluid(name);
            assertNotNull(profile, "Expected fluid profile for " + name);
            assertEquals(MaterialClass.PHYSICAL_TRANSLUCENT, profile.materialClass());
            var layer = TerrainScene.Layer.forModFluidProfile(profile.id());
            assertNotNull(layer, "Expected terrain layer for " + profile.id());
            assertTrue(layer.isModFluid());
            assertTrue(layer.usesVolumePass());
        }

        // Verify all mod fluid medium IDs are distinct and do not collide with GREEN_SCREEN_CONTACT (41)
        // or FUTURE_GLASS (42..57).
        var usedIds = new HashSet<Integer>();
        for (var layer : TerrainScene.Layer.values()) {
            if (!layer.isModFluid()) continue;
            int id = TerrainMediaSnapshot.mediumId(layer, 0);
            assertTrue(id > 0 && id <= 255, "Invalid medium id " + id + " for " + layer);
            assertNotEquals(TerrainMediaSnapshot.GREEN_SCREEN_CONTACT, id);
            assertFalse(id >= 42 && id < 58, "Collided with FUTURE_GLASS range: " + id);
            assertTrue(usedIds.add(id), "Duplicate mod fluid medium id: " + id);
        }
    }

    @Test
    void gtnhMagicTechAndTwilightModLightsClassifyAndEvaluate() {
        assertEquals(GtnhModLightCatalog.Kind.BLOOD_ALTAR,
                GtnhModLightCatalog.classifyTileEntity("WayofTime.alchemicalWizardry.common.tileEntity.TEAltar"));
        assertEquals(GtnhModLightCatalog.Kind.BLOOD_MASTER_STONE,
                GtnhModLightCatalog.classifyTileEntity("WayofTime.alchemicalWizardry.common.tileEntity.TEMasterStone"));
        assertEquals(GtnhModLightCatalog.Kind.RAILCRAFT_COKE_OVEN,
                GtnhModLightCatalog.classifyTileEntity("mods.railcraft.common.blocks.machine.alpha.TileCokeOven"));
        assertEquals(GtnhModLightCatalog.Kind.RAILCRAFT_BLAST_FURNACE,
                GtnhModLightCatalog.classifyTileEntity("mods.railcraft.common.blocks.machine.alpha.TileBlastFurnace"));
        assertEquals(GtnhModLightCatalog.Kind.TC_ESSENTIA_JAR,
                GtnhModLightCatalog.classifyTileEntity("thaumcraft.common.tiles.TileJarFillable"));
        assertEquals(GtnhModLightCatalog.Kind.BOTANIA_TERRA_PLATE,
                GtnhModLightCatalog.classifyTileEntity("vazkii.botania.common.block.tile.TileTerraPlate"));
        assertEquals(GtnhModLightCatalog.Kind.TF_FIREFLY,
                GtnhModLightCatalog.classifyTileEntity("twilightforest.tileentity.TileEntityTFFirefly"));
        assertEquals(GtnhModLightCatalog.Kind.TF_MOONWORM,
                GtnhModLightCatalog.classifyTileEntity("twilightforest.tileentity.TileEntityTFMoonworm"));

        // Active Blood Altar glows crimson; empty inactive altar emits null.
        assertNull(GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BLOOD_ALTAR, 0, false, 0f, -1, 0L));
        var altar = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.BLOOD_ALTAR, 0, true, 0.8f, -1, 10L);
        assertNotNull(altar);
        assertTrue(altar.r() > 0.8f && altar.g() < 0.2f);

        // Thaumcraft Node uses live RGB tint without replacing its rendered node sprite.
        var node = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.TC_NODE, 0, true, 1f, 0xFF5500, 0L);
        assertNotNull(node);
        assertEquals(GtnhModLightCatalog.OrbPalette.NONE, node.orbPalette());
        assertTrue(node.r() > 0.9f && node.b() < 0.1f);

        // Extra GT multiblocks: Vacuum Freezer (icy cyan), Distillation Tower (warm amber).
        var freezer = GtnhModLightCatalog.gtActiveControllerProfile(
                "gregtech.common.tileentities.machines.multi.MTEVacuumFreezer", 0, 0, -1);
        assertNotNull(freezer);
        assertTrue(freezer.b() > freezer.r());
        var dt = GtnhModLightCatalog.gtActiveControllerProfile(
                "gregtech.common.tileentities.machines.multi.MTEDistillationTower", 1, 0, 0);
        assertNotNull(dt);
        assertTrue(dt.r() > dt.b());

        // Verified mod emissive textures cover molten metals, xpjuice, twilight aurora, railcraft fronts.
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("tconstruct", "molten_iron"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("openblocks", "xpjuice_still"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("twilightforest", "aurora_pillar"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("railcraft", "coke_oven_front_lit"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("gtswn", "covers/wireless_connector_input"));
        assertTrue(GtnhModLightCatalog.isVerifiedModEmissiveTexture("gtswn", "matrix/fluid/center"));
    }

    @Test
    void animatedAutoPbrAndPorosityWetnessBehaveDeterministically() {
        var surface = AutoPbrClassifier.classify("gregtech", "iconsets/machine_hull_steel");
        assertNotNull(surface);
        int[] argb = new int[16 * 16];
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                int v = ((x + y) & 1) == 0 ? 180 : 110;
                argb[y * 16 + x] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
        }
        ByteBuffer norm = ByteBuffer.allocate(16 * 16 * 2);
        ByteBuffer rough = ByteBuffer.allocate(16 * 16);
        ByteBuffer metal = ByteBuffer.allocate(16 * 16);
        AutoPbrClassifier.writeNormalOthFromArgb(surface, argb, 16, 16, 16, 16, norm);
        AutoPbrClassifier.writeMaterialFromArgb(surface, argb, 16, 16, 16, 16, rough, metal);
        assertEquals(16 * 16 * 2, norm.remaining());
        assertEquals(16 * 16, rough.remaining());
        assertEquals((byte) 255, metal.get(0));

        // Porous surfaces darken more and stay rougher than dense stone/metal at full wetness.
        assertTrue(WetSurfaceMath.isPorousSurface("minecraft:dirt"));
        assertTrue(WetSurfaceMath.isPorousSurface("minecraft:grass"));
        assertFalse(WetSurfaceMath.isPorousSurface("minecraft:stone"));
        assertTrue(WetSurfaceMath.porousFilmAlphaByte(12) > WetSurfaceMath.denseFilmAlphaByte(12));
        assertTrue(Byte.toUnsignedInt(WetSurfaceMath.denseRoughnessByte(12))
                < Byte.toUnsignedInt(WetSurfaceMath.porousRoughnessByte(12)));
    }
}
