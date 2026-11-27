package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.nio.ByteBuffer;

/** The captured section and a one-block border, independent of later world edits and worker timing. */
final class TerrainMediaSnapshot {
    private static final int SIDE = 18;
    static final int BYTE_COUNT = SIDE * SIDE * SIDE;
    private final TerrainSection section;
    private final byte[] media = new byte[BYTE_COUNT];

    private TerrainMediaSnapshot(TerrainSection section) { this.section = section; }

    static TerrainMediaSnapshot capture(World world, TerrainSection section, TerrainOptics optics, boolean waterEnabled) {
        var provider = world.getChunkProvider();
        var chunks = new Chunk[9];
        int chunkX = section.x() >> 4, chunkZ = section.z() >> 4;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (provider.chunkExists(chunkX + dx, chunkZ + dz)) {
                    chunks[dx + 1 + (dz + 1) * 3] = provider.provideChunk(chunkX + dx, chunkZ + dz);
                }
            }
        }
        return capture(section, (x, y, z) -> {
            var chunk = chunks[((x >> 4) - chunkX + 1) + ((z >> 4) - chunkZ + 1) * 3];
            if (chunk == null || y < 0 || y >= 256) return TranslucentMediaBoundary.NO_MEDIUM;
            int localX = x & 15, localZ = z & 15;
            var block = chunk.getBlock(localX, y, localZ);
            if (block == Blocks.water || block == Blocks.flowing_water) {
                return waterEnabled && optics.waterEnabled(block, chunk.getBlockMetadata(localX, y, localZ))
                        ? mediumId(Layer.WATER, 0) : TranslucentMediaBoundary.NO_MEDIUM;
            }
            if (block == Blocks.ice || block == Blocks.glass || block == Blocks.glass_pane
                    || block == Blocks.stained_glass || block == Blocks.stained_glass_pane) {
                int meta = chunk.getBlockMetadata(localX, y, localZ);
                return mediumId(optics.glassLayer(block, meta), meta);
            }
            return TranslucentMediaBoundary.NO_MEDIUM;
        });
    }

    static TerrainMediaSnapshot capture(TerrainSection section, TranslucentMediaBoundary.MediumAt mediumAt) {
        var snapshot = new TerrainMediaSnapshot(section);
        for (int z = -1; z <= 16; z++) {
            for (int y = -1; y <= 16; y++) {
                for (int x = -1; x <= 16; x++) {
                    int medium = mediumAt.mediumId(section.x() + x, section.y() + y, section.z() + z);
                    snapshot.media[index(x, y, z)] = (byte) medium;
                }
            }
        }
        return snapshot;
    }

    static int mediumId(Layer layer, int meta) {
        if (layer == null) return TranslucentMediaBoundary.NO_MEDIUM;
        return switch (layer) {
            case WATER, WATER_COLD, WATER_SWAMP -> 1;
            case ICE -> 2;
            case CLEAR_GLASS -> 3;
            case CLEAR_GLASS_PANE -> 4;
            case STAINED_GLASS -> 5 + meta;
            case STAINED_GLASS_PANE -> 21 + meta;
            default -> TranslucentMediaBoundary.NO_MEDIUM;
        };
    }

    private static int index(int x, int y, int z) { return x + 1 + SIDE * (y + 1 + SIDE * (z + 1)); }

    private int mediumAt(int x, int y, int z) {
        int dx = x - section.x(), dy = y - section.y(), dz = z - section.z();
        if (dx < -1 || dx > 16 || dy < -1 || dy > 16 || dz < -1 || dz > 16) return TranslucentMediaBoundary.NO_MEDIUM;
        return Byte.toUnsignedInt(media[index(dx, dy, dz)]);
    }

    void separate(ByteBuffer vertices, int count) {
        TranslucentMediaBoundary.separateMedia(vertices, count, section.x(), section.y(), section.z(), this::mediumAt);
    }
}
