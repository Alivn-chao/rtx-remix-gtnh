package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;

import java.nio.ByteBuffer;

/** Separates the two coincident boundaries emitted between differently dyed glass blocks. */
final class StainedGlassFaces {
    private static final float EDGE_TOLERANCE = 1f / 8192;
    private static final float MEDIA_GAP = 1f / 4096;

    private StainedGlassFaces() {}

    static void separateMedia(ByteBuffer vertices, int count, TerrainSection section, World world) {
        separateMedia(vertices, count, section.x(), section.y(), section.z(), (x, y, z) ->
                world.blockExists(x, y, z) && world.getBlock(x, y, z) == Blocks.stained_glass
                        ? world.getBlockMetadata(x, y, z) : -1);
    }

    static void separateMedia(ByteBuffer vertices, int count, int worldX, int worldY, int worldZ, DyeAt dyeAt) {
        for (int first = 0; first < count * HardcodedVertex.STRIDE; first += 4 * HardcodedVertex.STRIDE) {
            int x = ownerCoordinate(vertices, first, 0);
            int y = ownerCoordinate(vertices, first, 4);
            int z = ownerCoordinate(vertices, first, 8);
            int blockX = worldX + x, blockY = worldY + y, blockZ = worldZ + z;
            int dye = dyeAt.at(blockX, blockY, blockZ);
            if (dye < 0) continue;
            separateEdges(vertices, first, 0, x, dye, dyeAt.at(blockX - 1, blockY, blockZ),
                    dyeAt.at(blockX + 1, blockY, blockZ));
            separateEdges(vertices, first, 4, y, dye, dyeAt.at(blockX, blockY - 1, blockZ),
                    dyeAt.at(blockX, blockY + 1, blockZ));
            separateEdges(vertices, first, 8, z, dye, dyeAt.at(blockX, blockY, blockZ - 1),
                    dyeAt.at(blockX, blockY, blockZ + 1));
        }
    }

    private static int ownerCoordinate(ByteBuffer vertices, int first, int axis) {
        float center = 0;
        for (int corner = 0; corner < 4; corner++) center += vertices.getFloat(first + corner * HardcodedVertex.STRIDE + axis);
        float normal = vertices.getFloat(first + 12 + axis);
        return (int) Math.floor(center * 0.25f - normal / 256f);
    }

    private static void separateEdges(ByteBuffer vertices, int first, int axis, int origin,
            int dye, int lowerDye, int upperDye) {
        boolean lower = lowerDye >= 0 && lowerDye != dye;
        boolean upper = upperDye >= 0 && upperDye != dye;
        if (!lower && !upper) return;
        for (int corner = 0; corner < 4; corner++) {
            int offset = first + corner * HardcodedVertex.STRIDE + axis;
            float value = vertices.getFloat(offset);
            if (lower && Math.abs(value - origin) <= EDGE_TOLERANCE) vertices.putFloat(offset, value + MEDIA_GAP);
            if (upper && Math.abs(value - origin - 1f) <= EDGE_TOLERANCE) vertices.putFloat(offset, value - MEDIA_GAP);
        }
    }

    @FunctionalInterface
    interface DyeAt { int at(int x, int y, int z); }
}
