package com.nvidia.rtxremix.gtnh.mixin;

import com.gtnewhorizon.gtnhlib.client.renderer.vao.IVertexArrayObject;
import com.gtnewhorizons.angelica.glsm.GLSMMatrices;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.tileentity.TileEntity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "tectech.thing.block.RenderForgeOfGods", remap = false)
public abstract class GodforgeRenderMixin {
    @Shadow private Matrix4f ringMatrix;
    @Unique private TileEntity remixGtnh$activeTile;

    @Inject(method = {"func_147500_a", "renderTileEntityAt"}, at = @At("HEAD"), require = 0)
    private void remixGtnh$beginTile(TileEntity tile, double x, double y, double z, float partialTicks,
            CallbackInfo ci) {
        this.remixGtnh$activeTile = tile;
    }

    @WrapOperation(method = "renderRing", at = @At(value = "INVOKE",
            target = "Lcom/gtnewhorizon/gtnhlib/client/renderer/vao/IVertexArrayObject;render()V"),
            require = 0)
    private void remixGtnh$captureRing(IVertexArrayObject ring, Operation<Void> original) {
        RemixClient.renderGodforgeRing(this.remixGtnh$activeTile, ring, this.ringMatrix, () -> original.call(ring));
    }

    @WrapOperation(method = {"func_147500_a", "renderTileEntityAt"},
            at = @At(value = "INVOKE",
                    target = "Ltectech/thing/block/RenderForgeOfGods;renderStarTransparentPass(Ltectech/thing/block/TileEntityForgeOfGods;DDDF)V"),
            require = 0)
    private void remixGtnh$deferStarTransparent(@Coerce Object renderer, @Coerce TileEntity tile,
            double x, double y, double z, float timer, Operation<Void> original) {
        remixGtnh$deferOrRun(tile, () -> original.call(renderer, tile, x, y, z, timer));
    }

    @WrapOperation(method = {"func_147500_a", "renderTileEntityAt"},
            at = @At(value = "INVOKE",
                    target = "Ltectech/thing/block/RenderForgeOfGods;RenderBeamSegment(Ltectech/thing/block/TileEntityForgeOfGods;DDDFZ)V"),
            require = 0)
    private void remixGtnh$deferBeam(@Coerce Object renderer, @Coerce TileEntity tile,
            double x, double y, double z, float timer, boolean dirty, Operation<Void> original) {
        remixGtnh$deferOrRun(tile, () -> original.call(renderer, tile, x, y, z, timer, dirty));
    }

    @Inject(method = {"func_147500_a", "renderTileEntityAt"}, at = @At("RETURN"), require = 0)
    private void remixGtnh$captureStarLight(TileEntity tile, double x, double y, double z, float partialTicks,
            CallbackInfo ci) {
        this.remixGtnh$activeTile = null;
        RemixClient.captureGodforgeStarLight(tile);
    }

    @Unique
    private void remixGtnh$deferOrRun(TileEntity tile, Runnable draw) {
        if (!RemixClient.canDeferGodforgeOverlay(tile)) {
            draw.run();
            return;
        }
        Matrix4f savedProjection = new Matrix4f(GLSMMatrices.getProjectionMatrix());
        Matrix4f savedModelView = new Matrix4f(GLSMMatrices.getModelViewMatrix());
        Runnable replay = () -> {
            Matrix4f prevProjection = new Matrix4f(GLSMMatrices.getProjectionMatrix());
            Matrix4f prevModelView = new Matrix4f(GLSMMatrices.getModelViewMatrix());
            GLSMMatrices.setProjectionMatrix(savedProjection);
            GLSMMatrices.setModelViewMatrix(savedModelView);
            try {
                draw.run();
            } finally {
                GLSMMatrices.setProjectionMatrix(prevProjection);
                GLSMMatrices.setModelViewMatrix(prevModelView);
            }
        };
        if (!RemixClient.deferGodforgeOverlay(tile, replay)) {
            draw.run();
        }
    }
}
