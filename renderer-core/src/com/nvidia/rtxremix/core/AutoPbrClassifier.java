/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Map;

/**
 * Heuristic AutoPBR material classifier and procedural normal/roughness/metallic
 * generator for Minecraft and GTNH sprites lacking authored LabPBR sidecars.
 *
 * <p>Combines upstream NVIDIA Community Edition {@code AutoPbr} vanilla rules with
 * GregTech / AE2 / Chisel / Ztones / industrial mod material heuristics and per-texel
 * ore-vein glint detection. Authored LabPBR {@code _n} / {@code _s} maps always take
 * precedence on a per-channel basis.
 */
public final class AutoPbrClassifier {
    public record Surface(float roughness, boolean metal, float normalStrength,
            float roughnessVariation, boolean oreVein) {
        public Surface(float roughness, boolean metal, float normalStrength, float roughnessVariation) {
            this(roughness, metal, normalStrength, roughnessVariation, false);
        }
    }

    /**
     * Heuristic subsurface scattering profile for sprites lacking authored LabPBR SSS maps.
     *
     * @param thickness       normalized thickness byte [0..1] (lower = more translucent)
     * @param fallbackTintRgb sRGB 0xRRGGBB scattering color used when the sprite is grayscale
     *                        (e.g. biome-tinted vanilla leaves/grass)
     * @param useSpriteColor  true to derive scattering color from non-grayscale sprite RGB
     * @param warmBoost       extra warm golden-green lift for backlit sunlit foliage
     */
    public record SubsurfaceProfile(float thickness, int fallbackTintRgb, boolean useSpriteColor, float warmBoost) {}

    private static final SubsurfaceProfile SSS_FOLIAGE = new SubsurfaceProfile(0.42f, 0x72C442, true, 0.22f);
    private static final SubsurfaceProfile SSS_CROP_FLOWER = new SubsurfaceProfile(0.44f, 0x9AD448, true, 0.20f);
    private static final SubsurfaceProfile SSS_SNOW = new SubsurfaceProfile(0.56f, 0xD4ECFF, false, 0.0f);
    private static final SubsurfaceProfile SSS_HONEY = new SubsurfaceProfile(0.48f, 0xFFB82E, false, 0.12f);
    private static final SubsurfaceProfile SSS_SLIME = new SubsurfaceProfile(0.46f, 0x62EB52, false, 0.08f);
    private static final SubsurfaceProfile SSS_WAX_MUSHROOM = new SubsurfaceProfile(0.52f, 0xE6D8B8, true, 0.10f);
    private static final SubsurfaceProfile SSS_AMETHYST = new SubsurfaceProfile(0.40f, 0xB86BFF, true, 0.15f);
    private static final SubsurfaceProfile SSS_SHROOMLIGHT = new SubsurfaceProfile(0.46f, 0xFFAE38, true, 0.16f);

    private static final Surface ITEM = new Surface(0.70f, false, 0.55f, 0.08f);
    private static final Surface GOLD = new Surface(0.16f, true, 0.35f, 0.08f);
    private static final Surface IRON = new Surface(0.16f, true, 0.15f, 0.04f);
    private static final Surface PRECIOUS_METAL = new Surface(0.18f, true, 0.35f, 0.08f);
    private static final Surface BRUSHED_ALLOY = new Surface(0.22f, true, 0.42f, 0.08f);
    private static final Surface COIL_METAL = new Surface(0.24f, true, 0.50f, 0.10f);
    private static final Surface INDUSTRIAL_METAL = new Surface(0.28f, true, 0.55f, 0.10f);
    private static final Surface CIRCUIT_BOARD = new Surface(0.32f, false, 0.65f, 0.10f);
    private static final Surface CERAMIC_TILE = new Surface(0.34f, false, 0.40f, 0.06f);
    private static final Surface DARK_STONE = new Surface(0.58f, false, 1.15f, 0.10f);
    private static final Surface COPPER = new Surface(0.28f, true, 0.40f, 0.10f);
    private static final Surface TARNISHED_COPPER = new Surface(0.45f, true, 0.60f, 0.12f);
    private static final Surface PATINA = new Surface(0.72f, false, 1.00f, 0.10f);
    private static final Surface IRONWORK = new Surface(0.35f, true, 0.60f, 0.10f);
    private static final Surface RAW_METAL = new Surface(0.55f, true, 1.40f, 0.12f);
    private static final Surface GEM = new Surface(0.08f, false, 0.30f, 0.04f);
    private static final Surface CRYSTAL = new Surface(0.14f, false, 0.35f, 0.05f);
    private static final Surface GLOSSY = new Surface(0.20f, false, 0.40f, 0.06f);
    private static final Surface QUARTZ = new Surface(0.30f, false, 0.60f, 0.06f);
    private static final Surface POLISHED = new Surface(0.36f, false, 0.60f, 0.08f);
    private static final Surface CONCRETE = new Surface(0.45f, false, 0.60f, 0.06f);
    private static final Surface SMOOTH = new Surface(0.48f, false, 0.80f, 0.08f);
    private static final Surface LAB_TILE = new Surface(0.38f, false, 0.45f, 0.06f);
    private static final Surface WOOD = new Surface(0.70f, false, 1.40f, 0.12f);
    private static final Surface FOLIAGE = new Surface(0.80f, false, 0.80f, 0.10f);
    private static final Surface NATURAL = new Surface(0.82f, false, 1.40f, 0.12f);
    private static final Surface ORE = new Surface(0.82f, false, 1.45f, 0.10f, true);
    private static final Surface LOOSE = new Surface(0.92f, false, 1.60f, 0.06f);
    private static final Surface SOFT = new Surface(0.95f, false, 1.00f, 0.04f);

    private static final Map<String, Surface> EXACT = Map.ofEntries(
            Map.entry("gold_block", GOLD),
            Map.entry("iron_block", IRON),
            Map.entry("netherite_block", new Surface(0.30f, true, 0.40f, 0.10f)),
            Map.entry("raw_iron_block", RAW_METAL),
            Map.entry("raw_gold_block", RAW_METAL),
            Map.entry("raw_copper_block", RAW_METAL),
            Map.entry("diamond_block", new Surface(0.06f, false, 0.30f, 0.04f)),
            Map.entry("emerald_block", GEM),
            Map.entry("lapis_block", new Surface(0.25f, false, 0.50f, 0.06f)),
            Map.entry("amethyst_block", GEM),
            Map.entry("budding_amethyst", GEM),
            Map.entry("amethyst_cluster", GEM),
            Map.entry("large_amethyst_bud", GEM),
            Map.entry("medium_amethyst_bud", GEM),
            Map.entry("small_amethyst_bud", GEM),
            Map.entry("end_rod", GLOSSY),
            Map.entry("honey_block_side", GLOSSY),
            Map.entry("slime_block", GLOSSY),
            Map.entry("redstone_block", new Surface(0.30f, false, 0.60f, 0.08f)),
            Map.entry("ice", new Surface(0.05f, false, 0.20f, 0.03f)),
            Map.entry("ice_packed", new Surface(0.12f, false, 0.30f, 0.04f)),
            Map.entry("packed_ice", new Surface(0.12f, false, 0.30f, 0.04f)),
            Map.entry("blue_ice", new Surface(0.08f, false, 0.25f, 0.03f)),
            Map.entry("obsidian", new Surface(0.12f, false, 0.40f, 0.05f)),
            Map.entry("crying_obsidian", new Surface(0.12f, false, 0.40f, 0.05f)),
            Map.entry("smooth_stone", SMOOTH),
            Map.entry("stone_slab_side", SMOOTH),
            Map.entry("stone_slab_top", SMOOTH),
            Map.entry("calcite", new Surface(0.55f, false, 1.00f, 0.08f)),
            Map.entry("iron_bars", IRONWORK),
            Map.entry("chain", IRONWORK),
            Map.entry("iron_trapdoor", IRONWORK),
            Map.entry("lightning_rod", COPPER));

    private AutoPbrClassifier() {}

    /**
     * Classifies a block atlas sprite by domain and path, returning {@code null}
     * for excluded special surfaces (water, lava, fire, portals, glass, missingno).
     */
    public static Surface classify(String domain, String path) {
        if (path == null || path.isEmpty()) return null;
        String dom = domain == null ? "minecraft" : domain.toLowerCase(Locale.ROOT);
        String p = path.toLowerCase(Locale.ROOT);
        if (p.equals("missingno") || p.contains("water") || p.contains("lava")
                || p.contains("fire") || p.contains("portal") || p.contains("beacon")
                || p.contains("glass") || p.endsWith("_glow") || p.contains("overlay")) {
            return null;
        }
        String leaf = p;
        int slash = p.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < p.length()) leaf = p.substring(slash + 1);

        Surface exact = EXACT.get(leaf);
        if (exact != null) return exact;

        if (leaf.startsWith("iron_door")) return IRONWORK;

        // Classify foliage/leaves before metal/gem/industrial rules so modded leaves like
        // silverbell_leaves, leaves_gold_fancy, or miscutils:trees/leaves/* stay rough foliage
        // (while excluding metallic steeleaf blocks and gregtech materialicons/LEAF/*).
        if (isFoliagePath(dom, p, leaf)) return FOLIAGE;

        // Copper oxidation tiers (Et Futurum / vanilla / mods)
        if (p.contains("copper")) {
            if (p.contains("oxidized") || p.contains("weathered")) return PATINA;
            if (p.contains("exposed")) return TARNISHED_COPPER;
            if (isOrePath(p, leaf)) return ORE;
            return COPPER;
        }

        // Ores (vanilla + GregTech + modded) -> rock host + metallic/gem vein glint
        if (isOrePath(p, leaf)) return ORE;

        // Industrial / GregTech / AE2 / tech mod surfaces (upgraded for GTNH 2.9.3 factory materials)
        if (isIndustrialDomain(dom)) {
            if (containsAny(p, "gold", "silver", "chrome", "stainless", "platinum", "iridium", "osmium",
                    "rhodium", "americium", "neutronium", "infinity", "electrum", "draconium", "awakened")) {
                return PRECIOUS_METAL;
            }
            if (containsAny(p, "titanium", "tungstensteel", "naquadah", "tritanium",
                    "hsse", "hsss", "hssg", "osmiridium", "duranium", "trinium", "manyullyn")) {
                return BRUSHED_ALLOY;
            }
            if (containsAny(p, "bronze", "brass", "coil", "kanthal", "nichrome", "cupronickel", "red_alloy")) {
                return COIL_METAL;
            }
            if (containsAny(p, "certus", "fluix", "crystal", "quantum", "amethyst", "tanzanite", "olivine")) {
                return CRYSTAL;
            }
            if (containsAny(p, "circuit", "board", "chip", "wafer", "solar", "screen", "monitor")) {
                return CIRCUIT_BOARD;
            }
            if (containsAny(p, "ceramic", "porcelain", "firebrick", "cleanroom", "plascrete")) {
                return CERAMIC_TILE;
            }
            if (containsAny(p, "granite", "basalt", "komatiite", "migmatite", "abyssal", "quarried")) {
                return DARK_STONE;
            }
            if (containsAny(p, "casing", "machine", "hull", "hatch", "muffler", "dynamo", "maintenance",
                    "bus", "turbine", "gearbox", "pipe", "wire", "cable", "frame", "metal", "alloy",
                    "plating", "steel", "iron", "tungsten", "alumin", "invar", "nickel", "cobalt",
                    "tin", "lead", "zinc", "vent", "grate", "controller", "drive", "energycell")) {
                return INDUSTRIAL_METAL;
            }
        }

        // Magic & Tinkers mod metals/stones (Thaumcraft, Botania, TConstruct, Blood Magic)
        if (containsAny(p, "terrasteel", "elementium", "manasteel", "thaumium", "voidmetal", "ardite", "alumite")) {
            return BRUSHED_ALLOY;
        }
        if (containsAny(p, "livingrock", "arcane_stone", "seared", "holystone", "bloodstone")) {
            return POLISHED;
        }
        if (containsAny(p, "livingwood", "dreamwood", "greatwood", "silverwood")) {
            return WOOD;
        }

        // Chisel / Ztones architectural & metallic blocks
        if ("chisel".equals(dom) || "ztones".equals(dom)) {
            if (containsAny(p, "factory", "tyrian", "technical", "metal", "iron", "steel", "copper", "gold")) {
                return INDUSTRIAL_METAL;
            }
            if (containsAny(p, "laboratory", "futura", "marble", "limestone", "korp", "bitt", "iszm", "lair", "porcelain")) {
                return LAB_TILE;
            }
            if (containsAny(p, "basalt", "obsidian", "voidstone", "grimstone")) {
                return DARK_STONE;
            }
        }

        // General pattern rules (aligned with CE AutoPbr)
        if (containsAny(leaf, "anvil", "cauldron", "hopper")) return IRONWORK;
        if (containsAny(p, "diamond", "emerald", "ruby", "sapphire", "amethyst", "peridot", "topaz", "gem")) {
            return GEM;
        }
        if (containsAny(p, "gold_block", "silver_block", "platinum_block", "chrome_block", "iridium_block")) {
            return PRECIOUS_METAL;
        }
        if (containsAny(p, "steel_block", "iron_block", "titanium_block", "tungsten_block",
                "aluminium_block", "aluminum_block", "bronze_block", "brass_block", "invar_block",
                "tin_block", "lead_block", "nickel_block", "metal_block")) {
            return INDUSTRIAL_METAL;
        }
        if (leaf.endsWith("_glazed_terracotta")) return GLOSSY;
        if (leaf.startsWith("quartz") || leaf.startsWith("smooth_quartz") || leaf.startsWith("chiseled_quartz")) {
            return QUARTZ;
        }
        if (leaf.startsWith("polished_") || p.contains("marble")) return POLISHED;
        if (leaf.endsWith("_concrete")) return CONCRETE;
        if (leaf.startsWith("prismarine") || leaf.startsWith("dark_prismarine")) return SMOOTH;
        if (containsAny(p, "grass", "fern", "vine", "sapling", "tallgrass", "bush")) return FOLIAGE;
        if (containsAny(p, "planks", "log_", "_log", "wood", "stem", "hyphae", "bark")) return WOOD;
        if (containsAny(p, "sand", "gravel", "dirt", "mud", "soul_soil", "powder", "clay", "mycelium", "podzol")) {
            return LOOSE;
        }
        if (containsAny(p, "wool", "carpet", "snow", "bed_", "hay_")) return SOFT;

        return NATURAL;
    }

    /**
     * Synthesizes octahedral {@code RG8_UNORM} normal pixels for a single sprite region
     * using luminance central differences clamped to the sprite bounds.
     */
    public static void writeNormalOth(Surface surface, ByteBuffer normalOut, int pbrWidth,
            int left, int top, int right, int bottom,
            ByteBuffer albedo, int atlasWidth, int atlasHeight,
            int originX, int originY, int endX, int endY) {
        int pbrHeight = normalOut.capacity() / (pbrWidth * 2);
        float strength = surface.normalStrength();
        byte[] rg = new byte[2];
        for (int y = top; y < bottom; y++) {
            int sourceY = Math.max(originY, Math.min(endY - 1, y * atlasHeight / pbrHeight));
            int upY = Math.max(originY, sourceY - 1);
            int downY = Math.min(endY - 1, sourceY + 1);
            int dstRow = y * pbrWidth;
            for (int x = left; x < right; x++) {
                int sourceX = Math.max(originX, Math.min(endX - 1, x * atlasWidth / pbrWidth));
                int offset = (sourceY * atlasWidth + sourceX) * 4;
                int dst = (dstRow + x) * 2;
                if (Byte.toUnsignedInt(albedo.get(offset + 3)) < 128) {
                    normalOut.put(dst, OctahedralNormal.FLAT_BYTE);
                    normalOut.put(dst + 1, OctahedralNormal.FLAT_BYTE);
                    continue;
                }
                int leftX = Math.max(originX, sourceX - 1);
                int rightX = Math.min(endX - 1, sourceX + 1);
                float base = luma(albedo, offset);
                float hL = opaqueLuma(albedo, (sourceY * atlasWidth + leftX) * 4, base);
                float hR = opaqueLuma(albedo, (sourceY * atlasWidth + rightX) * 4, base);
                float hU = opaqueLuma(albedo, (upY * atlasWidth + sourceX) * 4, base);
                float hD = opaqueLuma(albedo, (downY * atlasWidth + sourceX) * 4, base);
                float nx = -(hR - hL) * strength;
                float ny = (hD - hU) * strength;
                OctahedralNormal.encode(nx, ny, 1.0f, rg, 0);
                normalOut.put(dst, rg[0]);
                normalOut.put(dst + 1, rg[1]);
            }
        }
    }

    /**
     * Synthesizes {@code R8_UNORM} roughness and metallic pixels for a single sprite region,
     * including luminance-driven micro-roughness variation and per-texel ore-vein glint.
     */
    public static void writeMaterial(Surface surface, ByteBuffer roughnessOut, ByteBuffer metallicOut,
            int pbrWidth, int left, int top, int right, int bottom,
            ByteBuffer albedo, int atlasWidth, int atlasHeight,
            int originX, int originY, int endX, int endY) {
        int pbrHeight = roughnessOut.capacity() / pbrWidth;
        float sumLuma = 0f;
        int opaqueCount = 0;
        for (int ay = originY; ay < endY; ay++) {
            int row = ay * atlasWidth;
            for (int ax = originX; ax < endX; ax++) {
                int off = (row + ax) * 4;
                if (Byte.toUnsignedInt(albedo.get(off + 3)) >= 128) {
                    sumLuma += luma(albedo, off);
                    opaqueCount++;
                }
            }
        }
        float meanLuma = opaqueCount > 0 ? sumLuma / opaqueCount : 0.5f;
        float baseRough = surface.roughness();
        float variation = surface.roughnessVariation();
        byte baseMetal = surface.metal() ? (byte) 255 : (byte) 0;
        boolean oreVein = surface.oreVein();

        for (int y = top; y < bottom; y++) {
            int sourceY = Math.max(originY, Math.min(endY - 1, y * atlasHeight / pbrHeight));
            int dstRow = y * pbrWidth;
            for (int x = left; x < right; x++) {
                int sourceX = Math.max(originX, Math.min(endX - 1, x * atlasWidth / pbrWidth));
                int off = (sourceY * atlasWidth + sourceX) * 4;
                int dst = dstRow + x;
                int r = Byte.toUnsignedInt(albedo.get(off));
                int g = Byte.toUnsignedInt(albedo.get(off + 1));
                int b = Byte.toUnsignedInt(albedo.get(off + 2));
                float lum = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255.0f;

                if (oreVein) {
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    float sat = maxC > 0 ? (maxC - minC) / (float) maxC : 0f;
                    boolean isVein = sat > 0.24f || (lum > meanLuma + 0.14f && maxC > 130);
                    if (isVein) {
                        roughnessOut.put(dst, (byte) Math.round(0.24f * 255.0f));
                        metallicOut.put(dst, sat > 0.35f && maxC > 160 ? (byte) 0 : (byte) 255);
                        continue;
                    }
                }

                float rough = baseRough + variation * (meanLuma - lum) * 2.0f;
                rough = Math.max(0.02f, Math.min(1.0f, rough));
                roughnessOut.put(dst, (byte) Math.round(rough * 255.0f));
                metallicOut.put(dst, baseMetal);
            }
        }
    }

    private static boolean isFoliagePath(String dom, String fullPath, String leaf) {
        if ("gregtech".equals(dom) || fullPath.contains("steeleaf")) return false;
        if (fullPath.contains("leaves") || leaf.endsWith("leaves") || leaf.endsWith("_leaf")) {
            return !isOrePath(fullPath, leaf);
        }
        return false;
    }

    private static boolean isOrePath(String fullPath, String leaf) {
        if (!fullPath.contains("ore")) return false;
        if (containsAny(fullPath, "storage", "door", "floor", "core", "store", "spore", "forest", "more", "before", "ignore")) {
            return false;
        }
        return leaf.startsWith("ore") || leaf.endsWith("_ore") || leaf.contains("_ore_")
                || fullPath.contains("/ore") || fullPath.contains("ores/");
    }

    private static boolean isIndustrialDomain(String dom) {
        return dom.equals("gregtech") || dom.startsWith("gtnh") || dom.equals("ic2")
                || dom.equals("appliedenergistics2") || dom.equals("railcraft")
                || dom.equals("enderio") || dom.startsWith("galacticraft")
                || dom.equals("bartworks") || dom.equals("goodgenerator")
                || dom.equals("tectech") || dom.equals("kekztech")
                || dom.equals("miscutils") || dom.equals("gregicality")
                || dom.equals("gtswn") || dom.equals("opencomputers")
                || dom.equals("draconicevolution") || dom.equals("tconstruct");
    }

    /**
     * Classifies whether a block sprite should receive procedural AutoPBR subsurface scattering
     * when no authored LabPBR {@code _s}/{@code _sss} map exists.
     */
    public static SubsurfaceProfile classifySubsurface(String domain, String path) {
        if (path == null || path.isEmpty()) return null;
        String dom = domain == null ? "minecraft" : domain.toLowerCase(Locale.ROOT);
        String p = path.toLowerCase(Locale.ROOT);
        if (p.equals("missingno") || p.contains("water") || p.contains("lava")
                || p.contains("fire") || p.contains("portal") || p.contains("glass")
                || p.contains("overlay") || p.contains("ore")) {
            return null;
        }
        String leaf = p;
        int slash = p.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < p.length()) leaf = p.substring(slash + 1);

        // Grass cards are grayscale, tinted per vertex by the biome. The thin-opaque
        // cache samples a separate, untinted transmission texture at distance. Never
        // replace the biome with a constant yellow-green scattering lobe. An authored
        // _s/_sss profile is selected before this procedural fallback.
        if (dom.equals("minecraft") && switch (leaf) {
            case "tallgrass", "short_grass", "fern",
                    "double_plant_grass_bottom", "double_plant_grass_top",
                    "double_plant_fern_bottom", "double_plant_fern_top",
                    "tall_grass_bottom", "tall_grass_top", "large_fern_bottom", "large_fern_top" -> true;
            default -> false;
        }) return null;
        if (isFoliagePath(dom, p, leaf)) return SSS_FOLIAGE;
        if (containsAny(p, "tallgrass", "fern", "vine", "sapling", "double_plant", "reeds", "sugar_cane",
                "lilypad", "waterlily", "bush", "clover", "moss", "foliage")) {
            return SSS_FOLIAGE;
        }
        if (containsAny(p, "wheat", "carrots", "potatoes", "nether_wart", "flower", "rose", "tulip",
                "orchid", "daisy", "poppy", "dandelion", "petal", "crop", "berry", "plant")) {
            return SSS_CROP_FLOWER;
        }
        if (leaf.equals("snow") || leaf.startsWith("snow_") || leaf.endsWith("_snow")) {
            return SSS_SNOW;
        }
        if (p.contains("honey") && !p.contains("comb_empty")) return SSS_HONEY;
        if (p.contains("slime") && !p.contains("ore")) return SSS_SLIME;
        if (p.contains("amethyst")) return SSS_AMETHYST;
        if (p.contains("shroomlight")) return SSS_SHROOMLIGHT;
        if (containsAny(p, "mushroom", "wax", "candles", "coral")) return SSS_WAX_MUSHROOM;
        return null;
    }

    /**
     * Writes procedural RGBA8 {@code sssThickness} and {@code sssAlbedo} pixels for a sprite.
     * Grayscale biome-tinted foliage sprites automatically receive warm sunlit foliage green in
     * {@code sssAlbedo} so backlit canopies glow naturally instead of transmitting untinted grey.
     */
    public static void writeAutoSubsurface(SubsurfaceProfile profile, ByteBuffer thicknessOut, ByteBuffer sssAlbedoOut,
            int pbrWidth, int left, int top, int right, int bottom,
            ByteBuffer albedo, int atlasWidth, int atlasHeight,
            int originX, int originY, int endX, int endY) {
        if (profile == null || thicknessOut == null || sssAlbedoOut == null) return;
        int pbrHeight = thicknessOut.capacity() / (pbrWidth * 4);
        int thickByte = Math.max(16, Math.min(245, Math.round(profile.thickness() * 255.0f)));
        int fbR = (profile.fallbackTintRgb() >>> 16) & 0xFF;
        int fbG = (profile.fallbackTintRgb() >>> 8) & 0xFF;
        int fbB = profile.fallbackTintRgb() & 0xFF;

        // Detect whether the sprite is grayscale (biome-tinted vanilla/mod leaves/grass).
        boolean spriteGrayscale = true;
        if (profile.useSpriteColor()) {
            int chromaSum = 0;
            int samples = 0;
            for (int ay = originY; ay < endY; ay++) {
                int row = ay * atlasWidth;
                for (int ax = originX; ax < endX; ax++) {
                    int off = (row + ax) * 4;
                    if (Byte.toUnsignedInt(albedo.get(off + 3)) < 128) continue;
                    int r = Byte.toUnsignedInt(albedo.get(off));
                    int g = Byte.toUnsignedInt(albedo.get(off + 1));
                    int b = Byte.toUnsignedInt(albedo.get(off + 2));
                    chromaSum += Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                    samples++;
                }
            }
            spriteGrayscale = samples == 0 || (chromaSum / (float) samples) < 14.0f;
        }

        float warm = profile.warmBoost();
        for (int y = top; y < bottom; y++) {
            int sourceY = Math.max(originY, Math.min(endY - 1, y * atlasHeight / pbrHeight));
            int dstRow = y * pbrWidth;
            for (int x = left; x < right; x++) {
                int sourceX = Math.max(originX, Math.min(endX - 1, x * atlasWidth / pbrWidth));
                int off = (sourceY * atlasWidth + sourceX) * 4;
                int dst = (dstRow + x) * 4;
                if (Byte.toUnsignedInt(albedo.get(off + 3)) < 24) {
                    thicknessOut.putInt(dst, 0);
                    sssAlbedoOut.putInt(dst, 0);
                    continue;
                }
                int r = Byte.toUnsignedInt(albedo.get(off));
                int g = Byte.toUnsignedInt(albedo.get(off + 1));
                int b = Byte.toUnsignedInt(albedo.get(off + 2));
                int sr, sg, sb;
                if (!profile.useSpriteColor() || spriteGrayscale) {
                    float lum = Math.max(0.35f, Math.min(1.15f, (0.299f * r + 0.587f * g + 0.114f * b) / 190.0f));
                    sr = Math.min(255, Math.round(fbR * lum));
                    sg = Math.min(255, Math.round(fbG * lum));
                    sb = Math.min(255, Math.round(fbB * lum));
                } else {
                    sr = Math.min(255, Math.round(r * (1.0f + warm * 0.7f)));
                    sg = Math.min(255, Math.round(g * (1.0f + warm)));
                    sb = Math.min(255, Math.round(b * (1.0f - warm * 0.2f)));
                }
                thicknessOut.put(dst, (byte) thickByte);
                thicknessOut.put(dst + 1, (byte) thickByte);
                thicknessOut.put(dst + 2, (byte) thickByte);
                thicknessOut.put(dst + 3, (byte) 0xFF);
                sssAlbedoOut.put(dst, (byte) sr);
                sssAlbedoOut.put(dst + 1, (byte) sg);
                sssAlbedoOut.put(dst + 2, (byte) sb);
                sssAlbedoOut.put(dst + 3, (byte) 0xFF);
            }
        }
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }

    private static float opaqueLuma(ByteBuffer rgba, int offset, float fallback) {
        return Byte.toUnsignedInt(rgba.get(offset + 3)) < 128 ? fallback : luma(rgba, offset);
    }

    private static float luma(ByteBuffer rgba, int offset) {
        return (0.2126f * Byte.toUnsignedInt(rgba.get(offset))
                + 0.7152f * Byte.toUnsignedInt(rgba.get(offset + 1))
                + 0.0722f * Byte.toUnsignedInt(rgba.get(offset + 2))) / 255.0f;
    }

    /** Synthesizes live octahedral {@code RG8_UNORM} normals from an animated sprite's ARGB frame. */
    public static void writeNormalOthFromArgb(Surface surface, int[] argb, int srcW, int srcH,
            int dstW, int dstH, ByteBuffer normalOut) {
        float strength = surface.normalStrength();
        byte[] rg = new byte[2];
        for (int y = 0; y < dstH; y++) {
            int sy = Math.min(srcH - 1, y * srcH / dstH);
            int upY = Math.max(0, sy - 1);
            int downY = Math.min(srcH - 1, sy + 1);
            for (int x = 0; x < dstW; x++) {
                int sx = Math.min(srcW - 1, x * srcW / dstW);
                int px = argb[sy * srcW + sx];
                if ((px >>> 24) < 128) {
                    normalOut.put(OctahedralNormal.FLAT_BYTE).put(OctahedralNormal.FLAT_BYTE);
                    continue;
                }
                int lx = Math.max(0, sx - 1);
                int rx = Math.min(srcW - 1, sx + 1);
                float base = argbLuma(px);
                float hL = opaqueArgbLuma(argb[sy * srcW + lx], base);
                float hR = opaqueArgbLuma(argb[sy * srcW + rx], base);
                float hU = opaqueArgbLuma(argb[upY * srcW + sx], base);
                float hD = opaqueArgbLuma(argb[downY * srcW + sx], base);
                OctahedralNormal.encode(-(hR - hL) * strength, (hD - hU) * strength, 1.0f, rg, 0);
                normalOut.put(rg[0]).put(rg[1]);
            }
        }
        normalOut.flip();
    }

    /** Synthesizes live {@code R8_UNORM} roughness and metallic patches from an animated ARGB frame. */
    public static void writeMaterialFromArgb(Surface surface, int[] argb, int srcW, int srcH,
            int dstW, int dstH, ByteBuffer roughnessOut, ByteBuffer metallicOut) {
        float sumLuma = 0f;
        int opaqueCount = 0;
        for (int i = 0, n = srcW * srcH; i < n; i++) {
            if ((argb[i] >>> 24) >= 128) {
                sumLuma += argbLuma(argb[i]);
                opaqueCount++;
            }
        }
        float meanLuma = opaqueCount > 0 ? sumLuma / opaqueCount : 0.5f;
        float baseRough = surface.roughness();
        float variation = surface.roughnessVariation();
        byte baseMetal = surface.metal() ? (byte) 255 : (byte) 0;
        boolean oreVein = surface.oreVein();
        for (int y = 0; y < dstH; y++) {
            int sy = Math.min(srcH - 1, y * srcH / dstH);
            int srcRow = sy * srcW;
            for (int x = 0; x < dstW; x++) {
                int sx = Math.min(srcW - 1, x * srcW / dstW);
                int px = argb[srcRow + sx];
                int r = (px >>> 16) & 255;
                int g = (px >>> 8) & 255;
                int b = px & 255;
                float lum = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255.0f;
                if (oreVein) {
                    int maxC = Math.max(r, Math.max(g, b));
                    int minC = Math.min(r, Math.min(g, b));
                    float sat = maxC > 0 ? (maxC - minC) / (float) maxC : 0f;
                    if (sat > 0.24f || (lum > meanLuma + 0.14f && maxC > 130)) {
                        if (roughnessOut != null) roughnessOut.put((byte) Math.round(0.24f * 255.0f));
                        if (metallicOut != null) metallicOut.put(sat > 0.35f && maxC > 160 ? (byte) 0 : (byte) 255);
                        continue;
                    }
                }
                float rough = Math.max(0.02f, Math.min(1.0f, baseRough + variation * (meanLuma - lum) * 2.0f));
                if (roughnessOut != null) roughnessOut.put((byte) Math.round(rough * 255.0f));
                if (metallicOut != null) metallicOut.put(baseMetal);
            }
        }
        if (roughnessOut != null) roughnessOut.flip();
        if (metallicOut != null) metallicOut.flip();
    }

    /** Item icons include separate GT tool heads and handles, often tinted at draw time. */
    public static Surface classifyItem(String domain, String path) {
        if (path == null || path.isEmpty()) return null;
        String p = path.toLowerCase(Locale.ROOT);
        String leaf = p.substring(p.lastIndexOf('/') + 1);
        if (leaf.endsWith("_overlay") || leaf.endsWith("_glow") || leaf.equals("missingno")) return null;
        if (containsAny(leaf, "wood", "stick", "leather") || leaf.startsWith("handle_")
                || leaf.endsWith("_handle")) return WOOD;
        if (containsAny(p, "diamond", "emerald", "ruby", "sapphire")) return GEM;
        if (containsAny(p, "golden_", "gold_", "_gold", "platinum")) return GOLD;
        if (containsAny(p, "stone_", "flint", "obsidian", "bone_")) return ITEM;
        if (containsAny(leaf, "ingot", "nugget", "wrench", "screwdriver", "toolhead", "hammer",
                "iron_", "steel_", "shears", "bucket", "minecart", "chainmail", "anvil")
                || p.startsWith("materialicons/metallic/")) return INDUSTRIAL_METAL;
        Surface known = classify(domain, path);
        return known == null ? ITEM : known;
    }

    private static float opaqueArgbLuma(int px, float fallback) {
        return (px >>> 24) < 128 ? fallback : argbLuma(px);
    }

    private static float argbLuma(int px) {
        return (0.2126f * ((px >>> 16) & 255)
                + 0.7152f * ((px >>> 8) & 255)
                + 0.0722f * (px & 255)) / 255.0f;
    }
}
