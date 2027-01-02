/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.core.ModEntitySurfaceCatalog.ShaderVaoStyle;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

final class ModEffectsCoreTest {

    @Test
    void additiveGlowSurfaceBuildsColorEmissiveMaterialAndAdditiveBlend() {
        var surface = new EntitySurface(-1, true, EntitySurface.Mode.ADDITIVE_GLOW);
        var mat = surface.material(1234L, 5678L);
        assertEquals(5678L, mat.albedoTexture);
        assertEquals(5678L, mat.emissiveTexture);
        assertEquals(EntitySurface.MOD_GLOW_INTENSITY, mat.emissiveIntensity, 1e-4f);
        assertNotNull(mat.opaqueExt);
        assertEquals(1, mat.opaqueExt.blendType_hasvalue);
        assertEquals(MaterialInfoOpaqueEXT.BLEND_TYPE_COLOR_EMISSIVE, mat.opaqueExt.blendType_value);

        var blend = surface.instanceBlend();
        assertEquals(1, blend.alphaBlendEnabled);
        assertEquals(InstanceInfoBlendEXT.VK_BLEND_FACTOR_SRC_ALPHA, blend.srcColorBlendFactor);
        assertEquals(InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE, blend.dstColorBlendFactor);
        assertEquals(0, blend.alphaTestEnabled);
    }

    @Test
    void classifiesTstGtnlGtnhAndMteModSurfaces() {
        // TST + GTNL TileEntities
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileStar", null, false, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileArcaneHole", null, true, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileMiracleTopRender", null, false, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.Nxer.TwistSpaceTechnology.common.entity.TileEntityLaserBeacon", null, true, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.science.gtnl.common.block.blocks.tile.TileEntityArtificialStar", null, false, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.science.gtnl.common.block.blocks.tile.TileEntityEternalGregTechWorkshop", null, false, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.science.gtnl.common.block.blocks.tile.TileEntityNanoPhagocytosisPlant", null, false, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.science.gtnl.common.block.blocks.tile.TileEntityLaserBeacon", null, true, true));

        // TecTech EoH, GT Wormhole, DE, Botania, Thaumcraft
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "tectech.thing.block.TileEntityEyeOfHarmony", null, true, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "gregtech.common.tileentities.render.RenderingTileEntityWormhole", null, false, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyRelay", null, true, true));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "thaumcraft.common.tiles.TileNode", null, true, true));

        // OC / IC2NC screens glow only on Tessellator/blended screen face, not solid model casing
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "li.cil.oc.common.tileentity.Screen", null, false, true));
        assertFalse(ModEntitySurfaceCatalog.isGlowingModOwner(
                "li.cil.oc.common.tileentity.Screen", null, false, false));
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityInfoPanel", null, true, false));
        assertFalse(ModEntitySurfaceCatalog.isGlowingModOwner(
                "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityInfoPanel", null, false, false));

        // GT IMTERenderer unwrapping
        assertTrue(ModEntitySurfaceCatalog.isGlowingModOwner(
                "gregtech.api.metatileentity.BaseMetaTileEntity",
                "com.science.gtnl.common.machine.multiblock.KuangBiaoOneGiantNuclearFusionReactor",
                true, true));
        assertTrue(ModEntitySurfaceCatalog.isUntexturedEmissiveOwner(
                "gregtech.api.metatileentity.BaseMetaTileEntity",
                "com.science.gtnl.common.machine.multiblock.EpsilonBECEntanglementCluster"));
        assertTrue(ModEntitySurfaceCatalog.allowsAdditiveGlow(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileStarContainment", null));
        assertFalse(ModEntitySurfaceCatalog.isGlowingModOwner(
                "net.minecraft.tileentity.TileEntityChest", null, false, true));
    }

    @Test
    void classifiesShaderVaoStylesForEohTstAndGtnl() {
        // GLSL instanced orbit shaders must be skipped
        assertEquals(ShaderVaoStyle.SKIP, ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                "tectech.thing.block.TileEntityEyeOfHarmony", null, "tectech:shaders/orbit", true, false));
        // Opaque block-atlas rotating rings use full PBR block-atlas shading
        assertEquals(ShaderVaoStyle.BLOCK_ATLAS_PBR, ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileMiracleTopRender", null,
                "gregtech:shaders/fade_bypass", true, false));
        assertEquals(ShaderVaoStyle.BLOCK_ATLAS_PBR, ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                "com.science.gtnl.common.block.blocks.tile.TileEntityEternalGregTechWorkshop", null,
                "gregtech:shaders/ring", true, false));
        // Stars / barriers / EoH / Wormholes emit native RTX glow
        assertEquals(ShaderVaoStyle.EMISSIVE_OPAQUE, ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                "tectech.thing.block.TileEntityEyeOfHarmony", null, "tectech:shaders/star", false, false));
        assertEquals(ShaderVaoStyle.EMISSIVE_BLENDED, ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileMiracleTopRender", null,
                "gregtech:shaders/textured", false, true));
        assertEquals(ShaderVaoStyle.EMISSIVE_OPAQUE, ModEntitySurfaceCatalog.classifyShaderVaoStyle(
                "com.science.gtnl.common.block.blocks.tile.TileEntityArtificialStar", null,
                "sciencenotleisure:shaders/star", false, false));
    }

    @Test
    void stargateRippleTextureAndHorizonGeometryAreValid() {
        int size = 64;
        ByteBuffer tex = ByteBuffer.allocate(size * size * 4);
        GtnhModEffectsMath.fillStargateRippleTexture(tex, size, 1.25);
        assertEquals(size * size * 4, tex.remaining());
        int blueDominant = 0;
        for (int i = 0; i < size * size; i++) {
            int r = tex.get() & 0xFF;
            int g = tex.get() & 0xFF;
            int b = tex.get() & 0xFF;
            int a = tex.get() & 0xFF;
            assertTrue(a >= 180, "Event horizon alpha should stay vibrant");
            if (b > r) blueDominant++;
        }
        assertEquals(size * size, blueDominant);

        double[] identity = {1, 0, 0, 0, 1, 0, 0, 0, 1};
        double[][] ehGrid = new double[GtnhModEffectsMath.SG_POLAR_SEGMENTS + 2][GtnhModEffectsMath.SG_RADIAL_BANDS + 1];
        ehGrid[3][2] = 0.25;
        ByteBuffer verts = ByteBuffer.allocate(160 * 4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        int quads = GtnhModEffectsMath.writeStargateEventHorizonQuads(
                verts, ehGrid, 10.0, 64.0, -5.0, identity, 2.0, 2.5, 0xFFFFFFFF);
        assertEquals(160, quads);
        assertEquals(160 * 4 * HardcodedVertex.STRIDE, verts.position());
        verts.flip();
        for (int v = 0; v < 160 * 4; v++) {
            float x = verts.getFloat(v * HardcodedVertex.STRIDE);
            float y = verts.getFloat(v * HardcodedVertex.STRIDE + 4);
            float z = verts.getFloat(v * HardcodedVertex.STRIDE + 8);
            assertTrue(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z));
        }

        ByteBuffer chev = ByteBuffer.allocate(2 * 4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        assertEquals(2, GtnhModEffectsMath.writeStargateChevronQuads(chev, 40f, 0, 0, 0, identity, 0xFF2090FF));
        assertEquals(2 * 4 * HardcodedVertex.STRIDE, chev.position());

        LightInfo front = GtnhModEffectsMath.buildStargateAreaLight(0, 5, 0, identity, true, 1.0f);
        LightInfo back = GtnhModEffectsMath.buildStargateAreaLight(0, 5, 0, identity, false, 1.0f);
        assertNotNull(front.rectExt);
        assertNotNull(back.rectExt);
        assertEquals(1f, front.rectExt.direction.z, 1e-4f);
        assertEquals(-1f, back.rectExt.direction.z, 1e-4f);
        assertTrue(front.radiance.z > front.radiance.x);
    }

    @Test
    void crossedBeamsTorusRingsAndScreenLightsProduceExpectedGeometry() {
        ByteBuffer beamBuf = ByteBuffer.allocate(2 * 4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        assertEquals(0, GtnhModEffectsMath.writeCrossedBeamQuads(beamBuf, 1, 2, 3, 1, 2, 3, 0.1f, 0xFFFFFFFF));
        assertEquals(2, GtnhModEffectsMath.writeCrossedBeamQuads(beamBuf, 0, 0, 0, 0, 10, 0, 0.15f, 0xFFFF8822));
        assertEquals(2 * 4 * HardcodedVertex.STRIDE, beamBuf.position());

        int major = 24, minor = 6;
        ByteBuffer torusBuf = ByteBuffer.allocate(major * minor * 4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        int torusQuads = GtnhModEffectsMath.writeTorusQuads(
                torusBuf, 0, 64, 0, GtnhModEffectsMath.KUANGBIAO_RING_RADIUS, 0.45f,
                0.5f, 0.35f, major, minor, 0xFFFFAA33);
        assertEquals(major * minor, torusQuads);
        assertEquals(major * minor * 4 * HardcodedVertex.STRIDE, torusBuf.position());

        LightInfo screen = GtnhModEffectsMath.buildScreenAreaLight(
                1, 2, 3, 0, 0, 1, 1, 0, 0, 2.0f, 0, 1, 0, 1.0f, 0.3f, 0.9f, 1.0f, 80f);
        assertNotNull(screen.rectExt);
        assertEquals(2.0f, screen.rectExt.xSize, 1e-4f);

        LightInfo sphere = GtnhModEffectsMath.buildSphereLight(1, 2, 3, 0.2f, 0.8f, 1.0f, 0.25f, 60f, 0.4f);
        assertNotNull(sphere.sphereExt);
        assertEquals(0.25f, sphere.sphereExt.radius, 1e-4f);
    }

    @Test
    void expandedLightCatalogClassifiesEohTstGtnlAndDeCrystals() {
        assertEquals(GtnhModLightCatalog.Kind.EOH_CORE,
                GtnhModLightCatalog.classifyTileEntity("tectech.thing.block.TileEntityEyeOfHarmony"));
        assertEquals(GtnhModLightCatalog.Kind.GT_WORMHOLE,
                GtnhModLightCatalog.classifyTileEntity("gregtech.common.tileentities.render.RenderingTileEntityWormhole"));
        assertEquals(GtnhModLightCatalog.Kind.DE_ENERGY_CRYSTAL,
                GtnhModLightCatalog.classifyTileEntity(
                        "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyRelay"));
        assertEquals(GtnhModLightCatalog.Kind.TST_ARTIFICIAL_STAR,
                GtnhModLightCatalog.classifyTileEntity("com.Nxer.TwistSpaceTechnology.common.tile.TileStar"));
        assertEquals(GtnhModLightCatalog.Kind.TST_ARCANE_HOLE,
                GtnhModLightCatalog.classifyTileEntity("com.Nxer.TwistSpaceTechnology.common.tile.TileArcaneHole"));
        assertEquals(GtnhModLightCatalog.Kind.TST_MIRACLE_TOP,
                GtnhModLightCatalog.classifyTileEntity("com.Nxer.TwistSpaceTechnology.common.tile.TileMiracleTopRender"));
        assertEquals(GtnhModLightCatalog.Kind.GTNL_ARTIFICIAL_STAR,
                GtnhModLightCatalog.classifyTileEntity(
                        "com.science.gtnl.common.block.blocks.tile.TileEntityArtificialStar"));
        assertEquals(GtnhModLightCatalog.Kind.GTNL_ETERNAL_WORKSHOP,
                GtnhModLightCatalog.classifyTileEntity(
                        "com.science.gtnl.common.block.blocks.tile.TileEntityEternalGregTechWorkshop"));
        assertEquals(GtnhModLightCatalog.Kind.GTNL_NANO_PHAGOCYTOSIS,
                GtnhModLightCatalog.classifyTileEntity(
                        "com.science.gtnl.common.block.blocks.tile.TileEntityNanoPhagocytosisPlant"));

        var eohSmall = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.EOH_CORE, 0, true, 1.5f, -1, 0);
        var eohLarge = GtnhModLightCatalog.resolveTileProfile(GtnhModLightCatalog.Kind.EOH_CORE, 0, true, 6.0f, -1, 0);
        assertNotNull(eohSmall);
        assertNotNull(eohLarge);
        assertTrue(eohSmall.radiance() >= 15f && eohSmall.radiance() <= 60f);
        assertTrue(eohLarge.radiance() > eohSmall.radiance());

        var tstStar = GtnhModLightCatalog.resolveTileProfile(
                GtnhModLightCatalog.Kind.TST_ARTIFICIAL_STAR, 0, true, 2f, -1, 0);
        assertNotNull(tstStar);
        assertTrue(tstStar.radiance() >= 15f && tstStar.radiance() <= 60f);

        var kbController = GtnhModLightCatalog.gtActiveControllerProfile(
                "com.science.gtnl.common.machine.multiblock.KuangBiaoOneGiantNuclearFusionReactor", 0, 0, 1);
        assertNotNull(kbController);
        assertTrue(kbController.b() > kbController.r());
    }

    @Test
    void etFuturumAmethystEndRodAndShroomlightPbrAndSss() {
        var amethyst = AutoPbrClassifier.classify("etfuturum", "amethyst_cluster");
        assertNotNull(amethyst);
        assertEquals(0.08f, amethyst.roughness(), 1e-3f);
        assertFalse(amethyst.metal());

        var amethystSss = AutoPbrClassifier.classifySubsurface("etfuturum", "amethyst_cluster");
        assertNotNull(amethystSss);
        assertEquals(0xB86BFF, amethystSss.fallbackTintRgb());

        var shroomSss = AutoPbrClassifier.classifySubsurface("etfuturum", "shroomlight");
        assertNotNull(shroomSss);
        assertEquals(0xFFAE38, shroomSss.fallbackTintRgb());

        var endRod = AutoPbrClassifier.classify("etfuturum", "end_rod");
        assertNotNull(endRod);
        assertEquals(0.20f, endRod.roughness(), 1e-3f);
    }
}
