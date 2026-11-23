package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(TileEntityRendererDispatcher.class)
public abstract class TileEntityRendererDispatcherMixin {
    @WrapOperation(method = "renderTileEntityAt", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/tileentity/TileEntitySpecialRenderer;renderTileEntityAt(Lnet/minecraft/tileentity/TileEntity;DDDF)V"))
    private void remixGtnh$captureWorldTile(TileEntitySpecialRenderer renderer, TileEntity tile,
            double x, double y, double z, float partialTicks, Operation<Void> original) {
        var previous = RemixClient.beginChestRender(tile);
        try {
            original.call(renderer, tile, x, y, z, partialTicks);
        } finally {
            RemixClient.endChestRender(previous);
        }
    }
}
