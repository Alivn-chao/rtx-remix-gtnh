package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.core.RemixLightStore;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import net.minecraft.block.BlockTorch;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

final class BlockLights {
    private static final int LOCAL_RADIUS = 28;
    private static final int LOCAL_LIGHTS = 64;
    private static final int MAX_LIGHTS = 256;
    private static final int MAX_INDICATORS = 20;
    private static final int INDICATOR_RANGE = 20;
    private static final int LIGHTS_PER_CELL = 4;
    private static final ForgeDirection[] DECORATIVE_FACES = {
            ForgeDirection.UP, ForgeDirection.DOWN, ForgeDirection.NORTH, ForgeDirection.SOUTH,
            ForgeDirection.WEST, ForgeDirection.EAST
    };
    private static final Comparator<Candidate> BY_DISTANCE = Comparator.comparingDouble(Candidate::distance)
            .thenComparingInt(candidate -> candidate.source().x())
            .thenComparingInt(candidate -> candidate.source().y())
            .thenComparingInt(candidate -> candidate.source().z());
    private final RetainedLightRegistry<EmitterKey, Placement> active;
    private final HashSet<Source> selected = new HashSet<>();
    private final HashMap<EmitterKey, Placement> placements = new HashMap<>();
    private final List<Candidate> candidates = new ArrayList<>();
    private double cameraX, cameraY, cameraZ;
    private int originX, originZ;
    private boolean dirty = true;
    private int indicatorCount;
    BlockLights(RemixLightStore lights) {
        active = lights.registry(placement -> describe(placement.source(), placement.originX(), placement.originZ()));
    }

    static List<Source> read(World world, TerrainSection section, AtlasMaterials atlas) {
        int cx = section.x() >> 4;
        int cy = section.y() >> 4;
        int cz = section.z() >> 4;
        var provider = world.getChunkProvider();
        if (cy < 0 || !provider.chunkExists(cx, cz)) return List.of();
        var storage = provider.provideChunk(cx, cz).getBlockStorageArray();
        if (cy >= storage.length || storage[cy] == null) return List.of();

        var lights = new ArrayList<Source>();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    var block = storage[cy].getBlockByExtId(x, y, z);
                    if (block == Blocks.air) continue;
                    var lampKind = ModLampColors.kind(block);
                    if (lampKind == ModLampColors.Kind.OTHER && storage[cy].getExtBlocklightValue(x, y, z) == 0) continue;
                    int wx = section.x() + x, wy = section.y() + y, wz = section.z() + z;
                    if (lampKind.isDecorative()) {
                        var fixture = ModLampColors.decorative(lampKind, block, world, wx, wy, wz,
                                storage[cy].getExtBlockMetadata(x, y, z), atlas);
                        if (fixture != null) {
                            var face = exposedFace(world, wx, wy, wz);
                            if (face != ForgeDirection.UNKNOWN) lights.add(new Source(wx, wy, wz, fixture.level(),
                                    Emitter.DECORATIVE, face.ordinal(), true, null, fixture.color(), 0));
                        }
                        continue;
                    }
                    if (lampKind != ModLampColors.Kind.OTHER) {
                        var fixtures = ModLampColors.read(lampKind, world.getTileEntity(wx, wy, wz),
                                storage[cy].getExtBlockMetadata(x, y, z));
                        if (fixtures != null) {
                            for (var fixture : fixtures) lights.add(fromFixture(wx, wy, wz, block.isOpaqueCube(), fixture));
                            continue;
                        }
                    }
                    int level = Math.min(15, block.getLightValue(world, wx, wy, wz));
                    if (level <= 0) continue;
                    var type = block instanceof BlockTorch ? Emitter.TORCH
                            : block.getMaterial() == Material.lava ? Emitter.LAVA : Emitter.GENERIC;
                    if (type == Emitter.LAVA && world.getBlock(wx, wy + 1, wz).getMaterial() == Material.lava) continue;
                    int orientation = type == Emitter.TORCH ? world.getBlockMetadata(wx, wy, wz) : 0;
                    var color = block == Blocks.redstone_torch ? BlockLightColor.REDSTONE
                            : block == Blocks.torch || type == Emitter.LAVA ? null : atlas.lightColor(block, world, wx, wy, wz);
                    lights.add(new Source(wx, wy, wz, level, type, orientation, block.isOpaqueCube(), null, color, 0));
                }
            }
        }
        return lights;
    }

    private static ForgeDirection exposedFace(World world, int x, int y, int z) {
        for (var face : DECORATIVE_FACES) {
            int nx = x + face.offsetX, ny = y + face.offsetY, nz = z + face.offsetZ;
            if (!world.getBlock(nx, ny, nz).isNormalCube(world, nx, ny, nz)) return face;
        }
        return ForgeDirection.UNKNOWN;
    }

    private static Source fromFixture(int x, int y, int z, boolean opaque, ModLampColors.Fixture fixture) {
        var type = fixture.slot() == 0 ? Emitter.GENERIC : Emitter.MULTIPART;
        return new Source(x, y, z, fixture.level(), type, fixture.side(), opaque, null, fixture.color(), fixture.slot());
    }

    void invalidate() { dirty = true; }

    boolean beginFrame(double x, double y, double z, int sceneOriginX, int sceneOriginZ) {
        if (originX != sceneOriginX || originZ != sceneOriginZ) {
            originX = sceneOriginX;
            originZ = sceneOriginZ;
            invalidate();
        }
        double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ;
        dirty |= dx * dx + dy * dy + dz * dz >= 4;
        if (dirty) {
            cameraX = x;
            cameraY = y;
            cameraZ = z;
            candidates.clear();
        }
        return dirty;
    }

    void gather(List<Source> sources) {
        for (var light : sources) {
            var lamp = light.lamp();
            double dx = (lamp == null ? light.x() + 0.5 : lamp.x()) - cameraX;
            double dy = (lamp == null ? light.y() + 0.5 : lamp.y()) - cameraY;
            double dz = (lamp == null ? light.z() + 0.5 : lamp.z()) - cameraZ;
            candidates.add(new Candidate(light, dx * dx + dy * dy + dz * dz));
        }
    }

    void draw() {
        if (dirty) {
            chooseLights(candidates, selected);
            candidates.clear();
            placements.clear();
            for (var source : selected) placements.put(source.key(), new Placement(source, originX, originZ));
            active.reconcile(placements);
            indicatorCount = (int) selected.stream().filter(source -> source.lamp() != null).count();
            dirty = false;
        }
        active.drawAll();
    }

    static void chooseLights(List<Candidate> candidates, HashSet<Source> selected) {
        candidates.sort(BY_DISTANCE);
        selected.clear();
        for (var candidate : candidates) {
            if (selected.size() >= LOCAL_LIGHTS || candidate.distance() >= LOCAL_RADIUS * LOCAL_RADIUS) break;
            if (candidate.source().lamp() != null) continue;
            selected.add(candidate.source());
        }
        var counts = new HashMap<Cell, Integer>();
        // Give separate areas a light before filling the remaining slots with nearby clusters.
        for (int quota = 1; quota <= LIGHTS_PER_CELL && selected.size() < MAX_LIGHTS; quota *= 2) {
            for (var candidate : candidates) {
                if (selected.size() >= MAX_LIGHTS) break;
                var source = candidate.source();
                if (source.lamp() != null || selected.contains(source)) continue;
                var cell = new Cell(source.x() >> 5, source.y() >> 5, source.z() >> 5);
                int count = counts.getOrDefault(cell, 0);
                if (count < quota) {
                    selected.add(source);
                    counts.put(cell, count + 1);
                }
            }
        }
        int indicators = 0;
        for (var candidate : candidates) {
            if (indicators >= MAX_INDICATORS || candidate.distance() >= INDICATOR_RANGE * INDICATOR_RANGE) break;
            if (candidate.source().lamp() != null && selected.add(candidate.source())) indicators++;
        }
    }

    static LightInfo describe(Source source, int originX, int originZ) {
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
            return LightInfo.builder().radiance(lamp.red(), lamp.green(), lamp.blue()).rectExt(panel).build();
        }
        // A Minecraft torch is a small, high-radiance source. Use the upstream authored
        // radiance and radius and place it at the 1.7.10 flame particle's origin.
        boolean torch = source.type() == Emitter.TORCH;
        boolean wallTorch = torch && source.orientation() >= 1 && source.orientation() <= 4;
        float x = source.x() - originX + 0.5f;
        float y = source.y() + (source.opaque() ? 1.06f : 0.7f);
        float z = source.z() - originZ + 0.5f;
        if (wallTorch) {
            y += 0.22f;
            switch (source.orientation()) {
                case 1 -> x -= 0.27f;
                case 2 -> x += 0.27f;
                case 3 -> z -= 0.27f;
                case 4 -> z += 0.27f;
            }
        }
        if (source.type() == Emitter.MULTIPART) {
            y = source.y() + 0.5f;
            switch (source.orientation()) {
                case 0 -> y -= 0.20f;
                case 1 -> y += 0.20f;
                case 2 -> z -= 0.20f;
                case 3 -> z += 0.20f;
                case 4 -> x -= 0.20f;
                case 5 -> x += 0.20f;
            }
        }
        if (source.type() == Emitter.DECORATIVE) {
            var face = ForgeDirection.getOrientation(source.orientation());
            x += 0.56f * face.offsetX;
            y = source.y() + 0.5f + 0.56f * face.offsetY;
            z += 0.56f * face.offsetZ;
        }
        float intensity = source.level() * (torch ? 5f * 7.5f * 3f : 5f * 5f);
        var color = source.color() != null ? source.color()
                : torch || source.type() == Emitter.LAVA ? BlockLightColor.WARM : BlockLightColor.NEUTRAL;
        var shape = LightInfoSphereEXT.builder()
                .position(x, y, z)
                .radius(torch ? 0.08f : source.type() == Emitter.MULTIPART ? 0.11f : 0.18f)
                .build();
        return LightInfo.builder()
                .radiance(intensity * color.red(), intensity * color.green(), intensity * color.blue())
                .sphereExt(shape).build();
    }

    int activeCount() { return active.size(); }
    int indicatorCount() { return indicatorCount; }

    void reset() {
        selected.clear();
        placements.clear();
        candidates.clear();
        indicatorCount = 0;
        invalidate();
    }

    enum Emitter { TORCH, LAVA, GENERIC, MULTIPART, DECORATIVE }
    record Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque, Lamp lamp,
                  BlockLightColor color, int slot) {
        Source(int x, int y, int z, int level, Emitter type, int orientation, boolean opaque) {
            this(x, y, z, level, type, orientation, opaque, null, null, 0);
        }

        EmitterKey key() { return new EmitterKey(x, y, z, type, lamp, slot); }
    }
    record Lamp(double x, double y, double z, float width, float height, Vector3f directionU, Vector3f directionV,
                Vector3f outward, float red, float green, float blue) {
        Source source() {
            return new Source((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z),
                    0, Emitter.GENERIC, 0, false, this, null, 0);
        }
    }
    record Candidate(Source source, double distance) {}
    record EmitterKey(int x, int y, int z, Emitter type, Lamp lamp, int slot) {}
    private record Placement(Source source, int originX, int originZ) {}
    private record Cell(int x, int y, int z) {}
}
