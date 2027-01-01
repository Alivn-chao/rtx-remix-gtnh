/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.mixin;

import com.nvidia.rtxremix.gtnh.client.RemixClient;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks GregTech 5 / TecTech / TST / GTNL {@code ShaderHandle} model matrices and active shaders
 * during TESR rendering so {@code BaseVaoDrawMixin} / {@code IndexedVaoDrawMixin} can capture
 * rotating rings, Eye of Harmony stars, Miracle Top sails/barriers, Eternal Workshop, Nano
 * Phagocytosis Plant, Wormholes, and Artificial Stars into native RTX geometry.
 */
@Pseudo
@Mixin(targets = "gregtech.common.render.shader.ShaderHandle", remap = false)
public abstract class ShaderHandleMixin {
    @Inject(method = "use", at = @At("TAIL"), require = 0)
    private void remixGtnh$onShaderUse(CallbackInfo ci) {
        RemixClient.onGtShaderUse(this);
    }

    @Inject(method = "uploadModel", at = @At("HEAD"), require = 0)
    private void remixGtnh$onUploadModel(Matrix4fc model, CallbackInfo ci) {
        RemixClient.onGtShaderUploadModel(this, model);
    }
}
