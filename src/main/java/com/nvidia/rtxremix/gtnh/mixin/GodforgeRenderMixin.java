package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizon.gtnhlib.client.renderer.vao.IVertexArrayObject;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.tileentity.TileEntity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "tectech.thing.block.RenderForgeOfGods", remap = false)
public abstract class GodforgeRenderMixin {
    @Shadow private Matrix4f ringMatrix;

    @WrapOperation(method = "renderRing", at = @At(value = "INVOKE",
            target = "Lcom/gtnewhorizon/gtnhlib/client/renderer/vao/IVertexArrayObject;render()V"),
            require = 0)
    private void remixGtnh$captureRing(IVertexArrayObject ring, Operation<Void> original) {
        RemixClient.renderGodforgeRing(ring, this.ringMatrix, () -> original.call(ring));
    }

    @Inject(method = {"func_147500_a", "renderTileEntityAt"}, at = @At("TAIL"), require = 0)
    private void remixGtnh$captureStarLight(TileEntity tile, double x, double y, double z, float partialTicks,
            CallbackInfo ci) {
        RemixClient.captureGodforgeStarLight(tile);
    }
}
