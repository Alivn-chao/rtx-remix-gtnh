/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.EntitySurface;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL11.GL_ONE;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL14.GL_FUNC_ADD;
import static org.lwjgl.opengl.GL14.GL_FUNC_SUBTRACT;

final class ModEffectsHostTest {

    @Test
    void additiveModGlowBlendMatchesStandardAdditiveModesOnly() {
        assertTrue(WorldEntityCapture.supportsAdditiveModGlowBlend(
                GL_SRC_ALPHA, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD));
        assertTrue(WorldEntityCapture.supportsAdditiveModGlowBlend(
                GL_ONE, GL_ONE, GL_FUNC_ADD, GL_FUNC_ADD));
        assertFalse(WorldEntityCapture.supportsAdditiveModGlowBlend(
                GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_FUNC_ADD, GL_FUNC_ADD));
        assertFalse(WorldEntityCapture.supportsAdditiveModGlowBlend(
                GL_SRC_ALPHA, GL_ONE, GL_FUNC_SUBTRACT, GL_FUNC_ADD));
    }

    @Test
    void extractsGtMetaTileClassSafely() {
        assertNull(WorldEntityCapture.extractGtMetaTileClass(null));
        assertNull(WorldEntityCapture.extractGtMetaTileClass("plain-string"));
        assertFalse(WorldEntityCapture.isUntexturedEmissiveOwner("plain-string"));
        assertFalse(WorldEntityCapture.isAdditiveGlowOwner("plain-string"));
    }

    @Test
    void glowingModOwnerClassDelegatesToExpandedCatalog() {
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "com.Nxer.TwistSpaceTechnology.common.tile.TileStar", false, true));
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "com.science.gtnl.common.block.blocks.tile.TileEntityArtificialStar", false, true));
        assertTrue(WorldEntityCapture.isGlowingModOwnerClass(
                "tectech.thing.block.TileEntityEyeOfHarmony", true, true));
        assertEquals(EntitySurface.Mode.STANDARD,
                WorldEntityCapture.classifySurfaceMode("plain-object", false, false, true));
        assertEquals(EntitySurface.Mode.DOUSED,
                WorldEntityCapture.classifySurfaceMode("plain-object", false, true, true));
    }
}
