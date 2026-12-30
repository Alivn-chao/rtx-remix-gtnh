package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.BlockLightRuleSpec;
import com.nvidia.rtxremix.core.LightReachability;
import net.minecraft.block.Block;
import net.minecraft.block.BlockGlowstone;
import net.minecraft.block.material.Material;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.common.util.ForgeDirection;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockLightsTest {
    @Test
    void sectionReachRechecksCameraIntensityAndMutedSources() {
        var saved = BlockLightIntensityControls.snapshot();
        try {
            BlockLightIntensityControls.resetDefaults();
            int origin = -29_000_000;
            var lights = new BlockLights(null, true, 64);
            var sources = new ArrayList<BlockLights.Source>();
            for (int i = 0; i < 128; i++) sources.add(new BlockLights.Source(
                    origin + 96 + i % 8, 64, i / 8, 14, BlockLights.Emitter.TORCH, 1, false));
            var reach = lights.sectionReach(sources);
            for (int x : new int[]{0, 80, 0}) {
                assertTrue(lights.beginFrame(origin + x, 64, 0, origin, 0));
                lights.gather(sources, 3, reach);
                lights.draw();
                assertEquals(x == 0 ? 0 : 128, lights.activeCount(), lights.selectionStatus());
                assertTrue(lights.selectionStatus().contains("raw=131 merged=128"));
                assertTrue(lights.selectionStatus().contains("skippedBySection=" + (x == 0 ? 128 : 0)));
            }
            for (float scale : new float[]{4, 0, 4}) {
                BlockLightIntensityControls.set(BlockLightIntensityControls.Category.TORCH, scale);
                assertTrue(lights.beginFrame(origin, 64, 0, origin, 0));
                lights.gather(sources, 3, reach);
                lights.draw();
                assertEquals(scale == 0 ? 0 : 128, lights.activeCount());
                if (scale == 0) assertTrue(lights.selectionStatus().contains("muted=128"));
            }
            assertTrue(new BlockLights(null, false, 64).sectionReach(sources) == null);
            assertTrue(new BlockLights(null, true, 0).sectionReach(sources) == null);
        } finally {
            BlockLightIntensityControls.applyAll(saved);
        }
    }

    @Test
    void sectionReachKeepsMergedEdgeExitBandAndIndependentAccentBudget() {
        var lights = new BlockLights(null, true, 16);
        var panel = new BlockLights.Lamp(65, 64, 0, 16, 1, new Vector3f(1,0,0),
                new Vector3f(0,0,1), new Vector3f(0,-1,0), 0, 0, 0.01f);
        var sources = new ArrayList<BlockLights.Source>();
        sources.add(new BlockLights.Source(64, 64, 0, 1, BlockLights.Emitter.MICROBLOCK_FACE,
                ForgeDirection.DOWN.ordinal(), true, panel, null, 0));
        for (int i = 0; i < 3; i++) sources.add(new BlockLights.Source(67 + i, 64, 0, 1,
                BlockLights.Emitter.TORCH, 5, false));
        var reach = lights.sectionReach(sources);
        for (int x : new int[]{10, 0, -8}) {
            assertTrue(lights.beginFrame(x, 64, 0, 0, 0));
            lights.gather(sources, 0, reach);
            lights.draw();
            assertEquals(x < 0 ? 0 : 1, lights.activeCount(), lights.selectionStatus());
        }
        sources.add(panel.source());
        var mixed = lights.sectionReach(sources);
        for (int x : new int[]{-12, 50, -12}) {
            assertTrue(lights.beginFrame(x, 64, 0, 0, 0));
            lights.gather(sources, 0, mixed);
            lights.draw();
            assertEquals(x < 0 ? 0 : 5, lights.activeCount(), lights.selectionStatus());
            assertTrue(lights.selectionStatus().contains("skippedBySection=" + (x < 0 ? 5 : 0)));
        }
    }

    @Test
    void mixedSectionKeepsDimPanelEdgeEvenWhenAllOrdinaryLightsMiss() {
        var controls = BlockLightIntensityControls.snapshot();
        try {
            BlockLightIntensityControls.resetDefaults();
            var sources = new ArrayList<BlockLights.Source>();
            var panel = new BlockLights.Lamp(72, 64, 0, 20, 1, new Vector3f(1,0,0),
                    new Vector3f(0,0,1), new Vector3f(0,-1,0), 0.01f, 0, 0);
            sources.add(new BlockLights.Source(72, 64, 0, 1, BlockLights.Emitter.LAMP_FACE,
                    ForgeDirection.DOWN.ordinal(), true, panel, null, 0));
            sources.add(panel.source());
            for (int i = 0; i < 6; i++) sources.add(new BlockLights.Source(75 + i, 64, 0, 1,
                    BlockLights.Emitter.TORCH, 5, false));
            var lights = new BlockLights(null, true, 16);
            var reach = lights.sectionReach(sources);
            for (int x : new int[]{-4, 0, -4, 0}) {
                assertTrue(lights.beginFrame(x, 64, 0, 0, 0));
                lights.gather(sources, 0, reach);
                lights.draw();
                String counts = lights.selectionStatus();
                assertEquals(x < 0 ? 0 : 1, lights.activeCount(), counts);
                assertTrue(counts.contains("range=" + (x < 0 ? 2 : 1) + " sealed=0 power=6"), counts);
                assertTrue(counts.endsWith("skippedBySection=" + (x < 0 ? 8 : 0)), counts);
            }
            BlockLightIntensityControls.set(BlockLightIntensityControls.Category.DECORATIVE, 0);
            assertTrue(lights.beginFrame(0, 64, 0, 0, 0));
            lights.gather(sources, 0, reach);
            lights.draw();
            assertEquals(0, lights.activeCount());
            assertTrue(lights.selectionStatus().endsWith("muted=1 skippedBySection=8"));
        } finally {
            BlockLightIntensityControls.applyAll(controls);
        }
    }

    @Test
    void accentSectionKeepsExactBoundaryAndTwoBlockReturnAfterCompleteMiss() {
        for (boolean face : new boolean[]{false, true}) {
            int range = face ? 64 : 20;
            var sources = new ArrayList<BlockLights.Source>();
            for (int i = 0; i < 8; i++) {
                var lamp = new BlockLights.Lamp(range, 64, i, 1, 1, new Vector3f(1,0,0),
                        new Vector3f(0,0,1), new Vector3f(0,-1,0), 1, 1, 1);
                sources.add(face ? new BlockLights.Source(range, 64, i, 15, BlockLights.Emitter.LAMP_FACE,
                        ForgeDirection.DOWN.ordinal(), true, lamp, null, 0) : lamp.source());
            }
            var lights = new BlockLights(null, true, 16);
            var reference = new BlockLights(null, true, 16);
            var reach = lights.sectionReach(sources);
            for (int x : new int[]{0, 2, 0, 2, 4, -2}) {
                assertTrue(lights.beginFrame(x, 64, 0, 0, 0));
                assertTrue(reference.beginFrame(x, 64, 0, 0, 0));
                lights.gather(sources, 0, reach);
                reference.gather(sources, 0);
                lights.draw();
                reference.draw();
                String counts = lights.selectionStatus();
                assertEquals(reference.selectionStatus().split(" skippedBySection=")[0],
                        counts.split(" skippedBySection=")[0]);
                assertEquals(x > 0 ? 8 : 0, lights.activeCount(), counts);
                assertTrue(counts.endsWith("skippedBySection=" + (x > 0 ? 0 : 8)), counts);
            }
        }
    }

    @Test
    void disabledLightsDoNotConsumeSlotsWhenTheRoomIsFull() {
        var controls = BlockLightIntensityControls.snapshot();
        try {
            BlockLightIntensityControls.resetDefaults();
            var torch = BlockLightIntensityControls.Category.TORCH;
            var all = new ArrayList<BlockLights.Source>();
            for (int i = 0; i < 256; ++i) {
                all.add(new BlockLights.Source(i % 16, 64, i / 16, 14, BlockLights.Emitter.TORCH, 5, false));
            }
            for (int i = 0; i < 128; ++i) {
                all.add(new BlockLights.Source(24 + i % 16, 64, i / 16, 15, BlockLights.Emitter.GENERIC, 0, true));
            }
            var lights = new BlockLights(null, false, 0);
            lights.setMaxLights(128);
            for (float scale : new float[]{1f, 0f, 1f, 0f}) {
                BlockLightIntensityControls.set(torch, scale);
                assertTrue(lights.beginFrame(8, 64, 8, 0, 0));
                lights.gather(all);
                lights.draw();
                assertEquals(128, lights.activeCount(), lights.selectionStatus());
                if (scale == 0) assertTrue(lights.selectionStatus().contains("eligible=128 budgetDropped=0"));
            }
        } finally {
            BlockLightIntensityControls.applyAll(controls);
        }
    }

    @Test
    void userRuleUsesItsOwnCategoryBeforeBudgetSelection() {
        var controls = BlockLightIntensityControls.snapshot();
        try {
            var entry = BlockLightRuleSpec.parseRuleJson("sample", """
                    {"blocks":["minecraft:torch"],"light":{"type":"sphere","category":"torch","radius":0.2}}
                    """).lights().get(0);
            var category = BlockLightIntensityControls.Category.TORCH;
            var rule = new BlockLightRuleManager.ResolvedLight(entry, 4, 64, 0, ForgeDirection.UP,
                    BlockLightColor.NEUTRAL, 14, category);
            var source = new BlockLights.Source(4, 64, 0, 14, BlockLights.Emitter.RULE, 0, false,
                    null, rule.color(), 1, rule);
            BlockLightIntensityControls.set(BlockLightIntensityControls.Category.GENERIC, 0f);
            var lights = new BlockLights(null, true, 64);
            for (float scale : new float[]{1f, 0f, 1f}) {
                BlockLightIntensityControls.set(category, scale);
                assertTrue(lights.beginFrame(0, 64, 0, 0, 0));
                lights.gather(List.of(source));
                lights.draw();
                int expected = scale == 0 ? 0 : 1;
                assertEquals(expected, lights.activeCount());
                assertTrue(lights.selectionStatus().contains("eligible=" + expected + " budgetDropped=0"));
            }
        } finally {
            BlockLightIntensityControls.applyAll(controls);
        }
    }

    @Test
    void powerFilteringFollowsIntensityChangesAtFixedCamera() {
        var controls = BlockLightIntensityControls.snapshot();
        try {
            var all = List.of(new BlockLights.Source(96, 64, 0, 14, BlockLights.Emitter.TORCH, 5, false));
            var lights = new BlockLights(null, true, 64);
            for (float scale : new float[]{1f, 4f, 0.25f}) {
                BlockLightIntensityControls.set(BlockLightIntensityControls.Category.TORCH, scale);
                assertTrue(lights.beginFrame(0, 64, 0, 0, 0));
                lights.gather(all);
                lights.draw();
                assertEquals(scale == 4f ? 1 : 0, lights.activeCount(), lights.selectionStatus());
            }
        } finally {
            BlockLightIntensityControls.applyAll(controls);
        }
    }

    @Test
    void sharedEmissionCoordinatesKeepEveryTorchAndMultipartOffsetAcrossWorldOrigins() {
        int x = -29_000_000, z = 29_000_000;
        for (int side = 0; side <= 5; side++) {
            var torch = BlockLights.describe(
                    new BlockLights.Source(x, 64, z, 14, BlockLights.Emitter.TORCH, side, false), x, z).sphereExt.position;
            assertEquals(side == 1 ? 0.23f : side == 2 ? 0.77f : 0.5f, torch.x, 0.00001f);
            assertEquals(side >= 1 && side <= 4 ? 64.92f : 64.7f, torch.y, 0.00001f);
            assertEquals(side == 3 ? 0.23f : side == 4 ? 0.77f : 0.5f, torch.z, 0.00001f);

            var part = BlockLights.describe(
                    new BlockLights.Source(x, 64, z, 15, BlockLights.Emitter.MULTIPART, side, true), x, z).sphereExt.position;
            assertEquals(side == 4 ? 0.3f : side == 5 ? 0.7f : 0.5f, part.x, 0.00001f);
            assertEquals(side == 0 ? 64.3f : side == 1 ? 64.7f : 64.5f, part.y, 0.00001f);
            assertEquals(side == 2 ? 0.3f : side == 3 ? 0.7f : 0.5f, part.z, 0.00001f);
        }
    }

    @Test
    void reachThresholdUsesThePublishedFlamePositionOnBothSidesOfTheBlock() {
        var torch = new BlockLights.Source(0, 64, 0, 14, BlockLights.Emitter.TORCH, 1, false);
        for (double cameraX : new double[]{128.4, -127.6}) {
            var lights = new BlockLights(null, true, 128);
            assertTrue(lights.beginFrame(cameraX, 64.92, 0.5, 0, 0));
            lights.gather(List.of(torch));
            lights.draw();
            assertEquals(cameraX < 0 ? 1 : 0, lights.activeCount());
        }
    }

    @Test
    void reachUsesTheClosestEmittingPointForSingleAndMergedPanels() {
        // An unmerged blue face is too weak for distant selection. Its near edge still
        // enters the protected 48-block radius before its center, as does a merged edge.
        int x = -29_000_000, z = 29_000_000;
        for (float width : new float[]{0.25f, 0.98f, 1f, 3.98f}) {
            var lamp = new BlockLights.Lamp(x + 0.5, 65.008, z + 0.5, width, 0.75f,
                    new Vector3f(0, 0, 1), new Vector3f(-1, 0, 0), new Vector3f(0, -1, 0), 0, 0, 1);
            var source = new BlockLights.Source(x, 65, z, 1, BlockLights.Emitter.MICROBLOCK_FACE,
                    ForgeDirection.DOWN.ordinal(), true, lamp, null, 0);
            for (int sign : new int[]{-1, 1}) {
                double edge = lamp.z() + sign * width * 0.5;
                assertEquals(1, panelCount(source, lamp.x(), lamp.y(), edge + sign * 47.99, true));
                assertEquals(0, panelCount(source, lamp.x(), lamp.y(), edge + sign * 48.01, true));
                assertEquals(1, panelCount(source, lamp.x(), lamp.y(), edge + sign * 48.01, false));
                assertEquals(0, panelCount(source, lamp.x(), lamp.y() + sign * 48.01, lamp.z(), true));
            }
        }
    }

    @Test
    void panelPowerRangeIsMeasuredFromThePublishedEdgesWithoutExtendingAccents() {
        float size = 0.5f, radiance = (float) (BlockLights.TORCH_POWER / (Math.PI * size * size));
        var lamp = new BlockLights.Lamp(1.008, 65.5, 0.5, size, size,
                new Vector3f(0, 1, 0), new Vector3f(0, 0, 1), new Vector3f(1, 0, 0), radiance, radiance, radiance);
        var panel = new BlockLights.Source(0, 65, 0, 15, BlockLights.Emitter.DECORATIVE_FACE,
                ForgeDirection.EAST.ordinal(), true, lamp, null, 0);
        var info = BlockLights.describe(panel, 0, 0);
        assertEquals(info.rectExt.xSize * info.rectExt.ySize * Math.PI * info.radiance.x,
                BlockLights.power(panel), 0.001);
        assertEquals(BlockLights.TORCH_POWER, BlockLights.power(panel), 0.001);
        assertEquals(1, panelCount(panel, lamp.x(), lamp.y() - 128.24, lamp.z(), true));
        assertEquals(0, panelCount(panel, lamp.x(), lamp.y() - 128.26, lamp.z(), true));
        assertEquals(1, panelCount(panel, lamp.x(), lamp.y(), lamp.z() + 128.24, true));
        assertEquals(0, panelCount(panel, lamp.x() + 128.01, lamp.y(), lamp.z(), true));
        var accent = new BlockLights.Source(0, 65, 0, 15, BlockLights.Emitter.LAMP_FACE,
                ForgeDirection.EAST.ordinal(), true, lamp, null, 0);
        for (boolean filter : new boolean[]{false, true}) {
            assertEquals(1, panelCount(accent, lamp.x(), lamp.y(), lamp.z() + 63.99, filter));
            assertEquals(0, panelCount(accent, lamp.x(), lamp.y(), lamp.z() + 64.01, filter));
        }
    }

    private static int panelCount(BlockLights.Source source, double x, double y, double z, boolean filter) {
        var lights = new BlockLights(null, filter, 128);
        assertTrue(lights.beginFrame(x, y, z, source.x(), source.z()));
        lights.gather(List.of(source));
        lights.draw();
        return lights.activeCount();
    }

    @Test
    void localBudgetTiesStayStableThroughSmallRebuildsButReleaseOnMovement() {
        var sources = new ArrayList<BlockLights.Source>();
        for (int i = 0; i < 127; i++) {
            sources.add(new BlockLights.Source(10 + i % 11, 64, 10 + i / 11, 14, BlockLights.Emitter.TORCH, 0, false));
        }
        var left = new BlockLights.Source(1, 64, 15, 14, BlockLights.Emitter.TORCH, 0, false);
        var right = new BlockLights.Source(29, 64, 15, 14, BlockLights.Emitter.TORCH, 0, false);
        sources.add(left);
        sources.add(right);
        for (boolean filter : new boolean[]{false, true}) {
            var lights = new BlockLights(null, filter, 128);
            lights.setMaxLights(128);
            for (int frame = 0; frame < 10; frame++) {
                lights.invalidate(); // Simulate a section rebuild while the camera sways.
                double x = 15.5 + ((frame & 1) == 0 ? -0.125 : 0.125);
                assertTrue(lights.beginFrame(x, 64.5, 15.5, 0, 0));
                lights.gather(sources);
                lights.draw();
                assertEquals(128, lights.activeCount());
            }
            assertEquals(filter ? 1 : 10, lights.reconcileCount());
            assertTrue(lights.beginFrame(20.5, 64.5, 15.5, 0, 0));
            lights.gather(sources);
            lights.draw();
            assertEquals(filter ? 2 : 10, lights.reconcileCount());
            if (filter) assertTrue(lights.selectionStatus().contains("added=129 removed=1"));
        }
    }

    @Test
    void retainedTorchUsesReachHysteresisAndLowPowerCannotHideNearColor() {
        var lights = new BlockLights(null, true, 128);
        var torch = new BlockLights.Source(0, 64, 0, 14, BlockLights.Emitter.TORCH, 0, false);
        var blue = new BlockLights.Source(110, 64, 0, 1, BlockLights.Emitter.GENERIC, 0,
                false, null, new BlockLightColor(0, 0, 1), 0);
        int[] expected = {2, 2, 1, 1, 2};
        int i = 0;
        for (int x : new int[]{126, 140, 158, 140, 126}) {
            assertTrue(lights.beginFrame(x + 0.5, 64.5, 0.5, 0, 0));
            lights.gather(List.of(torch, blue));
            lights.draw();
            assertEquals(expected[i++], lights.activeCount());
        }
        assertTrue(lights.selectionStatus().contains("added=3 removed=1"));
        lights.reset();
        assertTrue(lights.selectionStatus().contains("added=0 removed=0"));
    }

    private static LightReachability.Section twoRooms() {
        var section = new LightReachability.Section(0, 0, 0);
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) {
            if (x == 0 || x == 6 || x == 15 || z == 0 || z == 15 || y == 0 || y == 15) section.markSolid(x, y, z);
        }
        return section;
    }

    @Test
    void exteriorFilterReturnsBudgetToOutdoorLightsAndReusesTheSectionProof() {
        var room = new LightReachability.Section(0, 0, 0);
        var candidates = new java.util.ArrayList<BlockLights.Source>();
        for (int y = 1; y <= 14; y++) for (int z = 1; z <= 14; z++) for (int x = 1; x <= 14; x++) {
            if (x == 1 || y == 1 || z == 1 || x == 14 || y == 14 || z == 14) room.markSolid(x, y, z);
            else if (candidates.size() < 606) {
                candidates.add(new BlockLights.Source(x, y, z, 14, BlockLights.Emitter.TORCH, 0, false));
            }
        }
        for (int i = 0; i < 128; i++) {
            candidates.add(new BlockLights.Source(32 + (i & 15), 3, i >> 4, 14, BlockLights.Emitter.TORCH, 0, false));
        }
        var lights = new BlockLights(null, true, 128);
        lights.setMaxLights(128);
        lights.replaceMask(null, room);
        assertTrue(lights.beginFrame(0.5, 3.5, 4.5, 0, 0));
        lights.gather(candidates);
        lights.draw();
        assertTrue(lights.selectionStatus().contains("eligible=734 budgetDropped=606 active=128"));
        assertTrue(lights.beginFrame(0.5, 3.5, 4.5, 0, 0));
        lights.gather(candidates);
        lights.draw();
        assertTrue(lights.selectionStatus().contains("sealed=606"));
        assertTrue(lights.selectionStatus().contains("localFloods=1 localPending=0 eligible=128 budgetDropped=0 active=128"));
        for (int i = 0; i < 30; i++) {
            assertFalse(lights.beginFrame(0.5, 3.5, 4.5, 0, 0));
            lights.draw();
        }
        assertEquals(2, lights.reconcileCount());
        assertTrue(lights.selectionStatus().contains("localFloods=1 localPending=0"));
    }

    @Test
    void outdoorBudgetRestoresTheOtherHalfOfAFactoryWhenAnUnlitWallIsRemoved() {
        var left = new LightReachability.Section(-16, 0, 0);
        var right = new LightReachability.Section(0, 0, 0);
        var candidates = new java.util.ArrayList<BlockLights.Source>();
        for (int y = 1; y <= 14; y++) for (int z = 1; z <= 14; z++) for (int x = -10; x <= 10; x++) {
            if (y == 1 || z == 1 || y == 14 || z == 14 || x == -10 || x == 10) {
                (x < 0 ? left : right).markSolid(x, y, z);
            } else if (x < 0 && candidates.size() < 606) {
                candidates.add(new BlockLights.Source(x, y, z, 14, BlockLights.Emitter.TORCH, 0, false));
            }
        }
        for (int i = 0; i < 128; i++) {
            candidates.add(new BlockLights.Source(32 + (i & 15), 3, i >> 4, 14, BlockLights.Emitter.TORCH, 0, false));
        }
        var lights = new BlockLights(null, true, 128);
        lights.setMaxLights(128);
        lights.replaceMask(null, left);
        lights.replaceMask(null, right);
        for (int frame = 0; frame < 30; frame++) {
            if (lights.beginFrame(-0.5, 0.5, 0.5, 0, 0)) lights.gather(candidates);
            lights.draw();
        }
        assertTrue(lights.selectionStatus().contains("sealed=606"), lights.selectionStatus());
        assertTrue(lights.selectionStatus().contains("eligible=128 budgetDropped=0 active=128"));
        assertTrue(lights.selectionStatus().contains("pairFloods=1 pairPending=0"));
        assertEquals(2, lights.reconcileCount());
        lights.replaceMask(right, null);
        assertTrue(lights.beginFrame(-0.5, 0.5, 0.5, 0, 0));
        lights.gather(candidates);
        lights.draw();
        assertTrue(lights.selectionStatus().contains("eligible=734 budgetDropped=606 active=128"));
    }

    @Test
    void exteriorCameraKeepsMixedPanelAndRestoresTheEnclosedTorchOnAnOpening() {
        var lights = new BlockLights(null, true, 128);
        var sealed = new LightReachability.Section(0, 0, 0);
        var opened = new LightReachability.Section(0, 0, 0);
        for (int x = 4; x <= 10; x++) for (int y = 4; y <= 10; y++) for (int z = 4; z <= 10; z++) {
            if (x == 4 || y == 4 || z == 4 || x == 10 || y == 10 || z == 10) {
                sealed.markSolid(x, y, z);
                if (x != 4 || y != 7 || z != 7) opened.markSolid(x, y, z);
            }
        }
        var panel = new BlockLights.Lamp(9, 7, 7, 7.98f, 0.98f,
                new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0),
                new org.joml.Vector3f(0, 0, 1), 1, 2, 3);
        var lamps = List.of(new BlockLights.Source(7, 7, 7, 14, BlockLights.Emitter.TORCH, 0, false),
                new BlockLights.Source(6, 7, 7, 15, BlockLights.Emitter.GLOWSTONE_FACE, 5, true, panel, null, 5));
        lights.replaceMask(null, sealed);
        for (int frame = 0; frame < 2; frame++) {
            assertTrue(lights.beginFrame(0, 3, 4, 0, 0));
            lights.gather(lamps);
            lights.draw();
            assertEquals(2 - frame, lights.activeCount());
        }
        assertFalse(lights.beginFrame(0, 3, 4, 0, 0));
        assertTrue(lights.selectionStatus().contains("sealed=1"));
        lights.replaceMask(sealed, opened);
        assertTrue(lights.beginFrame(0, 3, 4, 0, 0));
        lights.gather(lamps);
        lights.draw();
        assertEquals(2, lights.activeCount());
        assertFalse(lights.beginFrame(0, 3, 4, 0, 0));
    }

    @Test
    void onlyClosedRoomsRemoveSourcesAndCrossingPanelSurvives() {
        var lights = new BlockLights(null, true, 128);
        var section = twoRooms();
        lights.replaceMask(null, section);
        var panel = new BlockLights.Lamp(8, 8, 4, 7.98f, 0.98f,
                new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0),
                new org.joml.Vector3f(0, 0, 1), 1, 2, 3);
        var candidates = List.of(new BlockLights.Source(12, 4, 6, 14, BlockLights.Emitter.TORCH, 0, false),
                new BlockLights.Source(4, 8, 4, 15, BlockLights.Emitter.GLOWSTONE_FACE, 5, true, panel, null, 5));
        assertTrue(lights.beginFrame(2, 3, 4, 0, 0));
        lights.gather(candidates, 7);
        lights.draw();
        assertEquals(1, lights.activeCount());
        assertTrue(lights.selectionStatus().contains("raw=9 merged=2 range=0 sealed=1"));
        assertFalse(lights.beginFrame(2, 3, 4, 0, 0, true));
        var otherRoom = twoRooms();
        otherRoom.markSolid(11, 4, 5);
        lights.replaceMask(section, otherRoom);
        assertFalse(lights.beginFrame(2, 3, 4, 0, 0, true));
        lights.draw();
        assertEquals(1, lights.activeCount());
        assertEquals(1, lights.reconcileCount());
        lights.replaceMask(otherRoom, null);
        assertTrue(lights.beginFrame(2, 3, 4, 0, 0, true));
        lights.gather(candidates, 7);
        lights.draw();
        assertEquals(2, lights.activeCount());
        lights.replaceMask(null, section);
        assertTrue(lights.beginFrame(2, 3, 4, 0, 0));
        lights.gather(candidates, 7);
        lights.draw();
        assertEquals(1, lights.activeCount());
    }

    @Test
    void denseAreaPassesKeepTheirOrderAcrossTableGrowthAndHashSelectedLightsOnce() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var expected = new HashSet<BlockLights.Source>();
        for (int cell = 0; cell < 80; cell++) {
            for (int i = 0; i < 16; i++) {
                var c = light((cell - 40) * 32 + i, 64, -1, 10000 + cell * 16 + i);
                candidates.add(c);
                // Quotas 1 and 2 fill every cell, then 45 pairs and a single fit in the budget.
                if (i < 2 || cell < 45 && i < 4 || cell == 45 && i == 2) expected.add(c.source());
            }
        }
        var selected = new HashSet<BlockLights.Source>() {
            int attempts;

            @Override public boolean add(BlockLights.Source light) {
                attempts++;
                return super.add(light);
            }
        };
        BlockLights.chooseLights(candidates, selected, 251);
        assertEquals(expected, selected);
        assertEquals(selected.size(), selected.attempts);
    }

    @Test
    void largeLightBatchRefinesRoundedDistanceTiesBeforeApplyingCellQuotas() {
        var nearest = light(63, 70, 0, 10000.00001);
        var farther = light(-1, 70, 0, 10000.00002);
        var candidates = new ArrayList<BlockLights.Candidate>();
        candidates.add(farther);
        for (int i = 0; i < 1100; i++) candidates.add(light(i, 70, 1, 11000 + i));
        candidates.add(nearest);
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected, 1);
        assertEquals(java.util.Set.of(nearest.source()), selected);
        candidates.set(0, light(-1, 70, 0, nearest.distance()));
        BlockLights.chooseLights(candidates, selected, 1);
        assertEquals(java.util.Set.of(farther.source()), selected);
    }

    @Test
    void conflictingStatesResolveBeforeBudgetingAndDoNotSurviveAReplacement() {
        var wall = new BlockLights.Source(15, 64, -16, 12, BlockLights.Emitter.TORCH, 1, false);
        var floor = new BlockLights.Source(15, 64, -16, 14, BlockLights.Emitter.TORCH, 5, false);
        var other = new BlockLights.Source(15, 64, -16, 14, BlockLights.Emitter.TORCH, 2, false);
        var adjacent = new BlockLights.Source(16, 64, -16, 12, BlockLights.Emitter.TORCH, 1, false);
        for (var batch : List.of(List.of(wall, floor, adjacent, floor, other), List.of(other, adjacent, floor, wall))) {
            assertEquals(List.of(floor, adjacent), BlockLights.uniqueSources(batch));
        }
        assertEquals(List.of(wall), BlockLights.uniqueSources(List.of(wall, wall)));
        assertTrue(BlockLights.uniqueSources(List.of()).isEmpty());
    }

    @Test
    void usesTheLampColorInNativeRadianceAndKeepsItsIdentityAcrossColorChanges() {
        var red = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 2, false,
                null, BlockLightColor.fromRgb555(31 << 10), 1);
        var blue = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 2, false,
                null, BlockLightColor.fromRgb555(31), 1);
        var sameCellDifferentPart = new BlockLights.Source(12, 65, 13, 15, BlockLights.Emitter.MULTIPART, 4, false,
                null, blue.color(), 2);
        assertEquals(red.key(), blue.key());
        assertNotEquals(red, blue);
        assertNotEquals(blue.key(), sameCellDifferentPart.key());
        var nativeLight = BlockLights.describe(blue, 12, 13);
        assertEquals(0f, nativeLight.radiance.x);
        assertEquals(0f, nativeLight.radiance.y);
        assertEquals(375f, nativeLight.radiance.z);
        assertEquals(0.3f, nativeLight.sphereExt.position.z);
    }

    @Test
    void usesTheAttestedLampColorsAndDistinguishesOffFromAnUnavailableProvider() {
        var lamp = new ProgrammableLamp();
        assertTrue(ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0).isEmpty());
        lamp.color = 31 << 5;
        var green = ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0).get(0);
        assertEquals(new BlockLightColor(0f, 1f, 0f), green.color());
        assertEquals(15, green.level());
        lamp.invalidate();
        assertNull(ModLampColors.read(ModLampColors.Kind.COMPUTRONICS, lamp, 0));
        assertTrue(ModLampColors.projectRed(14).red() > ModLampColors.projectRed(14).blue());
        assertTrue(ModLampColors.projectRed(11).blue() > ModLampColors.projectRed(11).red());
        assertTrue(ModLampColors.projectRed(15).red() < ModLampColors.projectRed(0).red());
        var thaumicBlue = ModLampColors.read(ModLampColors.Kind.THAUMIC_HORIZONS, null, 4).get(0);
        assertTrue(thaumicBlue.color().blue() > thaumicBlue.color().red());
    }

    @Test
    void selectsOnlyTheRequestedDecorativeBlocksAndUsesTheLampLightLevel() {
        assertEquals(ModLampColors.Kind.GREEN_SCREEN, ModLampColors.decorativeKind("ExtraUtilities:greenscreen"));
        assertEquals(ModLampColors.Kind.COLORED_REDSTONE, ModLampColors.decorativeKind("extrautilities:color_redstoneLight"));
        assertEquals(ModLampColors.Kind.ANTI_BLOCK, ModLampColors.decorativeKind("chisel:antiBlock"));
        assertEquals(ModLampColors.Kind.OTHER, ModLampColors.decorativeKind("ExtraUtilities:color_wood"));

        var screen = ModLampColors.tintedBlock(5, 0xff0000);
        assertEquals(5, screen.level());
        assertEquals(BlockLightColor.fromSrgb(0xff0000), screen.color());
        var orangeLamp = ModLampColors.tintedBlock(15, 0xff7f00);
        assertEquals(15, orangeLamp.level());
        assertEquals(BlockLightColor.fromSrgb(0xff7f00), orangeLamp.color());
        assertNull(ModLampColors.tintedBlock(0, 0xff0000));
        assertNull(ModLampColors.tintedBlock(15, 0x000000));

        assertNull(ModLampColors.antiBlockPanel(0, BlockLightColor.NEUTRAL));
        for (int meta = 1; meta < 16; meta++) assertEquals(4, ModLampColors.antiBlockPanel(meta, null).level());
        var red = ModLampColors.antiBlockPanel(1, null).color();
        assertTrue(red.red() > red.green() && red.red() > red.blue());
        var replacement = BlockLightColor.fromSrgb(0x6677ff);
        assertEquals(replacement, ModLampColors.antiBlockPanel(1, replacement).color());
    }

    @Test
    void encodesDarkScreenColorsForMaterialEmissionWithoutChangingAnalyticColors() {
        var gray = ModLampColors.tintedBlock(7, 0x7f7f7f).color();
        assertEquals(0.212f, gray.red(), 0.001f);
        assertEquals(127f / 255, BlockLightColor.encodeSrgb(gray.red()), 0.00001f);
        var green = ModLampColors.tintedBlock(3, 0x009900).color();
        assertEquals(0.319f, green.green(), 0.001f);
        assertEquals(0.6f, BlockLightColor.encodeSrgb(green.green()), 0.00001f);
        assertEquals(0f, BlockLightColor.encodeSrgb(green.red()));
        assertNull(ModLampColors.tintedBlock(0, 0));
    }

    @Test
    void samplesTheBrightLampFaceWithoutTintingItWithTheDarkFrameOrTransparentPixels() {
        var pixels = ByteBuffer.allocate(4 * 5);
        pixels.putInt(0x292929ff).putInt(0x2060ffff).putInt(0x2560ffff).putInt(0xffff0000).putInt(0xff0000ff);
        var sample = BlockLightColor.sample(pixels, 5, 1, 0, 0, 4, 1);
        assertEquals(1f, sample.color().blue());
        assertTrue(sample.color().green() < 0.15f);
        assertTrue(sample.color().red() < sample.color().green());
        assertNull(BlockLightColor.sample(pixels, 5, 1, 3, 0, 1, 1));
        assertEquals(BlockLightColor.fromSrgb(0x11ff33), BlockLightColor.fromSrgb(0xffffff).tinted(0x11ff33));
    }

    public static final class ProgrammableLamp extends TileEntity {
        private int color;

        public int getLampColor() { return color; }
    }

    @Test
    void emitterIdentityIsIndependentOfLightLevelAndTorchOrientation() {
        var wallTorch = new BlockLights.Source(16, 65, 0, 14, BlockLights.Emitter.TORCH, 1, false);
        var floorTorch = new BlockLights.Source(16, 65, 0, 11, BlockLights.Emitter.TORCH, 5, false);
        var lava = new BlockLights.Source(16, 65, 0, 15, BlockLights.Emitter.LAVA, 0, false);
        assertEquals(wallTorch.key(), floorTorch.key());
        assertNotEquals(wallTorch.key(), lava.key());
    }

    @Test
    void usesOutwardRectanglesOnExposedGlowstoneFacesInTheBlockLightBudget() {
        var glowstone = new BlockGlowstone(Material.glass);
        var stone = new Block(Material.rock) {};
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var neighbors = new EnumMap<ForgeDirection, Block>(ForgeDirection.class);
        var world = (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
                new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getBlock")) throw new AssertionError(method);
                    for (var side : ForgeDirection.VALID_DIRECTIONS) {
                        if ((int) args[0] == 15 + side.offsetX && (int) args[1] == 64 + side.offsetY
                                && (int) args[2] == -16 + side.offsetZ) return neighbors.getOrDefault(side, air);
                    }
                    throw new AssertionError("Expected a neighboring block coordinate");
                });
        var sources = new ArrayList<BlockLights.Source>();
        var color = new BlockLightColor(1f, 0.6f, 0.25f);
        BlockLights.addGlowstoneFaces(sources, world, glowstone, 15, 64, -16, 15, color);
        assertEquals(6, sources.size());
        assertEquals(6, sources.stream().map(BlockLights.Source::key).distinct().count());
        double power = 0;
        for (var source : sources) {
            var info = BlockLights.describe(source, 0, -16);
            assertNull(info.sphereExt);
            assertNotNull(info.rectExt);
            power += info.radiance.x * info.rectExt.xSize * info.rectExt.ySize;
        }
        assertEquals(375 * 4 * Math.PI * 0.18 * 0.18, power, 0.001);

        neighbors.put(ForgeDirection.EAST, glowstone);
        neighbors.put(ForgeDirection.DOWN, stone);
        sources.clear();
        BlockLights.addGlowstoneFaces(sources, world, glowstone, 15, 64, -16, 15, color);
        assertEquals(4, sources.size());
        assertFalse(sources.stream().anyMatch(source -> source.orientation() == ForgeDirection.EAST.ordinal()
                || source.orientation() == ForgeDirection.DOWN.ordinal()));

        var top = sources.stream().filter(source -> source.orientation() == ForgeDirection.UP.ordinal()).findFirst().orElseThrow();
        var info = BlockLights.describe(top, 0, -16);
        assertEquals(65.008f, info.rectExt.position.y, 0.0001f);
        assertEquals(0.5f, info.rectExt.position.z);
        assertEquals(1f, info.rectExt.direction.y);
        assertEquals(info.radiance.x * 0.6f, info.radiance.y, 0.001f);

        var candidates = new ArrayList<BlockLights.Candidate>();
        candidates.add(new BlockLights.Candidate(top, 30 * 30));
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.contains(top));
    }

    @Test
    void reservesNearbyLightsWithoutCrowdingOutTheDistantScene() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        for (int i = 0; i < 240; i++) candidates.add(light(i % 16, 64, i / 16, i));
        for (int column = 0; column < 80; column++) {
            for (int i = 0; i < 12; i++) candidates.add(light(96 + column * 32 + i, 64, 0, 900 + column * 100 + i));
        }
        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);

        assertEquals(BlockLights.MAX_LIGHTS, selected.size());
        for (int i = 0; i < 192; i++) assertTrue(selected.contains(candidates.get(i).source()));
        for (int column = 0; column < 80; column++) {
            assertTrue(selected.contains(light(96 + column * 32, 64, 0, 0).source()));
            assertFalse(selected.contains(light(96 + column * 32 + 11, 64, 0, 0).source()));
        }
    }

    @Test
    void backfillsDenseCorridorLightsAndKeepsDistantLampFacesLit() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var corridor = new ArrayList<BlockLights.Source>();
        // 300 dense corridor block-face lights in a single 32x32x32 cell must all stay lit when under MAX_LIGHTS.
        for (int i = 0; i < 300; i++) {
            var candidate = light(i % 16, 64 + (i / 16) % 4, i / 64, (i * 0.25) * (i * 0.25));
            candidates.add(candidate);
            corridor.add(candidate.source());
        }
        // Lamp panel faces (e.g. Chisel antiblocks / ProjectRed lamps) stay lit up to 64 blocks away,
        // while tiny machine indicators stay bounded to 20 blocks.
        var farLampFace = new BlockLights.Source(40, 65, 0, 15, BlockLights.Emitter.LAMP_FACE, 2, true,
                new BlockLights.Lamp(40.5, 65.5, 0.0, 0.875f, 0.875f,
                        new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0), new org.joml.Vector3f(0, 0, -1),
                        45f, 45f, 45f), null, 2);
        var farIndicator = new BlockLights.Lamp(30.5, 65.5, 0.0, 0.2f, 0.2f,
                new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0), new org.joml.Vector3f(0, 0, -1),
                10f, 10f, 10f).source();
        candidates.add(new BlockLights.Candidate(farLampFace, 40 * 40));
        candidates.add(new BlockLights.Candidate(farIndicator, 30 * 30));

        var selected = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(candidates, selected);

        for (int i = 0; i < corridor.size(); i++) {
            assertTrue(selected.contains(corridor.get(i)), "Corridor light " + i + " should be selected");
        }
        assertTrue(selected.contains(farLampFace));
        assertFalse(selected.contains(farIndicator));
    }

    @Test
    void clearsUnloadedLightsEvenWhenNoLocalLightsRemain() {
        var candidates = new ArrayList<BlockLights.Candidate>();
        var distant = light(-96, 64, 0, 9_216);
        var selected = new HashSet<BlockLights.Source>();
        candidates.add(distant);
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.contains(distant.source()));

        candidates.clear();
        BlockLights.chooseLights(candidates, selected);
        assertTrue(selected.isEmpty());
    }

    @Test
    void emitsFourRectangularSideFacesForStandingAndHangingLanterns() {
        var standing = new ArrayList<BlockLights.Source>();
        BlockLights.addLanternFaces(standing, 10, 64, 20, 0, 15, BlockLightColor.WARM);
        assertEquals(4, standing.size());
        for (var source : standing) {
            assertEquals(BlockLights.Emitter.DECORATIVE_FACE, source.type());
            var info = BlockLights.describe(source, 0, 0);
            assertEquals(null, info.sphereExt);
            assertEquals(64.0 + 3.5 / 16.0, source.lamp().y(), 1e-4);
            assertTrue(info.rectExt.xSize > 0.25f && info.rectExt.ySize > 0.25f);
        }

        var hanging = new ArrayList<BlockLights.Source>();
        BlockLights.addLanternFaces(hanging, 10, 64, 20, 1, 10, BlockLightColor.fromSrgb(0x6DEDF1));
        assertEquals(4, hanging.size());
        for (var source : hanging) {
            assertEquals(64.0 + 4.5 / 16.0, source.lamp().y(), 1e-4);
            assertTrue(source.lamp().blue() > source.lamp().red());
        }
    }

    @Test
    void filteredAccentsStillFollowCameraAtBothRangeBoundaries() {
        var lights = new BlockLights(null);
        var u = new org.joml.Vector3f(1, 0, 0);
        var v = new org.joml.Vector3f(0, 1, 0);
        var n = new org.joml.Vector3f(0, 0, -1);
        var indicator = new BlockLights.Lamp(20, 64, 0, 0.25f, 0.25f, u, v, n, 2, 3, 4).source();
        var panel = new BlockLights.Source(64, 64, 0, 15, BlockLights.Emitter.LAMP_FACE, 2, true,
                new BlockLights.Lamp(64, 64, 0, 1, 1, u, v, n, 10, 11, 12), null, 2);
        var farBlock = new BlockLights.Source(100, 64, 0, 15, BlockLights.Emitter.GLOWSTONE_FACE, 2, true,
                new BlockLights.Lamp(100, 64, 0, 1, 1, u, v, n, 10, 11, 12), null, 2);
        var accents = List.of(indicator, panel, panel);
        for (int x : new int[] {0, 2, 4, 0, 2, 0}) {
            assertTrue(lights.beginFrame(x, 64, 0, 0, 0));
            lights.gather(accents);
            lights.gather(List.of(farBlock));
            lights.draw();
            assertEquals(x == 0 ? 1 : 3, lights.activeCount());
            assertEquals(x == 0 ? 0 : 1, lights.indicatorCount());
            assertFalse(lights.beginFrame(x + 1, 64, 0, 0, 0));
        }
        assertEquals(5, lights.reconcileCount());
        lights.invalidate();
        assertTrue(lights.beginFrame(0, 64, 0, 0, 0));
        lights.gather(accents);
        lights.draw();
        assertEquals(0, lights.activeCount());
        assertTrue(lights.beginFrame(2, 64, 0, 0, 0));
        lights.gather(accents);
        lights.draw();
        assertEquals(2, lights.activeCount());
    }

    @Test
    void skipsCameraRegatherWhenAllLightsFitBudgetAndHandlesNegativeCells() {
        var lights = new BlockLights(null);
        var torchA = new BlockLights.Source(-64, 64, -128, 14, BlockLights.Emitter.TORCH, 5, false);
        var torchB = new BlockLights.Source(12, 65, 34, 14, BlockLights.Emitter.TORCH, 5, false);

        assertTrue(lights.beginFrame(0, 64, 0, 0, 0));
        lights.gather(List.of(torchA, torchB));
        lights.draw();
        assertEquals(1, lights.reconcileCount());
        assertEquals(2, lights.activeCount());

        // Under budget with no ranged accents: moving the camera should not trigger re-gather or reconcile.
        assertFalse(lights.beginFrame(50, 64, 50, 0, 0),
                "moving camera when all lights fit budget and no ranged accents exist must stay cached");
        lights.draw();
        assertEquals(1, lights.reconcileCount());

        // Shifting scene origin invalidates placements even when the source set is unchanged.
        assertTrue(lights.beginFrame(50, 64, 50, 1024, 0));
        lights.gather(List.of(torchA, torchB));
        lights.draw();
        assertEquals(2, lights.reconcileCount());

        // Explicit invalidate with identical selection & same origin must skip redundant reconcile.
        lights.invalidate();
        assertTrue(lights.beginFrame(50, 64, 50, 1024, 0));
        lights.gather(List.of(torchA, torchB));
        lights.draw();
        assertEquals(2, lights.reconcileCount(), "identical light selection at same origin should skip reconcile");

        // Adding a ranged indicator restores 2-block camera responsiveness.
        var indicator = new BlockLights.Lamp(52.5, 64.5, 50.5, 0.2f, 0.2f,
                new org.joml.Vector3f(1, 0, 0), new org.joml.Vector3f(0, 1, 0), new org.joml.Vector3f(0, 0, -1),
                10f, 10f, 10f).source();
        lights.invalidate();
        assertTrue(lights.beginFrame(50, 64, 50, 1024, 0));
        lights.gather(List.of(torchA, torchB, indicator));
        lights.draw();
        assertEquals(3, lights.reconcileCount());
        assertEquals(1, lights.indicatorCount());
        assertFalse(lights.beginFrame(51, 64, 50, 1024, 0), "1-block move stays within 2-block indicator threshold");
        assertTrue(lights.beginFrame(52.1, 64, 50, 1024, 0), "2-block move triggers indicator re-selection");
    }

    @Test
    void microblockOnlySectionProvidesMutableLampsListForFaceEmitters() {
        var empty = BlockLights.sectionLighting(null, null, null);
        assertTrue(empty.lamps().isEmpty());
        assertTrue(empty.microblocks().isEmpty());

        var part = new MicroblockLights.Part(1, null, null, null,
                new ModLampColors.Fixture(BlockLightColor.NEUTRAL, 15, -1, 1), false);
        var lighting = BlockLights.sectionLighting(null, null, java.util.Map.of(0, List.of(part)));
        assertTrue(lighting.lamps().isEmpty());
        var added = new BlockLights.Source(0, 64, 0, 15, BlockLights.Emitter.MICROBLOCK_FACE, 1, true);
        lighting.lamps().add(added);
        assertEquals(List.of(added), lighting.lamps());
    }

    @Test
    void mergesCoplanarCeilingAndWallFacesWithExactLuminousFlux() {
        var faces = new ArrayList<BlockLights.Source>();
        var uDown = new org.joml.Vector3f(0, 0, 1);
        var vDown = new org.joml.Vector3f(-1, 0, 0);
        var nDown = new org.joml.Vector3f(0, -1, 0);
        // 4x3 glowstone ceiling at y=70 (x=10..12, z=20..23), facing DOWN (ordinal 0).
        float singleRad = 100f;
        float tile = 0.98f;
        for (int x = 10; x <= 12; x++) {
            for (int z = 20; z <= 23; z++) {
                var lamp = new BlockLights.Lamp(x + 0.5, 70 - 0.008, z + 0.5, tile, tile,
                        uDown, vDown, nDown, singleRad, singleRad * 0.8f, singleRad * 0.5f);
                faces.add(new BlockLights.Source(x, 70, z, 15, BlockLights.Emitter.GLOWSTONE_FACE,
                        ForgeDirection.DOWN.ordinal(), true, lamp, null, ForgeDirection.DOWN.ordinal()));
            }
        }
        // Adjacent differently-colored face on the same plane must NOT merge into the ceiling.
        var tintedLamp = new BlockLights.Lamp(13.5, 70 - 0.008, 20.5, tile, tile,
                uDown, vDown, nDown, 10f, 90f, 10f);
        faces.add(new BlockLights.Source(13, 70, 20, 15, BlockLights.Emitter.GLOWSTONE_FACE,
                ForgeDirection.DOWN.ordinal(), true, tintedLamp, null, ForgeDirection.DOWN.ordinal()));

        // 2x2 antiblock wall at z=5 (x=0..1, y=64..65), facing NORTH (ordinal 2).
        var uNorth = new org.joml.Vector3f(1, 0, 0);
        var vNorth = new org.joml.Vector3f(0, -1, 0);
        var nNorth = new org.joml.Vector3f(0, 0, -1);
        for (int x = 0; x <= 1; x++) {
            for (int y = 64; y <= 65; y++) {
                var lamp = new BlockLights.Lamp(x + 0.5, y + 0.5, 5 - 0.008, 0.875f, 0.875f,
                        uNorth, vNorth, nNorth, 45f, 45f, 45f);
                faces.add(new BlockLights.Source(x, y, 5, 15, BlockLights.Emitter.LAMP_FACE,
                        ForgeDirection.NORTH.ordinal(), true, lamp, null, ForgeDirection.NORTH.ordinal()));
            }
        }

        // Standing lantern (4 small non-square faces) must remain untouched.
        BlockLights.addLanternFaces(faces, 2, 64, 2, 0, 15, BlockLightColor.WARM);

        double fluxBefore = totalRedFlux(faces);
        var merged = BlockLights.mergeCoplanarFaces(faces);
        assertEquals(faces.stream().mapToDouble(BlockLights::power).sum(),
                merged.stream().mapToDouble(BlockLights::power).sum(), 0.01);
        // 1 merged ceiling + 1 tinted ceiling face + 1 merged antiblock wall + 4 lantern faces = 7.
        assertEquals(7, merged.size());
        assertEquals(fluxBefore, totalRedFlux(merged), 0.01);

        var ceiling = merged.stream()
                .filter(s -> s.type() == BlockLights.Emitter.GLOWSTONE_FACE && s.x() == 10 && s.z() == 20)
                .findFirst().orElseThrow();
        assertEquals(3.98f, ceiling.lamp().width(), 1e-4f);
        assertEquals(2.98f, ceiling.lamp().height(), 1e-4f);
        assertEquals(11.5, ceiling.lamp().x(), 1e-4);
        assertEquals(70 - 0.008, ceiling.lamp().y(), 1e-4);
        assertEquals(22.0, ceiling.lamp().z(), 1e-4);
        assertEquals(12 * singleRad * tile * tile,
                ceiling.lamp().red() * ceiling.lamp().width() * ceiling.lamp().height(), 0.01);

        var wall = merged.stream()
                .filter(s -> s.type() == BlockLights.Emitter.LAMP_FACE)
                .findFirst().orElseThrow();
        assertEquals(1.875f, wall.lamp().width(), 1e-4f);
        assertEquals(1.875f, wall.lamp().height(), 1e-4f);
        assertEquals(1.0, wall.lamp().x(), 1e-4);
        assertEquals(65.0, wall.lamp().y(), 1e-4);
        assertEquals(5 - 0.008, wall.lamp().z(), 1e-4);

        // L-shaped 3-tile glowstone strip merges into 2 rectangles with preserved total flux.
        var lShape = new ArrayList<BlockLights.Source>();
        for (int[] pos : new int[][] {{0, 0}, {1, 0}, {0, 1}}) {
            var lamp = new BlockLights.Lamp(pos[0] + 0.5, 70 - 0.008, pos[1] + 0.5, tile, tile,
                    uDown, vDown, nDown, singleRad, singleRad, singleRad);
            lShape.add(new BlockLights.Source(pos[0], 70, pos[1], 15, BlockLights.Emitter.GLOWSTONE_FACE,
                    ForgeDirection.DOWN.ordinal(), true, lamp, null, ForgeDirection.DOWN.ordinal()));
        }
        double lFlux = totalRedFlux(lShape);
        var lMerged = BlockLights.mergeCoplanarFaces(lShape);
        assertEquals(2, lMerged.size());
        assertEquals(lFlux, totalRedFlux(lMerged), 0.01);
    }

    @Test
    void usesClosestPointDistanceForWideMergedPanelsAndRespectsLiveBudget() {
        var lights = new BlockLights(null);
        lights.setMaxLights(128);
        assertEquals(128, lights.maxLights());

        var widePanel = new BlockLights.Source(0, 70, 0, 15, BlockLights.Emitter.GLOWSTONE_FACE,
                ForgeDirection.DOWN.ordinal(), true,
                new BlockLights.Lamp(8.0, 70 - 0.008, 8.0, 15.98f, 15.98f,
                        new org.joml.Vector3f(0, 0, 1), new org.joml.Vector3f(-1, 0, 0), new org.joml.Vector3f(0, -1, 0),
                        100f, 100f, 100f), null, ForgeDirection.DOWN.ordinal());
        var all = new ArrayList<BlockLights.Source>();
        all.add(widePanel);
        // 160 torches 6 blocks away horizontally from camera (1, 66, 1) — farther than the 4-block vertical panel distance,
        // but closer than the panel's center (~10.7 blocks away).
        for (int i = 0; i < 160; i++) {
            all.add(new BlockLights.Source(7 + (i % 8), 66 + (i / 64), 1 + ((i / 8) % 8), 14,
                    BlockLights.Emitter.TORCH, 5, false));
        }
        assertTrue(lights.beginFrame(1, 66, 1, 0, 0));
        lights.gather(all);
        lights.draw();
        assertEquals(128, lights.activeCount());

        // Raising the budget live invalidates and reconciles all 161 lights.
        lights.setMaxLights(256);
        assertTrue(lights.beginFrame(1, 66, 1, 0, 0));
        lights.gather(all);
        lights.draw();
        assertEquals(161, lights.activeCount());
        assertEquals(2, lights.reconcileCount());

        // Verify directly via chooseLights(limit=1) that the wide panel beats a torch closer to the panel's center.
        var chosen = new HashSet<BlockLights.Source>();
        // Closest point on 16x16 panel from (1,66,1) is (1, 69.992, 1) -> distSq ≈ 15.94 < 36.
        BlockLights.chooseLights(new ArrayList<>(List.of(
                new BlockLights.Candidate(all.get(1), 36.0),
                new BlockLights.Candidate(widePanel, 15.94))), chosen, 1);
        assertTrue(chosen.contains(widePanel));
        assertFalse(chosen.contains(all.get(1)));
    }

    @Test
    void furnaceEmitsWarmRectOnFrontFaceInsteadOfOverheadSphere() {
        assertEquals(ForgeDirection.NORTH, BlockLights.furnaceFacing(2));
        assertEquals(ForgeDirection.SOUTH, BlockLights.furnaceFacing(3));
        assertEquals(ForgeDirection.WEST, BlockLights.furnaceFacing(4));
        assertEquals(ForgeDirection.EAST, BlockLights.furnaceFacing(5));
        assertEquals(ForgeDirection.SOUTH, BlockLights.furnaceFacing(0));

        var stone = new Block(Material.rock) {};
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var neighbors = new EnumMap<ForgeDirection, Block>(ForgeDirection.class);
        var world = mockNeighbors(10, 64, 20, neighbors, air);

        var sources = new ArrayList<BlockLights.Source>();
        BlockLights.addFurnaceFace(sources, world, 10, 64, 20, 3, 13); // SOUTH (+Z)
        assertEquals(1, sources.size());
        var south = sources.get(0);
        assertEquals(BlockLights.Emitter.FURNACE_FACE, south.type());
        assertTrue(south.usesBlockLightBudget());
        var southInfo = BlockLights.describe(south, 0, 0);
        assertNull(southInfo.sphereExt);
        assertNotNull(southInfo.rectExt);
        assertEquals(10.5f, southInfo.rectExt.position.x, 1e-4f);
        assertEquals(64.375f, southInfo.rectExt.position.y, 1e-4f); // Front firebox, not 65.06 overhead
        assertEquals(21.008f, southInfo.rectExt.position.z, 1e-4f);
        assertEquals(1f, southInfo.rectExt.direction.z, 1e-4f);
        assertEquals(0.75f, southInfo.rectExt.xSize, 1e-4f);
        assertEquals(0.50f, southInfo.rectExt.ySize, 1e-4f);
        assertTrue(southInfo.radiance.x > southInfo.radiance.y && southInfo.radiance.y > southInfo.radiance.z);

        // EAST (+X) swaps u (vertical) and v (horizontal) so width stays horizontal and height stays vertical.
        sources.clear();
        BlockLights.addFurnaceFace(sources, world, 10, 64, 20, 5, 13);
        var eastInfo = BlockLights.describe(sources.get(0), 0, 0);
        assertEquals(11.008f, eastInfo.rectExt.position.x, 1e-4f);
        assertEquals(64.375f, eastInfo.rectExt.position.y, 1e-4f);
        assertEquals(0.50f, eastInfo.rectExt.xSize, 1e-4f);
        assertEquals(0.75f, eastInfo.rectExt.ySize, 1e-4f);
        assertEquals(1f, eastInfo.rectExt.direction.x, 1e-4f);

        // Solid block directly blocking the furnace front suppresses the face light.
        neighbors.put(ForgeDirection.EAST, stone);
        sources.clear();
        BlockLights.addFurnaceFace(sources, world, 10, 64, 20, 5, 13);
        assertTrue(sources.isEmpty());
    }

    @Test
    void activeBrickedBlastFurnaceEmitsFrontRectAndInteriorLavaEmitsUpwardRect() {
        assertTrue(BlockLights.isBrickedBlastFurnaceClassName(
                "gregtech.common.tileentities.machines.multi.MTEBrickedBlastFurnace"));
        assertFalse(BlockLights.isBrickedBlastFurnaceClassName(
                "gregtech.api.metatileentity.implementations.MTEBasicMachine"));
        assertNull(BlockLights.activeBrickedBlastFurnaceFacing(new FakeGtTile(new Object(), true, ForgeDirection.NORTH)));

        var brick = new Block(Material.rock) {};
        var lava = new Block(Material.lava) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };

        // Controller front grate faces NORTH (-Z) into air.
        var frontNeighbors = new EnumMap<ForgeDirection, Block>(ForgeDirection.class);
        var frontWorld = mockNeighbors(10, 64, 20, frontNeighbors, air);
        var controllerLights = new ArrayList<BlockLights.Source>();
        BlockLights.addBrickedBlastFurnaceFace(controllerLights, frontWorld, 10, 64, 20, ForgeDirection.NORTH);
        assertEquals(1, controllerLights.size());
        var bbfFront = controllerLights.get(0);
        assertEquals(BlockLights.Emitter.FURNACE_FACE, bbfFront.type());
        assertTrue(bbfFront.usesBlockLightBudget());
        var bbfInfo = BlockLights.describe(bbfFront, 0, 0);
        assertNull(bbfInfo.sphereExt);
        assertNotNull(bbfInfo.rectExt);
        assertEquals(10.5f, bbfInfo.rectExt.position.x, 1e-4f);
        assertEquals(64.5f, bbfInfo.rectExt.position.y, 1e-4f);
        assertEquals(19.992f, bbfInfo.rectExt.position.z, 1e-4f);
        assertEquals(-1f, bbfInfo.rectExt.direction.z, 1e-4f);
        assertEquals(0.50f, bbfInfo.rectExt.xSize, 1e-4f);
        assertEquals(0.375f, bbfInfo.rectExt.ySize, 1e-4f);

        // Lower interior lava block (meta=1): 4 brick walls, brick floor, upper lava above -> 0 exposed faces.
        var lowerNeighbors = new EnumMap<ForgeDirection, Block>(ForgeDirection.class);
        for (var side : ForgeDirection.VALID_DIRECTIONS) lowerNeighbors.put(side, brick);
        lowerNeighbors.put(ForgeDirection.UP, lava);
        var lowerLights = new ArrayList<BlockLights.Source>();
        BlockLights.addLavaFaces(lowerLights, mockNeighbors(10, 64, 21, lowerNeighbors, air), 10, 64, 21, 1, 15);
        assertTrue(lowerLights.isEmpty());

        // Upper interior lava block (meta=1): 4 brick walls, lower lava below, open chimney air above -> 1 UP rect.
        var upperNeighbors = new EnumMap<ForgeDirection, Block>(ForgeDirection.class);
        for (var side : ForgeDirection.VALID_DIRECTIONS) upperNeighbors.put(side, brick);
        upperNeighbors.put(ForgeDirection.DOWN, lava);
        upperNeighbors.put(ForgeDirection.UP, air);
        var upperLights = new ArrayList<BlockLights.Source>();
        BlockLights.addLavaFaces(upperLights, mockNeighbors(10, 65, 21, upperNeighbors, air), 10, 65, 21, 1, 15);
        assertEquals(1, upperLights.size());
        var lavaTop = upperLights.get(0);
        assertEquals(BlockLights.Emitter.LAVA_FACE, lavaTop.type());
        assertTrue(lavaTop.usesBlockLightBudget());
        var lavaInfo = BlockLights.describe(lavaTop, 0, 0);
        assertNull(lavaInfo.sphereExt);
        assertNotNull(lavaInfo.rectExt);
        assertEquals(65.0f + 7f / 9f + 0.008f, lavaInfo.rectExt.position.y, 1e-4f);
        assertEquals(1f, lavaInfo.rectExt.direction.y, 1e-4f);
        assertEquals(0.98f, lavaInfo.rectExt.xSize, 1e-4f);
        assertEquals(0.98f, lavaInfo.rectExt.ySize, 1e-4f);
    }

    @Test
    void lavaPoolFacesMergeCoplanarSameHeightWithoutMergingDifferentLiquidSteps() {
        var lava = new Block(Material.lava) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        var stone = new Block(Material.rock) {};
        var air = new Block(Material.air) {
            @Override public boolean isOpaqueCube() { return false; }
        };
        // 3x2 still lava (meta=0) at x=0..2, z=0..1 and 1x2 flowing lava (meta=1) at x=3, z=0..1.
        IBlockAccess poolWorld = (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
                new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getBlock")) throw new AssertionError(method);
                    int x = (int) args[0], y = (int) args[1], z = (int) args[2];
                    if (y == 65) return air;
                    if (y == 64 && x >= 0 && x <= 3 && z >= 0 && z <= 1) return lava;
                    return stone;
                });
        var raw = new ArrayList<BlockLights.Source>();
        for (int x = 0; x <= 3; x++) {
            int meta = x <= 2 ? 0 : 1;
            for (int z = 0; z <= 1; z++) {
                BlockLights.addLavaFaces(raw, poolWorld, x, 64, z, meta, 15);
            }
        }
        assertEquals(8, raw.size());
        double fluxBefore = totalRedFlux(raw);
        var merged = BlockLights.mergeCoplanarFaces(raw);
        // 3x2 meta=0 merges to 1 rect; 1x2 meta=1 stays separate at its lower surface height -> 2 rects total.
        assertEquals(2, merged.size());
        assertEquals(fluxBefore, totalRedFlux(merged), 0.01);
    }

    public static final class FakeGtTile extends TileEntity {
        private final Object mte;
        private final boolean active;
        private final ForgeDirection front;

        FakeGtTile(Object mte, boolean active, ForgeDirection front) {
            this.mte = mte;
            this.active = active;
            this.front = front;
        }

        public Object getMetaTileEntity() { return mte; }
        public boolean isActive() { return active; }
        public ForgeDirection getFrontFacing() { return front; }
    }

    private static IBlockAccess mockNeighbors(int cx, int cy, int cz, Map<ForgeDirection, Block> neighbors, Block fallback) {
        return (IBlockAccess) Proxy.newProxyInstance(IBlockAccess.class.getClassLoader(),
                new Class<?>[]{IBlockAccess.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getBlock")) throw new AssertionError(method);
                    int x = (int) args[0], y = (int) args[1], z = (int) args[2];
                    for (var side : ForgeDirection.VALID_DIRECTIONS) {
                        if (x == cx + side.offsetX && y == cy + side.offsetY && z == cz + side.offsetZ) {
                            return neighbors.getOrDefault(side, fallback);
                        }
                    }
                    throw new AssertionError("Unexpected neighbor query: " + x + "," + y + "," + z);
                });
    }

    private static double totalRedFlux(List<BlockLights.Source> sources) {
        double sum = 0;
        for (var s : sources) {
            sum += s.lamp().red() * s.lamp().width() * s.lamp().height();
        }
        return sum;
    }

    private static BlockLights.Candidate light(int x, int y, int z, double distanceSquared) {
        return new BlockLights.Candidate(new BlockLights.Source(x, y, z, 14, BlockLights.Emitter.TORCH, 5, false),
                distanceSquared);
    }
}
