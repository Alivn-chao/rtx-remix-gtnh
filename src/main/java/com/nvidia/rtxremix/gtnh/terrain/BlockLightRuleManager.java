/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoCylinderEXT;
import com.nvidia.rtxremix.LightInfoDiskEXT;
import com.nvidia.rtxremix.LightInfoLightShaping;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.core.BlockLightRuleSpec;
import com.nvidia.rtxremix.core.light.LightPowerPolicy;
import com.nvidia.rtxremix.core.light.LightShape;
import com.nvidia.rtxremix.core.BlockLightRuleSpec.BlockMatcher;
import com.nvidia.rtxremix.core.BlockLightRuleSpec.LightEntry;
import com.nvidia.rtxremix.core.BlockLightRuleSpec.PositionType;
import com.nvidia.rtxremix.core.BlockLightRuleSpec.Rule;
import com.nvidia.rtxremix.core.BlockLightRuleSpec.VecSpec;
import com.nvidia.rtxremix.core.BlockLightRuleSpec.VectorRef;
import net.minecraft.block.Block;
import net.minecraft.block.BlockFurnace;
import net.minecraft.block.BlockTorch;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.common.util.ForgeDirection;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * External JSON block light rule manager ({@code config/rtxremixgtnh/block_lights/*.json})
 * supporting sphere, cylinder, rect, and disk RTX lights with optional cone shaping and
 * hot reload via {@code /rtxremix lights reload}.
 */
public final class BlockLightRuleManager {
    private static final String EXAMPLE_CONTENT = """
            // Example custom RTX block light rule (rename to .json and run /rtxremix lights reload).
            // Supported shapes: "sphere", "cylinder", "rect", "disk".
            {
              "blocks": ["minecraft:redstone_lamp", "gregtech:gt.blockcasings4@1"],
              "lights": [
                {
                  "type": "sphere",
                  "position": { "type": "centroid" },
                  "color": [1.0, 0.72, 0.35],
                  "intensity": 280.0,
                  "radius": 0.22,
                  "volumetricRadianceScale": 0.5,
                  "category": "decorative"
                }
              ]
            }
            """;

    private static volatile Catalog activeCatalog = Catalog.EMPTY;
    private static volatile Path rulesDirectory;
    private static final AtomicLong GENERATION = new AtomicLong(1L);

    private BlockLightRuleManager() {}

    public static synchronized int load(Path gameDirectory) {
        if (gameDirectory == null) return 0;
        Path dir = gameDirectory.resolve("config/rtxremixgtnh/block_lights");
        rulesDirectory = dir;
        ensureExampleFile(dir);
        return reload();
    }

    public static synchronized int reload() {
        Path dir = rulesDirectory;
        if (dir == null) return 0;
        var logger = LogManager.getLogger("RTXRemixGTNH");
        List<Rule> parsed = BlockLightRuleSpec.loadDirectory(dir,
                (file, msg) -> logger.warn("Skipping invalid RTX block light rule {}: {}", file, msg));
        Map<Block, List<CompiledRule>> byBlock = new IdentityHashMap<>();
        int boundRules = 0;
        for (Rule rule : parsed) {
            boolean matchedAny = false;
            for (BlockMatcher matcher : rule.blocks()) {
                Block block = Block.blockRegistry == null ? null : Block.getBlockFromName(matcher.blockId());
                if (block == null) continue;
                byBlock.computeIfAbsent(block, ignored -> new ArrayList<>(2))
                        .add(new CompiledRule(rule, matcher));
                matchedAny = true;
            }
            if (matchedAny) boundRules++;
        }
        activeCatalog = new Catalog(byBlock, parsed.size(), boundRules);
        GENERATION.incrementAndGet();
        if (boundRules > 0) {
            logger.info("RTX Remix loaded {} custom block light rules ({} bound blocks) from {}.",
                    parsed.size(), boundRules, dir);
        }
        return boundRules;
    }

    public static long generation() {
        return GENERATION.get();
    }

    public static int ruleCount() {
        return activeCatalog.totalRules();
    }

    public static int boundRuleCount() {
        return activeCatalog.boundRules();
    }

    static boolean hasMatchingRules(Block block) {
        return block != null && activeCatalog.byBlock().containsKey(block);
    }

    static List<BlockLights.Source> resolve(Block block, int meta, IBlockAccess world,
            int x, int y, int z, AtlasMaterials atlas) {
        List<CompiledRule> candidates = activeCatalog.byBlock().get(block);
        if (candidates == null || candidates.isEmpty()) return List.of();
        ForgeDirection facing = inferFacing(block, meta);
        String facingName = facing == ForgeDirection.UNKNOWN ? null : facing.name().toLowerCase(Locale.ROOT);
        int lightLevel = Math.min(15, block.getLightValue(world, x, y, z));
        boolean lit = lightLevel > 0;
        List<BlockLights.Source> out = null;

        for (CompiledRule compiled : candidates) {
            if (!compiled.matcher().matchesMeta(meta)) continue;
            Rule rule = compiled.rule();
            if (!rule.condition().matches(meta, facingName, lit)) continue;
            BlockLightColor sampled = null;
            for (int idx = 0; idx < rule.lights().size(); idx++) {
                LightEntry entry = rule.lights().get(idx);
                BlockLightColor color;
                if (entry.hasColor()) {
                    color = new BlockLightColor(entry.colorR(), entry.colorG(), entry.colorB());
                } else {
                    if (sampled == null && atlas != null) sampled = atlas.lightColor(block, world, x, y, z);
                    color = sampled != null ? sampled : BlockLightColor.NEUTRAL;
                }
                double[] pos = resolvePosition(entry.position(), block, world, x, y, z, facing);
                var resolved = new ResolvedLight(entry, pos[0], pos[1], pos[2], facing,
                        color, Math.max(1, lightLevel), parseCategory(entry.category()));
                int slot = (rule.id().hashCode() * 31) ^ idx;
                if (out == null) out = new ArrayList<>(rule.lights().size());
                out.add(new BlockLights.Source(x, y, z, Math.max(1, lightLevel), BlockLights.Emitter.RULE,
                        0, block.isOpaqueCube(), null, color, slot, resolved));
            }
        }
        return out == null ? List.of() : out;
    }

    static EntityLights.Spectrum resolveItem(Block block, int meta, AtlasMaterials atlas) {
        List<CompiledRule> candidates = activeCatalog.byBlock().get(block);
        if (candidates == null || candidates.isEmpty()) return null;
        int level = Math.min(15, block.getLightValue());
        BlockLightColor bestColor = null;
        float bestRadiance = 0f;
        float bestRadius = 0.14f;
        for (CompiledRule compiled : candidates) {
            if (!compiled.matcher().matchesMeta(meta)) continue;
            for (LightEntry entry : compiled.rule().lights()) {
                float rad = entry.effectiveRadiance(Math.max(1, level));
                if (rad > bestRadiance) {
                    bestRadiance = rad;
                    bestRadius = Math.max(0.08f, Math.min(0.24f, entry.radius()));
                    bestColor = entry.hasColor()
                            ? new BlockLightColor(entry.colorR(), entry.colorG(), entry.colorB())
                            : (atlas != null ? atlas.lightColor(block, meta) : BlockLightColor.NEUTRAL);
                }
            }
        }
        if (bestRadiance <= 0f) return null;
        return new EntityLights.Spectrum(bestColor != null ? bestColor : BlockLightColor.NEUTRAL,
                bestRadius, bestRadiance);
    }

    private static double[] resolvePosition(BlockLightRuleSpec.PositionSpec pos, Block block,
            IBlockAccess world, int x, int y, int z, ForgeDirection facing) {
        if (pos.type() == PositionType.OFFSET) {
            return new double[]{x + pos.x(), y + pos.y(), z + pos.z()};
        }
        if (pos.type() == PositionType.FACING_OFFSET) {
            ForgeDirection opp = facing.getOpposite();
            return new double[]{
                    x + pos.x() + opp.offsetX * pos.scale(),
                    y + pos.y() + opp.offsetY * pos.scale(),
                    z + pos.z() + opp.offsetZ * pos.scale()
            };
        }
        // CENTROID
        try {
            block.setBlockBoundsBasedOnState(world, x, y, z);
            return new double[]{
                    x + 0.5 * (block.getBlockBoundsMinX() + block.getBlockBoundsMaxX()),
                    y + 0.5 * (block.getBlockBoundsMinY() + block.getBlockBoundsMaxY()),
                    z + 0.5 * (block.getBlockBoundsMinZ() + block.getBlockBoundsMaxZ())
            };
        } catch (RuntimeException ignored) {
            return new double[]{x + 0.5, y + 0.5, z + 0.5};
        }
    }

    private static ForgeDirection inferFacing(Block block, int meta) {
        if (block instanceof BlockTorch) {
            return switch (meta & 7) {
                case 1 -> ForgeDirection.EAST;
                case 2 -> ForgeDirection.WEST;
                case 3 -> ForgeDirection.SOUTH;
                case 4 -> ForgeDirection.NORTH;
                default -> ForgeDirection.UP;
            };
        }
        if (block instanceof BlockFurnace) {
            return switch (meta & 7) {
                case 2 -> ForgeDirection.NORTH;
                case 3 -> ForgeDirection.SOUTH;
                case 4 -> ForgeDirection.WEST;
                case 5 -> ForgeDirection.EAST;
                default -> ForgeDirection.NORTH;
            };
        }
        return switch (meta & 7) {
            case 2 -> ForgeDirection.NORTH;
            case 3 -> ForgeDirection.SOUTH;
            case 4 -> ForgeDirection.WEST;
            case 5 -> ForgeDirection.EAST;
            default -> ForgeDirection.UP;
        };
    }

    private static BlockLightIntensityControls.Category parseCategory(String name) {
        if (name == null) return BlockLightIntensityControls.Category.GENERIC;
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "torch" -> BlockLightIntensityControls.Category.TORCH;
            case "furnace" -> BlockLightIntensityControls.Category.FURNACE;
            case "lava" -> BlockLightIntensityControls.Category.LAVA;
            case "glowstone" -> BlockLightIntensityControls.Category.GLOWSTONE;
            case "decorative" -> BlockLightIntensityControls.Category.DECORATIVE;
            case "microblock" -> BlockLightIntensityControls.Category.MICROBLOCK;
            default -> BlockLightIntensityControls.Category.GENERIC;
        };
    }

    private static float[] resolveVec(VecSpec spec, ForgeDirection facing) {
        if (spec.ref() == VectorRef.LITERAL) return new float[]{spec.x(), spec.y(), spec.z()};
        ForgeDirection dir = facing == ForgeDirection.UNKNOWN ? ForgeDirection.UP : facing;
        if (spec.ref() == VectorRef.FACING_OPPOSITE) dir = dir.getOpposite();
        float x = dir.offsetX, y = dir.offsetY, z = dir.offsetZ;
        if (spec.ref() == VectorRef.FACING_AXIS) {
            x = Math.abs(x); y = Math.abs(y); z = Math.abs(z);
        }
        return (x == 0f && y == 0f && z == 0f) ? new float[]{0f, 1f, 0f} : new float[]{x, y, z};
    }

    private static void ensureExampleFile(Path dir) {
        try {
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
            }
            Path example = dir.resolve("_example.json.disabled");
            if (!Files.exists(example)) {
                Files.writeString(example, EXAMPLE_CONTENT, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {}
    }

    record ResolvedLight(LightEntry entry, double worldX, double worldY, double worldZ,
            ForgeDirection facing, BlockLightColor color, int lightLevel,
            BlockLightIntensityControls.Category category) {

        float power() {
            float rad = entry.effectiveRadiance(lightLevel);
            float r = color.red() * rad;
            float g = color.green() * rad;
            float b = color.blue() * rad;
            return switch (entry.shape()) {
                case SPHERE -> LightPowerPolicy.of(LightShape.SPHERE, entry.radius(), 0f, 0f, 0f, r, g, b);
                case CYLINDER -> LightPowerPolicy.of(LightShape.CYLINDER, entry.radius(), entry.axisLength(), 0f, 0f, r, g, b);
                case RECT -> LightPowerPolicy.of(LightShape.RECT, 0f, 0f, entry.xSize(), entry.ySize(), r, g, b);
                case DISK -> LightPowerPolicy.of(LightShape.DISK, 0f, 0f, entry.xSize(), entry.ySize(), r, g, b);
            };
        }

        LightInfo describe(int originX, int originZ) {
            float userScale = BlockLightIntensityControls.get(category);
            float rad = entry.effectiveRadiance(lightLevel) * userScale;
            float r = color.red() * rad;
            float g = color.green() * rad;
            float b = color.blue() * rad;
            float px = (float) (worldX - originX);
            float py = (float) worldY;
            float pz = (float) (worldZ - originZ);
            LightInfoLightShaping shaping = buildShaping(entry.shaping(), facing);
            var builder = LightInfo.builder().radiance(r, g, b);
            switch (entry.shape()) {
                case SPHERE -> {
                    var ext = LightInfoSphereEXT.builder()
                            .position(px, py, pz)
                            .radius(entry.radius())
                            .volumetricRadianceScale(entry.volumetricRadianceScale());
                    if (shaping != null) ext.shaping(shaping);
                    builder.sphereExt(ext.build());
                }
                case CYLINDER -> {
                    float[] ax = resolveVec(entry.axis(), facing);
                    builder.cylinderExt(LightInfoCylinderEXT.builder()
                            .position(px, py, pz)
                            .radius(entry.radius())
                            .axis(ax[0], ax[1], ax[2])
                            .axisLength(entry.axisLength())
                            .volumetricRadianceScale(entry.volumetricRadianceScale())
                            .build());
                }
                case RECT -> {
                    float[] xa = resolveVec(entry.xAxis(), facing);
                    float[] ya = resolveVec(entry.yAxis(), facing);
                    float[] dir = resolveVec(entry.direction(), facing);
                    var ext = LightInfoRectEXT.builder()
                            .position(px, py, pz)
                            .xAxis(xa[0], xa[1], xa[2]).xSize(entry.xSize())
                            .yAxis(ya[0], ya[1], ya[2]).ySize(entry.ySize())
                            .direction(dir[0], dir[1], dir[2])
                            .volumetricRadianceScale(entry.volumetricRadianceScale());
                    if (shaping != null) ext.shaping(shaping);
                    builder.rectExt(ext.build());
                }
                case DISK -> {
                    float[] xa = resolveVec(entry.xAxis(), facing);
                    float[] ya = resolveVec(entry.yAxis(), facing);
                    float[] dir = resolveVec(entry.direction(), facing);
                    var ext = LightInfoDiskEXT.builder()
                            .position(px, py, pz)
                            .xAxis(xa[0], xa[1], xa[2]).xRadius(entry.xSize())
                            .yAxis(ya[0], ya[1], ya[2]).yRadius(entry.ySize())
                            .direction(dir[0], dir[1], dir[2])
                            .volumetricRadianceScale(entry.volumetricRadianceScale());
                    if (shaping != null) ext.shaping(shaping);
                    builder.diskExt(ext.build());
                }
            }
            return builder.build();
        }

        private static LightInfoLightShaping buildShaping(BlockLightRuleSpec.ShapingSpec s, ForgeDirection facing) {
            if (s == null) return null;
            float[] dir = resolveVec(s.direction(), facing);
            var shaping = new LightInfoLightShaping();
            shaping.direction.x = dir[0];
            shaping.direction.y = dir[1];
            shaping.direction.z = dir[2];
            shaping.coneAngleDegrees = s.coneAngleDegrees();
            shaping.coneSoftness = s.coneSoftness();
            shaping.focusExponent = s.focusExponent();
            return shaping;
        }
    }

    private record CompiledRule(Rule rule, BlockMatcher matcher) {}

    private record Catalog(Map<Block, List<CompiledRule>> byBlock, int totalRules, int boundRules) {
        static final Catalog EMPTY = new Catalog(Map.of(), 0, 0);
    }
}
