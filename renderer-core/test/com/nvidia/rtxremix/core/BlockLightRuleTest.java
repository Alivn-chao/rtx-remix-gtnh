/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

final class BlockLightRuleTest {
    @Test
    void parsesAllShapesConditionsAndShapingAndSkipsMalformedFiles(@TempDir Path dir) throws Exception {
        String validJson = """
                // Custom GTNH lamp rule
                {
                  "blocks": ["gregtech:gt.blockcasings4@1", "Thaumcraft:blockMetalDevice@7-9"],
                  "when": { "metaMask": 15, "metaValue": 7, "properties": { "lit": "true" } },
                  "lights": [
                    {
                      "type": "rect",
                      "position": { "type": "offset", "x": 0.5, "y": 1.02, "z": 0.5 },
                      "color": [0.9, 0.7, 0.3],
                      "intensity": 120.0,
                      "xAxis": [1, 0, 0], "xSize": 0.8,
                      "yAxis": [0, 0, 1], "ySize": 0.8,
                      "direction": [0, -1, 0],
                      "shaping": { "direction": [0, -1, 0], "coneAngleDegrees": 70, "coneSoftness": 0.3, "focusExponent": 1.5 },
                      "category": "decorative"
                    },
                    {
                      "type": "cylinder",
                      "position": { "type": "centroid" },
                      "radius": 0.08,
                      "axis": "facing_axis",
                      "axisLength": 0.9
                    }
                  ]
                }
                """;
        Files.writeString(dir.resolve("01_gt_lamp.json"), validJson, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("02_broken.json"), "{ invalid json", StandardCharsets.UTF_8);

        var errors = new ArrayList<String>();
        var rules = BlockLightRuleSpec.loadDirectory(dir, (file, msg) -> errors.add(file));
        assertEquals(1, rules.size());
        assertEquals(1, errors.size());

        var rule = rules.get(0);
        assertEquals("user:01_gt_lamp", rule.id());
        assertEquals(2, rule.blocks().size());
        assertTrue(rule.blocks().get(0).matchesMeta(1));
        assertFalse(rule.blocks().get(0).matchesMeta(2));
        assertTrue(rule.blocks().get(1).matchesMeta(8));
        assertTrue(rule.condition().matches(7, "north", true));
        assertFalse(rule.condition().matches(8, "north", true));
        assertEquals(2, rule.lights().size());
        assertEquals(BlockLightRuleSpec.Shape.RECT, rule.lights().get(0).shape());
        assertNotNull(rule.lights().get(0).shaping());
        assertEquals(70f, rule.lights().get(0).shaping().coneAngleDegrees(), 1e-4f);
        assertEquals(BlockLightRuleSpec.Shape.CYLINDER, rule.lights().get(1).shape());
        assertEquals(BlockLightRuleSpec.VectorRef.FACING_AXIS, rule.lights().get(1).axis().ref());
    }

    @Test
    void modHeldLightCatalogRecognizesVerifiedGtnh293Items() {
        var nitor = ModHeldLightCatalog.lookup("Thaumcraft:ItemResource", 1);
        assertNotNull(nitor);
        assertTrue(nitor.openFlame());
        assertNull(ModHeldLightCatalog.lookup("Thaumcraft:ItemResource", 0));

        var soulTorch = ModHeldLightCatalog.lookup("etfuturum:soul_torch", 0);
        assertNotNull(soulTorch);
        assertTrue(soulTorch.openFlame());
        assertTrue(soulTorch.b() > soulTorch.r());

        assertTrue(ModHeldLightCatalog.isModOpenFlame("TConstruct:decoration.stonetorch", 0));
        assertTrue(ModHeldLightCatalog.isModOpenFlame("chisel:torch5", 0));
        assertTrue(ModHeldLightCatalog.isModOpenFlame("ExtraUtilities:magnumTorch", 0));

        var draconic = ModHeldLightCatalog.lookup("DraconicEvolution:draconicCore", 0);
        assertNotNull(draconic);
        assertFalse(draconic.openFlame());

        var botania = ModHeldLightCatalog.lookup("Botania:pylon", 0);
        assertNotNull(botania);
        assertTrue(botania.b() > botania.r());
    }
}
