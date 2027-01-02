package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.BlockLightRuleSpec;
import com.nvidia.rtxremix.core.LightReachability;
import com.nvidia.rtxremix.core.light.TerrainLightReach;
import net.minecraftforge.common.util.ForgeDirection;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic Task I replay regression at a strict 128-light ordinary budget.
 * Exercises beginFrame -> gather -> draw against an independent per-light BFS
 * and un-prefiltered reference for both pre-budget eligible and post-budget sets.
 */
class P0ILightBudgetTest {
    private static final long SEED = 20270102L;
    private static final int BUDGET = 128;
    private static final int REACH = 128;
    private static final double NEAR_LAMP_RADIUS_SQ = 8.0 * 8.0;

    @Test
    void multiStoryFactoryReplayMatchesStrictReferenceAtBudget128() {
        var savedControls = BlockLightIntensityControls.snapshot();
        try {
            BlockLightIntensityControls.resetDefaults();
            var rng = new Random(SEED);
            var rig = buildFactoryScene(rng);

            System.out.println("=== P0I Replay: budget=128 reach=128 seed=" + SEED
                    + " raw=" + rig.rawCount + " merged=" + rig.mergedCount()
                    + " ordinary=" + rig.ordinaryCount() + " accents=" + rig.accentCount() + " ===");

            var off = new BlockLights(null, false, 0);
            off.setMaxLights(BUDGET);
            var on = new BlockLights(null, true, REACH);
            on.setMaxLights(BUDGET);
            var refNoPrefilter = new BlockLights(null, true, REACH);
            refNoPrefilter.setMaxLights(BUDGET);
            var reaches = rig.buildReaches(on);

            // Push independent section opacity masks (with glass & water kept traversable).
            rig.publishAllMasks(on, false);
            rig.publishAllMasks(refNoPrefilter, true);

            record Step(String label, double camX, double camY, double camZ,
                        boolean forceRefresh, boolean pending, Runnable mutation) {}

            var steps = List.of(
                    new Step("01_corridor_init", 4.5, 65.5, 8.5, false, false, null),
                    new Step("02_corridor_settle_p2", 4.5, 65.5, 8.5, false, false, null),
                    new Step("03_corridor_settle_p3", 4.5, 65.5, 8.5, false, false, null),
                    new Step("04_corridor_settle_p4", 4.5, 65.5, 8.5, false, false, null),
                    new Step("05_open_pair_door", 4.5, 65.5, 8.5, false, false, () -> rig.setPairDoorOpen(true, on, refNoPrefilter)),
                    new Step("06_open_pair_settle", 4.5, 65.5, 8.5, false, false, null),
                    new Step("07_close_pair_door", 4.5, 65.5, 8.5, false, false, () -> rig.setPairDoorOpen(false, on, refNoPrefilter)),
                    new Step("08_close_pair_settle", 4.5, 65.5, 8.5, false, false, null),
                    new Step("09_close_pair_settle2", 4.5, 65.5, 8.5, false, false, null),
                    new Step("10_close_pair_settle3", 4.5, 65.5, 8.5, false, false, null),
                    new Step("11_break_local_wall", 4.5, 65.5, 8.5, false, false, () -> rig.setLocalWallOpen(true, on, refNoPrefilter)),
                    new Step("12_break_local_settle", 4.5, 65.5, 8.5, false, false, null),
                    new Step("13_reseal_local_wall", 4.5, 65.5, 8.5, false, false, () -> rig.setLocalWallOpen(false, on, refNoPrefilter)),
                    new Step("14_reseal_local_settle", 4.5, 65.5, 8.5, false, false, null),
                    new Step("15_enter_solid_seed", 0.5, 65.5, 8.5, false, false, null),
                    new Step("16_return_from_solid", 4.5, 65.5, 8.5, false, false, null),
                    new Step("17_enter_missing_chunk", 200.5, 65.5, 8.5, false, false, null),
                    new Step("18_return_from_missing", 4.5, 65.5, 8.5, false, false, null),
                    new Step("19_near_face_lamp", 19.2, 65.5, 8.5, false, false, null),
                    new Step("20_refresh_below_2b", 20.6, 65.5, 8.5, false, false, null),
                    new Step("21_refresh_above_2b", 21.4, 65.5, 8.5, false, false, null),
                    new Step("22_pending_upload", 21.4, 65.5, 8.5, false, true, null),
                    new Step("23_after_pending", 21.4, 65.5, 8.5, false, false, null),
                    new Step("24_after_pending_settle", 21.4, 65.5, 8.5, false, false, null),
                    new Step("25_unload_pair_neighbor", 4.5, 65.5, 8.5, false, false, () -> rig.unloadEastPairNeighbor(on, refNoPrefilter)),
                    new Step("26_reload_pair_neighbor", 4.5, 65.5, 8.5, false, false, () -> rig.reloadEastPairNeighbor(on, refNoPrefilter)),
                    new Step("27_reload_pair_settle", 4.5, 65.5, 8.5, false, false, null),
                    new Step("28_reload_pair_settle2", 4.5, 65.5, 8.5, false, false, null),
                    new Step("29_mute_torches", 4.5, 65.5, 8.5, false, false, () -> BlockLightIntensityControls.set(BlockLightIntensityControls.Category.TORCH, 0f)),
                    new Step("30_boost_torches", 4.5, 65.5, 8.5, false, false, () -> BlockLightIntensityControls.set(BlockLightIntensityControls.Category.TORCH, 4f)),
                    new Step("31_reset_torches", 4.5, 65.5, 8.5, false, false, () -> BlockLightIntensityControls.set(BlockLightIntensityControls.Category.TORCH, 1f)),
                    new Step("32_forced_refresh", 4.5, 65.5, 8.5, true, false, null),
                    new Step("33_far_edge_panel_in", 118.0, 65.5, 8.5, false, false, null),
                    new Step("34_far_edge_panel_exit", 142.0, 65.5, 8.5, false, false, null),
                    new Step("35_far_edge_panel_back", 4.5, 65.5, 8.5, false, false, null)
            );

            // Assert input strictly exceeds 128 ordinary candidates.
            assertTrue(rig.ordinaryCount() > BUDGET, "Expected >128 ordinary lights, got " + rig.ordinaryCount());

            for (var step : steps) {
                if (step.mutation() != null) step.mutation().run();
                if (step.forceRefresh()) {
                    off.invalidate();
                    on.invalidate();
                    refNoPrefilter.invalidate();
                }

                boolean offDirty = off.beginFrame(step.camX(), step.camY(), step.camZ(), 0, 0, step.pending());
                if (offDirty) {
                    for (var sec : rig.sections) off.gather(sec.sources, sec.mergedAway);
                }
                off.draw();

                boolean onDirty = on.beginFrame(step.camX(), step.camY(), step.camZ(), 0, 0, step.pending());
                if (onDirty) {
                    for (int i = 0; i < rig.sections.size(); i++) {
                        var sec = rig.sections.get(i);
                        on.gather(sec.sources, sec.mergedAway, reaches.get(i));
                    }
                }
                on.draw();

                boolean refDirty = refNoPrefilter.beginFrame(step.camX(), step.camY(), step.camZ(), 0, 0, step.pending());
                if (refDirty) {
                    for (var sec : rig.sections) refNoPrefilter.gather(sec.sources, sec.mergedAway);
                }
                refNoPrefilter.draw();

                assertEquals(refDirty, onDirty, step.label() + " dirty mismatch");
                Set<BlockLights.Source> onSelected = selectedSet(on);
                Set<BlockLights.Source> refSelected = selectedSet(refNoPrefilter);
                Set<BlockLights.Source> offSelected = selectedSet(off);

                // SectionReach pre-filter must produce the exact same post-budget selected set as no-prefilter.
                assertEquals(refSelected, onSelected, step.label() + " SectionReach changed selected set");
                // Ordinary count inside the selected set must never exceed 128.
                long onOrdinary = onSelected.stream().filter(BlockLights.Source::usesBlockLightBudget).count();
                long onAccents = onSelected.size() - onOrdinary;
                assertTrue(onOrdinary <= BUDGET, step.label() + " ordinary exceeded budget: " + onOrdinary);
                assertTrue(onAccents <= 62, step.label() + " exempt accents exceeded cap (42+20): " + onAccents);

                // Compare pre-budget eligible sets (SectionReach vs no-prefilter) via selectionStatus counters.
                assertEquals(stripPrefilter(refNoPrefilter.selectionStatus()), stripPrefilter(on.selectionStatus()),
                        step.label() + " status diverged from un-prefiltered reference");

                // Near-face lamp check: any unmuted reachable ordinary lamp within 8 blocks must be selected
                // on gathered frames (when camera isn't inside solid/missing).
                int nearMissesOn = countNearMisses(rig, step.camX(), step.camY(), step.camZ(), onSelected);
                int nearMissesOff = countNearMisses(rig, step.camX(), step.camY(), step.camZ(), offSelected);

                double energyOn = totalPower(onSelected);
                double energyOff = totalPower(offSelected);

                System.out.printf(Locale.ROOT,
                        "%s off=[%s energy=%.1f nearMiss=%d] on=[%s ord=%d exempt=%d energy=%.1f nearMiss=%d]%n",
                        step.label(),
                        off.selectionStatus(), energyOff, nearMissesOff,
                        on.selectionStatus(), onOrdinary, onAccents, energyOn, nearMissesOn);

                // When pending upload is active, reachability must fail open (no sealed removals).
                if (step.pending()) {
                    assertTrue(on.selectionStatus().contains("sealed=0"),
                            step.label() + " must not seal lights while captures are pending: " + on.selectionStatus());
                }
                // Glass and water wall lamps in the open room must never be culled as sealed.
                if (step.label().equals("04_corridor_settle_p4")) {
                    assertTrue(onSelected.contains(rig.glassRoomLamp), "glass wall must stay traversable");
                    assertTrue(onSelected.contains(rig.waterRoomLamp), "water wall must stay traversable");
                    assertTrue(onSelected.contains(rig.customRuleLight), "custom RULE light must survive");
                    // Sealed pair room must be culled after settling.
                    assertFalse(onSelected.contains(rig.pairRoomTorch), "closed 2-section pair room torch should be culled");
                    assertFalse(onSelected.contains(rig.localRoomTorch), "closed 1-section room torch should be culled");
                }
                if (step.label().equals("06_open_pair_settle")) {
                    assertTrue(onSelected.contains(rig.pairRoomTorch), "opened pair door must restore torch");
                }
                if (step.label().equals("12_break_local_settle")) {
                    assertTrue(onSelected.contains(rig.localRoomTorch), "broken local wall must restore torch");
                }
                if (step.label().equals("15_enter_solid_seed") || step.label().equals("17_enter_missing_chunk")) {
                    assertTrue(on.selectionStatus().contains("sealed=0"),
                            step.label() + " invalid seed must fail open");
                }
                if (step.label().equals("25_unload_pair_neighbor")) {
                    assertTrue(on.selectionStatus().contains("sealed=0") || onSelected.contains(rig.pairRoomTorch),
                            "unloading pair neighbor must keep pair torch conservatively");
                }
                if (step.label().equals("19_near_face_lamp")) {
                    assertTrue(onSelected.contains(rig.nearFaceLamp), "near-face lamp must remain selected");
                    assertEquals(0, nearMissesOn, "no near lamp should be missed right next to camera");
                }
                if (step.label().equals("29_mute_torches")) {
                    assertTrue(onSelected.stream().noneMatch(s -> s.type() == BlockLights.Emitter.TORCH),
                            "muted torches must not occupy slots");
                }
            }
        } finally {
            BlockLightIntensityControls.applyAll(savedControls);
        }
    }

    @Test
    void equalScoreMultiFaceAndAccentTiesUnderInputPermutation() {
        // Test whether reordering identical-(distance, x, y, z) faces causes selection jitter at the 128th slot.
        var base = new ArrayList<BlockLights.Source>();
        for (int i = 0; i < 127; i++) {
            base.add(new BlockLights.Source(1 + (i % 8), 64, 1 + (i / 8), 14, BlockLights.Emitter.TORCH, 5, false));
        }
        // 6 faces of one glowstone block at (40, 64, 40) sharing identical (x, y, z) and identical center distance
        // when connectivity == null.
        var u = new Vector3f(1, 0, 0);
        var v = new Vector3f(0, 1, 0);
        var n = new Vector3f(0, 0, 1);
        var faces = new ArrayList<BlockLights.Source>();
        for (var side : ForgeDirection.VALID_DIRECTIONS) {
            var lamp = new BlockLights.Lamp(40.5 + 0.508 * side.offsetX, 64.5 + 0.508 * side.offsetY,
                    40.5 + 0.508 * side.offsetZ, 0.98f, 0.98f, u, v, n, 100f, 100f, 100f);
            faces.add(new BlockLights.Source(40, 64, 40, 15, BlockLights.Emitter.GLOWSTONE_FACE,
                    side.ordinal(), true, lamp, null, side.ordinal()));
        }
        var tieBase = new ArrayList<BlockLights.Source>();
        for (int i = 0; i < 64; i++) {
            tieBase.add(new BlockLights.Source(1 + (i % 8), 64, 1 + (i / 8), 14, BlockLights.Emitter.TORCH, 5, false));
        }
        for (int c = 0; c < 63; c++) {
            tieBase.add(new BlockLights.Source(64 + c * 32, 64, 0, 14, BlockLights.Emitter.TORCH, 5, false));
        }
        var multipartTie = new ArrayList<BlockLights.Source>();
        for (int slot = 0; slot < 4; slot++) {
            multipartTie.add(new BlockLights.Source(40, 64, 40, 15, BlockLights.Emitter.MULTIPART,
                    slot, false, null, BlockLightColor.NEUTRAL, slot));
        }
        var orderA = new ArrayList<>(tieBase);
        orderA.addAll(multipartTie);
        var orderB = new ArrayList<>(tieBase);
        var reversedParts = new ArrayList<>(multipartTie);
        Collections.reverse(reversedParts);
        orderB.addAll(reversedParts);

        var selectedA = new HashSet<BlockLights.Source>();
        var selectedB = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(toCandidates(orderA, 0.5, 64.5, 0.5), selectedA, BUDGET);
        BlockLights.chooseLights(toCandidates(orderB, 0.5, 64.5, 0.5), selectedB, BUDGET);
        boolean ordinaryTieStable = selectedA.equals(selectedB);
        System.out.println("P0I Tie Check (ordinary multipart slot tie): stable=" + ordinaryTieStable);

        // Accent tie test (42 LAMP_FACE budget at maxLights=128, 43rd face tied on exact center distance):
        var accentA = new ArrayList<BlockLights.Source>();
        for (int i = 0; i < 41; i++) {
            var lamp = new BlockLights.Lamp(10 + i, 64.5, 0.5, 0.875f, 0.875f, u, v, n, 45f, 45f, 45f);
            accentA.add(new BlockLights.Source(10 + i, 64, 0, 15, BlockLights.Emitter.LAMP_FACE, 2, true, lamp, null, 2));
        }
        var tiedAccents = new ArrayList<BlockLights.Source>();
        for (int slot = 0; slot < 3; slot++) {
            var lamp = new BlockLights.Lamp(60.5, 64.5, 0.5, 0.875f, 0.875f, u, v, n, 45f, 45f, 45f);
            tiedAccents.add(new BlockLights.Source(60, 64, 0, 15, BlockLights.Emitter.LAMP_FACE, slot, true, lamp, null, slot));
        }
        var accentOrderA = new ArrayList<>(accentA);
        accentOrderA.addAll(tiedAccents);
        var accentOrderB = new ArrayList<>(accentA);
        var revAccents = new ArrayList<>(tiedAccents);
        Collections.reverse(revAccents);
        accentOrderB.addAll(revAccents);

        var accentSelA = new HashSet<BlockLights.Source>();
        var accentSelB = new HashSet<BlockLights.Source>();
        BlockLights.chooseLights(toCandidates(accentOrderA, 0.5, 64.5, 0.5), accentSelA, BUDGET);
        BlockLights.chooseLights(toCandidates(accentOrderB, 0.5, 64.5, 0.5), accentSelB, BUDGET);
        boolean accentTieStable = accentSelA.equals(accentSelB);
        System.out.println("P0I Tie Check (accent LAMP_FACE slot tie): stable=" + accentTieStable);

        // Glowstone face tie test at the exact 128th slot when connectivity == null (all share block center distance):
        var gsA = new ArrayList<>(tieBase);
        gsA.addAll(faces);
        var gsB = new ArrayList<>(tieBase);
        var revFaces = new ArrayList<>(faces);
        Collections.reverse(revFaces);
        gsB.addAll(revFaces);
        var gsSelA = new HashSet<BlockLights.Source>();
        var gsSelB = new HashSet<BlockLights.Source>();
        // Distance computed from block center (40.5, 64.5, 40.5) as gather() does when connectivity==null for unmerged faces.
        double dSq = 40.0 * 40.0 + 40.0 * 40.0;
        var cA = new ArrayList<BlockLights.Candidate>();
        var cB = new ArrayList<BlockLights.Candidate>();
        for (var s : tieBase) {
            double d = Math.pow(s.x() + 0.5 - 0.5, 2) + Math.pow(s.z() + 0.5 - 0.5, 2);
            cA.add(new BlockLights.Candidate(s, d));
            cB.add(new BlockLights.Candidate(s, d));
        }
        for (var s : faces) cA.add(new BlockLights.Candidate(s, dSq));
        for (var s : revFaces) cB.add(new BlockLights.Candidate(s, dSq));
        BlockLights.chooseLights(cA, gsSelA, BUDGET);
        BlockLights.chooseLights(cB, gsSelB, BUDGET);
        boolean glowstoneTieStable = gsSelA.equals(gsSelB);
        System.out.println("P0I Tie Check (glowstone face tie): stable=" + glowstoneTieStable);

        assertTrue(ordinaryTieStable, "Equal-distance multipart sources in the same block must not flip under input reordering");
        assertTrue(accentTieStable, "Equal-distance LAMP_FACE sources in the same block must not flip under input reordering");
        assertTrue(glowstoneTieStable, "Equal-distance glowstone faces in the same block must not flip under input reordering");
    }

    @Test
    void sectionReachDoesNotMissNearEdgeOfWideCoplanarPanelOrNearFaceLamp() {
        var lights = new BlockLights(null, true, 64);
        var ref = new BlockLights(null, true, 64);
        // Wide 16x16 merged ceiling panel whose center (120, 70, 8) is far beyond reach=64 from x=40,
        // wait: dim panel whose power barely clears threshold only near its closest edge.
        float rad = 0.05f;
        var panel = new BlockLights.Lamp(120.0, 65.008, 8.0, 15.98f, 15.98f,
                new Vector3f(1, 0, 0), new Vector3f(0, 0, 1), new Vector3f(0, -1, 0), rad, rad, rad);
        var sources = new ArrayList<BlockLights.Source>();
        sources.add(new BlockLights.Source(112, 65, 0, 1, BlockLights.Emitter.GLOWSTONE_FACE,
                ForgeDirection.DOWN.ordinal(), true, panel, null, ForgeDirection.DOWN.ordinal()));
        for (int i = 0; i < 6; i++) {
            sources.add(new BlockLights.Source(125 + i, 65, 8, 1, BlockLights.Emitter.TORCH, 5, false));
        }
        var reach = lights.sectionReach(sources);
        for (double x = 58.0; x <= 70.0; x += 0.5) {
            lights.invalidate();
            ref.invalidate();
            assertTrue(lights.beginFrame(x, 65.008, 8.0, 0, 0));
            assertTrue(ref.beginFrame(x, 65.008, 8.0, 0, 0));
            lights.gather(sources, 0, reach);
            ref.gather(sources, 0);
            lights.draw();
            ref.draw();
            assertEquals(selectedSet(ref), selectedSet(lights), "Mismatch at x=" + x);
        }
    }

    @Test
    void hysteresisDoesNotStarveCloseNewLightAcrossLocalQuota() {
        var lights = new BlockLights(null, true, REACH);
        lights.setMaxLights(BUDGET);
        // 64 retained torches at d ≈ 47.0 blocks, then introduce a brand-new lamp at d = 46.0 (within hysteresis)
        // and another brand-new lamp right in front of camera at d = 1.0 (must ALWAYS win!).
        var ring = new ArrayList<BlockLights.Source>();
        for (int i = 0; i < 64; i++) {
            double angle = (2.0 * Math.PI * i) / 64.0;
            int tx = (int) Math.round(47.0 * Math.cos(angle));
            int tz = (int) Math.round(47.0 * Math.sin(angle));
            ring.add(new BlockLights.Source(tx, 64, tz, 14, BlockLights.Emitter.TORCH, 5, false));
        }
        // Add 64 distant cell fillers within reach=128 (radius 80..110 across distinct 32x32x32 cells).
        for (int c = 0; c < 64; c++) {
            double angle = (2.0 * Math.PI * c) / 64.0;
            double r = 80.0 + (c % 2) * 28.0;
            int tx = (int) Math.round(r * Math.cos(angle));
            int tz = (int) Math.round(r * Math.sin(angle));
            int ty = 64 + ((c % 4) - 1) * 16;
            ring.add(new BlockLights.Source(tx, ty, tz, 14, BlockLights.Emitter.TORCH, 5, false));
        }
        var extraClose = new BlockLights.Source(46, 64, 0, 14, BlockLights.Emitter.TORCH, 5, false);
        var inFace = new BlockLights.Source(1, 64, 0, 14, BlockLights.Emitter.TORCH, 5, false);
        var frame2 = new ArrayList<>(ring);
        frame2.add(extraClose);
        frame2.add(inFace);

        assertTrue(lights.beginFrame(0.5, 64.5, 0.5, 0, 0));
        lights.gather(ring);
        lights.draw();
        assertEquals(BUDGET, selectedSet(lights).size());

        lights.invalidate();
        assertTrue(lights.beginFrame(0.5, 64.5, 0.5, 0, 0));
        lights.gather(frame2);
        lights.draw();
        var after = selectedSet(lights);
        assertEquals(BUDGET, after.size());
        assertTrue(after.contains(inFace), "Near lamp at d=1.0 must never be evicted by retained 47-block ring");
        // Note: extraClose at d=46.0 may either stay out (expected ~3.9% hysteresis) or enter via cell backfill.
        System.out.println("P0I Hysteresis Check: inFace=" + after.contains(inFace)
                + " extraClose46=" + after.contains(extraClose));
    }

    @Test
    void budgetExemptCategoriesAreIsolatedAndExactAt128() {
        var lights = new BlockLights(null, false, 0);
        lights.setMaxLights(BUDGET);
        var all = new ArrayList<BlockLights.Source>();
        // 150 ordinary lights
        for (int i = 0; i < 150; i++) {
            all.add(new BlockLights.Source(i % 15, 64, i / 15, 14, BlockLights.Emitter.TORCH, 5, false));
        }
        // 50 LAMP_FACE panels (cap at limit=128 is max(32, 128/3) = 42)
        var u = new Vector3f(1, 0, 0);
        var v = new Vector3f(0, 1, 0);
        var n = new Vector3f(0, 0, 1);
        for (int i = 0; i < 50; i++) {
            var lamp = new BlockLights.Lamp(20.5 + (i % 10), 64.5, 0.5 + (i / 10), 0.875f, 0.875f, u, v, n, 45f, 45f, 45f);
            all.add(new BlockLights.Source(20 + (i % 10), 64, i / 10, 15, BlockLights.Emitter.LAMP_FACE, 2, true, lamp, null, 2));
        }
        // 30 tiny machine indicators (cap is MAX_INDICATORS = 20)
        for (int i = 0; i < 30; i++) {
            var lamp = new BlockLights.Lamp(5.5 + (i % 6), 65.5, 5.5 + (i / 6), 0.2f, 0.2f, u, v, n, 10f, 10f, 10f);
            all.add(new BlockLights.Source(5 + (i % 6), 65, 5 + (i / 6), 0, BlockLights.Emitter.GENERIC, 0, false, lamp, null, i));
        }
        // 1 custom RULE light (shares the ordinary 128 budget!)
        var entry = BlockLightRuleSpec.parseRuleJson("coil", """
                {"blocks":["minecraft:iron_block"],"light":{"type":"sphere","category":"decorative","radius":0.2}}
                """).lights().get(0);
        var resolved = new BlockLightRuleManager.ResolvedLight(entry, 0.5, 64.5, 0.5, ForgeDirection.UP,
                BlockLightColor.fromSrgb(0x44ccff), 15, BlockLightIntensityControls.Category.DECORATIVE);
        var ruleLight = new BlockLights.Source(0, 64, 0, 15, BlockLights.Emitter.RULE, 0, true,
                null, resolved.color(), 7, resolved);
        all.add(ruleLight);

        assertTrue(lights.beginFrame(0.5, 64.5, 0.5, 0, 0));
        lights.gather(all);
        lights.draw();

        var chosen = selectedSet(lights);
        long ord = chosen.stream().filter(BlockLights.Source::usesBlockLightBudget).count();
        long lampFaces = chosen.stream().filter(s -> s.type() == BlockLights.Emitter.LAMP_FACE).count();
        long indicators = chosen.stream().filter(s -> s.lamp() != null && !s.type().isBlockFace()).count();
        assertEquals(128, ord, "ordinary budget must stay 128");
        assertEquals(42, lampFaces, "LAMP_FACE exempt cap at limit=128 is 42");
        assertEquals(20, indicators, "indicator exempt cap is 20");
        assertEquals(190, chosen.size());
        assertTrue(chosen.contains(ruleLight), "near custom RULE light must win inside ordinary budget");
    }

    @Test
    void randomizedMultiSectionReplayMatchesIndependentBfsOnEverySettledFrame() {
        // Check LightReachability directly against an independent 3D BFS over a 2-section pair room
        // with glass/water flags (non-solid), door flips, wall breaks, chunk unload, and camera teleports.
        var rng = new Random(SEED ^ 0x5A5A5A5AL);
        var reach = new LightReachability();
        var solid = new HashMap<Long, boolean[]>(); // key -> 4096 cells
        int[] xs = {-16, 0, 16};
        for (int ox : xs) solid.put(keyOf(ox, 64, 0), new boolean[4096]);
        // Build outer shell around (-16..15, 66..71, 2..7) with interior divider at x=0 and camera room in x=16..31.
        for (int x = -10; x <= 10; x++) {
            for (int y = 66; y <= 71; y++) {
                for (int z = 2; z <= 7; z++) {
                    if (x == -10 || x == 10 || x == 0 || y == 66 || y == 71 || z == 2 || z == 7) {
                        setCell(solid, x, y, z, true);
                    }
                }
            }
        }
        var currentSections = new HashMap<Long, LightReachability.Section>();
        for (int ox : xs) {
            var s = toSection(ox, 64, 0, solid.get(keyOf(ox, 64, 0)));
            currentSections.put(keyOf(ox, 64, 0), s);
            reach.replace(null, s);
        }
        // Camera at (20, 68, 4) (open boundary!). Query emitters on both sides of x=0 seam.
        int[] emittersX = {-5, 5, -2, 2};
        int camX = 20, camY = 68, camZ = 4;
        for (int step = 0; step < 60; step++) {
            // Randomly toggle either divider door (0,68,4), far door (10,68,4), or glass slot (-10,68,4 -> stays open!).
            int action = rng.nextInt(5);
            int tx = action == 0 ? 0 : action == 1 ? 10 : action == 2 ? -10 : 5;
            if (tx != 5) {
                toggleCell(solid, tx, 68, 4);
                int ox = tx & ~15;
                long k = keyOf(ox, 64, 0);
                var prev = currentSections.get(k);
                var next = toSection(ox, 64, 0, solid.get(k));
                currentSections.put(k, next);
                reach.replace(prev, next);
            } else if (action == 3) {
                camX = rng.nextBoolean() ? 20 : -5;
            }
            for (int f = 0; f < 4; f++) {
                reach.ensureReachabilityOnce(camX, camY, camZ, false);
                for (int ex : emittersX) reach.reachable(ex, 68, 4);
            }
            // Independent check: camera reaches emitter OR (both camera and emitter escape the 3-section bounding box).
            boolean camEscapes = canEscape(solid, camX, camY, camZ);
            for (int ex : emittersX) {
                boolean actual = reach.reachable(ex, 68, 4);
                boolean independent = canReachDirectly(solid, camX, camY, camZ, ex, 68, 4)
                        || (camEscapes && canEscape(solid, ex, 68, 4));
                if (independent) {
                    assertTrue(actual, "Step " + step + " camX=" + camX + " falsely culled reachable emitter x=" + ex);
                }
            }
        }
    }

    private static boolean canReachDirectly(Map<Long, boolean[]> solid, int sx, int sy, int sz, int ex, int ey, int ez) {
        if (isSolid(solid, sx, sy, sz) || isSolid(solid, ex, ey, ez)) return true;
        var seen = new HashSet<Long>();
        var q = new ArrayDeque<int[]>();
        q.add(new int[]{ex, ey, ez});
        int[][] dirs = {{-1,0,0},{1,0,0},{0,-1,0},{0,1,0},{0,0,-1},{0,0,1}};
        while (!q.isEmpty()) {
            var p = q.removeFirst();
            int x = p[0], y = p[1], z = p[2];
            if (x == sx && y == sy && z == sz) return true;
            if (x < -16 || x >= 32 || y < 64 || y >= 80 || z < 0 || z >= 16) continue;
            long k = ((long) (x + 16) << 16) | ((long) (y - 64) << 8) | (z & 0xFFL);
            if (!seen.add(k)) continue;
            if (isSolid(solid, x, y, z)) continue;
            for (var d : dirs) q.add(new int[]{x + d[0], y + d[1], z + d[2]});
        }
        return false;
    }

    private static boolean canEscape(Map<Long, boolean[]> solid, int ex, int ey, int ez) {
        if (isSolid(solid, ex, ey, ez)) return true;
        var seen = new HashSet<Long>();
        var q = new ArrayDeque<int[]>();
        q.add(new int[]{ex, ey, ez});
        int[][] dirs = {{-1,0,0},{1,0,0},{0,-1,0},{0,1,0},{0,0,-1},{0,0,1}};
        while (!q.isEmpty()) {
            var p = q.removeFirst();
            int x = p[0], y = p[1], z = p[2];
            if (x < -16 || x >= 32 || y < 64 || y >= 80 || z < 0 || z >= 16) return true;
            long k = ((long) (x + 16) << 16) | ((long) (y - 64) << 8) | (z & 0xFFL);
            if (!seen.add(k)) continue;
            if (isSolid(solid, x, y, z)) continue;
            for (var d : dirs) q.add(new int[]{x + d[0], y + d[1], z + d[2]});
        }
        return false;
    }

    private static boolean isSolid(Map<Long, boolean[]> solid, int x, int y, int z) {
        var arr = solid.get(keyOf(x & ~15, y & ~15, z & ~15));
        if (arr == null) return false;
        return arr[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
    }

    private static void setCell(Map<Long, boolean[]> solid, int x, int y, int z, boolean value) {
        var arr = solid.get(keyOf(x & ~15, y & ~15, z & ~15));
        arr[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] = value;
    }

    private static void toggleCell(Map<Long, boolean[]> solid, int x, int y, int z) {
        setCell(solid, x, y, z, !isSolid(solid, x, y, z));
    }

    private static LightReachability.Section toSection(int ox, int oy, int oz, boolean[] arr) {
        var s = new LightReachability.Section(ox, oy, oz);
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            if (arr[(y << 8) | (z << 4) | x]) s.markSolid(x, y, z);
        }
        return s;
    }

    private static long keyOf(int ox, int oy, int oz) {
        return (((long) ox & 0xFFFFFL) << 40) | (((long) oy & 0xFFFFFL) << 20) | ((long) oz & 0xFFFFFL);
    }

    private static List<BlockLights.Candidate> toCandidates(List<BlockLights.Source> sources, double cx, double cy, double cz) {
        var out = new ArrayList<BlockLights.Candidate>(sources.size());
        for (var s : sources) {
            double dx = s.x() + 0.5 - cx, dy = s.y() + 0.5 - cy, dz = s.z() + 0.5 - cz;
            out.add(new BlockLights.Candidate(s, dx * dx + dy * dy + dz * dz));
        }
        return out;
    }

    private static int countNearMisses(FactoryRig rig, double camX, double camY, double camZ, Set<BlockLights.Source> selected) {
        int misses = 0;
        for (var sec : rig.sections) {
            for (var s : sec.sources) {
                if (!s.usesBlockLightBudget()) continue;
                if (s.type() == BlockLights.Emitter.TORCH && BlockLightIntensityControls.get(BlockLightIntensityControls.Category.TORCH) <= 0f) {
                    continue;
                }
                double dx = (s.lamp() != null ? s.lamp().x() : s.x() + 0.5) - camX;
                double dy = (s.lamp() != null ? s.lamp().y() : s.y() + 0.5) - camY;
                double dz = (s.lamp() != null ? s.lamp().z() : s.z() + 0.5) - camZ;
                if (dx * dx + dy * dy + dz * dz > NEAR_LAMP_RADIUS_SQ) continue;
                // Only count unoccluded open-room lamps as near misses.
                if (s == rig.localRoomTorch && !rig.localWallOpen) continue;
                if (s == rig.pairRoomTorch && !rig.pairDoorOpen) continue;
                if (!selected.contains(s)) misses++;
            }
        }
        return misses;
    }

    private static double totalPower(Set<BlockLights.Source> selected) {
        double sum = 0.0;
        for (var s : selected) sum += BlockLights.power(s);
        return sum;
    }

    private static String stripPrefilter(String status) {
        int idx = status.indexOf(" skippedBySection=");
        return idx < 0 ? status : status.substring(0, idx);
    }

    @SuppressWarnings("unchecked")
    private static Set<BlockLights.Source> selectedSet(BlockLights lights) {
        try {
            Field f = BlockLights.class.getDeclaredField("previousSelected");
            f.setAccessible(true);
            return new HashSet<>((HashSet<BlockLights.Source>) f.get(lights));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static final class SectionBucket {
        final List<BlockLights.Source> sources;
        final int mergedAway;
        SectionBucket(List<BlockLights.Source> sources, int mergedAway) {
            this.sources = sources;
            this.mergedAway = mergedAway;
        }
    }

    private static final class FactoryRig {
        final List<SectionBucket> sections;
        final int rawCount;
        final BlockLights.Source localRoomTorch;
        final BlockLights.Source pairRoomTorch;
        final BlockLights.Source glassRoomLamp;
        final BlockLights.Source waterRoomLamp;
        final BlockLights.Source nearFaceLamp;
        final BlockLights.Source customRuleLight;

        final LightReachability.Section localClosed;
        final LightReachability.Section localOpened;
        final LightReachability.Section pairWest;
        final LightReachability.Section pairEastClosed;
        final LightReachability.Section pairEastOpened;
        LightReachability.Section localClosedRef;
        LightReachability.Section localOpenedRef;
        LightReachability.Section pairWestRef;
        LightReachability.Section pairEastClosedRef;
        LightReachability.Section pairEastOpenedRef;
        boolean localWallOpen;
        boolean pairDoorOpen;
        boolean pairEastLoaded = true;

        FactoryRig(List<SectionBucket> sections, int rawCount,
                   BlockLights.Source localRoomTorch, BlockLights.Source pairRoomTorch,
                   BlockLights.Source glassRoomLamp, BlockLights.Source waterRoomLamp,
                   BlockLights.Source nearFaceLamp, BlockLights.Source customRuleLight,
                   LightReachability.Section localClosed, LightReachability.Section localOpened,
                   LightReachability.Section pairWest, LightReachability.Section pairEastClosed,
                   LightReachability.Section pairEastOpened) {
            this.sections = sections;
            this.rawCount = rawCount;
            this.localRoomTorch = localRoomTorch;
            this.pairRoomTorch = pairRoomTorch;
            this.glassRoomLamp = glassRoomLamp;
            this.waterRoomLamp = waterRoomLamp;
            this.nearFaceLamp = nearFaceLamp;
            this.customRuleLight = customRuleLight;
            this.localClosed = localClosed;
            this.localOpened = localOpened;
            this.pairWest = pairWest;
            this.pairEastClosed = pairEastClosed;
            this.pairEastOpened = pairEastOpened;
            this.localClosedRef = cloneSection(localClosed);
            this.localOpenedRef = cloneSection(localOpened);
            this.pairWestRef = cloneSection(pairWest);
            this.pairEastClosedRef = cloneSection(pairEastClosed);
            this.pairEastOpenedRef = cloneSection(pairEastOpened);
        }

        private static LightReachability.Section cloneSection(LightReachability.Section src) {
            try {
                Field fx = LightReachability.Section.class.getDeclaredField("x");
                Field fy = LightReachability.Section.class.getDeclaredField("y");
                Field fz = LightReachability.Section.class.getDeclaredField("z");
                Field fs = LightReachability.Section.class.getDeclaredField("solid");
                fx.setAccessible(true);
                fy.setAccessible(true);
                fz.setAccessible(true);
                fs.setAccessible(true);
                var copy = new LightReachability.Section(fx.getInt(src), fy.getInt(src), fz.getInt(src));
                long[] bits = (long[]) fs.get(src);
                for (int i = 0; i < 4096; i++) {
                    if ((bits[i >>> 6] & (1L << i)) != 0) copy.markSolid(i & 15, (i >>> 8) & 15, (i >>> 4) & 15);
                }
                return copy;
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        int mergedCount() { return sections.stream().mapToInt(s -> s.sources.size()).sum(); }
        long ordinaryCount() {
            return sections.stream().flatMap(s -> s.sources.stream()).filter(BlockLights.Source::usesBlockLightBudget).count();
        }
        long accentCount() { return mergedCount() - ordinaryCount(); }

        List<BlockLights.SectionReach> buildReaches(BlockLights lights) {
            var out = new ArrayList<BlockLights.SectionReach>(sections.size());
            for (var s : sections) out.add(lights.sectionReach(s.sources));
            return out;
        }

        void publishAllMasks(BlockLights lights, boolean ref) {
            // Open corridor sections containing the camera seed (0,64,0) and (16,64,0), with a solid wall block at (0,65,8) for the blocked-seed test.
            var corridor = new LightReachability.Section(0, 64, 0);
            corridor.markSolid(0, 1, 8);
            var corridorEast = new LightReachability.Section(16, 64, 0);
            lights.replaceMask(null, corridor);
            lights.replaceMask(null, corridorEast);
            lights.replaceMask(null, ref ? localClosedRef : localClosed);
            lights.replaceMask(null, ref ? pairWestRef : pairWest);
            lights.replaceMask(null, ref ? pairEastClosedRef : pairEastClosed);
            // Glass & water separator walls are intentionally NOT marked solid (non-opaque vanilla/mod rule).
        }

        void setPairDoorOpen(boolean open, BlockLights a, BlockLights b) {
            if (pairDoorOpen == open) return;
            var prev = pairDoorOpen ? pairEastOpened : pairEastClosed;
            var next = open ? pairEastOpened : pairEastClosed;
            var prevRef = pairDoorOpen ? pairEastOpenedRef : pairEastClosedRef;
            var nextRef = open ? pairEastOpenedRef : pairEastClosedRef;
            pairDoorOpen = open;
            if (pairEastLoaded) {
                a.replaceMask(prev, next);
                b.replaceMask(prevRef, nextRef);
            }
        }

        void setLocalWallOpen(boolean open, BlockLights a, BlockLights b) {
            if (localWallOpen == open) return;
            var prev = localWallOpen ? localOpened : localClosed;
            var next = open ? localOpened : localClosed;
            var prevRef = localWallOpen ? localOpenedRef : localClosedRef;
            var nextRef = open ? localOpenedRef : localClosedRef;
            localWallOpen = open;
            a.replaceMask(prev, next);
            b.replaceMask(prevRef, nextRef);
        }

        void unloadEastPairNeighbor(BlockLights a, BlockLights b) {
            if (!pairEastLoaded) return;
            var prev = pairDoorOpen ? pairEastOpened : pairEastClosed;
            var prevRef = pairDoorOpen ? pairEastOpenedRef : pairEastClosedRef;
            pairEastLoaded = false;
            a.replaceMask(prev, null);
            b.replaceMask(prevRef, null);
        }

        void reloadEastPairNeighbor(BlockLights a, BlockLights b) {
            if (pairEastLoaded) return;
            var next = pairDoorOpen ? pairEastOpened : pairEastClosed;
            var nextRef = pairDoorOpen ? pairEastOpenedRef : pairEastClosedRef;
            pairEastLoaded = true;
            a.replaceMask(null, next);
            b.replaceMask(null, nextRef);
        }
    }

    private static FactoryRig buildFactoryScene(Random rng) {
        var uDown = new Vector3f(0, 0, 1);
        var vDown = new Vector3f(-1, 0, 0);
        var nDown = new Vector3f(0, -1, 0);
        var uWall = new Vector3f(1, 0, 0);
        var vWall = new Vector3f(0, 1, 0);
        var nWall = new Vector3f(0, 0, 1);

        var sections = new ArrayList<SectionBucket>();
        int raw = 0;

        // 1. Local single-section sealed room at (-32, 64, 0) with a solid wall at x=-20..-26, y=64..70, z=4..10.
        var localClosed = new LightReachability.Section(-32, 64, 0);
        var localOpened = new LightReachability.Section(-32, 64, 0);
        for (int x = 6; x <= 12; x++) for (int y = 0; y <= 6; y++) for (int z = 4; z <= 10; z++) {
            if (x == 6 || x == 12 || y == 0 || y == 6 || z == 4 || z == 10) {
                localClosed.markSolid(x, y, z);
                if (x != 12 || y != 2 || z != 7) localOpened.markSolid(x, y, z);
            }
        }
        var localRoomTorch = new BlockLights.Source(-23, 66, 7, 14, BlockLights.Emitter.TORCH, 5, false);
        var localList = new ArrayList<BlockLights.Source>();
        localList.add(localRoomTorch);
        for (int i = 0; i < 4; i++) {
            localList.add(new BlockLights.Source(-24 + i, 66, 6, 14, BlockLights.Emitter.TORCH, 5, false));
        }
        sections.add(new SectionBucket(localList, 0));
        raw += localList.size();

        // 2. Two-section sealed machine chamber across x=48 seam (pairWest at 32,64,0; pairEast at 48,64,0).
        var pairWest = new LightReachability.Section(32, 64, 0);
        var pairEastClosed = new LightReachability.Section(48, 64, 0);
        var pairEastOpened = new LightReachability.Section(48, 64, 0);
        for (int x = 42; x <= 53; x++) for (int y = 65; y <= 71; y++) for (int z = 4; z <= 10; z++) {
            if (x == 42 || x == 53 || y == 65 || y == 71 || z == 4 || z == 10) {
                if (x < 48) pairWest.markSolid(x, y, z);
                else {
                    pairEastClosed.markSolid(x, y, z);
                    if (x != 53 || y != 67 || z != 7) pairEastOpened.markSolid(x, y, z);
                }
            }
        }
        var pairRoomTorch = new BlockLights.Source(45, 67, 7, 14, BlockLights.Emitter.TORCH, 5, false);
        var pairSources = new ArrayList<BlockLights.Source>();
        pairSources.add(pairRoomTorch);
        for (int i = 0; i < 5; i++) {
            pairSources.add(new BlockLights.Source(44 + (i % 3), 67, 6 + (i / 3), 14, BlockLights.Emitter.TORCH, 5, false));
        }
        sections.add(new SectionBucket(pairSources, 0));
        raw += pairSources.size();

        // 3. Multi-story open factory floor + glass/water separator bays + colored lamps + working coils (y=64..95).
        var floor1 = new ArrayList<BlockLights.Source>();
        for (int i = 0; i < 110; i++) {
            int fx = 2 + (i % 14) + rng.nextInt(2);
            int fy = 65 + ((i / 28) * 6);
            int fz = 2 + ((i / 14) % 2) * 5 + rng.nextInt(4);
            var type = (i % 9 == 0) ? BlockLights.Emitter.FURNACE_FACE : BlockLights.Emitter.TORCH;
            if (type == BlockLights.Emitter.FURNACE_FACE) {
                var lamp = new BlockLights.Lamp(fx + 0.5, fy + 0.375, fz + 1.008, 0.75f, 0.5f,
                        uWall, vWall, nWall, 200f, 120f, 50f);
                floor1.add(new BlockLights.Source(fx, fy, fz, 13, type, ForgeDirection.SOUTH.ordinal(), true, lamp, null, ForgeDirection.SOUTH.ordinal()));
            } else {
                floor1.add(new BlockLights.Source(fx, fy, fz, 14, type, 5, false));
            }
        }
        // Glass wall lamp & water wall lamp (in unblocked open corridor section).
        var glassRoomLamp = new BlockLights.Source(6, 67, 10, 15, BlockLights.Emitter.DECORATIVE_FACE,
                ForgeDirection.DOWN.ordinal(), true,
                new BlockLights.Lamp(6.5, 66.992, 10.5, 0.98f, 0.98f, uDown, vDown, nDown, 140f, 220f, 255f), null, 0);
        var waterRoomLamp = new BlockLights.Source(10, 67, 10, 15, BlockLights.Emitter.DECORATIVE_FACE,
                ForgeDirection.DOWN.ordinal(), true,
                new BlockLights.Lamp(10.5, 66.992, 10.5, 0.98f, 0.98f, uDown, vDown, nDown, 60f, 180f, 240f), null, 0);
        var nearFaceLamp = new BlockLights.Source(19, 65, 8, 15, BlockLights.Emitter.GLOWSTONE_FACE,
                ForgeDirection.EAST.ordinal(), true,
                new BlockLights.Lamp(19.008, 65.5, 8.5, 0.98f, 0.98f, new Vector3f(0, 1, 0), new Vector3f(0, 0, 1), new Vector3f(1, 0, 0), 260f, 220f, 150f), null, ForgeDirection.EAST.ordinal());
        var entry = BlockLightRuleSpec.parseRuleJson("coil", """
                {"blocks":["minecraft:iron_block"],"light":{"type":"sphere","category":"decorative","radius":0.2}}
                """).lights().get(0);
        var resolvedRule = new BlockLightRuleManager.ResolvedLight(entry, 5.5, 65.5, 8.5, ForgeDirection.UP,
                BlockLightColor.fromSrgb(0xffaa33), 15, BlockLightIntensityControls.Category.DECORATIVE);
        var customRuleLight = new BlockLights.Source(5, 65, 8, 15, BlockLights.Emitter.RULE, 0, true,
                null, resolvedRule.color(), 9, resolvedRule);
        floor1.add(glassRoomLamp);
        floor1.add(waterRoomLamp);
        floor1.add(nearFaceLamp);
        floor1.add(customRuleLight);
        // Add exempt accent panels (LAMP_FACE) and tiny machine indicators.
        for (int i = 0; i < 46; i++) {
            var lamp = new BlockLights.Lamp(1.5 + (i % 12), 68.5 + (i / 12), 1.5, 0.875f, 0.875f, uWall, vWall, nWall, 45f, 20f, 70f);
            floor1.add(new BlockLights.Source(1 + (i % 12), 68 + (i / 12), 1, 15, BlockLights.Emitter.LAMP_FACE, 2, true, lamp, null, 2));
        }
        for (int i = 0; i < 24; i++) {
            var lamp = new BlockLights.Lamp(2.5 + (i % 8), 66.5, 2.5 + (i / 8), 0.2f, 0.2f, uWall, vWall, nWall, 10f, 2f, 2f);
            floor1.add(new BlockLights.Source(2 + (i % 8), 66, 2 + (i / 8), 0, BlockLights.Emitter.GENERIC, 0, false, lamp, null, i));
        }
        // Coplanar merged glowstone ceiling faces (simulated before/after merge counts).
        var ceilingRaw = new ArrayList<BlockLights.Source>();
        for (int x = 1; x <= 4; x++) for (int z = 1; z <= 3; z++) {
            var lamp = new BlockLights.Lamp(x + 0.5, 73 - 0.008, z + 0.5, 0.98f, 0.98f, uDown, vDown, nDown, 100f, 100f, 100f);
            ceilingRaw.add(new BlockLights.Source(x, 73, z, 15, BlockLights.Emitter.GLOWSTONE_FACE,
                    ForgeDirection.DOWN.ordinal(), true, lamp, null, ForgeDirection.DOWN.ordinal()));
        }
        var ceilingMerged = BlockLights.mergeCoplanarFaces(ceilingRaw);
        int mergedAway = ceilingRaw.size() - ceilingMerged.size();
        floor1.addAll(ceilingMerged);
        raw += floor1.size() + mergedAway;
        sections.add(new SectionBucket(floor1, mergedAway));

        // 4. Distant multi-cell outdoor yard (>48 blocks away across multiple 32x32x32 cells).
        var distant = new ArrayList<BlockLights.Source>();
        for (int cell = 0; cell < 12; cell++) {
            for (int k = 0; k < 5; k++) {
                distant.add(new BlockLights.Source(64 + cell * 16 + k, 65, 24 + (cell % 3) * 16, 14,
                        BlockLights.Emitter.TORCH, 5, false));
            }
        }
        sections.add(new SectionBucket(distant, 0));
        raw += distant.size();

        // 5. Far wide dim panel section around x=168 whose near edge crosses reach=128 before its center.
        var farPanelList = new ArrayList<BlockLights.Source>();
        var farPanel = new BlockLights.Lamp(176.0, 65.5, 8.5, 15.98f, 1.98f,
                new Vector3f(1, 0, 0), new Vector3f(0, 1, 0), new Vector3f(0, 0, -1), 0.1f, 0.1f, 0.1f);
        farPanelList.add(new BlockLights.Source(168, 65, 8, 1, BlockLights.Emitter.DECORATIVE_FACE,
                ForgeDirection.NORTH.ordinal(), true, farPanel, null, ForgeDirection.NORTH.ordinal()));
        for (int i = 0; i < 6; i++) {
            farPanelList.add(new BlockLights.Source(180 + i, 65, 8, 1, BlockLights.Emitter.TORCH, 5, false));
        }
        sections.add(new SectionBucket(farPanelList, 0));
        raw += farPanelList.size();

        return new FactoryRig(sections, raw, localRoomTorch, pairRoomTorch, glassRoomLamp, waterRoomLamp,
                nearFaceLamp, customRuleLight, localClosed, localOpened, pairWest, pairEastClosed, pairEastOpened);
    }
}
