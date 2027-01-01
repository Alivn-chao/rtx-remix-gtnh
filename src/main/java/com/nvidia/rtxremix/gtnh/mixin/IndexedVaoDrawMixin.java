/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.gtnewhorizon.gtnhlib.client.renderer.vao.IndexedVAO", remap = false)
public abstract class IndexedVaoDrawMixin {
    @Inject(method = "draw()V", at = @At("HEAD"), require = 0)
    private void remixGtnh$onIndexedVaoDraw(CallbackInfo ci) {
        RemixClient.onGtnhLibVaoDraw(this);
    }
}
