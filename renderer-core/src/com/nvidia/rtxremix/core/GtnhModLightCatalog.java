/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;

/**
 * Pure-Java catalog of verified GTNH 2.9.3 multiblock and popular mod TileEntity
 * RTX light emitters (GregTech/TecTech, Thaumcraft 4, Draconic Evolution, Botania).
 *
 * <p>Matched strictly by verified runtime class names so host integration needs zero
 * compile-time mod dependencies.
 */
public final class GtnhModLightCatalog {
    public enum Kind {
        NONE,
        DE_ENERGY_STORAGE_CORE,
        DE_REACTOR_CORE,
        DE_ENERGY_PYLON,
        DE_ENERGY_CRYSTAL,
        DE_CHAOS_SHARD,
        EOH_CORE,
        GT_WORMHOLE,
        GT_NANO_FORGE,
        TST_ARTIFICIAL_STAR,
        TST_ARCANE_HOLE,
        TST_MIRACLE_TOP,
        TST_STAR_CONTAINMENT,
        TST_SOLAR_BOILER,
        TST_LASER_BEACON,
        GTNL_ARTIFICIAL_STAR,
        GTNL_ETERNAL_WORKSHOP,
        GTNL_NANO_PHAGOCYTOSIS,
        GTNL_LASER_BEACON,
        GTNL_WATER_CANDLE,
        TC_NODE,
        TC_NODE_ENERGIZED,
        TC_JAR_NODE,
        TC_ESSENTIA_JAR,
        TC_INFUSION_MATRIX,
        TC_CRUCIBLE,
        TC_ALCHEMY_FURNACE,
        TC_ARCANE_LAMP,
        TC_ARCANE_LAMP_GROWTH,
        TC_ARCANE_LAMP_FERTILITY,
        TC_NITOR,
        BLOOD_ALTAR,
        BLOOD_MASTER_STONE,
        RAILCRAFT_COKE_OVEN,
        RAILCRAFT_BLAST_FURNACE,
        BOTANIA_PYLON,
        BOTANIA_POOL,
        BOTANIA_ALF_PORTAL,
        BOTANIA_SPREADER,
        BOTANIA_BIFROST,
        BOTANIA_TERRA_PLATE,
        BOTANIA_APOTHECARY,
        TF_FIREFLY,
        TF_MOONWORM,
        GT_LASER,
        GT_MACHINE_CONTROLLER
    }

    public enum OrbPalette {
        NONE,
        ARCANE_CYAN,
        ENERGIZED_VIOLET,
        NITOR_GOLD,
        CHAOS_CRIMSON
    }

    public record LightProfile(
            float offsetX,
            float offsetY,
            float offsetZ,
            float r,
            float g,
            float b,
            float radius,
            float radiance,
            float volumetricScale,
            double maxRange,
            OrbPalette orbPalette,
            float orbRadius) {
    }

    private GtnhModLightCatalog() {}

    public static Kind classifyTileEntity(String className) {
        if (className == null || className.isEmpty()) return Kind.NONE;
        return switch (className) {
            case "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyStorageCore" ->
                    Kind.DE_ENERGY_STORAGE_CORE;
            case "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.reactor.TileReactorCore" ->
                    Kind.DE_REACTOR_CORE;
            case "com.brandon3055.draconicevolution.common.tileentities.multiblocktiles.TileEnergyPylon" ->
                    Kind.DE_ENERGY_PYLON;
            case "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyRelay",
                    "com.brandon3055.draconicevolution.common.tileentities.energynet.TileEnergyTransceiver",
                    "com.brandon3055.draconicevolution.common.tileentities.energynet.TileWirelessEnergyTransceiver" ->
                    Kind.DE_ENERGY_CRYSTAL;
            case "com.brandon3055.draconicevolution.common.tileentities.TileChaosShard",
                    "com.brandon3055.draconicevolution.common.tileentities.TileChaosCrystal" ->
                    Kind.DE_CHAOS_SHARD;
            case "tectech.thing.block.TileEntityEyeOfHarmony" -> Kind.EOH_CORE;
            case "gregtech.common.tileentities.render.RenderingTileEntityWormhole" -> Kind.GT_WORMHOLE;
            case "gregtech.common.tileentities.render.RenderingTileEntityNanoForge" -> Kind.GT_NANO_FORGE;
            case "com.Nxer.TwistSpaceTechnology.common.tile.TileStar" -> Kind.TST_ARTIFICIAL_STAR;
            case "com.Nxer.TwistSpaceTechnology.common.tile.TileArcaneHole" -> Kind.TST_ARCANE_HOLE;
            case "com.Nxer.TwistSpaceTechnology.common.tile.TileMiracleTopRender" -> Kind.TST_MIRACLE_TOP;
            case "com.Nxer.TwistSpaceTechnology.common.tile.TileStarContainment" -> Kind.TST_STAR_CONTAINMENT;
            case "com.Nxer.TwistSpaceTechnology.common.tile.TileLargeSolarBoilerRender" -> Kind.TST_SOLAR_BOILER;
            case "com.Nxer.TwistSpaceTechnology.common.entity.TileEntityLaserBeacon" -> Kind.TST_LASER_BEACON;
            case "com.science.gtnl.common.block.blocks.tile.TileEntityArtificialStar" -> Kind.GTNL_ARTIFICIAL_STAR;
            case "com.science.gtnl.common.block.blocks.tile.TileEntityEternalGregTechWorkshop" ->
                    Kind.GTNL_ETERNAL_WORKSHOP;
            case "com.science.gtnl.common.block.blocks.tile.TileEntityNanoPhagocytosisPlant" ->
                    Kind.GTNL_NANO_PHAGOCYTOSIS;
            case "com.science.gtnl.common.block.blocks.tile.TileEntityLaserBeacon" -> Kind.GTNL_LASER_BEACON;
            case "com.science.gtnl.common.block.blocks.tile.TileEntityWaterCandle" -> Kind.GTNL_WATER_CANDLE;
            case "thaumcraft.common.tiles.TileNode" -> Kind.TC_NODE;
            case "thaumcraft.common.tiles.TileNodeEnergized" -> Kind.TC_NODE_ENERGIZED;
            case "thaumcraft.common.tiles.TileJarNode" -> Kind.TC_JAR_NODE;
            case "thaumcraft.common.tiles.TileJarFillable",
                    "thaumcraft.common.tiles.TileJarFillableVoid" -> Kind.TC_ESSENTIA_JAR;
            case "thaumcraft.common.tiles.TileInfusionMatrix" -> Kind.TC_INFUSION_MATRIX;
            case "thaumcraft.common.tiles.TileCrucible" -> Kind.TC_CRUCIBLE;
            case "thaumcraft.common.tiles.TileAlchemyFurnace",
                    "thaumcraft.common.tiles.TileAlchemyFurnaceAdvanced" -> Kind.TC_ALCHEMY_FURNACE;
            case "thaumcraft.common.tiles.TileArcaneLamp" -> Kind.TC_ARCANE_LAMP;
            case "thaumcraft.common.tiles.TileArcaneLampGrowth" -> Kind.TC_ARCANE_LAMP_GROWTH;
            case "thaumcraft.common.tiles.TileArcaneLampFertility" -> Kind.TC_ARCANE_LAMP_FERTILITY;
            case "thaumcraft.common.tiles.TileNitor" -> Kind.TC_NITOR;
            case "WayofTime.alchemicalWizardry.common.tileEntity.TEAltar" -> Kind.BLOOD_ALTAR;
            case "WayofTime.alchemicalWizardry.common.tileEntity.TEMasterStone" -> Kind.BLOOD_MASTER_STONE;
            case "mods.railcraft.common.blocks.machine.alpha.TileCokeOven" -> Kind.RAILCRAFT_COKE_OVEN;
            case "mods.railcraft.common.blocks.machine.alpha.TileBlastFurnace" -> Kind.RAILCRAFT_BLAST_FURNACE;
            case "vazkii.botania.common.block.tile.TilePylon" -> Kind.BOTANIA_PYLON;
            case "vazkii.botania.common.block.tile.mana.TilePool" -> Kind.BOTANIA_POOL;
            case "vazkii.botania.common.block.tile.TileAlfPortal" -> Kind.BOTANIA_ALF_PORTAL;
            case "vazkii.botania.common.block.tile.mana.TileSpreader" -> Kind.BOTANIA_SPREADER;
            case "vazkii.botania.common.block.tile.TileBifrost" -> Kind.BOTANIA_BIFROST;
            case "vazkii.botania.common.block.tile.TileTerraPlate" -> Kind.BOTANIA_TERRA_PLATE;
            case "vazkii.botania.common.block.tile.TileAltar" -> Kind.BOTANIA_APOTHECARY;
            case "twilightforest.tileentity.TileEntityTFFirefly" -> Kind.TF_FIREFLY;
            case "twilightforest.tileentity.TileEntityTFMoonworm" -> Kind.TF_MOONWORM;
            case "gregtech.common.tileentities.render.RenderingTileEntityLaser" -> Kind.GT_LASER;
            case "gregtech.api.metatileentity.BaseMetaTileEntity" -> Kind.GT_MACHINE_CONTROLLER;
            default -> {
                if (className.endsWith(".BaseMetaTileEntity")) yield Kind.GT_MACHINE_CONTROLLER;
                yield Kind.NONE;
            }
        };
    }

    /**
     * Evaluates a GT MetaTileEntity controller class name when active.
     * Returns {@code null} for machines already handled by BlockLights (e.g. Bricked Blast Furnace)
     * or non-luminous standard machines.
     */
    public static LightProfile gtActiveControllerProfile(String metaTileClassName,
            int frontOffsetX, int frontOffsetY, int frontOffsetZ) {
        if (metaTileClassName == null || metaTileClassName.isEmpty()) return null;
        String simple = metaTileClassName;
        int dot = simple.lastIndexOf('.');
        if (dot >= 0) simple = simple.substring(dot + 1);
        String lower = simple.toLowerCase(Locale.ROOT);
        // Bricked / Bronze blast furnaces already have dedicated area-rect lights in BlockLights.
        if (lower.contains("brickedblastfurnace") || lower.contains("bronzeblastfurnace")) return null;

        float ox = 0.5f + frontOffsetX * 0.58f;
        float oy = 0.5f + frontOffsetY * 0.58f;
        float oz = 0.5f + frontOffsetZ * 0.58f;

        if (lower.contains("fusioncomputer") || lower.contains("advfusion")
                || lower.contains("plasmagenerator") || lower.contains("largeplasma")) {
            return new LightProfile(ox, oy, oz, 0.45f, 0.68f, 1.0f, 0.36f, 360f, 0.55f, 128.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("electricblastfurnace") || lower.contains("megablastfurnace")
                || lower.contains("volcanus") || lower.contains("alloyblastsmelter")
                || lower.contains("pyrolyseoven") || lower.contains("multismelter")
                || lower.contains("implosioncompressor")) {
            return new LightProfile(ox, oy, oz, 1.0f, 0.52f, 0.14f, 0.30f, 290f, 0.40f, 96.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("vacuumfreezer") || lower.contains("megavacuumfreezer") || lower.contains("cryofreezer")) {
            return new LightProfile(ox, oy, oz, 0.36f, 0.86f, 1.0f, 0.28f, 210f, 0.35f, 80.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("distillationtower") || lower.contains("oilcracker")
                || lower.contains("megadistillation")) {
            return new LightProfile(ox, oy, oz, 1.0f, 0.66f, 0.22f, 0.28f, 220f, 0.35f, 88.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("largechemicalreactor") || lower.contains("megachemicalreactor")
                || lower.contains("assemblyline")) {
            return new LightProfile(ox, oy, oz, 0.30f, 0.92f, 1.0f, 0.26f, 220f, 0.35f, 80.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("largeturbine") || lower.contains("xlturbine")) {
            return new LightProfile(ox, oy, oz, 1.0f, 0.78f, 0.32f, 0.28f, 210f, 0.35f, 80.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("hatchdynamotunnel") || lower.contains("hatchenergytunnel")) {
            return new LightProfile(ox, oy, oz, 0.20f, 0.85f, 1.0f, 0.24f, 260f, 0.60f, 96.0, OrbPalette.NONE, 0f);
        }
        // TST & GTNL endgame multiblock controllers (calibrated for ~0.35-0.45m radius flux)
        if (lower.contains("kuangbiao") || lower.contains("kerrnewman") || lower.contains("epsilonbec")) {
            return new LightProfile(ox, oy, oz, 0.42f, 0.72f, 1.0f, 0.42f, 130f, 0.50f, 144.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("atomicenergyexcitation") || lower.contains("advancedhypernaquadah")
                || lower.contains("meganqreactor") || lower.contains("eyeofharmonyinjector")) {
            return new LightProfile(ox, oy, oz, 0.30f, 0.96f, 0.68f, 0.40f, 125f, 0.45f, 128.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("miracletop") || lower.contains("lagrangedyson") || lower.contains("spacescaler")
                || lower.contains("stellarmaterialsiphon") || lower.contains("photonicquantum")) {
            return new LightProfile(ox, oy, oz, 1.0f, 0.84f, 0.45f, 0.42f, 130f, 0.50f, 144.0, OrbPalette.NONE, 0f);
        }
        if (lower.contains("highperformancecomputation")) {
            return new LightProfile(ox, oy, oz, 0.26f, 0.84f, 1.0f, 0.34f, 140f, 0.40f, 112.0, OrbPalette.NONE, 0f);
        }
        return null;
    }

    /**
     * Builds the calibrated RTX light profile for a classified non-GT TileEntity.
     *
     * @param kind     TileEntity classification
     * @param meta     block metadata (0..15)
     * @param active   mod-specific active/online flag
     * @param level    tier / fill fraction (0..1 for pools/spreader, 1..8 for energy core tier)
     * @param rgbTint  optional sRGB tint (0xRRGGBB) or negative to use default color
     * @param worldTime world time in ticks (used for slow Bifrost hue cycle)
     */
    public static LightProfile resolveTileProfile(Kind kind, int meta, boolean active, float level,
            int rgbTint, long worldTime) {
        return switch (kind) {
            case DE_ENERGY_STORAGE_CORE -> {
                if (!active) yield null;
                float tier = Math.max(1f, Math.min(8f, level > 0f ? level : 1f));
                float radius = 0.70f + tier * 0.20f;
                float radiance = 130f + tier * 24f;
                yield new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.56f, 0.14f, radius, radiance, 0.55f, 128.0,
                        OrbPalette.NONE, 0f);
            }
            case DE_REACTOR_CORE -> {
                float r = active ? 1.0f : 0.32f;
                float g = active ? 0.42f : 0.76f;
                float b = active ? 0.12f : 1.0f;
                float radiance = active ? 340f : 160f;
                yield new LightProfile(0.5f, 0.5f, 0.5f, r, g, b, 1.15f, radiance, 0.65f, 128.0,
                        OrbPalette.NONE, 0f);
            }
            case DE_ENERGY_PYLON ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.25f, 0.85f, 1.0f, 0.28f, 160f, 0.35f, 80.0,
                            OrbPalette.NONE, 0f);
            case DE_ENERGY_CRYSTAL -> {
                boolean draconic = (meta & 1) == 1 || level >= 1f;
                float r = draconic ? 1.0f : 0.22f;
                float g = draconic ? 0.58f : 0.82f;
                float b = draconic ? 0.14f : 1.0f;
                yield new LightProfile(0.5f, 0.5f, 0.5f, r, g, b, 0.22f, 110f, 0.35f, 72.0, OrbPalette.NONE, 0f);
            }
            case DE_CHAOS_SHARD ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.78f, 0.14f, 0.96f, 0.50f, 90f, 0.50f, 112.0,
                            OrbPalette.CHAOS_CRIMSON, 0.26f);
            // Large stellar/megastructure spheres use Godforge-calibrated surface luminance (~18-45 nits)
            // because RTX sphere flux scales with 4*pi*r^2; higher radiance clips nearby halls to white.
            case EOH_CORE -> {
                float sz = Math.max(0.8f, Math.min(8.0f, level > 0.05f ? level : 3.0f));
                yield new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.78f, 0.42f, sz * 0.42f,
                        16f + Math.min(12f, sz * 1.5f), 0.45f, 192.0, OrbPalette.NONE, 0f);
            }
            case GT_WORMHOLE ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.52f, 0.32f, 1.0f, 0.85f, 36f, 0.45f, 144.0,
                            OrbPalette.NONE, 0f);
            case GT_NANO_FORGE ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.28f, 0.86f, 1.0f, 0.75f, 42f, 0.45f, 144.0,
                            OrbPalette.NONE, 0f);
            case TST_ARTIFICIAL_STAR, GTNL_ARTIFICIAL_STAR -> {
                float sz = Math.max(0.6f, Math.min(7.0f, level > 0.05f ? level : 2.5f));
                yield new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.82f, 0.48f, sz * 0.42f,
                        18f + Math.min(12f, sz * 1.5f), 0.50f, 192.0, OrbPalette.NONE, 0f);
            }
            case TST_ARCANE_HOLE ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.62f, 0.24f, 1.0f, 0.65f, 45f, 0.50f, 128.0,
                            OrbPalette.NONE, 0f);
            case TST_MIRACLE_TOP ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.58f, 0.88f, 1.0f, 1.40f, 22f, 0.50f, 192.0,
                            OrbPalette.NONE, 0f);
            case TST_STAR_CONTAINMENT ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.68f, 0.90f, 1.0f, 1.10f, 24f, 0.50f, 192.0,
                            OrbPalette.NONE, 0f);
            case TST_SOLAR_BOILER ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.74f, 0.28f, 0.90f, 28f, 0.45f, 144.0,
                            OrbPalette.NONE, 0f);
            case TST_LASER_BEACON, GTNL_LASER_BEACON -> {
                float[] rgb = rgbOrDefault(rgbTint, 0.22f, 0.92f, 1.0f);
                yield new LightProfile(0.5f, 1.5f, 0.5f, rgb[0], rgb[1], rgb[2], 0.32f, 120f, 0.60f, 144.0,
                        OrbPalette.NONE, 0f);
            }
            case GTNL_ETERNAL_WORKSHOP ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.76f, 0.38f, 1.80f, 20f, 0.50f, 224.0,
                            OrbPalette.NONE, 0f);
            case GTNL_NANO_PHAGOCYTOSIS -> {
                float[] rgb = rgbOrDefault(rgbTint, 0.38f, 0.86f, 1.0f);
                float sz = Math.max(0.8f, Math.min(7.0f, level > 0.05f ? level : 3.0f));
                yield new LightProfile(0.5f, 0.5f, 0.5f, rgb[0], rgb[1], rgb[2], sz * 0.45f, 20f, 0.50f, 224.0,
                        OrbPalette.NONE, 0f);
            }
            case GTNL_WATER_CANDLE ->
                    new LightProfile(0.5f, 0.65f, 0.5f, 0.32f, 0.78f, 1.0f, 0.10f, 120f, 0.25f, 56.0,
                            OrbPalette.NONE, 0f);
            case TC_NODE -> {
                float[] rgb = rgbOrDefault(rgbTint, 0.72f, 0.90f, 1.0f);
                yield new LightProfile(0.5f, 0.5f, 0.5f, rgb[0], rgb[1], rgb[2], 0.24f, 250f, 0.50f, 80.0,
                        OrbPalette.NONE, 0f);
            }
            case TC_NODE_ENERGIZED -> {
                float[] rgb = rgbOrDefault(rgbTint, 0.86f, 0.68f, 1.0f);
                yield new LightProfile(0.5f, 0.5f, 0.5f, rgb[0], rgb[1], rgb[2], 0.34f, 400f, 0.70f, 96.0,
                        OrbPalette.NONE, 0f);
            }
            case TC_JAR_NODE -> {
                float[] rgb = rgbOrDefault(rgbTint, 0.70f, 0.88f, 1.0f);
                yield new LightProfile(0.5f, 0.44f, 0.5f, rgb[0], rgb[1], rgb[2], 0.16f, 150f, 0.30f, 64.0,
                        OrbPalette.NONE, 0f);
            }
            case TC_ESSENTIA_JAR -> {
                if (level <= 0.01f) yield null;
                float fill = Math.max(0.15f, Math.min(1.0f, level));
                float[] rgb = rgbOrDefault(rgbTint, 0.55f, 0.82f, 1.0f);
                yield new LightProfile(0.5f, 0.38f, 0.5f, rgb[0], rgb[1], rgb[2], 0.14f,
                        28f + 56f * fill, 0.15f, 40.0, OrbPalette.NONE, 0f);
            }
            case TC_INFUSION_MATRIX -> {
                float radiance = active ? 360f : 85f;
                float radius = active ? 0.34f : 0.20f;
                yield new LightProfile(0.5f, 0.5f, 0.5f, 0.80f, 0.48f, 1.0f, radius, radiance, active ? 0.55f : 0.20f,
                        80.0, OrbPalette.NONE, 0f);
            }
            case TC_CRUCIBLE -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 0.78f, 0.5f, 0.68f, 0.44f, 1.0f, 0.22f, 120f, 0.25f, 56.0,
                        OrbPalette.NONE, 0f);
            }
            case TC_ALCHEMY_FURNACE -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.58f, 0.16f, 0.28f, 220f, 0.35f, 72.0,
                        OrbPalette.NONE, 0f);
            }
            case TC_ARCANE_LAMP ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.92f, 0.72f, 0.24f, 320f, 0.35f, 80.0,
                            OrbPalette.NONE, 0f);
            case TC_ARCANE_LAMP_GROWTH ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.34f, 1.0f, 0.56f, 0.22f, 260f, 0.35f, 80.0,
                            OrbPalette.NONE, 0f);
            case TC_ARCANE_LAMP_FERTILITY ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.54f, 0.72f, 0.22f, 260f, 0.35f, 80.0,
                            OrbPalette.NONE, 0f);
            case TC_NITOR -> {
                float[] rgb = rgbOrDefault(rgbTint, 1.0f, 0.78f, 0.24f);
                yield new LightProfile(0.5f, 0.5f, 0.5f, rgb[0], rgb[1], rgb[2], 0.16f, 330f, 0.40f, 80.0,
                        OrbPalette.NONE, 0f);
            }
            case BLOOD_ALTAR -> {
                if (!active && level <= 0.01f) yield null;
                float fill = Math.max(0.10f, Math.min(1.0f, level));
                float pulse = active ? 1.0f + 0.18f * (float) Math.sin(worldTime * 0.25) : 1.0f;
                float radiance = (active ? 260f : 70f + 110f * fill) * pulse;
                yield new LightProfile(0.5f, 0.95f, 0.5f, 0.96f, 0.12f, 0.16f, 0.28f,
                        radiance, active ? 0.50f : 0.22f, 80.0, OrbPalette.NONE, 0f);
            }
            case BLOOD_MASTER_STONE -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 1.1f, 0.5f, 0.88f, 0.14f, 0.38f, 0.36f,
                        320f, 0.60f, 96.0, OrbPalette.NONE, 0f);
            }
            case RAILCRAFT_COKE_OVEN -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.54f, 0.16f, 0.42f,
                        230f, 0.35f, 80.0, OrbPalette.NONE, 0f);
            }
            case RAILCRAFT_BLAST_FURNACE -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 0.5f, 0.5f, 1.0f, 0.64f, 0.24f, 0.46f,
                        310f, 0.45f, 96.0, OrbPalette.NONE, 0f);
            }
            case BOTANIA_PYLON -> {
                int variant = meta & 3;
                float r = variant == 1 ? 0.22f : variant == 2 ? 0.95f : 0.18f;
                float g = variant == 1 ? 1.0f : variant == 2 ? 0.24f : 0.72f;
                float b = variant == 1 ? 0.42f : variant == 2 ? 0.85f : 1.0f;
                yield new LightProfile(0.5f, 0.55f, 0.5f, r, g, b, 0.24f, 275f, 0.45f, 80.0,
                        OrbPalette.NONE, 0f);
            }
            case BOTANIA_POOL -> {
                if (level <= 0.01f) yield null;
                float fill = Math.max(0.05f, Math.min(1.0f, level));
                yield new LightProfile(0.5f, 0.36f, 0.5f, 0.12f, 0.78f, 1.0f, 0.26f,
                        55f + 145f * fill, 0.30f, 64.0, OrbPalette.NONE, 0f);
            }
            case BOTANIA_ALF_PORTAL -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 2.0f, 0.5f, 0.22f, 1.0f, 0.48f, 0.90f, 300f, 0.60f, 96.0,
                        OrbPalette.NONE, 0f);
            }
            case BOTANIA_SPREADER -> {
                if (level <= 0.01f) yield null;
                float fill = Math.max(0.1f, Math.min(1.0f, level));
                yield new LightProfile(0.5f, 0.5f, 0.5f, 0.26f, 0.90f, 0.68f, 0.16f,
                        60f + 70f * fill, 0.25f, 56.0, OrbPalette.NONE, 0f);
            }
            case BOTANIA_BIFROST -> {
                double phase = (worldTime % 240L) * (Math.PI * 2.0 / 240.0);
                float r = 0.62f + 0.38f * (float) Math.sin(phase);
                float g = 0.62f + 0.38f * (float) Math.sin(phase + Math.PI * 2.0 / 3.0);
                float b = 0.62f + 0.38f * (float) Math.sin(phase + Math.PI * 4.0 / 3.0);
                yield new LightProfile(0.5f, 0.5f, 0.5f, r, g, b, 0.22f, 145f, 0.30f, 64.0,
                        OrbPalette.NONE, 0f);
            }
            case BOTANIA_TERRA_PLATE -> {
                if (level <= 0.01f) yield null;
                float fill = Math.max(0.15f, Math.min(1.0f, level));
                yield new LightProfile(0.5f, 0.35f, 0.5f, 0.20f, 1.0f, 0.62f, 0.32f,
                        120f + 260f * fill, 0.55f, 80.0, OrbPalette.NONE, 0f);
            }
            case BOTANIA_APOTHECARY -> {
                if (!active) yield null;
                yield new LightProfile(0.5f, 0.85f, 0.5f, 1.0f, 0.46f, 0.12f, 0.22f,
                        180f, 0.25f, 56.0, OrbPalette.NONE, 0f);
            }
            case TF_FIREFLY ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.84f, 1.0f, 0.30f, 0.12f,
                            185f, 0.35f, 64.0, OrbPalette.NONE, 0f);
            case TF_MOONWORM ->
                    new LightProfile(0.5f, 0.5f, 0.5f, 0.58f, 1.0f, 0.42f, 0.12f,
                            175f, 0.30f, 64.0, OrbPalette.NONE, 0f);
            case GT_LASER -> {
                float[] rgb = rgbOrDefault(rgbTint, 0.20f, 0.86f, 1.0f);
                yield new LightProfile(0.5f, 0.5f, 0.5f, rgb[0], rgb[1], rgb[2], 0.28f, 340f, 0.85f, 112.0,
                        OrbPalette.NONE, 0f);
            }
            default -> null;
        };
    }

    /** Returns true if the given block atlas texture path belongs to a verified GTNH mod emissive surface. */
    public static boolean isVerifiedModEmissiveTexture(String domain, String path) {
        if (domain == null || path == null) return false;
        String d = domain.toLowerCase(Locale.ROOT);
        String p = path.toLowerCase(Locale.ROOT);
        return switch (d) {
            case "gregtech", "tectech", "miscutils", "goodgenerator", "bartworks", "kekztech", "gtnhintergalactic" ->
                    p.contains("overlay_energy_out_multi_laser")
                            || p.contains("overlay_energy_in_multi_laser")
                            || p.contains("em_candy_active")
                            || p.contains("em_laser")
                            || (p.contains("largeturbine_") && p.contains("_active"))
                            || p.contains("steam_turbine_side_active")
                            || p.contains("overlay_front_electric_blast_furnace_animated_active")
                            || p.contains("overlay_fusion") && p.contains("glow")
                            || p.contains("machine_casing_fusion_glass_yellow_glow");
            case "thaumcraft" ->
                    p.equals("animatedglow") || p.contains("nitor")
                            || p.contains("arcane_lamp") || p.contains("crucible_lava")
                            || p.contains("alchemical_furnace_front_on");
            case "draconicevolution" ->
                    p.contains("draconium_block_charged") || p.contains("charged_draconium")
                            || p.contains("safety_flame");
            case "botania" ->
                    p.equals("sealamp") || p.equals("bifrost") || p.equals("bifrostperm")
                            || p.equals("blazeblock") || p.equals("manawater");
            case "tconstruct" ->
                    p.contains("molten") || p.contains("liquid_ender") || p.contains("liquid_emerald");
            case "openblocks" ->
                    p.contains("xpjuice");
            case "twilightforest" ->
                    p.contains("aurora") || p.contains("firefly") || p.contains("moonworm") || p.contains("torchberry");
            case "alchemicalwizardry", "bloodmagic" ->
                    p.contains("bloodlight") || p.contains("lifessence") || p.contains("ritual");
            case "railcraft" ->
                    p.contains("coke_oven_front_lit") || p.contains("blast_furnace_front_lit");
            case "etfuturum" ->
                    p.equals("shroomlight") || p.equals("soul_fire_0") || p.equals("soul_fire_1")
                            || p.equals("soul_torch") || p.equals("end_rod");
            case "gtswn" ->
                    p.contains("wireless_connector") || p.startsWith("matrix/") || p.contains("blocks/matrix/");
            case "vendingmachine" ->
                    p.contains("vending_machine_overlay_active_")
                            || p.contains("vending_machine_front_on_glow")
                            || p.contains("vending_uplink_machine_overlay_active");
            default -> false;
        };
    }

    private static float[] rgbOrDefault(int rgbTint, float dr, float dg, float db) {
        if (rgbTint < 0) return new float[]{dr, dg, db};
        float r = ((rgbTint >>> 16) & 0xFF) / 255f;
        float g = ((rgbTint >>> 8) & 0xFF) / 255f;
        float b = (rgbTint & 0xFF) / 255f;
        if (r + g + b < 0.05f) return new float[]{dr, dg, db};
        return new float[]{r, g, b};
    }
}
