/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;

/**
 * Pure-Java surface classification catalog for GTNH 2.9.3, Twist Space Technology (TST),
 * GT Not Leisure (GTNL / ScienceNotLeisure), Draconic Evolution, Botania, Thaumcraft 4,
 * OpenComputers, IC2 Nuclear Control, SGCraft, and TecTech / GregTech TESRs and Shader-VAO
 * multiblock animations.
 *
 * <p>Matched strictly by verified runtime class names so host integration requires zero
 * compile-time mod dependencies.</p>
 */
public final class ModEntitySurfaceCatalog {
    public enum ShaderVaoStyle {
        /** Skip raw VAO capture (e.g. GLSL vertex-instanced orbit shaders with uniform transform arrays). */
        SKIP,
        /** Shared PBR block-atlas material (rotating structure rings: MiracleTop, EternalWorkshop, NanoPhagocytosis). */
        BLOCK_ATLAS_PBR,
        /** Opaque self-lit emissive material (solid stellar cores, artificial stars, wormholes). */
        EMISSIVE_OPAQUE,
        /** Alpha-blended self-lit emissive material (star corona shells, forcefield barriers, spheres). */
        EMISSIVE_BLENDED
    }

    private ModEntitySurfaceCatalog() {}

    /**
     * Returns {@code true} when a TESR or entity draw belonging to {@code ownerClass}
     * (and optional GT MetaTileEntity {@code mteClass}) should be rendered with self-lit
     * emissive RTX shading ({@link EntitySurface.Mode#MOD_GLOW} or {@link EntitySurface.Mode#ADDITIVE_GLOW}).
     */
    public static boolean isGlowingModOwner(String ownerClass, String mteClass,
            boolean blended, boolean isTessellator) {
        if (ownerClass == null || ownerClass.isEmpty()) return false;
        switch (ownerClass) {
            case "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyStorageCore",
                    "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorCore",
                    "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyPylon",
                    "com.brandon3055.draconicevolution.common.tileentities.TileChaosShard",
                    "com.brandon3055.draconicevolution.common.tileentities.TileChaosCrystal",
                    "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyRelay",
                    "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyTransceiver",
                    "com.brandon3055.draconicevolution.common.tileentities.energynet.TileWirelessEnergyTransceiver",
                    "com.brandon3055.draconicevolution.common.entity.EntityChaosVortex",
                    "com.brandon3055.draconicevolution.common.entity.EntityDragonHeart",
                    "vazkii.botania.common.block.tile.TilePylon",
                    "vazkii.botania.common.block.tile.TileAlfPortal",
                    "vazkii.botania.common.block.tile.TileTerraPlate",
                    "vazkii.botania.common.entity.EntityManaBurst",
                    "thaumcraft.common.tiles.TileNode",
                    "thaumcraft.common.tiles.TileNodeEnergized",
                    "thaumcraft.common.tiles.TileJarNode",
                    "thaumcraft.common.tiles.TileInfusionMatrix",
                    "thaumcraft.common.tiles.TileNitor",
                    "twilightforest.tileentity.TileEntityTFFirefly",
                    "twilightforest.tileentity.TileEntityTFMoonworm",
                    "gregtech.common.tileentities.render.RenderingTileEntityLaser",
                    "gregtech.common.tileentities.render.RenderingTileEntityWormhole",
                    "gregtech.common.tileentities.render.RenderingTileEntityNanoForge",
                    "tectech.thing.block.TileEntityEyeOfHarmony",
                    // Twist Space Technology (TST)
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileStar",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileArcaneHole",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileStarContainment",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileMiracleTopRender",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileLargeSolarBoilerRender",
                    "com.Nxer.TwistSpaceTechnology.common.entity.TileEntityLaserBeacon",
                    // GT Not Leisure (GTNL / ScienceNotLeisure)
                    "com.science.gtnl.common.block.blocks.tile.TileEntityArtificialStar",
                    "com.science.gtnl.common.block.blocks.tile.TileEntityEternalGregTechWorkshop",
                    "com.science.gtnl.common.block.blocks.tile.TileEntityNanoPhagocytosisPlant",
                    "com.science.gtnl.common.block.blocks.tile.TileEntityLaserBeacon",
                    "com.science.gtnl.common.block.blocks.tile.TileEntityWaterCandle" -> {
                return true;
            }
            // Botania's TilePool stone basin & Blood Altar render via ModelRenderer; only Tessellator fluid glows.
            case "vazkii.botania.common.block.tile.mana.TilePool",
                    "WayofTime.alchemicalWizardry.common.tileEntity.TEAltar" -> {
                return isTessellator;
            }
            // Only the Tessellator/blended screen face glows; solid casing models stay shaded.
            case "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityInfoPanel",
                    "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityAdvancedInfoPanel",
                    "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityInfoPanelExtender",
                    "shedar.mods.ic2.nuclearcontrol.tileentities.TileEntityAdvancedInfoPanelExtender",
                    "li.cil.oc.common.tileentity.Screen" -> {
                return isTessellator || blended;
            }
            case "vazkii.botania.common.block.tile.mana.TileSpreader",
                    "com.science.gtnl.common.block.blocks.tile.TileEntityEnderElevator",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileEyeOfWoodRender" -> {
                return blended;
            }
            default -> {}
        }
        return isGlowingGtMetaTile(mteClass);
    }

    /**
     * Returns {@code true} when an owner legitimately emits untextured colored beams, rings,
     * or energy arcs through {@code Tessellator} with {@code GL_TEXTURE_2D} disabled.
     */
    public static boolean isUntexturedEmissiveOwner(String ownerClass, String mteClass) {
        if (ownerClass == null || ownerClass.isEmpty()) return false;
        switch (ownerClass) {
            case "gregtech.common.tileentities.render.RenderingTileEntityLaser",
                    "com.Nxer.TwistSpaceTechnology.common.entity.TileEntityLaserBeacon",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileStarContainment",
                    "com.Nxer.TwistSpaceTechnology.common.tile.TileArcaneHole",
                    "com.science.gtnl.common.block.blocks.tile.TileEntityLaserBeacon",
                    "thaumcraft.common.tiles.TileInfusionMatrix",
                    "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyStorageCore",
                    "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorCore" -> {
                return true;
            }
            default -> {}
        }
        if (mteClass == null || mteClass.isEmpty()) return false;
        String lower = mteClass.toLowerCase(Locale.ROOT);
        return lower.contains("epsilonbecentanglementcluster")
                || lower.contains("kuangbiao")
                || lower.contains("highperformancecomputationarray")
                || lower.contains("kerrnewmanhomogenizer")
                || lower.contains("atomicenergyexcitation")
                || lower.contains("advancedhypernaquadah");
    }

    /**
     * Returns {@code true} when additive blending ({@code GL_SRC_ALPHA, GL_ONE} or {@code GL_ONE, GL_ONE})
     * should be captured as {@link EntitySurface.Mode#ADDITIVE_GLOW}.
     */
    public static boolean allowsAdditiveGlow(String ownerClass, String mteClass) {
        return isGlowingModOwner(ownerClass, mteClass, true, true)
                || isUntexturedEmissiveOwner(ownerClass, mteClass);
    }

    /** Classifies GT / GTNL / TST {@code IMTERenderer} MetaTileEntity animation classes. */
    public static boolean isGlowingGtMetaTile(String mteClass) {
        if (mteClass == null || mteClass.isEmpty()) return false;
        String lower = mteClass.toLowerCase(Locale.ROOT);
        return lower.contains("kerrnewmanhomogenizer")
                || lower.contains("atomicenergyexcitationplant")
                || lower.contains("advancedhypernaquadahreactor")
                || lower.contains("epsilonbecentanglementcluster")
                || lower.contains("highperformancecomputationarray")
                || lower.contains("kuangbiaoonegiantnuclearfusionreactor")
                || lower.contains("eyeofharmonyinjector")
                || lower.contains("miracletop")
                || lower.contains("lagrangedysonspacestation")
                || lower.contains("spacescaler")
                || lower.contains("stellarmaterialsiphon")
                || lower.contains("photonicquantum")
                || lower.contains("meganqreactor")
                || lower.contains("artificialstar")
                || lower.contains("wormhole")
                || lower.contains("dyson");
    }

    /**
     * Classifies a GT5 {@code ShaderHandle} + {@code IVertexArrayObject} draw into its native
     * RTX material path for {@code ShaderVaoScene}.
     */
    public static ShaderVaoStyle classifyShaderVaoStyle(String ownerClass, String mteClass,
            String shaderId, boolean usesBlockAtlas, boolean blended) {
        String id = shaderId == null ? "" : shaderId.toLowerCase(Locale.ROOT);
        // GLSL orbit instancing computes per-planet world positions from uniform arrays; skip raw VAO copy.
        if (id.contains("orbit")) return ShaderVaoStyle.SKIP;
        // Fade-bypass shaders on opaque block-atlas structure rings keep full PBR block-atlas shading.
        if (usesBlockAtlas && !blended && (id.contains("fade") || id.contains("ring"))) {
            return ShaderVaoStyle.BLOCK_ATLAS_PBR;
        }
        // Star, wormhole, EoH, artificial star, forcefield barriers, and glowing spheres emit RTX light.
        if (id.contains("star") || id.contains("textured") || id.contains("glow")
                || isGlowingModOwner(ownerClass, mteClass, blended, true)) {
            return blended ? ShaderVaoStyle.EMISSIVE_BLENDED : ShaderVaoStyle.EMISSIVE_OPAQUE;
        }
        return usesBlockAtlas && !blended ? ShaderVaoStyle.BLOCK_ATLAS_PBR : ShaderVaoStyle.EMISSIVE_BLENDED;
    }
}
