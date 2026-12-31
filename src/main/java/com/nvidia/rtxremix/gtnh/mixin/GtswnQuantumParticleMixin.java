/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Suppresses GT-Simple-Wireless-Network's late-raster quantum voxel cube draw when
 * RTX Remix submits those glowing cubes natively. Silently ignored if absent.
 */
@Pseudo
@Mixin(targets = "com.miaokatze.gtswn.client.QuantumVoxelParticleHandler", remap = false)
public abstract class GtswnQuantumParticleMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$suppressHostQuantumParticles(RenderWorldLastEvent event, CallbackInfo ci) {
        if (RemixClient.ownsGtswnQuantumParticles()) ci.cancel();
    }
}
