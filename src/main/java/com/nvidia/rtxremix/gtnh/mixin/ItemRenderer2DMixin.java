package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.IItemRenderer.ItemRenderType;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = ItemRenderer.class, priority = 1100)
public abstract class ItemRenderer2DMixin {
    @WrapMethod(method = "renderItem(Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/item/ItemStack;ILnet/minecraftforge/client/IItemRenderer$ItemRenderType;)V",
            remap = false)
    private void remixGtnh$trackHeldItem(EntityLivingBase entity, ItemStack stack, int pass, ItemRenderType type,
            Operation<Void> original) {
        Object previous = RemixClient.beginHeldItemRender(entity, stack);
        try {
            original.call(entity, stack, pass, type);
        } finally {
            RemixClient.endHeldItemRender(previous);
        }
    }

    @WrapMethod(method = "renderItemIn2D")
    private static void remixGtnh$captureItemIn2D(Tessellator tessellator,
            float u1, float v1, float u2, float v2,
            int iconWidth, int iconHeight, float thickness,
            Operation<Void> original) {
        int captureState = RemixClient.beginItemIn2DCapture(u1, v1, u2, v2, iconWidth, iconHeight, thickness);
        if (captureState == RemixClient.ITEM2D_CAPTURED_SKIP_HOST) return;
        try {
            original.call(tessellator, u1, v1, u2, v2, iconWidth, iconHeight, thickness);
        } finally {
            if (captureState == RemixClient.ITEM2D_CAPTURED_RUN_HOST) {
                RemixClient.endItemIn2DCapture();
            }
        }
    }
}
