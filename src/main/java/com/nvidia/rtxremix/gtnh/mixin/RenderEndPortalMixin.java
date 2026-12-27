/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.tileentity.RenderEndPortal;
import net.minecraft.tileentity.TileEntityEndPortal;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(RenderEndPortal.class)
public abstract class RenderEndPortalMixin {
    @WrapMethod(method = "renderTileEntityAt(Lnet/minecraft/tileentity/TileEntityEndPortal;DDDF)V")
    private void remixGtnh$captureEndPortal(TileEntityEndPortal tile,
            double x, double y, double z, float partialTicks, Operation<Void> original) {
        if (RemixClient.captureEndPortal(tile)) return;
        original.call(tile, x, y, z, partialTicks);
    }
}
