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

    @Test
    void validatesTheRealIndexedDrawBeforeTranscoding() {
        var indices = java.nio.ByteBuffer.allocate(24);
        for (int i : new int[]{2, 3, 1, 1, 3, 0}) indices.putInt(i);
        indices.flip();
        assertTrue(ShaderVaoScene.validIndices(indices, 6, 4, 4));
        assertEquals(0, indices.position());
        assertFalse(ShaderVaoScene.validIndices(indices, 6, 4, 3));
        indices.putInt(4, -1);
        assertFalse(ShaderVaoScene.validIndices(indices, 6, 4, 4));
        assertFalse(ShaderVaoScene.validIndices(indices, 9, 4, 4));
        assertFalse(ShaderVaoScene.validIndices(indices, 5, 4, 4));
        var unsigned = java.nio.ByteBuffer.allocate(6).putShort((short) 0xffff)
                .putShort((short) 0).putShort((short) 1).flip();
        assertTrue(ShaderVaoScene.validIndices(unsigned, 3, 2, 65536));
        assertFalse(ShaderVaoScene.validIndices(unsigned, 3, 2, 65535));
    }
}
