package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.LightReachability;
import com.nvidia.rtxremix.core.light.LightPowerPolicy;
import com.nvidia.rtxremix.core.light.LightShape;
import com.nvidia.rtxremix.core.light.TerrainLightReach;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.core.RemixLightStore;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.BlockFurnace;
import net.minecraft.block.BlockTorch;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class BlockLights {
    private static final int LOCAL_RADIUS = 48;
    private static final double HELD_LOCAL_SQ = LOCAL_RADIUS * LOCAL_RADIUS * 1.5;
    private static final int LOCAL_LIGHTS = 192;
    private static final double RETAINED_DISTANCE_SCALE = 0.925;
    static final int MAX_LIGHTS = Math.max(128, Math.min(2048, Integer.getInteger("rtxremix.gtnh.maxBlockLights", 384)));
    private static final int MAX_INDICATORS = 20;
    private static final int MAX_LAMP_FACES = 128;
    private static final boolean MERGE_COPLANAR_FACES = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.mergeBlockLights", "true"));
    private static final int INDICATOR_RANGE = 20;
    private static final int LAMP_FACE_RANGE = 64;
    private static final int LIGHTS_PER_CELL = 8;
    private static final float GENERIC_LIGHT_RADIUS = 0.18f;
    private static final float GENERIC_RADIANCE_PER_LEVEL = 25f;
    private static final float TORCH_RADIANCE_PER_LEVEL = 5f * 7.5f * 3f;
    private static final float TORCH_RADIUS = 0.08f;
    static final float TORCH_POWER = power(new Source(0, 0, 0, 14, Emitter.TORCH, 0, false));
    private static final float GLOWSTONE_FACE_SIZE = 0.98f;
    private static final float FURNACE_FACE_WIDTH = 12f / 16f;
    private static final float FURNACE_FACE_HEIGHT = 8f / 16f;
    private static final double FURNACE_FACE_CENTER_Y = 0.375;
    private static final float BRICKED_BLAST_FURNACE_FACE_WIDTH = 8f / 16f;
    private static final float BRICKED_BLAST_FURNACE_FACE_HEIGHT = 6f / 16f;
    private static final double BRICKED_BLAST_FURNACE_CENTER_Y = 0.5;
    private static final int BRICKED_BLAST_FURNACE_LEVEL = 14;
    private static final float BRICKED_BLAST_FURNACE_RADIANCE = 252f;
    private static final float LANTERN_FACE_WIDTH = 4.5f / 16f;
    private static final float LANTERN_FACE_HEIGHT = 5.0f / 16f;
    private static final double LANTERN_HALF_WIDTH = 3.0 / 16.0;
    private static final ForgeDirection[] HORIZONTAL_SIDES = {
            ForgeDirection.NORTH, ForgeDirection.SOUTH, ForgeDirection.WEST, ForgeDirection.EAST
    };
    // Match the former sphere's total emitted power when all six faces are exposed.
    private static final float GLOWSTONE_RADIANCE_PER_LEVEL = GENERIC_RADIANCE_PER_LEVEL
            * (float) (4 * Math.PI * GENERIC_LIGHT_RADIUS * GENERIC_LIGHT_RADIUS)
            / (6 * GLOWSTONE_FACE_SIZE * GLOWSTONE_FACE_SIZE);
    // Match one hemisphere of the former sphere's flux on a single front furnace opening or exposed lava face.
    private static final float FURNACE_RADIANCE_PER_LEVEL = GENERIC_RADIANCE_PER_LEVEL
            * (float) (4 * Math.PI * GENERIC_LIGHT_RADIUS * GENERIC_LIGHT_RADIUS)
            / (2 * FURNACE_FACE_WIDTH * FURNACE_FACE_HEIGHT);
    private static final float LAVA_RADIANCE_PER_LEVEL = GENERIC_RADIANCE_PER_LEVEL
            * (float) (4 * Math.PI * GENERIC_LIGHT_RADIUS * GENERIC_LIGHT_RADIUS)
            / (2 * GLOWSTONE_FACE_SIZE * GLOWSTONE_FACE_SIZE);
    private static final float LANTERN_RADIANCE_PER_LEVEL = GENERIC_RADIANCE_PER_LEVEL
            * (float) (4 * Math.PI * GENERIC_LIGHT_RADIUS * GENERIC_LIGHT_RADIUS)
            / (4 * LANTERN_FACE_WIDTH * LANTERN_FACE_HEIGHT);
    private static final Comparator<Candidate> BY_DISTANCE = (a, b) -> {
        int order = Double.compare(a.distance(), b.distance());
        if (order == 0) order = Integer.compare(a.source().x(), b.source().x());
        if (order == 0) order = Integer.compare(a.source().y(), b.source().y());
        if (order == 0) order = Integer.compare(a.source().z(), b.source().z());
        if (order == 0) order = compareSourceTie(a.source(), b.source());
        return order;
    };

    // Keep equal-(distance, x, y, z) selection order independent of input batch order.
    private static int compareSourceTie(Source a, Source b) {
        if (a == b) return 0;
        int order = Integer.compare(a.type().ordinal(), b.type().ordinal());
        if (order == 0) order = Integer.compare(a.slot(), b.slot());
        if (order == 0) order = Integer.compare(a.orientation(), b.orientation());
        if (order == 0) order = Integer.compare(b.level(), a.level());
        if (order == 0) order = Boolean.compare(b.opaque(), a.opaque());
        if (order == 0) order = compareColor(a.color(), b.color());
        if (order == 0) order = compareLamp(a.lamp(), b.lamp());
        return order;
    }

    private static int compareColor(BlockLightColor a, BlockLightColor b) {
        if (a == b) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        int order = Float.compare(a.red(), b.red());
        if (order == 0) order = Float.compare(a.green(), b.green());
        if (order == 0) order = Float.compare(a.blue(), b.blue());
        return order;
    }

    private static int compareLamp(Lamp a, Lamp b) {
        if (a == b) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        int order = Double.compare(a.x(), b.x());
        if (order == 0) order = Double.compare(a.y(), b.y());
        if (order == 0) order = Double.compare(a.z(), b.z());
        if (order == 0) order = Float.compare(a.width(), b.width());
        if (order == 0) order = Float.compare(a.height(), b.height());
        if (order == 0) order = Float.compare(a.red(), b.red());
        if (order == 0) order = Float.compare(a.green(), b.green());
        if (order == 0) order = Float.compare(a.blue(), b.blue());
        if (order == 0) order = compareVec(a.directionU(), b.directionU());
        if (order == 0) order = compareVec(a.directionV(), b.directionV());
        if (order == 0) order = compareVec(a.outward(), b.outward());
        return order;
    }

    private static int compareVec(Vector3f a, Vector3f b) {
        if (a == b) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        int order = Float.compare(a.x, b.x);
        if (order == 0) order = Float.compare(a.y, b.y);
        if (order == 0) order = Float.compare(a.z, b.z);
        return order;
    }
    private static final int FLAG_LANTERN = 1;
    private static final int FLAG_FULL_AREA_LAMP = 2;
    private static final int FLAG_GT_MACHINE = 4;
    private static final int FLAG_SOUL_FLAME = 8;
    private static final int FLAG_END_ROD = 16;
    private static final int FLAG_CAMPFIRE = 32;
    private static final int FLAG_AMETHYST_CLUSTER = 64;
    private static final ConcurrentHashMap<Block, Byte> BLOCK_FLAGS = new ConcurrentHashMap<>();
    private static final ClassValue<GtMachineAccess> GT_MACHINE_ACCESS = new ClassValue<>() {
        @Override protected GtMachineAccess computeValue(Class<?> type) {
            return GtMachineAccess.inspect(type);
        }
    };
    private final RetainedLightRegistry<EmitterKey, Placement> active;
    private final LightReachability connectivity;
    private final float threshold;
    private HashSet<Source> selected = new HashSet<>();
    private HashSet<Source> previousSelected = new HashSet<>();
    private final HashMap<EmitterKey, Placement> placements = new HashMap<>();
    private IdentityHashMap<Source, Placement> retained = new IdentityHashMap<>();
    private IdentityHashMap<Source, Placement> nextRetained = new IdentityHashMap<>();
    private final Selection selection = new Selection();
    private double cameraX, cameraY, cameraZ;
    private int originX, originZ;
    private int reconciledOriginX, reconciledOriginZ;
    private long reconciledIntensityGeneration = -1L;
    private boolean reconciled;
    private boolean dirty = true;
    private boolean selectionDependsOnCamera = true;
    private boolean hasRangedAccents;
    private int indicatorCount;
    private int reconcileCount;
    private int maxLights = MAX_LIGHTS;
    private int sources, mergedAway, outOfRange, occluded, lowEnergy, muted, eligible, budgetDropped;
    private int skippedBySection;
    private long selectedIn, selectedOut;

    BlockLights(RemixLightStore lights) {
        this(lights, Boolean.getBoolean("rtxremix.gtnh.reachableLights"),
                Integer.getInteger("rtxremix.gtnh.lightReachBlocks", 128));
    }

    BlockLights(RemixLightStore lights, boolean filter, int reach) {
        connectivity = filter ? new LightReachability() : null;
        threshold = filter && reach > 0 ? TerrainLightReach.thresholdFor(reach, TORCH_POWER) : 0f;
        active = lights == null ? null
                : lights.registry(placement -> describe(placement.source(), placement.originX(), placement.originZ()));
    }

    SectionLighting read(World world, TerrainSection section, AtlasMaterials atlas) {
        int cx = section.x() >> 4;
        int cy = section.y() >> 4;
        int cz = section.z() >> 4;
        var provider = world.getChunkProvider();
        if (cy < 0 || !provider.chunkExists(cx, cz)) return SectionLighting.EMPTY;
        var storage = provider.provideChunk(cx, cz).getBlockStorageArray();
        if (cy >= storage.length || storage[cy] == null) return SectionLighting.EMPTY;

        ArrayList<Source> lights = null;
        HashMap<Integer, ModLampColors.Fixture> decorative = null;
        HashMap<Integer, List<MicroblockLights.Part>> microblocks = null;
        var sectionStorage = storage[cy];
        var mask = connectivity == null ? null
                : new LightReachability.Section(section.x(), section.y(), section.z());
        Block previous = null;
        boolean solid = false;
        ModLampColors.Kind lampKind = ModLampColors.Kind.OTHER;
        boolean gtMachine = false;
        boolean furnaceBlock = false;
        boolean hasCustomRules = false;
        boolean alwaysInspect = false;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    var block = sectionStorage.getBlockByExtId(x, y, z);
                    if (block == Blocks.air) continue;
                    if (previous != block) {
                        previous = block;
                        lampKind = ModLampColors.kind(block);
                        gtMachine = isGtMachineBlock(block);
                        furnaceBlock = block instanceof BlockFurnace;
                        hasCustomRules = BlockLightRuleManager.hasMatchingRules(block);
                        alwaysInspect = lampKind != ModLampColors.Kind.OTHER || block == Blocks.glowstone
                                || gtMachine || furnaceBlock || hasCustomRules;
                        // Only vanilla full opaque cubes can prove a wall. Modded shapes, doors,
                        // leaves, water and glass stay traversable even if they obscure skylight.
                        if (mask != null) {
                            int id = Block.getIdFromBlock(block);
                            solid = id > 0 && id < 176 && block.isOpaqueCube()
                                    && block.renderAsNormalBlock() && block.getRenderType() == 0;
                        }
                    }
                    if (solid) mask.markSolid(x, y, z);
                    if (!alwaysInspect && sectionStorage.getExtBlocklightValue(x, y, z) == 0) continue;
                    int wx = section.x() + x, wy = section.y() + y, wz = section.z() + z;
                    if (hasCustomRules) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        var custom = BlockLightRuleManager.resolve(block, meta, world, wx, wy, wz, atlas);
                        if (!custom.isEmpty()) {
                            if (lights == null) lights = new ArrayList<>();
                            lights.addAll(custom);
                            continue;
                        }
                    }
                    if (lampKind == ModLampColors.Kind.ANTI_BLOCK) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        var fixture = ModLampColors.antiBlockPanel(meta, meta == 0 ? null : atlas.lightColor(block, world, wx, wy, wz));
                        if (fixture != null) {
                            if (lights == null) lights = new ArrayList<>();
                            addLampFaces(lights, world, block, wx, wy, wz, fixture);
                        }
                        continue;
                    }
                    if (lampKind.isDecorative()) {
                        var fixture = ModLampColors.decorative(lampKind, block, world, wx, wy, wz,
                                sectionStorage.getExtBlockMetadata(x, y, z));
                        if (fixture != null) {
                            if (decorative == null) decorative = new HashMap<>();
                            if (lights == null) lights = new ArrayList<>();
                            decorative.put(x | y << 4 | z << 8, fixture);
                            addBlockFaces(lights, world, block, wx, wy, wz, Emitter.DECORATIVE_FACE,
                                    fixture.level(), fixture.color(), fixture.level() * GLOWSTONE_RADIANCE_PER_LEVEL,
                                    GLOWSTONE_FACE_SIZE);
                        }
                        continue;
                    }
                    if (lampKind != ModLampColors.Kind.OTHER) {
                        TileEntity tile = world.getTileEntity(wx, wy, wz);
                        List<?> parts = lampKind == ModLampColors.Kind.MULTIPART ? ModLampColors.parts(tile) : null;
                        var emitters = parts == null ? List.<MicroblockLights.Part>of() : MicroblockLights.read(parts, atlas);
                        if (!emitters.isEmpty()) {
                            if (microblocks == null) microblocks = new HashMap<>();
                            microblocks.put(x | y << 4 | z << 8, emitters);
                        }
                        var fixtures = lampKind == ModLampColors.Kind.MULTIPART ? ModLampColors.multipart(parts, emitters)
                                : ModLampColors.read(lampKind, tile, sectionStorage.getExtBlockMetadata(x, y, z));
                        if (fixtures != null) {
                            boolean lampFaces = !fixtures.isEmpty() && lampKind == ModLampColors.Kind.PROJECT_RED
                                    && atlas.hasProjectRedEmission(block, world, wx, wy, wz);
                            if (!fixtures.isEmpty() && lights == null) lights = new ArrayList<>();
                            for (var fixture : fixtures) {
                                if (lampFaces) addLampFaces(lights, world, block, wx, wy, wz, fixture);
                                else lights.add(fromFixture(wx, wy, wz, block.isOpaqueCube(), fixture));
                            }
                            continue;
                        }
                    }
                    if (gtMachine) {
                        var front = activeBrickedBlastFurnaceFacing(world.getTileEntity(wx, wy, wz));
                        if (front != null) {
                            if (lights == null) lights = new ArrayList<>();
                            addBrickedBlastFurnaceFace(lights, world, wx, wy, wz, front);
                            continue;
                        }
                    }
                    int level = Math.min(15, block.getLightValue(world, wx, wy, wz));
                    if (level <= 0) continue;
                    if (lights == null) lights = new ArrayList<>();
                    if (furnaceBlock) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        addFurnaceFace(lights, world, wx, wy, wz, meta, level);
                        continue;
                    }
                    if (block.getMaterial() == Material.lava) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        addLavaFaces(lights, world, wx, wy, wz, meta, level);
                        continue;
                    }
                    if (isLanternBlock(block)) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        BlockLightColor lanternColor = isSoulFlameBlock(block)
                                ? BlockLightColor.SOUL_CYAN : atlas.lightColor(block, world, wx, wy, wz);
                        addLanternFaces(lights, wx, wy, wz, meta, level, lanternColor);
                        continue;
                    }
                    if (isFullBlockAreaLamp(block)) {
                        addGlowstoneFaces(lights, world, block, wx, wy, wz, level, atlas.lightColor(block, world, wx, wy, wz));
                        continue;
                    }
                    if (isCampfireBlock(block)) {
                        BlockLightColor fireColor = isSoulFlameBlock(block)
                                ? BlockLightColor.SOUL_CYAN : BlockLightColor.CAMPFIRE_WARM;
                        lights.add(new Source(wx, wy, wz, level, Emitter.GENERIC, 0, false, null, fireColor, 0));
                        continue;
                    }
                    if (isEndRodBlock(block)) {
                        int meta = sectionStorage.getExtBlockMetadata(x, y, z);
                        lights.add(new Source(wx, wy, wz, level, Emitter.GENERIC, meta, false, null,
                                BlockLightColor.END_ROD_PEARL, 0));
                        continue;
                    }
                    if (isAmethystClusterBlock(block)) {
                        lights.add(new Source(wx, wy, wz, level, Emitter.GENERIC, 0, false, null,
                                BlockLightColor.AMETHYST_VIOLET, 0));
                        continue;
                    }
                    var type = block instanceof BlockTorch ? Emitter.TORCH : Emitter.GENERIC;
                    int orientation = type == Emitter.TORCH ? world.getBlockMetadata(wx, wy, wz) : 0;
                    var color = isSoulFlameBlock(block) ? BlockLightColor.SOUL_CYAN
                            : block == Blocks.redstone_torch ? BlockLightColor.REDSTONE
                            : block == Blocks.torch ? null : atlas.lightColor(block, world, wx, wy, wz);
                    lights.add(new Source(wx, wy, wz, level, type, orientation, block.isOpaqueCube(), null, color, 0));
                }
            }
        }
        int beforeMerge = lights == null ? 0 : lights.size();
        if (MERGE_COPLANAR_FACES && lights != null && lights.size() > 1) {
            lights = mergeCoplanarFaces(lights);
        }
        var result = sectionLighting(lights, decorative, microblocks);
        return mask == null && beforeMerge == result.lamps().size() ? result : new SectionLighting(
                result.lamps(), result.decorative(), result.microblocks(), beforeMerge - result.lamps().size(), mask);
    }

    static ArrayList<Source> mergeCoplanarFaces(List<Source> lights) {
        if (lights == null || lights.isEmpty()) return new ArrayList<>();
        if (lights.size() == 1) return new ArrayList<>(lights);
        var result = new ArrayList<Source>(lights.size());
        Map<PlaneGroup, ArrayList<Source>> groups = null;
        for (int i = 0, n = lights.size(); i < n; i++) {
            var source = lights.get(i);
            var lamp = source.lamp();
            if (!isMergeableBlockFace(source, lamp)) {
                result.add(source);
                continue;
            }
            var side = ForgeDirection.VALID_DIRECTIONS[source.orientation()];
            int plane = side.offsetX != 0 ? source.x() : side.offsetY != 0 ? source.y() : source.z();
            int planePosBits = Float.floatToIntBits((float) (side.offsetX != 0 ? lamp.x()
                    : side.offsetY != 0 ? lamp.y() : lamp.z()));
            var groupKey = new PlaneGroup(source.type(), source.orientation(), plane, planePosBits, source.level(),
                    Float.floatToIntBits(lamp.width()), Float.floatToIntBits(lamp.red()),
                    Float.floatToIntBits(lamp.green()), Float.floatToIntBits(lamp.blue()));
            if (groups == null) groups = new HashMap<>();
            groups.computeIfAbsent(groupKey, ignored -> new ArrayList<>()).add(source);
        }
        if (groups == null) return result;
        for (var entry : groups.entrySet()) {
            var group = entry.getValue();
            if (group.size() == 1) {
                result.add(group.get(0));
                continue;
            }
            mergePlaneGroup(entry.getKey(), group, result);
        }
        return result;
    }

    private static boolean isMergeableBlockFace(Source source, Lamp lamp) {
        if (lamp == null) return false;
        var type = source.type();
        if (type != Emitter.GLOWSTONE_FACE && type != Emitter.DECORATIVE_FACE
                && type != Emitter.LAMP_FACE && type != Emitter.LAVA_FACE) return false;
        int orientation = source.orientation();
        return orientation >= 0 && orientation < ForgeDirection.VALID_DIRECTIONS.length
                && source.slot() == orientation
                && lamp.width() == lamp.height() && lamp.width() >= 0.875f;
    }

    private static void mergePlaneGroup(PlaneGroup key, ArrayList<Source> group, ArrayList<Source> out) {
        var side = ForgeDirection.VALID_DIRECTIONS[key.orientation()];
        int minU = Integer.MAX_VALUE, maxU = Integer.MIN_VALUE;
        int minV = Integer.MAX_VALUE, maxV = Integer.MIN_VALUE;
        for (int i = 0, n = group.size(); i < n; i++) {
            var s = group.get(i);
            int u = axisU(side, s);
            int v = axisV(side, s);
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
        }
        long spanULong = (long) maxU - minU + 1;
        long spanVLong = (long) maxV - minV + 1;
        if (spanULong <= 0 || spanVLong <= 0 || spanULong * spanVLong > 4096) {
            out.addAll(group);
            return;
        }
        int spanU = (int) spanULong;
        int spanV = (int) spanVLong;
        var grid = new Source[spanU * spanV];
        for (int i = 0, n = group.size(); i < n; i++) {
            var s = group.get(i);
            int idx = (axisV(side, s) - minV) * spanU + (axisU(side, s) - minU);
            if (grid[idx] != null) {
                // Unexpected duplicate block face at the same coordinates; preserve safely.
                out.add(s);
            } else {
                grid[idx] = s;
            }
        }
        for (int v = 0; v < spanV; v++) {
            int row = v * spanU;
            for (int u = 0; u < spanU; u++) {
                var origin = grid[row + u];
                if (origin == null) continue;
                int du = 1;
                while (u + du < spanU && grid[row + u + du] != null) du++;
                int dv = 1;
                outer:
                while (v + dv < spanV) {
                    int nextRow = (v + dv) * spanU;
                    for (int k = 0; k < du; k++) {
                        if (grid[nextRow + u + k] == null) break outer;
                    }
                    dv++;
                }
                for (int y = 0; y < dv; y++) {
                    int clearRow = (v + y) * spanU;
                    for (int x = 0; x < du; x++) grid[clearRow + u + x] = null;
                }
                if (du == 1 && dv == 1) {
                    out.add(origin);
                    continue;
                }
                var baseLamp = origin.lamp();
                float tile = baseLamp.width();
                float mergedWidth = (du - 1) + tile;
                float mergedHeight = (dv - 1) + tile;
                // Preserve exact total luminous flux across the merged rectangular emitter.
                float fluxScale = (float) (((double) du * dv * tile * tile) / ((double) mergedWidth * mergedHeight));
                double centerU = minU + u + du * 0.5;
                double centerV = minV + v + dv * 0.5;
                double cx, cy, cz;
                if (side.offsetX != 0) {
                    cx = baseLamp.x();
                    cy = centerU;
                    cz = centerV;
                } else if (side.offsetY != 0) {
                    cx = centerV;
                    cy = baseLamp.y();
                    cz = centerU;
                } else {
                    cx = centerU;
                    cy = centerV;
                    cz = baseLamp.z();
                }
                var mergedLamp = new Lamp(cx, cy, cz, mergedWidth, mergedHeight,
                        baseLamp.directionU(), baseLamp.directionV(), baseLamp.outward(),
                        baseLamp.red() * fluxScale, baseLamp.green() * fluxScale, baseLamp.blue() * fluxScale);
                out.add(new Source(origin.x(), origin.y(), origin.z(), origin.level(), origin.type(),
                        origin.orientation(), true, mergedLamp, null, origin.slot()));
            }
        }
    }

    private static int axisU(ForgeDirection side, Source source) {
        return side.offsetX != 0 ? source.y() : side.offsetY != 0 ? source.z() : source.x();
    }

    private static int axisV(ForgeDirection side, Source source) {
        return side.offsetX != 0 ? source.z() : side.offsetY != 0 ? source.x() : source.y();
    }

    static SectionLighting sectionLighting(List<Source> lights, Map<Integer, ModLampColors.Fixture> decorative,
            Map<Integer, List<MicroblockLights.Part>> microblocks) {
        if ((lights == null || lights.isEmpty()) && (decorative == null || decorative.isEmpty())
                && (microblocks == null || microblocks.isEmpty())) {
            return SectionLighting.EMPTY;
        }
        // TerrainFaceLayers.splitDecorativeFaces appends microblock face emitters to lighting.lamps().
        List<Source> mutableLamps = lights != null ? lights
                : (microblocks != null && !microblocks.isEmpty() ? new ArrayList<>() : List.of());
        return new SectionLighting(mutableLamps,
                decorative == null ? Map.of() : decorative,
                microblocks == null ? Map.of() : microblocks);
    }

    record SectionLighting(List<Source> lamps, Map<Integer, ModLampColors.Fixture> decorative,
                           Map<Integer, List<MicroblockLights.Part>> microblocks, int mergedAway,
                           LightReachability.Section mask) {
        SectionLighting(List<Source> lamps, Map<Integer, ModLampColors.Fixture> decorative,
                        Map<Integer, List<MicroblockLights.Part>> microblocks) {
            this(lamps, decorative, microblocks, 0, null);
        }
        private static final SectionLighting EMPTY = new SectionLighting(List.of(), Map.of(), Map.of());
    }

    private static void addLampFaces(List<Source> lights, World world, Block block,
            int x, int y, int z, ModLampColors.Fixture fixture) {
        addBlockFaces(lights, world, block, x, y, z, Emitter.LAMP_FACE,
                fixture.level(), fixture.color(), fixture.level() * 3f, 0.875f);
    }

    static void addGlowstoneFaces(List<Source> lights, IBlockAccess world, Block block,
            int x, int y, int z, int level, BlockLightColor color) {
        addBlockFaces(lights, world, block, x, y, z, Emitter.GLOWSTONE_FACE,
                level, color == null ? BlockLightColor.NEUTRAL : color,
                level * GLOWSTONE_RADIANCE_PER_LEVEL, GLOWSTONE_FACE_SIZE);
    }

    static boolean isLanternBlock(Block block) {
        return (blockFlags(block) & FLAG_LANTERN) != 0;
    }

    static boolean isFullBlockAreaLamp(Block block) {
        if (block == Blocks.glowstone || block == Blocks.lit_redstone_lamp) return true;
        return (blockFlags(block) & FLAG_FULL_AREA_LAMP) != 0;
    }

    static boolean isGtMachineBlock(Block block) {
        return (blockFlags(block) & FLAG_GT_MACHINE) != 0;
    }

    static boolean isSoulFlameBlock(Block block) {
        return (blockFlags(block) & FLAG_SOUL_FLAME) != 0;
    }

    static boolean isEndRodBlock(Block block) {
        return (blockFlags(block) & FLAG_END_ROD) != 0;
    }

    static boolean isCampfireBlock(Block block) {
        return (blockFlags(block) & FLAG_CAMPFIRE) != 0;
    }

    static boolean isAmethystClusterBlock(Block block) {
        return (blockFlags(block) & FLAG_AMETHYST_CLUSTER) != 0;
    }

    private static byte blockFlags(Block block) {
        Byte cached = BLOCK_FLAGS.get(block);
        if (cached != null) return cached;
        int flags = 0;
        for (Class<?> type = block.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if ("ganymedes01.etfuturum.blocks.BlockLantern".equals(name)) flags |= FLAG_LANTERN;
            else if ("ganymedes01.etfuturum.blocks.BlockSeaLantern".equals(name)
                    || "ganymedes01.etfuturum.blocks.BlockShroomlight".equals(name)
                    || "ganymedes01.etfuturum.blocks.BlockCopperBulb".equals(name)) flags |= FLAG_FULL_AREA_LAMP;
            else if ("ganymedes01.etfuturum.blocks.BlockSoulTorch".equals(name)) flags |= FLAG_SOUL_FLAME;
            else if ("ganymedes01.etfuturum.blocks.BlockEndRod".equals(name)) flags |= FLAG_END_ROD;
            else if ("ganymedes01.etfuturum.blocks.BlockAmethystCluster".equals(name)) flags |= FLAG_AMETHYST_CLUSTER;
            else if ("gregtech.common.blocks.BlockMachines".equals(name)) flags |= FLAG_GT_MACHINE;
        }
        String id = Block.blockRegistry != null ? Block.blockRegistry.getNameForObject(block) : null;
        if (id != null) {
            String lowerId = id.toLowerCase(java.util.Locale.ROOT);
            if (lowerId.equals("etfuturum:lantern") || lowerId.equals("etfuturum:soul_lantern")) {
                flags |= FLAG_LANTERN;
            }
            if (lowerId.equals("etfuturum:sea_lantern") || lowerId.equals("etfuturum:shroomlight")
                    || lowerId.equals("etfuturum:copper_bulb")) {
                flags |= FLAG_FULL_AREA_LAMP;
            }
            if (lowerId.contains("soul_torch") || lowerId.contains("soul_lantern")
                    || lowerId.contains("soul_fire") || lowerId.contains("soul_campfire")) {
                flags |= FLAG_SOUL_FLAME;
            }
            if (lowerId.equals("etfuturum:end_rod") || lowerId.endsWith(":end_rod")) {
                flags |= FLAG_END_ROD;
            }
            if (lowerId.contains("campfire")) {
                flags |= FLAG_CAMPFIRE;
            }
            if (lowerId.contains("amethyst_cluster") || lowerId.contains("amethyst_bud")) {
                flags |= FLAG_AMETHYST_CLUSTER;
            }
            if (lowerId.equals("gregtech:gt.blockmachines")) {
                flags |= FLAG_GT_MACHINE;
            }
        }
        byte result = (byte) flags;
        BLOCK_FLAGS.putIfAbsent(block, result);
        return result;
    }

    static ForgeDirection furnaceFacing(int meta) {
        return switch (meta & 7) {
            case 2 -> ForgeDirection.NORTH;
            case 4 -> ForgeDirection.WEST;
            case 5 -> ForgeDirection.EAST;
            default -> ForgeDirection.SOUTH;
        };
    }

    static void addFurnaceFace(List<Source> lights, IBlockAccess world, int x, int y, int z, int meta, int level) {
        var front = furnaceFacing(meta);
        int nx = x + front.offsetX, ny = y, nz = z + front.offsetZ;
        if (world.getBlock(nx, ny, nz).isNormalCube(world, nx, ny, nz)) return;
        float sizeA = front.offsetX != 0 ? FURNACE_FACE_HEIGHT : FURNACE_FACE_WIDTH;
        float sizeB = front.offsetX != 0 ? FURNACE_FACE_WIDTH : FURNACE_FACE_HEIGHT;
        lights.add(rectangle(x, y, z, level, Emitter.FURNACE_FACE, front, front.ordinal(),
                x + 0.5 + 0.5 * front.offsetX, y + FURNACE_FACE_CENTER_Y, z + 0.5 + 0.5 * front.offsetZ,
                sizeA, sizeB, BlockLightColor.WARM, level * FURNACE_RADIANCE_PER_LEVEL));
    }

    static void addBrickedBlastFurnaceFace(List<Source> lights, IBlockAccess world,
            int x, int y, int z, ForgeDirection front) {
        if (front == null || front == ForgeDirection.UNKNOWN || front.offsetY != 0) return;
        int nx = x + front.offsetX, ny = y, nz = z + front.offsetZ;
        if (world.getBlock(nx, ny, nz).isNormalCube(world, nx, ny, nz)) return;
        float sizeA = front.offsetX != 0 ? BRICKED_BLAST_FURNACE_FACE_HEIGHT : BRICKED_BLAST_FURNACE_FACE_WIDTH;
        float sizeB = front.offsetX != 0 ? BRICKED_BLAST_FURNACE_FACE_WIDTH : BRICKED_BLAST_FURNACE_FACE_HEIGHT;
        lights.add(rectangle(x, y, z, BRICKED_BLAST_FURNACE_LEVEL, Emitter.FURNACE_FACE, front, front.ordinal(),
                x + 0.5 + 0.5 * front.offsetX, y + BRICKED_BLAST_FURNACE_CENTER_Y, z + 0.5 + 0.5 * front.offsetZ,
                sizeA, sizeB, BlockLightColor.WARM, BRICKED_BLAST_FURNACE_RADIANCE));
    }

    static float lavaSurfaceHeight(int meta, boolean lavaAbove) {
        if (lavaAbove || (meta & 8) != 0) return 1.0f;
        return 1.0f - ((meta & 7) + 1) / 9.0f;
    }

    static void addLavaFaces(List<Source> lights, IBlockAccess world, int x, int y, int z, int meta, int level) {
        var above = world.getBlock(x, y + 1, z);
        boolean lavaAbove = above.getMaterial() == Material.lava;
        float topHeight = lavaSurfaceHeight(meta, lavaAbove);
        float radiance = level * LAVA_RADIANCE_PER_LEVEL;
        for (var side : ForgeDirection.VALID_DIRECTIONS) {
            int nx = x + side.offsetX, ny = y + side.offsetY, nz = z + side.offsetZ;
            var neighbor = side == ForgeDirection.UP ? above : world.getBlock(nx, ny, nz);
            if (neighbor.getMaterial() == Material.lava || neighbor.isNormalCube(world, nx, ny, nz)) continue;
            if (side == ForgeDirection.UP) {
                lights.add(rectangle(x, y, z, level, Emitter.LAVA_FACE, side, side.ordinal(),
                        x + 0.5, y + topHeight, z + 0.5,
                        GLOWSTONE_FACE_SIZE, GLOWSTONE_FACE_SIZE, BlockLightColor.WARM, radiance));
            } else if (side == ForgeDirection.DOWN) {
                lights.add(rectangle(x, y, z, level, Emitter.LAVA_FACE, side, side.ordinal(),
                        x + 0.5, y, z + 0.5,
                        GLOWSTONE_FACE_SIZE, GLOWSTONE_FACE_SIZE, BlockLightColor.WARM, radiance));
            } else {
                float sideHeight = Math.max(0.1f, topHeight * GLOWSTONE_FACE_SIZE);
                float sizeA = side.offsetX != 0 ? sideHeight : GLOWSTONE_FACE_SIZE;
                float sizeB = side.offsetX != 0 ? GLOWSTONE_FACE_SIZE : sideHeight;
                lights.add(rectangle(x, y, z, level, Emitter.LAVA_FACE, side, side.ordinal(),
                        x + 0.5 + 0.5 * side.offsetX, y + topHeight * 0.5, z + 0.5 + 0.5 * side.offsetZ,
                        sizeA, sizeB, BlockLightColor.WARM, radiance));
            }
        }
    }

    static ForgeDirection activeBrickedBlastFurnaceFacing(Object tile) {
        if (tile == null) return null;
        if (tile instanceof TileEntity te && te.isInvalid()) return null;
        var access = GT_MACHINE_ACCESS.get(tile.getClass());
        if (!access.supported()) return null;
        try {
            Object machine = access.getMetaTileEntity().invoke(tile);
            if (machine == null || !isBrickedBlastFurnaceMeta(machine)) return null;
            if (!Boolean.TRUE.equals(access.isActive().invoke(tile))) return null;
            Object facing = access.getFrontFacing().invoke(tile);
            if (facing instanceof ForgeDirection direction
                    && direction != ForgeDirection.UNKNOWN && direction.offsetY == 0) {
                return direction;
            }
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static boolean isBrickedBlastFurnaceMeta(Object machine) {
        for (Class<?> type = machine.getClass(); type != null; type = type.getSuperclass()) {
            if (isBrickedBlastFurnaceClassName(type.getName())) return true;
        }
        return false;
    }

    static boolean isBrickedBlastFurnaceClassName(String name) {
        return "gregtech.common.tileentities.machines.multi.MTEBrickedBlastFurnace".equals(name)
                || "gregtech.common.tileentities.machines.multi.MTEBronzeBlastFurnace".equals(name);
    }

    private record GtMachineAccess(Method getMetaTileEntity, Method isActive, Method getFrontFacing) {
        private static final GtMachineAccess NONE = new GtMachineAccess(null, null, null);

        boolean supported() {
            return getMetaTileEntity != null && isActive != null && getFrontFacing != null;
        }

        private static GtMachineAccess inspect(Class<?> type) {
            try {
                Method mte = type.getMethod("getMetaTileEntity");
                Method active = type.getMethod("isActive");
                Method facing = type.getMethod("getFrontFacing");
                return new GtMachineAccess(mte, active, facing);
            } catch (NoSuchMethodException unavailable) {
                return NONE;
            }
        }
    }

    static void addLanternFaces(List<Source> lights, int x, int y, int z, int meta, int level, BlockLightColor color) {
        double offsetY = (meta & 1) != 0 ? 0.0625 : 0.0;
        double centerY = y + offsetY + 3.5 / 16.0;
        var resolved = color == null ? BlockLightColor.WARM : color;
        float radiance = level * LANTERN_RADIANCE_PER_LEVEL;
        for (var side : HORIZONTAL_SIDES) {
            float sizeA = side.offsetX != 0 ? LANTERN_FACE_HEIGHT : LANTERN_FACE_WIDTH;
            float sizeB = side.offsetX != 0 ? LANTERN_FACE_WIDTH : LANTERN_FACE_HEIGHT;
            lights.add(rectangle(x, y, z, level, Emitter.DECORATIVE_FACE, side, side.ordinal(),
                    x + 0.5 + LANTERN_HALF_WIDTH * side.offsetX, centerY,
                    z + 0.5 + LANTERN_HALF_WIDTH * side.offsetZ, sizeA, sizeB, resolved, radiance));
        }
    }

    private static void addBlockFaces(List<Source> lights, IBlockAccess world, Block block,
            int x, int y, int z, Emitter type, int level, BlockLightColor color, float radiance, float size) {
        for (var side : ForgeDirection.VALID_DIRECTIONS) {
            int nx = x + side.offsetX, ny = y + side.offsetY, nz = z + side.offsetZ;
            var neighbor = world.getBlock(nx, ny, nz);
            if (neighbor == block || neighbor.isNormalCube(world, nx, ny, nz)
                    || !block.shouldSideBeRendered(world, nx, ny, nz, side.ordinal())) continue;
            lights.add(rectangle(x, y, z, level, type, side, side.ordinal(),
                    x + 0.5 + 0.5 * side.offsetX, y + 0.5 + 0.5 * side.offsetY,
                    z + 0.5 + 0.5 * side.offsetZ, size, size, color, radiance));
        }
    }

    static Source microblockFace(int x, int y, int z, TerrainFaceLayers.Face face, int slot,
            ModLampColors.Fixture fixture, TerrainSection section) {
        int axis = Math.abs(face.direction()) - 1;
        var side = MicroblockLights.direction(face.direction());
        double plane = face.plane() / 4096.0;
        double a = (face.minimumA() + face.maximumA()) / 8192.0;
        double b = (face.minimumB() + face.maximumB()) / 8192.0;
        float sizeA = (face.maximumA() - face.minimumA()) * (0.98f / 4096);
        float sizeB = (face.maximumB() - face.minimumB()) * (0.98f / 4096);
        return rectangle(x, y, z, fixture.level(), Emitter.MICROBLOCK_FACE, side, slot,
                section.x() + (axis == 0 ? plane : axis == 1 ? b : a),
                section.y() + (axis == 0 ? a : axis == 1 ? plane : b),
                section.z() + (axis == 0 ? b : axis == 1 ? a : plane),
                sizeA, sizeB, fixture.color(), fixture.level() * GLOWSTONE_RADIANCE_PER_LEVEL);
    }

    private static Source rectangle(int x, int y, int z, int level, Emitter type, ForgeDirection side, int slot,
            double centerX, double centerY, double centerZ, float sizeA, float sizeB, BlockLightColor color,
            float radiance) {
        var normal = new Vector3f(side.offsetX, side.offsetY, side.offsetZ);
        // Cyclic tangents match the face dimensions provided by the captured mesh.
        var u = side.offsetX != 0 ? new Vector3f(0, 1, 0)
                : side.offsetY != 0 ? new Vector3f(0, 0, 1) : new Vector3f(1, 0, 0);
        var v = normal.cross(u, new Vector3f());
        // Keep the one-sided emitter just outside the rendered surface.
        var lamp = new Lamp(centerX + 0.008 * side.offsetX, centerY + 0.008 * side.offsetY,
                centerZ + 0.008 * side.offsetZ, sizeA, sizeB, u, v, normal,
                color.red() * radiance, color.green() * radiance, color.blue() * radiance);
        return new Source(x, y, z, level, type, side.ordinal(), true, lamp, null, slot);
    }

    private static Source fromFixture(int x, int y, int z, boolean opaque, ModLampColors.Fixture fixture) {
        var type = fixture.slot() == 0 ? Emitter.GENERIC : Emitter.MULTIPART;
        return new Source(x, y, z, fixture.level(), type, fixture.side(), opaque, null, fixture.color(), fixture.slot());
    }

    // Capture can report one panel more than once (multiple host batches). Resolve the
    // emitter slot before applying quotas, once per new section, not in each camera sort.
    static List<Source> uniqueSources(List<Source> captured) {
        if (captured.isEmpty()) return List.of();
        if (captured.size() == 1) return List.of(captured.get(0));
        var slots = new LinkedHashMap<EmitterKey, Source>();
        for (var light : captured) slots.merge(light.key(), light, BlockLights::preferState);
        return List.copyOf(slots.values());
    }

    // Only compare states of the same stable emitter. An updated section replaces the
    // entire earlier list; a dimmer or unpowered block cannot inherit its old brightness.
    static Source preferState(Source a, Source b) {
        if (a.equals(b)) return a;
        int order = Integer.compare(a.level(), b.level());
        if (order == 0) order = Integer.compare(a.orientation(), b.orientation());
        if (order == 0) order = Boolean.compare(a.opaque(), b.opaque());
        if (order == 0) order = Boolean.compare(a.color() != null, b.color() != null);
        if (order == 0 && a.color() != null) {
            order = Float.compare(a.color().red(), b.color().red());
            if (order == 0) order = Float.compare(a.color().green(), b.color().green());
            if (order == 0) order = Float.compare(a.color().blue(), b.color().blue());
        }
        if (order == 0) order = Boolean.compare(a.lamp() != null, b.lamp() != null);
        if (order == 0 && a.lamp() != null) {
            var first = a.lamp();
            var second = b.lamp();
            // The orientation defines the basis for a block rectangle. Indicator keys
            // already include the full lamp, so overlapping distinct LEDs stay separate.
            order = Float.compare(first.width(), second.width());
            if (order == 0) order = Float.compare(first.height(), second.height());
            if (order == 0) order = Double.compare(first.x(), second.x());
            if (order == 0) order = Double.compare(first.y(), second.y());
            if (order == 0) order = Double.compare(first.z(), second.z());
            if (order == 0) order = Float.compare(first.red(), second.red());
            if (order == 0) order = Float.compare(first.green(), second.green());
            if (order == 0) order = Float.compare(first.blue(), second.blue());
        }
        return order >= 0 ? a : b;
    }

    void invalidate() { dirty = true; }

    void replaceMask(LightReachability.Section old, LightReachability.Section next) {
        if (connectivity != null) connectivity.replace(old, next);
    }

    boolean filtersLights() { return connectivity != null; }

    int maxLights() { return maxLights; }

    void setMaxLights(int limit) {
        int clamped = Math.max(128, Math.min(2048, limit));
        if (maxLights != clamped) {
            maxLights = clamped;
            invalidate();
        }
    }

    boolean beginFrame(double x, double y, double z, int sceneOriginX, int sceneOriginZ) {
        return beginFrame(x, y, z, sceneOriginX, sceneOriginZ, false);
    }

    boolean beginFrame(double x, double y, double z, int sceneOriginX, int sceneOriginZ, boolean pending) {
        if (connectivity != null && connectivity.ensureReachabilityOnce(
                (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), pending)) invalidate();
        if (originX != sceneOriginX || originZ != sceneOriginZ
                || reconciledIntensityGeneration != BlockLightIntensityControls.generation()) {
            originX = sceneOriginX;
            originZ = sceneOriginZ;
            invalidate();
        }
        if (!dirty && selectionDependsOnCamera) {
            double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
            double thresholdSq = hasRangedAccents ? 4.0 : 16.0;
            dirty = dx * dx + dy * dy + dz * dz >= thresholdSq;
        }
        if (dirty) {
            if (connectivity != null) connectivity.beginSelection();
            cameraX = x;
            cameraY = y;
            cameraZ = z;
            selection.clear();
            hasRangedAccents = false;
            sources = mergedAway = outOfRange = occluded = lowEnergy = muted = skippedBySection = 0;
        }
        return dirty;
    }

    void gather(List<Source> sources) {
        gather(sources, 0);
    }

    void gather(List<Source> sources, int merged) {
        gather(sources, merged, null);
    }

    // A lower bound on distance and an upper bound on power. Never use the section
    // center: merged panels and configured fixture offsets can cross its boundary.
    static final class SectionReach {
        private final List<Source> lights;
        private double minX, minY, minZ, maxX, maxY, maxZ;
        private int originX, originZ;
        private long generation = -1;
        private float peak;
        private int muted, accents, maxAccentRange;

        private SectionReach(List<Source> lights) { this.lights = lights; }

        private void refresh(int ox, int oz, long controls) {
            originX = ox;
            originZ = oz;
            generation = controls;
            minX = minY = minZ = Double.POSITIVE_INFINITY;
            maxX = maxY = maxZ = Double.NEGATIVE_INFINITY;
            peak = 0;
            muted = accents = maxAccentRange = 0;
            for (var source : lights) {
                float scale = intensityScale(source);
                if (scale <= 0) {
                    muted++;
                    continue;
                }
                boolean budgeted = source.usesBlockLightBudget();
                if (budgeted) {
                    peak = Math.max(peak, power(source) * scale);
                } else {
                    accents++;
                    maxAccentRange = Math.max(maxAccentRange, accentRange(source));
                }
                var lamp = source.lamp();
                var rule = source.ruleLight();
                double x, y, z, radius = 0;
                if (lamp != null) {
                    x = lamp.x();
                    y = lamp.y();
                    z = lamp.z();
                    // The sum of the two half-extents bounds every axis of a rotated face.
                    if (budgeted || lamp.width() > 1f || lamp.height() > 1f) {
                        radius = (lamp.width() + (double) lamp.height()) * 0.5;
                    }
                } else if (rule != null) {
                    x = rule.worldX();
                    y = rule.worldY();
                    z = rule.worldZ();
                } else {
                    x = ox + (double) sphereX(source, ox);
                    y = sphereY(source);
                    z = oz + (double) sphereZ(source, oz);
                }
                minX = Math.min(minX, x - radius);
                minY = Math.min(minY, y - radius);
                minZ = Math.min(minZ, z - radius);
                maxX = Math.max(maxX, x + radius);
                maxY = Math.max(maxY, y + radius);
                maxZ = Math.max(maxZ, z + radius);
            }
        }

        private boolean outside(BlockLights frame) {
            long controls = BlockLightIntensityControls.generation();
            if (controls != generation || originX != frame.originX || originZ != frame.originZ) {
                refresh(frame.originX, frame.originZ, controls);
            }
            if (muted == lights.size()) return true;
            double dx = Math.max(0, Math.max(minX - frame.cameraX, frame.cameraX - maxX));
            double dy = Math.max(0, Math.max(minY - frame.cameraY, frame.cameraY - maxY));
            double dz = Math.max(0, Math.max(minZ - frame.cameraZ, frame.cameraZ - maxZ));
            double d2 = dx * dx + dy * dy + dz * dz;
            // Reject a mixed section only when *both* independent budgets miss. In
            // particular, indicators have a fixed range even at arbitrarily low power.
            if (accents > 0) {
                if (!(d2 >= maxAccentRange * maxAccentRange)) return false;
                if (muted + accents == lights.size()) return true;
            }
            // Give every ordinary candidate the full exit band, including previously unselected lights.
            return d2 > HELD_LOCAL_SQ && Float.isFinite(peak)
                    && !TerrainLightReach.shouldDraw(peak, d2, frame.threshold, true);
        }
    }

    SectionReach sectionReach(List<Source> lights) {
        if (threshold <= 0 || lights.size() < 4) return null;
        return new SectionReach(lights);
    }

    private static int accentRange(Source source) {
        return source.type() == Emitter.LAMP_FACE ? LAMP_FACE_RANGE : INDICATOR_RANGE;
    }

    void gather(List<Source> sources, int merged, SectionReach reach) {
        this.sources += sources.size();
        mergedAway += merged;
        if (reach != null && reach.lights == sources && reach.outside(this)) {
            muted += reach.muted;
            outOfRange += reach.accents;
            hasRangedAccents |= reach.accents > 0; // Keep the two-block camera refresh even after a full miss.
            lowEnergy += sources.size() - reach.muted - reach.accents;
            skippedBySection += sources.size();
            return;
        }
        for (int i = 0; i < sources.size(); i++) {
            var light = sources.get(i);
            // A muted category must not occupy the local, cell or accent budget.
            float intensityScale = intensityScale(light);
            if (intensityScale <= 0f) {
                muted++;
                continue;
            }
            var lamp = light.lamp();
            var ruleLight = light.ruleLight();
            double dx, dy, dz;
            if (lamp != null) {
                dx = lamp.x() - cameraX;
                dy = lamp.y() - cameraY;
                dz = lamp.z() - cameraZ;
            } else if (ruleLight != null) {
                dx = ruleLight.worldX() - cameraX;
                dy = ruleLight.worldY() - cameraY;
                dz = ruleLight.worldZ() - cameraZ;
            } else if (connectivity != null) {
                // Measure the same scene-relative position we publish to the native light.
                dx = sphereX(light, originX) - (cameraX - originX);
                dy = sphereY(light) - cameraY;
                dz = sphereZ(light, originZ) - (cameraZ - originZ);
            } else {
                dx = light.x() + 0.5 - cameraX;
                dy = light.y() + 0.5 - cameraY;
                dz = light.z() + 0.5 - cameraZ;
            }
            // Use the same closest point before and after coplanar merging. A small
            // face can cross the local or power boundary while its center is still outside.
            // Keep legacy budget ordering and the separate accent ranges unchanged.
            boolean budgeted = light.usesBlockLightBudget();
            if (lamp != null && ((connectivity != null && budgeted) || lamp.width() > 1f || lamp.height() > 1f)) {
                var u = lamp.directionU();
                var v = lamp.directionV();
                double halfU = lamp.width() * 0.5;
                double halfV = lamp.height() * 0.5;
                double projU = -(dx * u.x + dy * u.y + dz * u.z);
                double projV = -(dx * v.x + dy * v.y + dz * v.z);
                double clampU = Math.max(-halfU, Math.min(halfU, projU));
                double clampV = Math.max(-halfV, Math.min(halfV, projV));
                dx += clampU * u.x + clampV * v.x;
                dy += clampU * u.y + clampV * v.y;
                dz += clampU * u.z + clampV * v.z;
            }
            double distance = dx * dx + dy * dy + dz * dz;
            if (!budgeted) {
                // A camera move can bring even the last culled accent back into range.
                hasRangedAccents = true;
                int range = accentRange(light);
                if (distance >= range * range) {
                    outOfRange++;
                    continue;
                }
            } else {
                if (connectivity != null && connectivity.canFilter() && !canReach(light)) {
                    occluded++;
                    continue;
                }
                // Keep GTNH's local quota intact, including saturated blue and small emissive faces.
                if (distance > LOCAL_RADIUS * LOCAL_RADIUS) {
                    boolean held = threshold > 0f ? previousSelected.contains(light) : retained.containsKey(light);
                    // Keep weak local lamps for the same 1.5x squared-distance band on exit.
                    if (threshold > 0f && (!held || distance > HELD_LOCAL_SQ)
                            && !TerrainLightReach.shouldDraw(power(light) * intensityScale, distance, threshold, held)) {
                        lowEnergy++;
                        continue;
                    }
                    if (held) distance = LOCAL_RADIUS * LOCAL_RADIUS
                            + (distance - LOCAL_RADIUS * LOCAL_RADIUS) * RETAINED_DISTANCE_SCALE;
                } else if (connectivity != null && distance < LOCAL_RADIUS * LOCAL_RADIUS
                        && previousSelected.contains(light)) {
                    // Budget ties only. Never move a light across the local quota boundary
                    // or use this adjusted distance for power, visibility or native radiance.
                    distance *= RETAINED_DISTANCE_SCALE;
                }
            }
            selection.gather(light, distance);
        }
    }

    private boolean canReach(Source source) {
        var ruleLight = source.ruleLight();
        if (ruleLight != null) {
            return connectivity.reachable((int) Math.floor(ruleLight.worldX()),
                    (int) Math.floor(ruleLight.worldY()), (int) Math.floor(ruleLight.worldZ()));
        }
        var lamp = source.lamp();
        if (lamp == null) {
            // Wall torches and multipart offsets stay in their source voxel.
            return connectivity.reachable(source.x(), source.y() + (source.opaque()
                    && source.type() != Emitter.MULTIPART ? 1 : 0), source.z());
        }
        // A merged panel may span a divider. Any reachable emitting cell keeps the entire panel.
        var u = lamp.directionU();
        var v = lamp.directionV();
        double x = (Math.abs(u.x) * lamp.width() + Math.abs(v.x) * lamp.height()) * 0.5;
        double y = (Math.abs(u.y) * lamp.width() + Math.abs(v.y) * lamp.height()) * 0.5;
        double z = (Math.abs(u.z) * lamp.width() + Math.abs(v.z) * lamp.height()) * 0.5;
        for (int iy = (int) Math.floor(lamp.y() - y); iy <= lamp.y() + y; iy++) {
            for (int iz = (int) Math.floor(lamp.z() - z); iz <= lamp.z() + z; iz++) {
                for (int ix = (int) Math.floor(lamp.x() - x); ix <= lamp.x() + x; ix++) {
                    if (connectivity.reachable(ix, iy, iz)) return true;
                }
            }
        }
        return false;
    }

    private static float intensityScale(Source source) {
        var rule = source.ruleLight();
        return rule == null ? BlockLightIntensityControls.multiplierFor(source.type())
                : BlockLightIntensityControls.get(rule.category());
    }

    // Unscaled reference for the reach threshold. Apply the user's scale to candidates only.
    static float power(Source source) {
        if (source.ruleLight() != null) return source.ruleLight().power();
        var lamp = source.lamp();
        if (lamp != null) {
            return LightPowerPolicy.of(LightShape.RECT, 0f, 0f, lamp.width(), lamp.height(),
                    lamp.red(), lamp.green(), lamp.blue());
        }
        float intensity = sphereIntensity(source);
        var color = sphereColor(source);
        return LightPowerPolicy.of(LightShape.SPHERE, sphereRadius(source), 0f, 0f, 0f,
                intensity * color.red(), intensity * color.green(), intensity * color.blue());
    }

    // Wall torches use the flame particle origin. Multipart lights sit inside their cover.
    private static float sphereX(Source source, int originX) {
        float x = source.x() - originX + 0.5f;
        int side = source.orientation();
        return switch (source.type()) {
            case TORCH -> side == 1 ? x - 0.27f : side == 2 ? x + 0.27f : x;
            case MULTIPART -> side == 4 ? x - 0.20f : side == 5 ? x + 0.20f : x;
            default -> x;
        };
    }

    private static float sphereY(Source source) {
        int side = source.orientation();
        if (source.type() == Emitter.MULTIPART) {
            float y = source.y() + 0.5f;
            return side == 0 ? y - 0.20f : side == 1 ? y + 0.20f : y;
        }
        float y = source.y() + (source.opaque() ? 1.06f : 0.7f);
        return source.type() == Emitter.TORCH && side >= 1 && side <= 4 ? y + 0.22f : y;
    }

    private static float sphereZ(Source source, int originZ) {
        float z = source.z() - originZ + 0.5f;
        int side = source.orientation();
        return switch (source.type()) {
            case TORCH -> side == 3 ? z - 0.27f : side == 4 ? z + 0.27f : z;
            case MULTIPART -> side == 2 ? z - 0.20f : side == 3 ? z + 0.20f : z;
            default -> z;
        };
    }

    private static float sphereRadius(Source source) {
        return source.type() == Emitter.TORCH ? TORCH_RADIUS
                : source.type() == Emitter.MULTIPART ? 0.11f : GENERIC_LIGHT_RADIUS;
    }

    private static float sphereIntensity(Source source) {
        return source.level() * (source.type() == Emitter.TORCH ? TORCH_RADIANCE_PER_LEVEL : GENERIC_RADIANCE_PER_LEVEL);
    }

    private static BlockLightColor sphereColor(Source source) {
        if (source.color() != null) return source.color();
        return source.type() == Emitter.TORCH || source.type() == Emitter.LAVA
                ? BlockLightColor.WARM : BlockLightColor.NEUTRAL;
    }

    void draw() {
        if (dirty) {
            selection.choose(selected, maxLights);
            eligible = selection.ordinary.size() + selection.accents.size();
            budgetDropped = eligible - selected.size();
            selectionDependsOnCamera = selection.ordinary.size() > maxLights || hasRangedAccents
                    || threshold > 0f && (lowEnergy > 0 || !selection.ordinary.isEmpty());
            selection.clear();
            long intensityGen = BlockLightIntensityControls.generation();
            boolean sameOrigin = reconciled && originX == reconciledOriginX && originZ == reconciledOriginZ
                    && intensityGen == reconciledIntensityGeneration;
            if (!sameOrigin || !selected.equals(previousSelected)) {
                placements.clear();
                int added = 0;
                int indicators = 0;
                for (var source : selected) {
                    if (!previousSelected.contains(source)) added++;
                    if (intensityScale(source) <= 0f) continue;
                    var next = sameOrigin ? retained.get(source) : null;
                    if (next == null) next = new Placement(source, originX, originZ, intensityGen, source.key());
                    var key = next.key();
                    nextRetained.put(source, next);
                    var prior = placements.putIfAbsent(key, next);
                    if (prior != null) {
                        if (preferState(prior.source(), source) == source) placements.put(key, next);
                    } else if (source.lamp() != null && !source.type().isBlockFace()) indicators++;
                }
                if (active != null) active.reconcile(placements);
                selectedIn += added;
                selectedOut += previousSelected.size() + added - selected.size();
                var old = retained;
                retained = nextRetained;
                nextRetained = old;
                nextRetained.clear();
                var spare = previousSelected;
                previousSelected = selected;
                selected = spare;
                reconcileCount++;
                indicatorCount = indicators;
                reconciledOriginX = originX;
                reconciledOriginZ = originZ;
                reconciledIntensityGeneration = intensityGen;
                reconciled = true;
            }
            dirty = false;
        }
        if (active != null) active.drawAll();
    }

    static void chooseLights(List<Candidate> candidates, HashSet<Source> selected) {
        chooseLights(candidates, selected, MAX_LIGHTS);
    }

    static void chooseLights(List<Candidate> candidates, HashSet<Source> selected, int maxLights) {
        var selection = new Selection();
        for (var candidate : candidates) selection.gather(candidate.source(), candidate.distance());
        selection.choose(selected, maxLights);
    }

    /** Ordinary and accent lights use independent quotas and never compete for the same slots. */
    private static final class Selection {
        private final ArrayList<Candidate> ordinary = new ArrayList<>();
        private final ArrayList<Candidate> accents = new ArrayList<>();
        private final CellCounts counts = new CellCounts();
        private final ArrayList<Candidate> scratch = new ArrayList<>();
        private long[] distanceKeys = new long[0];
        private Candidate[] ordered = new Candidate[0];

        // One slot per currently gathered source. Only Source escapes into the selected set.
        void gather(Source source, double distance) {
            int i = ordinary.size() + accents.size();
            if (i == scratch.size()) scratch.add(new Candidate(source, distance));
            var candidate = scratch.get(i);
            candidate.source = source;
            candidate.distance = distance;
            (source.usesBlockLightBudget() ? ordinary : accents).add(candidate);
        }

        void clear() {
            for (int i = 0, n = ordinary.size() + accents.size(); i < n; i++) scratch.get(i).source = null;
            ordinary.clear();
            accents.clear();
        }

        void choose(HashSet<Source> selected, int budgetLimit) {
            selected.clear();
            int limit = Math.max(1, budgetLimit);
            if (ordinary.size() <= limit) {
                for (int i = 0; i < ordinary.size(); i++) selected.add(ordinary.get(i).source());
            } else {
                chooseOrdinary(selected, limit);
            }
            if (accents.isEmpty()) return;
            int lampFaceBudget = Math.min(MAX_LAMP_FACES, Math.max(32, limit / 3));
            int indicators = 0, lampFaces = 0;
            accents.sort(BY_DISTANCE);
            for (var candidate : accents) {
                if (candidate.distance() >= LAMP_FACE_RANGE * LAMP_FACE_RANGE) break;
                if (indicators >= MAX_INDICATORS && lampFaces >= lampFaceBudget) break;
                var source = candidate.source();
                if (source.type() == Emitter.LAMP_FACE) {
                    if (lampFaces < lampFaceBudget && selected.add(source)) lampFaces++;
                } else if (candidate.distance() < INDICATOR_RANGE * INDICATOR_RANGE
                        && indicators < MAX_INDICATORS && selected.add(source)) indicators++;
            }
        }

        private void chooseOrdinary(HashSet<Source> selected, int limit) {
            sortOrdinary();
            int localQuota = Math.min(LOCAL_LIGHTS, Math.max(1, limit / 2));
            int first = 0;
            while (first < ordinary.size() && selected.size() < localQuota) {
                var candidate = ordinary.get(first);
                if (candidate.distance() >= LOCAL_RADIUS * LOCAL_RADIUS) break;
                selected.add(candidate.source());
                first++;
            }
            counts.clear();
            // Locals do not consume area slots. Skip their prefix on every subsequent pass.
            for (int quota = 1; quota <= LIGHTS_PER_CELL && selected.size() < limit; quota *= 2) {
                for (int i = first; i < ordinary.size() && selected.size() < limit; i++) {
                    counts.admit(ordinary.get(i), quota, selected);
                }
            }
            // Backfill dense corridors in the original nearest-first order.
            for (int i = first; i < ordinary.size() && selected.size() < limit; i++) {
                var candidate = ordinary.get(i);
                if (candidate.cell != 0) selected.add(candidate.source());
            }
        }

        private void sortOrdinary() {
            int n = ordinary.size();
            if (n < 1024) {
                ordinary.sort(BY_DISTANCE);
                return;
            }
            if (distanceKeys.length < n) {
                int capacity = n + (n >> 1);
                distanceKeys = new long[capacity];
                ordered = new Candidate[capacity];
            }
            // Squared distances are nonnegative. The rounded key is monotone, never final:
            // refine collisions using the original double, XYZ and stable enumeration order.
            for (int i = 0; i < n; i++) {
                int coarse = Float.floatToIntBits((float) ordinary.get(i).distance());
                distanceKeys[i] = ((long) coarse << 32) | i;
            }
            Arrays.sort(distanceKeys, 0, n);
            int first = 0;
            for (int i = 0; i < n; i++) {
                ordered[i] = ordinary.get((int) distanceKeys[i]);
                if (i + 1 == n || (distanceKeys[i] >>> 32) != (distanceKeys[i + 1] >>> 32)) {
                    if (i > first) Arrays.sort(ordered, first, i + 1, BY_DISTANCE);
                    first = i + 1;
                }
            }
            for (int i = 0; i < n; i++) ordinary.set(i, ordered[i]);
            Arrays.fill(ordered, 0, n, null);
        }
    }

    private static long packCell(int cx, int cy, int cz) {
        return ((long) cx & 0x3FFFFFL) | (((long) cy & 0xFFFFFL) << 22) | (((long) cz & 0x3FFFFFL) << 42);
    }

    static LightInfo describe(Source source, int originX, int originZ) {
        if (source.ruleLight() != null) return source.ruleLight().describe(originX, originZ);
        float userScale = BlockLightIntensityControls.multiplierFor(source.type());
        var lamp = source.lamp();
        if (lamp != null) {
            var u = lamp.directionU();
            var v = lamp.directionV();
            var outward = lamp.outward();
            var panel = LightInfoRectEXT.builder()
                    .position((float) (lamp.x() - originX), (float) lamp.y(), (float) (lamp.z() - originZ))
                    .xAxis(u.x, u.y, u.z).xSize(lamp.width())
                    .yAxis(v.x, v.y, v.z).ySize(lamp.height())
                    .direction(outward.x, outward.y, outward.z).volumetricRadianceScale(0f).build();
            return LightInfo.builder()
                    .radiance(lamp.red() * userScale, lamp.green() * userScale, lamp.blue() * userScale)
                    .rectExt(panel).build();
        }
        float intensity = sphereIntensity(source) * userScale;
        var color = sphereColor(source);
        var shape = LightInfoSphereEXT.builder()
                .position(sphereX(source, originX), sphereY(source), sphereZ(source, originZ))
                .radius(sphereRadius(source))
                .build();
        return LightInfo.builder()
                .radiance(intensity * color.red(), intensity * color.green(), intensity * color.blue())
                .sphereExt(shape).build();
    }

    int activeCount() { return active == null ? placements.size() : active.size(); }
    int indicatorCount() { return indicatorCount; }
    int reconcileCount() { return reconcileCount; }

    String selectionStatus() {
        return "lights raw=" + (sources + mergedAway) + " merged=" + sources + " range=" + outOfRange
                + " sealed=" + occluded + " power=" + lowEnergy + " flood="
                + (connectivity == null ? "off" : connectivity.status())
                + " eligible=" + eligible + " budgetDropped=" + budgetDropped + " active=" + activeCount()
                + " added=" + selectedIn + " removed=" + selectedOut + " reconciles=" + reconcileCount
                + " muted=" + muted + " skippedBySection=" + skippedBySection;
    }

    void reset() {
        selected.clear();
        previousSelected.clear();
        retained.clear();
        nextRetained.clear();
        placements.clear();
        selection.clear();
        reconciled = false;
        reconciledIntensityGeneration = -1L;
        selectionDependsOnCamera = true;
        hasRangedAccents = false;
        indicatorCount = 0;
        selectedIn = selectedOut = 0;
        skippedBySection = 0;
        sources = mergedAway = outOfRange = occluded = lowEnergy = muted = eligible = budgetDropped = reconcileCount = 0;
        if (connectivity != null) connectivity.clear();
        invalidate();
    }

    enum Emitter {
        TORCH, LAVA, GENERIC, MULTIPART, LAMP_FACE, GLOWSTONE_FACE, DECORATIVE_FACE, MICROBLOCK_FACE,
        FURNACE_FACE, LAVA_FACE, RULE;

        boolean isBlockFace() {
            return this == LAMP_FACE || this == GLOWSTONE_FACE || this == DECORATIVE_FACE
                    || this == MICROBLOCK_FACE || this == FURNACE_FACE || this == LAVA_FACE;
        }
    }
    record Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque, Lamp lamp,
                  BlockLightColor color, int slot, BlockLightRuleManager.ResolvedLight ruleLight) {
        Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque) {
            this(x, y, z, level, type, orientation, opaque, null, null, 0, null);
        }

        Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque, Lamp lamp,
               BlockLightColor color, int slot) {
            this(x, y, z, level, type, orientation, opaque, lamp, color, slot, null);
        }

        boolean usesBlockLightBudget() { return lamp == null || type.isBlockFace() && type != Emitter.LAMP_FACE; }

        EmitterKey key() { return new EmitterKey(x, y, z, type, type.isBlockFace() ? null : lamp, slot); }
    }
    record Lamp(double x, double y, double z, float width, float height, Vector3f directionU, Vector3f directionV,
                Vector3f outward, float red, float green, float blue) {
        Source source() {
            return new Source((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z),
                    0, Emitter.GENERIC, 0, false, this, null, 0);
        }
    }
    static final class Candidate {
        private Source source;
        private double distance;
        private int cell;

        Candidate(Source source, double distance) {
            this.source = source;
            this.distance = distance;
        }

        Source source() { return source; }
        double distance() { return distance; }
    }
    record EmitterKey(int x, int y, int z, Emitter type, Lamp lamp, int slot) {}
    private record Placement(Source source, int originX, int originZ, long intensityGeneration, EmitterKey key) {}
    private record PlaneGroup(Emitter type, int orientation, int plane, int planePosBits, int level, int sizeBits,
                              int redBits, int greenBits, int blueBits) {}

    /** Stable indices let later quota passes reuse the first cell lookup, even after rehashing. */
    private static final class CellCounts {
        private long[] keys = new long[64];
        private int[] values = new int[64];
        private byte[] admitted = new byte[64];
        private int size;

        void clear() {
            if (size != 0) {
                Arrays.fill(values, 0);
                size = 0;
            }
        }

        void admit(Candidate candidate, int quota, HashSet<Source> selected) {
            if (quota == 1) {
                var source = candidate.source();
                candidate.cell = index(packCell(source.x() >> 5, source.y() >> 5, source.z() >> 5));
            }
            int cell = candidate.cell;
            if (cell == 0 || admitted[cell] >= quota) return;
            if (selected.add(candidate.source())) admitted[cell]++;
            // Already counted or a duplicate. Neither needs to be hashed again.
            candidate.cell = 0;
        }

        private int index(long key) {
            if (size * 2 >= keys.length) rehash();
            int mask = keys.length - 1;
            int slot = mix(key) & mask;
            while (values[slot] != 0) {
                if (keys[slot] == key) return values[slot];
                slot = (slot + 1) & mask;
            }
            keys[slot] = key;
            values[slot] = ++size;
            admitted[size] = 0;
            return size;
        }

        private void rehash() {
            long[] oldKeys = keys;
            int[] oldValues = values;
            int newLen = oldKeys.length << 1;
            keys = new long[newLen];
            values = new int[newLen];
            admitted = Arrays.copyOf(admitted, newLen);
            int mask = newLen - 1;
            for (int i = 0; i < oldKeys.length; i++) {
                int v = oldValues[i];
                if (v == 0) continue;
                long k = oldKeys[i];
                int slot = mix(k) & mask;
                while (values[slot] != 0) slot = (slot + 1) & mask;
                keys[slot] = k;
                values[slot] = v;
            }
        }

        private static int mix(long key) {
            long h = key ^ (key >>> 33);
            h *= 0xff51afd7ed558ccdL;
            h ^= h >>> 33;
            return (int) h;
        }
    }
}
