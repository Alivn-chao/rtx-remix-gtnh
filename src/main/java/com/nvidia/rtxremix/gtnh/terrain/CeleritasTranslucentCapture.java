package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import net.minecraft.block.Block;
import net.minecraft.block.BlockPane;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.world.World;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

/** Separates native physical surfaces from the translucent geometry still drawn by Celeritas. */
public final class CeleritasTranslucentCapture {
    // Compact UVs are quantized to 17 bits. Account for one encoded step at a sprite boundary.
    private static final float UV_STEP = 1f / 131072;
    private static final float INWARD = 1f / 256;
    private static final TerrainScene.Layer[] PROFILES = {
            TerrainScene.Layer.WATER, TerrainScene.Layer.WATER_COLD, TerrainScene.Layer.WATER_SWAMP,
            TerrainScene.Layer.STAINED_GLASS, TerrainScene.Layer.STAINED_GLASS_PANE,
            TerrainScene.Layer.CLEAR_GLASS, TerrainScene.Layer.CLEAR_GLASS_PANE,
            TerrainScene.Layer.ICE,
            TerrainScene.Layer.BUILDCRAFT_OIL,
            TerrainScene.Layer.IC2_REINFORCED_GLASS,
            TerrainScene.Layer.BW_BOROSILICATE_GLASS, TerrainScene.Layer.BW_HIGH_TIER_BOROSILICATE_GLASS,
            TerrainScene.Layer.BW_EXTRA_BOROSILICATE_GLASS, TerrainScene.Layer.BW_TRANSPARENT_BOROSILICATE_GLASS,
            TerrainScene.Layer.GT_EXOFOUNDRY_GLASS,
            TerrainScene.Layer.FUTURE_GLASS, TerrainScene.Layer.ZTONES_GLASS, TerrainScene.Layer.TINKERS_STAINED_GLASS,
            TerrainScene.Layer.TINKERS_STAINED_GLASS_PANE, TerrainScene.Layer.CHISEL_BUBBLE_GLASS,
            TerrainScene.Layer.CHISEL_PANEL_GLASS, TerrainScene.Layer.CHISEL_FANCY_GLASS,
            TerrainScene.Layer.CHISEL_BORDERLESS_GLASS, TerrainScene.Layer.CHISEL_FORESTRY_GLASS,
            TerrainScene.Layer.CHISEL_STAINED_GLASS_PANE,
            TerrainScene.Layer.HOST_CUTOUT, TerrainScene.Layer.MACHINE, TerrainScene.Layer.GRASS_BLOCK
    };
    private static final int HOST_CUTOUT = Arrays.asList(PROFILES).indexOf(TerrainScene.Layer.HOST_CUTOUT);

    public record Input(TerrainVertexFormat format, ByteBuffer vertices, int buildTime,
            CeleritasTranslucentProvenance.SectionSnapshot provenance, boolean requireProvenance) {
        public Input(TerrainVertexFormat format, ByteBuffer vertices) {
            this(format, vertices, 0, null, false);
        }
    }

    private CeleritasTranslucentCapture() {}

    public static List<TerrainScene.RawSurface> captureOpaque(World world, TerrainSection section,
            TerrainScene.RawSurface opaque, TerrainOptics optics, boolean clearGlass) {
        int cx = section.x() >> 4, cy = section.y() >> 4, cz = section.z() >> 4;
        var provider = world.getChunkProvider();
        if (cy < 0 || !provider.chunkExists(cx, cz)) return List.of(opaque);
        var storages = provider.provideChunk(cx, cz).getBlockStorageArray();
        if (cy >= storages.length) return List.of(opaque);
        var storage = storages[cy];
        if (storage == null || storage.isEmpty()) return List.of(opaque);

        var glass = Blocks.glass;
        var glassPane = Blocks.glass_pane;
        var alloyGlass = optics.ic2GlassBlock();
        var machines = optics.gtMachineBlock();
        var grass = Blocks.grass;
        int present = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    var block = storage.getBlockByExtId(x, y, z);
                    if (block == Blocks.air) continue;
                    if (clearGlass && block == glass) present |= 1;
                    else if (clearGlass && block == glassPane) present |= 2;
                    else if (alloyGlass != null && block == alloyGlass) present |= 4;
                    else if (machines != null && block == machines) present |= 8;
                    else if (block == grass) present |= 16;
                }
            }
        }
        if (present == 0) return List.of(opaque);
        return captureOpaque(opaque, optics, clearGlass, storage::getBlockByExtId, machines, present);
    }

    static List<TerrainScene.RawSurface> captureOpaque(TerrainScene.RawSurface opaque, TerrainOptics optics,
            boolean clearGlass, BlockAt blockAt, Block machines) {
        return captureOpaque(opaque, optics, clearGlass, blockAt, machines, clearGlass ? 31 : (4 | 8 | 16));
    }

    private static List<TerrainScene.RawSurface> captureOpaque(TerrainScene.RawSurface opaque, TerrainOptics optics,
            boolean clearGlass, BlockAt blockAt, Block machines, int present) {
        var cube = (present & 1) != 0 && clearGlass && Blocks.glass != null
                ? GlassSprite.sides(optics.glassLayer(Blocks.glass, 0), Blocks.glass, 0, null) : null;
        var pane = (present & 2) != 0 && clearGlass && Blocks.glass_pane != null
                ? GlassSprite.sides(optics.glassLayer(Blocks.glass_pane, 0), Blocks.glass_pane, 0,
                        ((BlockPane) Blocks.glass_pane).func_150097_e()) : null;
        var alloyGlass = (present & 4) != 0 ? optics.ic2GlassBlock() : null;
        var alloy = alloyGlass == null ? null : clearGlass
                ? GlassSprite.sides(optics.glassLayer(alloyGlass, 0), alloyGlass, 0, null)
                : new GlassSprite(TerrainScene.Layer.HOST_CUTOUT, List.of());
        boolean hasGlass = cube != null || pane != null || alloy != null;
        boolean hasOpaque = (present & (8 | 16)) != 0;
        if (!hasGlass && !hasOpaque) return List.of(opaque);
        GlassAt glassAt = !hasGlass ? null : (x, y, z) -> {
            var block = blockAt.at(x, y, z);
            if (block == null) return null;
            if (cube != null && block == Blocks.glass) return cube;
            if (pane != null && block == Blocks.glass_pane) return pane;
            if (alloy != null && block == alloyGlass) return alloy;
            return null;
        };
        OpaqueAt opaqueAt = !hasOpaque ? null : (x, y, z) -> {
            var block = blockAt.at(x, y, z);
            if (block == null) return null;
            if (machines != null && block == machines) return TerrainScene.Layer.MACHINE;
            return Blocks.grass != null && block == Blocks.grass ? TerrainScene.Layer.GRASS_BLOCK : null;
        };
        var surfaces = classify(new Input(opaque.format(), opaque.vertices()), null, null,
                (x, y, z) -> null, glassAt, opaque.layer(), opaqueAt);
        return surfaces.isEmpty() ? List.of(opaque) : surfaces;
    }

    public static List<TerrainScene.RawSurface> capture(World world, TerrainSection section, Input input,
            boolean water, boolean glass, boolean keepFallback, TerrainOptics optics) {
        if (!world.getChunkProvider().chunkExists(section.x() >> 4, section.z() >> 4)) return List.of();
        return capture(input, water, glass, keepFallback, optics,
                water ? SpriteBounds.of(Blocks.water.getIcon(1, 0)) : null,
                water ? SpriteBounds.of(Blocks.water.getIcon(2, 0)) : null,
                (x, y, z) -> world.getBlock(section.x() + x, section.y() + y, section.z() + z),
                (x, y, z) -> world.getBlockMetadata(section.x() + x, section.y() + y, section.z() + z),
                (x, y, z) -> {
                    int worldX = section.x() + x, worldY = section.y() + y, worldZ = section.z() + z;
                    var block = world.getBlock(worldX, worldY, worldZ);
                    return (block == Blocks.water || block == Blocks.flowing_water)
                            && optics.waterEnabled(block, world.getBlockMetadata(worldX, worldY, worldZ))
                            ? TerrainScene.waterLayer(world.getBiomeGenForCoords(worldX, worldZ)) : null;
                });
    }

    static List<TerrainScene.RawSurface> capture(Input input, boolean water, boolean glass, boolean keepFallback,
            TerrainOptics optics, SpriteBounds still, SpriteBounds flowing, BlockAt blockAt, MetaAt metaAt,
            WaterAt waterAt) {
        if (input.requireProvenance()) {
            var provenance = input.provenance();
            var faces = provenance != null && provenance.matchesBuild(input.buildTime()) ? provenance.faces() : null;
            if (faces == null || !faces.covers(input.vertices().remaining() / (4 * input.format().stride))) {
                return capture(input, null, null, (x, y, z) -> null, null, keepFallback);
            }
            var checked = new BitSet(4096);
            var accepted = new BitSet(4096);
            BlockAt gatedBlockAt = (x, y, z) -> {
                var entry = provenance.at(x, y, z);
                if (entry == null || !entry.trusted()) return null;
                int cell = x | (y << 4) | (z << 8);
                if (!checked.get(cell)) {
                    accepted.set(cell, entry.matches(blockAt.at(x, y, z), metaAt.at(x, y, z))
                            && provenance.matchesNeighborhood(x, y, z, blockAt, metaAt));
                    checked.set(cell);
                }
                return accepted.get(cell) ? entry.block() : null;
            };
            WaterAt gatedWaterAt = (x, y, z) -> gatedBlockAt.at(x, y, z) == null ? null : waterAt.profile(x, y, z);
            MetaAt capturedMetaAt = (x, y, z) -> provenance.at(x, y, z).meta();
            var glassAt = glass ? glassSprites(gatedBlockAt, capturedMetaAt, optics, blockAt, metaAt, water) : null;
            var classified = classify(input, water ? still : null, water ? flowing : null, gatedWaterAt, glassAt,
                    keepFallback ? TerrainScene.Layer.TRANSLUCENT_FALLBACK : null, null, faces);
            var oilBlock = optics.oilBlock();
            if (water && glass && oilBlock != null) {
                var contacts = new WaterOilContactFaces.Collector();
                for (var entry : provenance.entries().entrySet()) {
                    var obs = entry.getValue();
                    if (!obs.trusted() || !optics.isVanillaWater(obs.block())) continue;
                    int key = entry.getKey();
                    int x = CeleritasTranslucentProvenance.SectionSnapshot.cellX(key);
                    int y = CeleritasTranslucentProvenance.SectionSnapshot.cellY(key);
                    int z = CeleritasTranslucentProvenance.SectionSnapshot.cellZ(key);
                    var waterLayer = gatedWaterAt.profile(x, y, z);
                    if (waterLayer != null && waterLayer.isWater()) {
                        contacts.appendWaterBlock(waterLayer, blockAt, metaAt, oilBlock, x, y, z);
                    }
                }
                if (!contacts.isEmpty()) {
                    var combined = new ArrayList<TerrainScene.RawSurface>(classified.size() + 3);
                    combined.addAll(classified);
                    combined.addAll(contacts.buildSurfaces());
                    return combined;
                }
            }
            return classified;
        }
        var glassAt = glass ? glassSprites(blockAt, metaAt, optics, null, null, water) : null;
        return capture(input, water ? still : null, water ? flowing : null, waterAt, glassAt, keepFallback);
    }

    private static GlassAt glassSprites(BlockAt blockAt, MetaAt metaAt, TerrainOptics optics,
            BlockAt liveNeighbors, MetaAt liveMetas, boolean waterEnabled) {
        var cubes = Blocks.stained_glass == null ? null : new GlassSprite[16];
        var pane = Blocks.stained_glass_pane;
        var panes = pane == null ? null : new GlassSprite[16];
        var ice = Blocks.ice == null ? null : GlassSprite.sides(optics.glassLayer(Blocks.ice, 0), Blocks.ice, 0, null);
        if (cubes != null || panes != null) {
            for (int meta = 0; meta < 16; meta++) {
                if (cubes != null) {
                    cubes[meta] = GlassSprite.sides(optics.glassLayer(Blocks.stained_glass, meta), Blocks.stained_glass, meta, null);
                }
                if (panes != null) {
                    panes[meta] = GlassSprite.sides(optics.glassLayer(pane, meta), pane, meta, pane.func_150104_b(meta));
                }
            }
        }
        var bwTieredBlock = optics.bwTieredBlock();
        var bwTiered = bwTieredBlock == null ? null : blockSprites(optics, bwTieredBlock);
        var bwExtraBlock = optics.bwExtraBlock();
        var bwExtra = bwExtraBlock == null ? null : blockSprites(optics, bwExtraBlock);
        var gtGlass1Block = optics.gtGlass1Block();
        var gtGlass1 = gtGlass1Block == null ? null : blockSprites(optics, gtGlass1Block);
        var futureBlock = optics.futureGlassBlock();
        var future = futureBlock == null ? null : blockSprites(optics, futureBlock);
        var ztonesBlock = optics.ztonesGlassBlock();
        var ztones = ztonesBlock == null ? null : blockSprites(optics, ztonesBlock);
        var tinkersBlock = optics.tinkersStainedGlassBlock();
        var tinkers = tinkersBlock == null ? null : blockSprites(optics, tinkersBlock);
        var tinkersPaneBlock = optics.tinkersStainedPaneBlock();
        var tinkersPanes = tinkersPaneBlock == null ? null : blockSprites(optics, tinkersPaneBlock);
        var chisel = new HashMap<Block, GlassSprite[]>();
        var oilBlock = optics.oilBlock();
        var oil = liveNeighbors != null && oilBlock != null
                ? GlassSprite.sides(optics.modFluidLayer(oilBlock), oilBlock, 0, null) : null;
        return (x, y, z) -> {
            var block = blockAt.at(x, y, z);
            if (block == null) return null;
            if (cubes != null && block == Blocks.stained_glass) return cubes[metaAt.at(x, y, z) & 15];
            if (panes != null && block == pane) return panes[metaAt.at(x, y, z) & 15];
            if (ice != null && block == Blocks.ice) return ice;
            if (bwTiered != null && block == bwTieredBlock) return bwTiered[metaAt.at(x, y, z) & 15];
            if (bwExtra != null && block == bwExtraBlock) return bwExtra[metaAt.at(x, y, z) & 15];
            if (gtGlass1 != null && block == gtGlass1Block) return gtGlass1[metaAt.at(x, y, z) & 15];
            if (future != null && block == futureBlock) return future[metaAt.at(x, y, z) & 15];
            if (ztones != null && block == ztonesBlock) return ztones[metaAt.at(x, y, z) & 15];
            if (tinkers != null && block == tinkersBlock) return tinkers[metaAt.at(x, y, z) & 15];
            if (tinkersPanes != null && block == tinkersPaneBlock) return tinkersPanes[metaAt.at(x, y, z) & 15];
            if (optics.isChiselGlass(block)) {
                return chisel.computeIfAbsent(block, key -> blockSprites(optics, key))[metaAt.at(x, y, z) & 15];
            }
            if (oil != null && block == oilBlock
                    && !optics.touchesUnsupportedVanillaWater(liveNeighbors, liveMetas, waterEnabled, x, y, z)) return oil;
            return null;
        };
    }

    private static GlassSprite[] blockSprites(TerrainOptics optics, Block block) {
        var sprites = new GlassSprite[16];
        for (int meta = 0; meta < sprites.length; meta++) {
            sprites[meta] = GlassSprite.sides(optics.glassLayer(block, meta), block, meta, null);
        }
        return sprites;
    }

    static List<TerrainScene.RawSurface> capture(Input input, SpriteBounds still, SpriteBounds flowing, WaterAt waterAt) {
        return capture(input, still, flowing, waterAt, false);
    }

    static List<TerrainScene.RawSurface> capture(Input input, SpriteBounds still, SpriteBounds flowing, WaterAt waterAt,
            boolean keepFallback) {
        return capture(input, still, flowing, waterAt, null, keepFallback);
    }

    static List<TerrainScene.RawSurface> capture(Input input, SpriteBounds still, SpriteBounds flowing,
            WaterAt waterAt, GlassAt glassAt, boolean keepFallback) {
        return classify(input, still, flowing, waterAt, glassAt,
                keepFallback ? TerrainScene.Layer.TRANSLUCENT_FALLBACK : null);
    }

    static List<TerrainScene.RawSurface> classify(Input input, SpriteBounds still, SpriteBounds flowing,
            WaterAt waterAt, GlassAt glassAt, TerrainScene.Layer fallbackLayer) {
        return classify(input, still, flowing, waterAt, glassAt, fallbackLayer, null);
    }

    static List<TerrainScene.RawSurface> classify(Input input, SpriteBounds still, SpriteBounds flowing,
            WaterAt waterAt, GlassAt glassAt, TerrainScene.Layer fallbackLayer, OpaqueAt opaqueAt) {
        return classify(input, still, flowing, waterAt, glassAt, fallbackLayer, opaqueAt, null);
    }

    private static List<TerrainScene.RawSurface> classify(Input input, SpriteBounds still, SpriteBounds flowing,
            WaterAt waterAt, GlassAt glassAt, TerrainScene.Layer fallbackLayer, OpaqueAt opaqueAt,
            CeleritasTranslucentFaces faces) {
        if (still == null && flowing == null && glassAt == null && fallbackLayer == null) return List.of();
        var bytes = input.vertices().slice().order(ByteOrder.LITTLE_ENDIAN);
        var format = input.format();
        int quadBytes = 4 * format.stride;
        if (bytes.remaining() == 0 || bytes.remaining() > TerrainScene.MAX_MESH_BYTES
                || bytes.remaining() % quadBytes != 0) return List.of();

        byte[] profiles = new byte[bytes.remaining() / quadBytes];
        int[] counts = new int[PROFILES.length];
        int[] glassOwners = glassAt == null ? null : new int[profiles.length];
        var incompleteGlass = new BitSet();
        var corners = new Vector3f[] {new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
        var normal = new Vector3f();
        var diagonal = new Vector3f();
        var midpoint = new Vector3f();
        var center = new Vector3f();
        for (int quad = 0; quad < profiles.length; quad++) {
            int offset = quad * quadBytes;
            var face = faces == null ? null : faces.at(quad);
            boolean waterSprite = ((face == null || still != null && still.equals(face.sprite()))
                    && matches(format, bytes, offset, still))
                    || ((face == null || flowing != null && flowing.equals(face.sprite()))
                    && matches(format, bytes, offset, flowing));
            if (!waterSprite && glassAt == null && opaqueAt == null) continue;
            for (int vertex = 0; vertex < 4; vertex++) {
                format.readPosition(bytes, offset + vertex * format.stride, corners[vertex]);
            }
            corners[2].sub(corners[0], normal);
            corners[3].sub(corners[1], diagonal);
            normal.cross(diagonal);
            if (!(normal.lengthSquared() > 1e-12f)) continue;
            if (face == null) {
                normal.normalize();
                midpoint.set(corners[0]).add(corners[1]).add(corners[2]).add(corners[3]).mul(0.25f);
                center.set(midpoint).fma(-INWARD, normal);
            } else {
                center.set(face.x(), face.y(), face.z());
            }
            TerrainScene.Layer layer = null;
            boolean matchedWaterBackface = false;
            if (waterSprite) {
                if (insideSection(center.x) && insideSection(center.y) && insideSection(center.z)) {
                    layer = waterAt.profile((int) center.x, (int) center.y, (int) center.z);
                }
                if (face == null && layer == null && normal.y <= 0.5f) {
                    // Liquid sides are vertical and the underside points down. A vanilla top changes height by
                    // at most one block per axis, so its upward unit normal has y >= 1 / sqrt(3).
                    // The 0.001 inset on the reversed side is smaller than INWARD; probe back into the liquid.
                    float bx = midpoint.x + INWARD * normal.x;
                    float by = midpoint.y + INWARD * normal.y;
                    float bz = midpoint.z + INWARD * normal.z;
                    if (insideSection(bx) && insideSection(by) && insideSection(bz)) {
                        layer = waterAt.profile((int) bx, (int) by, (int) bz);
                        matchedWaterBackface = layer != null;
                    }
                }
            }
            if (!matchedWaterBackface && (!insideSection(center.x) || !insideSection(center.y) || !insideSection(center.z))) {
                continue;
            }
            int x = (int) center.x, y = (int) center.y, z = (int) center.z;
            if (layer == null && opaqueAt != null) layer = opaqueAt.at(x, y, z);
            if (layer == null && glassAt != null) {
                var sprites = glassAt.at(x, y, z);
                if (sprites != null) {
                    int owner = 1 + (x | y << 4 | z << 8);
                    glassOwners[quad] = owner;
                    if (face == null ? sprites.matches(format, bytes, offset)
                            : face.sprite() != null && sprites.bounds().contains(face.sprite())
                                    && matches(format, bytes, offset, face.sprite())) {
                        layer = sprites.layer();
                    } else {
                        incompleteGlass.set(owner);
                    }
                }
            }
            for (int profile = 0; profile < PROFILES.length; profile++) {
                if (PROFILES[profile] != layer) continue;
                profiles[quad] = (byte) (profile + 1);
                counts[profile]++;
                break;
            }
        }

        // A missing face can leave the ray inside an open medium. Keep all faces of that block in the host layer.
        if (!incompleteGlass.isEmpty()) {
            for (int quad = 0; quad < profiles.length; quad++) {
                if (!incompleteGlass.get(glassOwners[quad])) continue;
                if (profiles[quad] != 0) counts[profiles[quad] - 1]--;
                if (opaqueAt == null) profiles[quad] = 0;
                else {
                    profiles[quad] = (byte) (HOST_CUTOUT + 1);
                    counts[HOST_CUTOUT]++;
                }
            }
        }

        var surfaces = new ArrayList<TerrainScene.RawSurface>(PROFILES.length + 1);
        var filtered = new ByteBuffer[PROFILES.length];
        int fallbackQuads = profiles.length;
        for (int profile = 0; profile < PROFILES.length; profile++) {
            if (counts[profile] == 0) continue;
            fallbackQuads -= counts[profile];
            filtered[profile] = ByteBuffer.allocate(counts[profile] * quadBytes);
            surfaces.add(TerrainScene.RawSurface.owned(format, PROFILES[profile], filtered[profile]));
        }
        if (fallbackLayer != null && fallbackQuads == profiles.length) {
            return List.of(new TerrainScene.RawSurface(format, fallbackLayer, bytes));
        }
        ByteBuffer fallback = fallbackLayer != null && fallbackQuads > 0 ? ByteBuffer.allocate(fallbackQuads * quadBytes) : null;
        if (fallback != null) {
            surfaces.add(TerrainScene.RawSurface.owned(format, fallbackLayer, fallback));
        }
        for (int quad = 0; quad < profiles.length; quad++) {
            var output = profiles[quad] == 0 ? fallback : filtered[profiles[quad] - 1];
            if (output == null) continue;
            int write = output.position();
            output.put(write, bytes, quad * quadBytes, quadBytes).position(write + quadBytes);
        }
        for (var surface : surfaces) surface.vertices().flip();
        return surfaces;
    }

    private static boolean insideSection(float value) { return value >= 0f && value < 16f; }

    private static boolean matches(TerrainVertexFormat format, ByteBuffer bytes, int first, SpriteBounds bounds) {
        if (bounds == null) return false;
        for (int vertex = 0; vertex < 4; vertex++) {
            int offset = first + vertex * format.stride;
            if (!bounds.contains(format.readUv(bytes, offset, 0), format.readUv(bytes, offset, 1))) return false;
        }
        return true;
    }

    @FunctionalInterface
    interface BlockAt { Block at(int x, int y, int z); }

    @FunctionalInterface
    interface MetaAt { int at(int x, int y, int z); }

    @FunctionalInterface
    interface WaterAt { TerrainScene.Layer profile(int x, int y, int z); }

    @FunctionalInterface
    interface GlassAt { GlassSprite at(int x, int y, int z); }

    @FunctionalInterface
    interface OpaqueAt { TerrainScene.Layer at(int x, int y, int z); }

    record GlassSprite(TerrainScene.Layer layer, List<SpriteBounds> bounds) {
        GlassSprite(TerrainScene.Layer layer, SpriteBounds face, SpriteBounds edge) {
            this(layer, edge == null ? List.of(face) : List.of(face, edge));
        }

        static GlassSprite sides(TerrainScene.Layer layer, Block block, int meta, IIcon edge) {
            if (layer == null) return null;
            if (layer == TerrainScene.Layer.HOST_CUTOUT) return new GlassSprite(layer, List.of());
            var baseIcons = new ArrayList<IIcon>(7);
            var bounds = new LinkedHashSet<SpriteBounds>();
            for (int side = 0; side < 6; side++) {
                var icon = block.getIcon(side, meta);
                if (icon != null) baseIcons.add(icon);
            }
            if (edge != null) baseIcons.add(edge);
            if (layer == TerrainScene.Layer.TINKERS_STAINED_GLASS || layer == TerrainScene.Layer.TINKERS_STAINED_GLASS_PANE) {
                TinkersGlassSprites.append(block, meta, baseIcons);
            }
            for (var icon : baseIcons) {
                var sprite = SpriteBounds.of(icon);
                if (sprite != null) bounds.add(sprite);
            }
            if (layer != TerrainScene.Layer.BUILDCRAFT_OIL) {
                for (var ctmIcon : AngelicaCtmSprites.collect(block, meta, baseIcons, layer.isGlass())) {
                    var sprite = SpriteBounds.of(ctmIcon);
                    if (sprite != null) bounds.add(sprite);
                }
            }
            return new GlassSprite(layer, List.copyOf(bounds));
        }

        boolean matches(TerrainVertexFormat format, ByteBuffer bytes, int offset) {
            if (layer == TerrainScene.Layer.HOST_CUTOUT) return true;
            for (var sprite : bounds) {
                if (CeleritasTranslucentCapture.matches(format, bytes, offset, sprite)) return true;
            }
            return false;
        }
    }

    record SpriteBounds(float minU, float minV, float maxU, float maxV) {
        static SpriteBounds of(IIcon icon) {
            if (icon == null || !(icon.getMinU() < icon.getMaxU()) || !(icon.getMinV() < icon.getMaxV())) return null;
            return new SpriteBounds(icon.getMinU(), icon.getMinV(), icon.getMaxU(), icon.getMaxV());
        }

        boolean contains(float u, float v) {
            return u >= minU - UV_STEP && u <= maxU + UV_STEP && v >= minV - UV_STEP && v <= maxV + UV_STEP;
        }
    }
}
