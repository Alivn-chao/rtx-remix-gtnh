/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Coordinates GT-Simple-Wireless-Network's late-raster OpenGL hex panel, relief wall,
 * and link-particle draw with RTX Remix's per-frame ownership proof and same-frame
 * host fallback. Silently ignored when {@code gtswn} is not installed.
 */
@Pseudo
@Mixin(targets = "com.miaokatze.gtswn.client.LinkNodeVisualHandler", remap = false)
public abstract class GtswnLinkNodeMixin {
    @WrapMethod(method = "render", require = 0)
    private void remixGtnh$wrapHostLinkNodeRender(RenderWorldLastEvent event, Operation<Void> original) {
        RemixClient.renderGtswnLinkNodeVisuals(event, () -> original.call(event));
    }
}
