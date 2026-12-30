package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.BlockAt;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.MetaAt;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.world.IBlockAccess;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Emits the outward vanilla-water boundary faces culled by 1.7.10 {@link BlockLiquid#shouldSideBeRendered}
 * when vanilla water contacts a captured mod fluid (including BuildCraft oil) using {@link Material#water}.
 *
 * <p>Adapted from upstream NVIDIA {@code BlockQuadEmitter#emitFluidQuads} fluid-identity neighbor culling:
 * each fluid volume emits single outward faces whenever an adjacent cell holds a different fluid.
 * Corner heights follow 1.7.10 {@code RenderBlocks#getLiquidHeight} so synthesized side faces weld
 * cleanly onto the host-emitted water top surface without seams or overlapping backfaces.
 */
public final class WaterOilContactFaces {
    static final float FLUID_INSET = 0.001f;
    private static final int FORGE_VERTEX_INTS = 8;
    private static final int FORGE_QUAD_INTS = 4 * FORGE_VERTEX_INTS;

    private WaterOilContactFaces() {}

    // BlockLiquid culls by material, not fluid identity. Non-water materials already have a vanilla face.
    static Set<Block> contactFluids(Block oil, Set<Block> extraFluids) {
        Set<Block> result = Collections.newSetFromMap(new IdentityHashMap<>());
        if (isForeignWaterMaterial(oil)) result.add(oil);
        for (Block block : extraFluids) {
            if (isForeignWaterMaterial(block)) result.add(block);
        }
        return Collections.unmodifiableSet(result);
    }

    /** Returns true if the block at {@code (x, y, z)} touches a non-BlockLiquid {@link Material#water} block. */
    public static boolean touchesForeignWaterMaterial(IBlockAccess access, int x, int y, int z) {
        return isForeignWaterMaterial(access.getBlock(x, y + 1, z))
                || isForeignWaterMaterial(access.getBlock(x, y - 1, z))
                || isForeignWaterMaterial(access.getBlock(x, y, z - 1))
                || isForeignWaterMaterial(access.getBlock(x, y, z + 1))
                || isForeignWaterMaterial(access.getBlock(x - 1, y, z))
                || isForeignWaterMaterial(access.getBlock(x + 1, y, z));
    }

    private static boolean isForeignWaterMaterial(Block neighbor) {
        return neighbor != null && neighbor.getMaterial() == Material.water && !(neighbor instanceof BlockLiquid);
    }

    /** Matches 1.7.10 {@code RenderBlocks#getLiquidHeight} for {@link Material#water} corners. */
    static float vanillaCornerHeight(BlockAt blocks, MetaAt metas, int cornerX, int y, int cornerZ) {
        int weight = 0;
        float weightedDrop = 0f;
        for (int i = 0; i < 4; i++) {
            int bx = cornerX - (i & 1);
            int bz = cornerZ - ((i >> 1) & 1);
            var above = blocks.at(bx, y + 1, bz);
            if (above != null && above.getMaterial() == Material.water) return 1f;
            var block = blocks.at(bx, y, bz);
            var material = block == null ? Material.air : block.getMaterial();
            if (material == Material.water) {
                int meta = metas.at(bx, y, bz) & 15;
                float drop = liquidHeightPercent(meta);
                if (meta >= 8 || meta == 0) {
                    weightedDrop += drop * 10f;
                    weight += 10;
                }
                weightedDrop += drop;
                weight++;
            } else if (!material.isSolid()) {
                weightedDrop += 1f;
                weight++;
            }
        }
        return weight > 0 ? 1f - weightedDrop / weight : 1f;
    }

    private static float liquidHeightPercent(int meta) {
        return ((meta >= 8 ? 0 : meta) + 1) / 9f;
    }

    /** Accumulates synthesized Forge-format water quads per water biome layer within one 16^3 section. */
    public static final class Collector {
        private final EnumMap<TerrainScene.Layer, IntBufferBuilder> buffers = new EnumMap<>(TerrainScene.Layer.class);

        public void clear() {
            buffers.clear();
        }

        public boolean isEmpty() {
            return buffers.isEmpty();
        }

        public void appendWaterBlock(TerrainScene.Layer waterLayer, IBlockAccess access, Set<Block> contactFluids,
                int sectionX, int sectionY, int sectionZ, int worldX, int worldY, int worldZ) {
            appendWaterBlock(waterLayer,
                    (x, y, z) -> access.getBlock(sectionX + x, sectionY + y, sectionZ + z),
                    (x, y, z) -> access.getBlockMetadata(sectionX + x, sectionY + y, sectionZ + z),
                    contactFluids, worldX - sectionX, worldY - sectionY, worldZ - sectionZ);
        }

        void appendWaterBlock(TerrainScene.Layer waterLayer, BlockAt blocks, MetaAt metas, Set<Block> contactFluids,
                int lx, int ly, int lz) {
            if (waterLayer == null || !waterLayer.isWater() || contactFluids.isEmpty()) return;
            boolean contactUp = contactFluids.contains(blocks.at(lx, ly + 1, lz));
            boolean contactDown = contactFluids.contains(blocks.at(lx, ly - 1, lz));
            boolean contactNorth = contactFluids.contains(blocks.at(lx, ly, lz - 1));
            boolean contactSouth = contactFluids.contains(blocks.at(lx, ly, lz + 1));
            boolean contactWest = contactFluids.contains(blocks.at(lx - 1, ly, lz));
            boolean contactEast = contactFluids.contains(blocks.at(lx + 1, ly, lz));
            if (!contactUp && !contactDown && !contactNorth && !contactSouth && !contactWest && !contactEast) return;

            var out = buffers.computeIfAbsent(waterLayer, ignored -> new IntBufferBuilder());
            float x0 = lx, x1 = lx + 1f;
            float y0 = ly, y1 = ly + 1f;
            float z0 = lz, z1 = lz + 1f;

            if (contactUp) {
                // Vanilla culled water's top face, so water's side quads reach y + 1.0.
                // TranslucentMediaBoundary pulls both this cap and the side top edges down by MEDIA_GAP,
                // keeping water watertight while remaining > 0.001 blocks below the adjacent fluid's bottom at y + 1.001.
                out.quad(x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0);
            }
            if (contactDown) {
                // Water's side quads start at y + 0.0; TranslucentMediaBoundary pulls both this bottom
                // and the side bottom edges up by MEDIA_GAP, staying > 0.001 blocks above the adjacent fluid's top at y - 0.001.
                out.quad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
            }
            if (contactNorth || contactSouth || contactWest || contactEast) {
                float h00 = vanillaCornerHeight(blocks, metas, lx, ly, lz);
                float h01 = vanillaCornerHeight(blocks, metas, lx, ly, lz + 1);
                float h11 = vanillaCornerHeight(blocks, metas, lx + 1, ly, lz + 1);
                float h10 = vanillaCornerHeight(blocks, metas, lx + 1, ly, lz);
                var above = blocks.at(lx, ly + 1, lz);
                if (above == null || above.getMaterial() != Material.water) {
                    // Match RenderBlocks#renderBlockLiquid's 0.001 drop when water emitted its own top face.
                    h00 = Math.max(0f, h00 - FLUID_INSET);
                    h01 = Math.max(0f, h01 - FLUID_INSET);
                    h11 = Math.max(0f, h11 - FLUID_INSET);
                    h10 = Math.max(0f, h10 - FLUID_INSET);
                }
                if (contactNorth) {
                    float z = z0 + FLUID_INSET;
                    out.quad(x0, y0, z, x0, y0 + h00, z, x1, y0 + h10, z, x1, y0, z);
                }
                if (contactSouth) {
                    float z = z1 - FLUID_INSET;
                    out.quad(x0, y0, z, x1, y0, z, x1, y0 + h11, z, x0, y0 + h01, z);
                }
                if (contactWest) {
                    float x = x0 + FLUID_INSET;
                    out.quad(x, y0, z0, x, y0, z1, x, y0 + h01, z1, x, y0 + h00, z0);
                }
                if (contactEast) {
                    float x = x1 - FLUID_INSET;
                    out.quad(x, y0, z0, x, y0 + h10, z0, x, y0 + h11, z1, x, y0, z1);
                }
            }
        }

        public List<TerrainScene.RawSurface> buildSurfaces() {
            if (buffers.isEmpty()) return List.of();
            var result = new ArrayList<TerrainScene.RawSurface>(buffers.size());
            buffers.forEach((layer, builder) -> {
                if (builder.size > 0) {
                    result.add(TerrainScene.RawSurface.ownedSynthesized(TerrainVertexFormat.FORGE, layer,
                            builder.toByteBuffer()));
                }
            });
            return result;
        }
    }

    private static final class IntBufferBuilder {
        private int[] data = new int[FORGE_QUAD_INTS * 4];
        private int size;

        void quad(float x0, float y0, float z0, float x1, float y1, float z1,
                float x2, float y2, float z2, float x3, float y3, float z3) {
            if (size + FORGE_QUAD_INTS > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, size + FORGE_QUAD_INTS));
            }
            vertex(x0, y0, z0);
            vertex(x1, y1, z1);
            vertex(x2, y2, z2);
            vertex(x3, y3, z3);
        }

        private void vertex(float x, float y, float z) {
            int offset = size;
            data[offset] = Float.floatToRawIntBits(x);
            data[offset + 1] = Float.floatToRawIntBits(y);
            data[offset + 2] = Float.floatToRawIntBits(z);
            data[offset + 3] = 0;
            data[offset + 4] = 0;
            data[offset + 5] = -1;
            data[offset + 6] = 0;
            data[offset + 7] = 0;
            size = offset + FORGE_VERTEX_INTS;
        }

        ByteBuffer toByteBuffer() {
            var bytes = ByteBuffer.allocate(size * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            bytes.asIntBuffer().put(data, 0, size);
            return bytes;
        }
    }
}
