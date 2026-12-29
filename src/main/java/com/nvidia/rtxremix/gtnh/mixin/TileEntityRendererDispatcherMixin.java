package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityEndPortal;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(TileEntityRendererDispatcher.class)
public abstract class TileEntityRendererDispatcherMixin {
    // Angelica can replace the dispatcher's call to the TESR.
    @WrapMethod(method = "renderTileEntityAt")
    private void remixGtnh$captureWorldTile(TileEntity tile,
            double x, double y, double z, float partialTicks, Operation<Void> original) {
        if (tile instanceof TileEntityEndPortal portal && RemixClient.captureEndPortal(portal)) {
            return;
        }
        var previous = RemixClient.beginChestRender(tile);
        var previousEntity = RemixClient.beginWorldEntityRender(tile);
        try {
            original.call(tile, x, y, z, partialTicks);
        } finally {
            RemixClient.endWorldEntityRender(previousEntity);
            RemixClient.endChestRender(previous);
        }
    }
}
