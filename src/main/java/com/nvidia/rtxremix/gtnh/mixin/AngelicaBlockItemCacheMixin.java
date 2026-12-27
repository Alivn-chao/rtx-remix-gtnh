package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.block.Block;
import net.minecraft.client.renderer.RenderBlocks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Bypasses Angelica's display-list cache for 3D block items ONLY during first-person
 * hand and off-frustum capture-only passes (at most 1-2 held blocks per frame), so
 * {@link net.minecraft.client.renderer.RenderBlocks#renderBlockAsItem} emits vertices
 * through {@link net.minecraft.client.renderer.Tessellator#draw()} for full LabPBR RTX
 * capture while leaving GUI/inventory/world item caching untouched.
 */
@Pseudo
@Mixin(targets = "com.gtnewhorizons.angelica.rendering.items.BlockRenderListManager", remap = false)
public abstract class AngelicaBlockItemCacheMixin {
    @Inject(method = "rendersPlainItem(Lnet/minecraft/client/renderer/RenderBlocks;Lnet/minecraft/block/Block;F)Z",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void remixGtnh$bypassCachedBlockItemDuringCapture(RenderBlocks renderer, Block block,
            float brightness, CallbackInfoReturnable<Boolean> ci) {
        if (RemixClient.shouldBypassBlockItemDisplayList()) {
            ci.setReturnValue(false);
        }
    }

    @Inject(method = "callOrStartCompiling(I)I", at = @At("HEAD"), cancellable = true, require = 0)
    private static void remixGtnh$bypassItemFrameDisplayListDuringCapture(int displayList,
            CallbackInfoReturnable<Integer> ci) {
        if (RemixClient.shouldBypassBlockItemDisplayList()) {
            ci.setReturnValue(0);
        }
    }
}
