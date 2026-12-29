package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.core.FluidTopOcclusion;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.world.IBlockAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Culls covered fluid top faces on the non-Angelica Forge terrain path using
 * upstream's {@link FluidTopOcclusion} flood-fill (Angelica 2.2.53 already
 * runs its own {@code HiddenFluidTops} pass).
 */
@Mixin(RenderBlocks.class)
public abstract class RenderBlocksFluidTopMixin {
    @Unique
    private static final int REMIX_FLUID_CULL_RADIUS = 2;
    @Unique
    private final int[] remixGtnh$fluidCullStack = new int[(REMIX_FLUID_CULL_RADIUS * 2 + 1) * (REMIX_FLUID_CULL_RADIUS * 2 + 1)];

    @WrapOperation(method = "renderBlockLiquid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/block/Block;shouldSideBeRendered(Lnet/minecraft/world/IBlockAccess;IIII)Z"),
            require = 0)
    private boolean remixGtnh$cullHiddenFluidTop(Block block, IBlockAccess world, int nx, int ny, int nz, int side,
            Operation<Boolean> original) {
        boolean visible = original.call(block, world, nx, ny, nz, side);
        if (!visible || side != 1 || RemixClient.angelicaLoaded() || !RemixClient.wantsTerrainCapture()) {
            return visible;
        }
        int bx = nx;
        int by = ny - 1;
        int bz = nz;
        Material fluidMaterial = block.getMaterial();
        if (fluidMaterial != Material.water && fluidMaterial != Material.lava) return true;
        if (!remixGtnh$isCoveredFullFluid(world, fluidMaterial, bx, by, bz)) return true;

        var exposure = FluidTopOcclusion.classifyConnectedOrigin(REMIX_FLUID_CULL_RADIUS, remixGtnh$fluidCullStack,
                (dx, dz) -> remixGtnh$classifyCell(world, fluidMaterial, bx + dx, by, bz + dz));
        return exposure == FluidTopOcclusion.Exposure.EXPOSED;
    }

    @Unique
    private static boolean remixGtnh$isCoveredFullFluid(IBlockAccess world, Material fluidMaterial, int x, int y, int z) {
        Block above = world.getBlock(x, y + 1, z);
        if (!above.isOpaqueCube()) return false;
        Block self = world.getBlock(x, y, z);
        if (!(self instanceof BlockLiquid) || self.getMaterial() != fluidMaterial) return false;
        int meta = world.getBlockMetadata(x, y, z);
        return meta == 0 || (meta & 8) != 0;
    }

    @Unique
    private static byte remixGtnh$classifyCell(IBlockAccess world, Material fluidMaterial, int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        if (!(block instanceof BlockLiquid) || block.getMaterial() != fluidMaterial) {
            return FluidTopOcclusion.BLOCKED;
        }
        Block above = world.getBlock(x, y + 1, z);
        if (!above.isOpaqueCube()) {
            return above.getMaterial() == fluidMaterial ? FluidTopOcclusion.BLOCKED : FluidTopOcclusion.EXPOSED;
        }
        int meta = world.getBlockMetadata(x, y, z);
        return (meta == 0 || (meta & 8) != 0) ? FluidTopOcclusion.CONNECTED : FluidTopOcclusion.EXPOSED;
    }
}
