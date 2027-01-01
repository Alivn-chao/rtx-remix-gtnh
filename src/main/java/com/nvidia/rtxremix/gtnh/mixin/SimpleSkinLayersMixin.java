package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.client.SimpleSkinLayerCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures 3D extruded player skin layers (hair, hats, sleeves, jackets, pants) rendered by
 * SimpleSkinBackport ({@code roadhog360.simpleskinbackport.client.SkinLayers}) so they enter
 * the RTX Remix scene and host shape-depth mask instead of falling back to unlit host raster.
 */
@Pseudo
@Mixin(targets = "roadhog360.simpleskinbackport.client.SkinLayers", remap = false)
public abstract class SimpleSkinLayersMixin {
    @Inject(method = "draw", at = @At("HEAD"), require = 0)
    private static void remixGtnh$recordSkinLayerMesh(@Coerce Object mesh, CallbackInfo ci) {
        SimpleSkinLayerCapture.recordMesh(mesh);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lroadhog360/simpleskinbackport/client/SkinLayerCache$Layer;compiled(I)V"), require = 0)
    private static void remixGtnh$bindSkinLayerDisplayList(@Coerce Object layer, int displayList,
            Operation<Void> original) {
        original.call(layer, displayList);
        SimpleSkinLayerCapture.bindDisplayList(displayList);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL11;glCallList(I)V"), require = 0)
    private static void remixGtnh$captureSkinLayerDraw(int displayList, Operation<Void> original) {
        if (!RemixClient.captureSimpleSkinLayer(displayList)) {
            original.call(displayList);
        }
    }

    @Inject(method = "clear", at = @At("HEAD"), require = 0)
    private static void remixGtnh$clearSkinLayerCache(CallbackInfo ci) {
        SimpleSkinLayerCapture.clear();
    }
}
