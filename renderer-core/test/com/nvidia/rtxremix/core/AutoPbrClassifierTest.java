/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

final class AutoPbrClassifierTest {
    @Test
    void classifiesVanillaAndGtnhMaterialsAndExcludesFluidsAndGlass() {
        var gold = AutoPbrClassifier.classify("minecraft", "gold_block");
        assertNotNull(gold);
        assertTrue(gold.metal());
        assertEquals(0.16f, gold.roughness(), 1e-4f);

        var gtCasing = AutoPbrClassifier.classify("gregtech", "iconsets/machine_casing_steel");
        assertNotNull(gtCasing);
        assertTrue(gtCasing.metal());
        assertTrue(gtCasing.roughness() < 0.35f);

        var gtChrome = AutoPbrClassifier.classify("gregtech", "iconsets/machine_casing_stainless_steel");
        assertNotNull(gtChrome);
        assertTrue(gtChrome.metal());
        assertTrue(gtChrome.roughness() <= 0.20f);

        var ore = AutoPbrClassifier.classify("minecraft", "iron_ore");
        assertNotNull(ore);
        assertTrue(ore.oreVein());

        var wood = AutoPbrClassifier.classify("minecraft", "planks_oak");
        assertNotNull(wood);
        assertFalse(wood.metal());
        assertEquals(0.70f, wood.roughness(), 1e-4f);

        // Modded leaves with metal/gem words in their names must still classify as rough non-metal foliage.
        for (String[] leaf : new String[][]{
                {"miscutils", "trees/leaves/leaves_rainforest"},
                {"miscutils", "trees/leaves/leaves_pine"},
                {"natura", "silverbell_leaves_fancy"},
                {"biomesoplenty", "leaves_gold_fancy"},
                {"thaumicbases", "goldenOak/leaves"},
                {"ic2", "blockRubLeaves"}
        }) {
            var surface = AutoPbrClassifier.classify(leaf[0], leaf[1]);
            assertNotNull(surface, leaf[0] + ":" + leaf[1]);
            assertFalse(surface.metal(), leaf[0] + ":" + leaf[1] + " must not be metal");
            assertEquals(0.80f, surface.roughness(), 1e-4f, leaf[0] + ":" + leaf[1]);
        }

        // Metallic steeleaf blocks must not be misclassified as foliage.
        var gtSteeleaf = AutoPbrClassifier.classify("gregtech", "iconsets/BLOCK_STEELEAF");
        assertNotNull(gtSteeleaf);
        assertNotEquals(0.80f, gtSteeleaf.roughness(), 1e-4f);

        // Excluded special sprites return null.
        assertNull(AutoPbrClassifier.classify("minecraft", "water_still"));
        assertNull(AutoPbrClassifier.classify("minecraft", "lava_flow"));
        assertNull(AutoPbrClassifier.classify("minecraft", "portal"));
        assertNull(AutoPbrClassifier.classify("minecraft", "glass"));
        assertNull(AutoPbrClassifier.classify("minecraft", "missingno"));
    }

    @Test
    void generatesOctahedralNormalsAndOreVeinGlint() {
        var albedo = ByteBuffer.allocate(4 * 4 * 4);
        // Gray stone background (120, 120, 120) with a bright warm metal vein at (2, 2) = (230, 210, 175).
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                int off = (y * 4 + x) * 4;
                boolean vein = (x == 2 && y == 2);
                albedo.put(off, (byte) (vein ? 230 : 120));
                albedo.put(off + 1, (byte) (vein ? 210 : 120));
                albedo.put(off + 2, (byte) (vein ? 175 : 120));
                albedo.put(off + 3, (byte) 255);
            }
        }
        var normal = ByteBuffer.allocate(4 * 4 * 2);
        var roughness = ByteBuffer.allocate(4 * 4);
        var metallic = ByteBuffer.allocate(4 * 4);
        var ore = AutoPbrClassifier.classify("minecraft", "gold_ore");
        assertNotNull(ore);

        AutoPbrClassifier.writeNormalOth(ore, normal, 4, 0, 0, 4, 4, albedo, 4, 4, 0, 0, 4, 4);
        AutoPbrClassifier.writeMaterial(ore, roughness, metallic, 4, 0, 0, 4, 4, albedo, 4, 4, 0, 0, 4, 4);

        // Host stone stays rough dielectric; vein pixel becomes glossy metallic!
        int rockIdx = 0;
        int veinIdx = 2 * 4 + 2;
        assertEquals(0, Byte.toUnsignedInt(metallic.get(rockIdx)));
        assertTrue(Byte.toUnsignedInt(roughness.get(rockIdx)) > 180);
        assertEquals(255, Byte.toUnsignedInt(metallic.get(veinIdx)));
        assertTrue(Byte.toUnsignedInt(roughness.get(veinIdx)) < 80);

        // Neighbor of vein has tilted octahedral normal away from flat (128, 128).
        int leftOfVein = (2 * 4 + 1) * 2;
        assertTrue(Math.abs(Byte.toUnsignedInt(normal.get(leftOfVein)) - 128) > 2
                || Math.abs(Byte.toUnsignedInt(normal.get(leftOfVein + 1)) - 128) > 2);
    }
}
