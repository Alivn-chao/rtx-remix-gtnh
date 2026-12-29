/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraft.client.renderer.tileentity.TileEntitySignRenderer;
import net.minecraft.tileentity.TileEntitySign;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures vanilla 1.7.10 sign text into native RTX geometry right after the sign board
 * renders so sign lettering stays crisp under Angelica's BatchingFontRenderer and visible
 * in RTX primary rays and reflections.
 */
@Mixin(TileEntitySignRenderer.class)
public abstract class TileEntitySignRendererMixin {
    @Inject(method = "renderTileEntityAt(Lnet/minecraft/tileentity/TileEntitySign;DDDF)V",
            at = @At("RETURN"), require = 0)
    private void remixGtnh$captureSignText(TileEntitySign sign, double x, double y, double z,
            float partialTicks, CallbackInfo ci) {
        RemixClient.captureSignText(sign, x, y, z);
    }
}
