package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.world.World;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Separates native physical surfaces from the translucent geometry still drawn by Celeritas. */
public final class CeleritasTranslucentCapture {
    // Compact UVs are quantized to 17 bits. Account for one encoded step at a sprite boundary.
    private static final float UV_STEP = 1f / 131072;
    private static final float INWARD = 1f / 256;
    private static final TerrainScene.Layer[] PROFILES = {
            TerrainScene.Layer.WATER, TerrainScene.Layer.WATER_COLD, TerrainScene.Layer.WATER_SWAMP,
            TerrainScene.Layer.STAINED_GLASS
    };

    public record Input(TerrainVertexFormat format, ByteBuffer vertices) {}

    private CeleritasTranslucentCapture() {}

    public static List<TerrainScene.RawSurface> capture(World world, TerrainSection section, Input input,
            boolean water, boolean glass, boolean keepFallback) {
        if (!world.getChunkProvider().chunkExists(section.x() >> 4, section.z() >> 4)) return List.of();
        var glassSprites = new SpriteBounds[glass ? 16 : 0];
        for (int meta = 0; meta < glassSprites.length; meta++) {
            glassSprites[meta] = SpriteBounds.of(Blocks.stained_glass.getIcon(1, meta));
        }
        return capture(input, water ? SpriteBounds.of(Blocks.water.getIcon(1, 0)) : null,
                water ? SpriteBounds.of(Blocks.water.getIcon(2, 0)) : null, glassSprites,
                (x, y, z) -> {
                    var block = world.getBlock(section.x() + x, section.y() + y, section.z() + z);
                    return block == Blocks.water || block == Blocks.flowing_water
                            ? TerrainScene.waterLayer(world.getBiomeGenForCoords(section.x() + x, section.z() + z)) : null;
                }, (x, y, z) -> world.getBlock(section.x() + x, section.y() + y, section.z() + z) == Blocks.stained_glass
                        ? world.getBlockMetadata(section.x() + x, section.y() + y, section.z() + z) : -1, keepFallback);
    }

    static List<TerrainScene.RawSurface> capture(Input input, SpriteBounds still, SpriteBounds flowing, WaterAt waterAt) {
        return capture(input, still, flowing, waterAt, false);
    }

    static List<TerrainScene.RawSurface> capture(Input input, SpriteBounds still, SpriteBounds flowing, WaterAt waterAt,
            boolean keepFallback) {
        return capture(input, still, flowing, new SpriteBounds[0], waterAt, (x, y, z) -> -1, keepFallback);
    }

    static List<TerrainScene.RawSurface> capture(Input input, SpriteBounds still, SpriteBounds flowing,
            SpriteBounds[] glassSprites, WaterAt waterAt, GlassAt glassAt, boolean keepFallback) {
        if (still == null && flowing == null && glassSprites.length == 0 && !keepFallback) return List.of();
        var bytes = input.vertices().slice().order(ByteOrder.LITTLE_ENDIAN);
        var format = input.format();
        int quadBytes = 4 * format.stride;
        if (bytes.remaining() == 0 || bytes.remaining() > TerrainScene.MAX_MESH_BYTES
                || bytes.remaining() % quadBytes != 0) return List.of();

        byte[] profiles = new byte[bytes.remaining() / quadBytes];
        int[] counts = new int[PROFILES.length];
        var corners = new Vector3f[] {new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
        var normal = new Vector3f();
        var diagonal = new Vector3f();
        var center = new Vector3f();
        for (int quad = 0; quad < profiles.length; quad++) {
            int offset = quad * quadBytes;
            boolean waterSprite = matches(format, bytes, offset, still) || matches(format, bytes, offset, flowing);
            if (!waterSprite && glassSprites.length == 0) continue;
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
            if (layer == null && glassSprites.length != 0) {
                int meta = glassAt.metadata(x, y, z);
                if (meta >= 0 && meta < glassSprites.length && matches(format, bytes, offset, glassSprites[meta])) {
                    layer = TerrainScene.Layer.STAINED_GLASS;
                }
            }
            for (int profile = 0; profile < PROFILES.length; profile++) {
                if (PROFILES[profile] != layer) continue;
                profiles[quad] = (byte) (profile + 1);
                counts[profile]++;
                break;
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
        ByteBuffer fallback = keepFallback && fallbackQuads > 0 ? ByteBuffer.allocate(fallbackQuads * quadBytes) : null;
        if (fallback != null) {
            surfaces.add(new TerrainScene.RawSurface(format, TerrainScene.Layer.TRANSLUCENT_FALLBACK, fallback));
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
    interface GlassAt { int metadata(int x, int y, int z); }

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
