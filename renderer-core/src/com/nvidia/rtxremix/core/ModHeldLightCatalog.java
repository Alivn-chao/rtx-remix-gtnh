/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.util.Locale;

/**
 * Verified GTNH 2.9.3 mod held-item dynamic light catalog covering Et Futurum,
 * Thaumcraft 4, Draconic Evolution, Botania, Tinkers' Construct, Galacticraft,
 * Chisel, Twilight Forest, and Extra Utilities.
 *
 * <p>All registry names were audited directly against the GTNH 2.9.3 mod JARs.
 */
public final class ModHeldLightCatalog {
    public record HeldLightProfile(float r, float g, float b, float radius, float radiance, boolean openFlame) {}

    // Calibrated linear RGB palettes
    private static final HeldLightProfile TORCH_WARM = new HeldLightProfile(1.0f, 0.35f, 0.10f, 0.08f, 1575f, true);
    private static final HeldLightProfile SOUL_TORCH = new HeldLightProfile(0.22f, 0.88f, 1.00f, 0.08f, 1125f, true);
    private static final HeldLightProfile LANTERN_WARM = new HeldLightProfile(1.0f, 0.52f, 0.16f, 0.14f, 450f, false);
    private static final HeldLightProfile SOUL_LANTERN = new HeldLightProfile(0.25f, 0.85f, 1.00f, 0.14f, 340f, false);
    private static final HeldLightProfile END_ROD = new HeldLightProfile(0.95f, 0.90f, 1.00f, 0.10f, 360f, false);
    private static final HeldLightProfile GLOWSTONE_TORCH = new HeldLightProfile(1.0f, 0.72f, 0.25f, 0.10f, 880f, false);
    private static final HeldLightProfile MAGNUM_TORCH = new HeldLightProfile(1.0f, 0.45f, 0.12f, 0.10f, 1800f, true);
    private static final HeldLightProfile NITOR = new HeldLightProfile(1.0f, 0.56f, 0.14f, 0.12f, 620f, true);
    private static final HeldLightProfile CANDLE = new HeldLightProfile(1.0f, 0.48f, 0.14f, 0.07f, 650f, true);
    private static final HeldLightProfile ARCANE_LAMP = new HeldLightProfile(0.95f, 0.86f, 0.58f, 0.16f, 480f, false);
    private static final HeldLightProfile THAUM_WAND = new HeldLightProfile(0.55f, 0.35f, 1.00f, 0.12f, 180f, false);
    private static final HeldLightProfile BOTANIA_MANA = new HeldLightProfile(0.18f, 0.82f, 1.00f, 0.14f, 380f, false);
    private static final HeldLightProfile BOTANIA_FIRE = new HeldLightProfile(1.0f, 0.38f, 0.08f, 0.14f, 480f, false);
    private static final HeldLightProfile DRACONIC_CORE = new HeldLightProfile(1.0f, 0.48f, 0.08f, 0.16f, 520f, false);
    private static final HeldLightProfile WYVERN_CORE = new HeldLightProfile(0.68f, 0.25f, 1.00f, 0.15f, 420f, false);
    private static final HeldLightProfile CHAOTIC_CORE = new HeldLightProfile(0.95f, 0.12f, 0.28f, 0.16f, 560f, false);
    private static final HeldLightProfile FIREFLY = new HeldLightProfile(0.76f, 1.00f, 0.26f, 0.10f, 340f, false);
    private static final HeldLightProfile TORCHBERRY = new HeldLightProfile(1.0f, 0.72f, 0.22f, 0.10f, 280f, false);

    private ModHeldLightCatalog() {}

    /**
     * Looks up a held light profile for a GTNH mod item or block registry name and metadata.
     * Returns {@code null} if the item is not in the curated mod catalog.
     */
    public static HeldLightProfile lookup(String registryName, int meta) {
        if (registryName == null || registryName.isEmpty()) return null;
        String id = registryName.toLowerCase(Locale.ROOT);

        // Et Futurum Requiem
        if (id.startsWith("etfuturum:")) {
            return switch (id) {
                case "etfuturum:soul_torch" -> SOUL_TORCH;
                case "etfuturum:lantern" -> LANTERN_WARM;
                case "etfuturum:soul_lantern" -> SOUL_LANTERN;
                case "etfuturum:end_rod" -> END_ROD;
                case "etfuturum:shroomlight" -> LANTERN_WARM;
                case "etfuturum:sea_lantern" -> BOTANIA_MANA;
                default -> null;
            };
        }

        // Tinkers' Construct / Chisel / Extra Utilities / Galacticraft torches & lamps
        if (id.equals("tconstruct:decoration.stonetorch")) return TORCH_WARM;
        if (id.startsWith("chisel:torch")) return TORCH_WARM;
        if (id.equals("extrautilities:magnumtorch")) return MAGNUM_TORCH;
        if (id.equals("extrautilities:chandelier")) return LANTERN_WARM;
        if (id.equals("galacticraftcore:tile.glowstonetorch")) return GLOWSTONE_TORCH;
        if (id.equals("galacticraftcore:tile.unlittorchlit")) return TORCH_WARM;
        if (id.equals("galacticraftcore:tile.arclamp")) return ARCANE_LAMP;

        // Thaumcraft 4
        if (id.startsWith("thaumcraft:")) {
            if (id.equals("thaumcraft:itemresource")) {
                return meta == 1 ? NITOR : null; // meta 1 = Nitor
            }
            if (id.equals("thaumcraft:blockcandle")) return CANDLE;
            if (id.equals("thaumcraft:blockmetaldevice") && meta >= 7 && meta <= 9) return ARCANE_LAMP;
            if (id.equals("thaumcraft:blockcrystal")) return THAUM_WAND;
            if (id.equals("thaumcraft:wandcasting") || id.equals("thaumcraft:focusfire")) return THAUM_WAND;
            return null;
        }

        // Botania
        if (id.startsWith("botania:")) {
            return switch (id) {
                case "botania:firerod", "botania:smeltrod", "botania:blazeblock" -> BOTANIA_FIRE;
                case "botania:pylon", "botania:shinyflower", "botania:sealamp",
                        "botania:managlass", "botania:starsword", "botania:manatablet" -> BOTANIA_MANA;
                default -> null;
            };
        }

        // Draconic Evolution
        if (id.startsWith("draconicevolution:")) {
            return switch (id) {
                case "draconicevolution:wyverncore" -> WYVERN_CORE;
                case "draconicevolution:chaoticcore", "draconicevolution:chaosshard",
                        "draconicevolution:chaosfragment" -> CHAOTIC_CORE;
                case "draconicevolution:draconiccore", "draconicevolution:awakenedcore",
                        "draconicevolution:dragonheart", "draconicevolution:draconicdistructionstaff",
                        "draconicevolution:sunfocus", "draconicevolution:safetyflame" -> DRACONIC_CORE;
                default -> null;
            };
        }

        // Twilight Forest
        if (id.startsWith("twilightforest:")) {
            return switch (id) {
                case "twilightforest:tile.tffirefly", "twilightforest:tile.tffireflyjar",
                        "twilightforest:tile.tfmoonworm", "twilightforest:moonwormqueen" -> FIREFLY;
                case "twilightforest:item.torchberries", "twilightforest:lampofcinders" -> TORCHBERRY;
                default -> null;
            };
        }

        return null;
    }

    /** Returns true if a mod item is an open-flame torch/candle/nitor that douses underwater. */
    public static boolean isModOpenFlame(String registryName, int meta) {
        HeldLightProfile profile = lookup(registryName, meta);
        return profile != null && profile.openFlame();
    }
}
