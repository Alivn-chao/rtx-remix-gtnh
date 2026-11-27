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
            TerrainScene.Layer.ICE, TerrainScene.Layer.HOST_CUTOUT, TerrainScene.Layer.MACHINE, TerrainScene.Layer.GRASS_BLOCK
    };
    private static final int HOST_CUTOUT = Arrays.asList(PROFILES).indexOf(TerrainScene.Layer.HOST_CUTOUT);

    public record Input(TerrainVertexFormat format, ByteBuffer vertices) {}

    private CeleritasTranslucentCapture() {}

    public static List<TerrainScene.RawSurface> captureOpaque(World world, TerrainSection section,
            TerrainScene.RawSurface opaque, TerrainOptics optics, boolean clearGlass) {
        if (!world.getChunkProvider().chunkExists(section.x() >> 4, section.z() >> 4)) return List.of(opaque);
        var cube = clearGlass ? GlassSprite.sides(optics.glassLayer(Blocks.glass, 0), Blocks.glass, 0, null) : null;
        var pane = clearGlass ? GlassSprite.sides(optics.glassLayer(Blocks.glass_pane, 0), Blocks.glass_pane, 0,
                ((BlockPane) Blocks.glass_pane).func_150097_e()) : null;
        var machines = Block.getBlockFromName("gregtech:gt.blockmachines");
        var alloyGlass = Block.getBlockFromName("IC2:blockAlloyGlass");
        var surfaces = classify(new Input(opaque.format(), opaque.vertices()), null, null,
                (x, y, z) -> null, (x, y, z) -> {
                    var block = world.getBlock(section.x() + x, section.y() + y, section.z() + z);
                    return block == Blocks.glass ? cube : block == Blocks.glass_pane ? pane : null;
                }, opaque.layer(), (x, y, z) -> {
                    var block = world.getBlock(section.x() + x, section.y() + y, section.z() + z);
                    if (block == alloyGlass) return TerrainScene.Layer.HOST_CUTOUT;
                    if (block == machines) return TerrainScene.Layer.MACHINE;
                    return block == Blocks.grass ? TerrainScene.Layer.GRASS_BLOCK : null;
                });
        return surfaces.isEmpty() ? List.of(opaque) : surfaces;
    }

    public static List<TerrainScene.RawSurface> capture(World world, TerrainSection section, Input input,
            boolean water, boolean glass, boolean keepFallback, TerrainOptics optics) {
        if (!world.getChunkProvider().chunkExists(section.x() >> 4, section.z() >> 4)) return List.of();
        var glassAt = glass ? glassSprites(world, section, optics) : null;
        return capture(input, water ? SpriteBounds.of(Blocks.water.getIcon(1, 0)) : null,
                water ? SpriteBounds.of(Blocks.water.getIcon(2, 0)) : null,
                (x, y, z) -> {
                    var block = world.getBlock(section.x() + x, section.y() + y, section.z() + z);
                    return (block == Blocks.water || block == Blocks.flowing_water)
                            && optics.waterEnabled(block, world.getBlockMetadata(section.x() + x, section.y() + y, section.z() + z))
                            ? TerrainScene.waterLayer(world.getBiomeGenForCoords(section.x() + x, section.z() + z)) : null;
                }, glassAt, keepFallback);
    }

    private static GlassAt glassSprites(World world, TerrainSection section, TerrainOptics optics) {
        var cubes = new GlassSprite[16];
        var panes = new GlassSprite[16];
        var pane = Blocks.stained_glass_pane;
        var ice = GlassSprite.sides(optics.glassLayer(Blocks.ice, 0), Blocks.ice, 0, null);
        for (int meta = 0; meta < cubes.length; meta++) {
            cubes[meta] = GlassSprite.sides(optics.glassLayer(Blocks.stained_glass, meta), Blocks.stained_glass, meta, null);
            panes[meta] = GlassSprite.sides(optics.glassLayer(pane, meta), pane, meta, pane.func_150104_b(meta));
        }
        return (x, y, z) -> {
            int worldX = section.x() + x, worldY = section.y() + y, worldZ = section.z() + z;
            var block = world.getBlock(worldX, worldY, worldZ);
            if (block == Blocks.stained_glass) return cubes[world.getBlockMetadata(worldX, worldY, worldZ)];
            if (block == pane) return panes[world.getBlockMetadata(worldX, worldY, worldZ)];
            if (block == Blocks.ice) return ice;
            return null;
        };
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
        var center = new Vector3f();
        for (int quad = 0; quad < profiles.length; quad++) {
            int offset = quad * quadBytes;
            boolean waterSprite = matches(format, bytes, offset, still) || matches(format, bytes, offset, flowing);
            if (!waterSprite && glassAt == null && opaqueAt == null) continue;
            for (int vertex = 0; vertex < 4; vertex++) {
                format.readPosition(bytes, offset + vertex * format.stride, corners[vertex]);
            }
            corners[2].sub(corners[0], normal);
            corners[3].sub(corners[1], diagonal);
            normal.cross(diagonal);
            if (!(normal.lengthSquared() > 1e-12f)) continue;
            center.set(corners[0]).add(corners[1]).add(corners[2]).add(corners[3]).mul(0.25f)
                    .fma(-INWARD, normal.normalize());
            if (!insideSection(center.x) || !insideSection(center.y) || !insideSection(center.z)) continue;
            int x = (int) center.x, y = (int) center.y, z = (int) center.z;
            var layer = waterSprite ? waterAt.profile(x, y, z) : null;
            if (layer == null && opaqueAt != null) layer = opaqueAt.at(x, y, z);
            if (layer == null && glassAt != null) {
                var sprites = glassAt.at(x, y, z);
                if (sprites != null) {
                    int owner = 1 + (x | y << 4 | z << 8);
                    glassOwners[quad] = owner;
                    if (sprites.matches(format, bytes, offset)) {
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
            surfaces.add(new TerrainScene.RawSurface(format, PROFILES[profile], filtered[profile]));
        }
        if (fallbackLayer != null && fallbackQuads == profiles.length) {
            return List.of(new TerrainScene.RawSurface(format, fallbackLayer, bytes));
        }
        ByteBuffer fallback = fallbackLayer != null && fallbackQuads > 0 ? ByteBuffer.allocate(fallbackQuads * quadBytes) : null;
        if (fallback != null) {
            surfaces.add(new TerrainScene.RawSurface(format, fallbackLayer, fallback));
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
            var bounds = new LinkedHashSet<SpriteBounds>();
            for (int side = 0; side < 6; side++) {
                var sprite = SpriteBounds.of(block.getIcon(side, meta));
                if (sprite != null) bounds.add(sprite);
            }
            var edgeBounds = SpriteBounds.of(edge);
            if (edgeBounds != null) bounds.add(edgeBounds);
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
