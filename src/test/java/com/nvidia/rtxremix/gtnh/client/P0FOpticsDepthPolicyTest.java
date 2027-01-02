package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage;
import com.nvidia.rtxremix.gtnh.client.DeferredTranslucentPass.DepthSource;
import com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.Context;
import com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason;
import com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.Flags;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage.DISABLED;
import static com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage.HOST_MATERIAL;
import static com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage.OWNED;
import static com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage.UNAVAILABLE;
import static com.nvidia.rtxremix.gtnh.client.DeferredTranslucentPass.DepthSource.GLASS;
import static com.nvidia.rtxremix.gtnh.client.DeferredTranslucentPass.DepthSource.REPLAY;
import static com.nvidia.rtxremix.gtnh.client.DeferredTranslucentPass.DepthSource.WATER;
import static com.nvidia.rtxremix.gtnh.client.DeferredTranslucentPass.DepthSource.WATER_WITH_CLEAR_GLASS;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.CAMERA_UNDERWATER;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.DEFERRED_FAILED;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.DISTANT_TERRAIN;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.FALLBACK_GEOMETRY;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.GLASS_WITH_VISIBLE_CLEAR_GLASS;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.INCOMPLETE_COVERAGE;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.MIXED_WATER_AND_GLASS;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.NONE;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.NON_CELERITAS;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.NOT_DEPTH_ONLY;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.NO_CAPTURED_PASS_DEPTH;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.NO_PASS1_OPTICS;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.NO_PREVIEW_DEPTH;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.PASS_NOT_OWNED;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.PRIMARY_TERRAIN_UNCOVERED;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.REUSE_DISABLED;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.UNRESOLVED_SECTIONS;
import static com.nvidia.rtxremix.gtnh.client.P0FOpticsDepthPolicy.FallbackReason.WATER_WITH_CLEAR_GLASS_DISABLED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class P0FOpticsDepthPolicyTest {
    private static final int DEPTH_TEX = 42;
    private static final Flags ALL_OFF = new Flags(false, false, false);
    private static final Flags WATER_ONLY = new Flags(true, false, false);
    private static final Flags WATER_AND_CLEAR = new Flags(true, true, false);
    private static final Flags GLASS_ONLY = new Flags(false, false, true);
    private static final Flags ALL_ON = new Flags(true, true, true);
    private static final Flags ORPHAN_CLEAR = new Flags(false, true, false);

    private static DeferredTranslucentPass ownedPass() {
        var pass = new DeferredTranslucentPass();
        assertTrue(pass.begin());
        pass.finish(OWNED);
        return pass;
    }

    private static Context baseContext(boolean water, boolean glass, boolean clearGlass) {
        return new Context(true, false, false, false, true, true, true, true,
                water, glass, clearGlass, false, false);
    }

    static Stream<Arguments> materialMatrix() {
        return Stream.of(
                // Pure water
                Arguments.of("pure water / all off", ALL_OFF, true, false, false, false, REPLAY, REUSE_DISABLED, false, false),
                Arguments.of("pure water / glass only", GLASS_ONLY, true, false, false, false, REPLAY, REUSE_DISABLED, false, false),
                Arguments.of("pure water / orphan clear flag", ORPHAN_CLEAR, true, false, false, false, REPLAY, REUSE_DISABLED, false, false),
                Arguments.of("pure water / water only", WATER_ONLY, true, false, false, false, WATER, NONE, false, false),
                Arguments.of("pure water / all on", ALL_ON, true, false, false, false, WATER, NONE, false, false),

                // Pure physical glass — water flags must never apply to glass
                Arguments.of("pure glass / all off", ALL_OFF, false, true, false, false, REPLAY, REUSE_DISABLED, true, false),
                Arguments.of("pure glass / water only", WATER_ONLY, false, true, false, false, REPLAY, REUSE_DISABLED, true, false),
                Arguments.of("pure glass / water+clear", WATER_AND_CLEAR, false, true, false, false, REPLAY, REUSE_DISABLED, true, false),
                Arguments.of("pure glass / glass only", GLASS_ONLY, false, true, false, false, GLASS, NONE, true, false),
                Arguments.of("pure glass / all on", ALL_ON, false, true, false, false, GLASS, NONE, true, false),

                // Water + clear cutout glass
                Arguments.of("water+cutout visible / water only", WATER_ONLY, true, false, true, false, REPLAY, WATER_WITH_CLEAR_GLASS_DISABLED, true, false),
                Arguments.of("water+cutout visible / water+clear", WATER_AND_CLEAR, true, false, true, false, WATER_WITH_CLEAR_GLASS, NONE, true, false),
                Arguments.of("water+cutout visible / glass only", GLASS_ONLY, true, false, true, false, REPLAY, REUSE_DISABLED, true, false),
                Arguments.of("water+cutout visible / all on", ALL_ON, true, false, true, false, WATER_WITH_CLEAR_GLASS, NONE, true, false),
                Arguments.of("water+cutout outside / water only", WATER_ONLY, true, false, true, true, WATER, NONE, false, true),
                Arguments.of("water+cutout outside / water+clear", WATER_AND_CLEAR, true, false, true, true, WATER, NONE, false, true),
                Arguments.of("water+cutout outside / glass only", GLASS_ONLY, true, false, true, true, REPLAY, REUSE_DISABLED, true, false),

                // Physical glass + clear cutout glass — never reuse as WATER_WITH_CLEAR_GLASS
                Arguments.of("glass+cutout visible / glass only", GLASS_ONLY, false, true, true, false, REPLAY, GLASS_WITH_VISIBLE_CLEAR_GLASS, true, false),
                Arguments.of("glass+cutout visible / all on", ALL_ON, false, true, true, false, REPLAY, GLASS_WITH_VISIBLE_CLEAR_GLASS, true, false),
                Arguments.of("glass+cutout visible / water+clear", WATER_AND_CLEAR, false, true, true, false, REPLAY, REUSE_DISABLED, true, false),
                Arguments.of("glass+cutout outside / glass only", GLASS_ONLY, false, true, true, true, GLASS, NONE, true, true),
                Arguments.of("glass+cutout outside / all on", ALL_ON, false, true, true, true, GLASS, NONE, true, true),
                Arguments.of("glass+cutout outside / water+clear", WATER_AND_CLEAR, false, true, true, true, REPLAY, REUSE_DISABLED, true, false),

                // Water + physical glass simultaneously
                Arguments.of("water+glass / all on", ALL_ON, true, true, false, false, REPLAY, MIXED_WATER_AND_GLASS, true, false),
                Arguments.of("water+glass+cutout visible / all on", ALL_ON, true, true, true, false, REPLAY, MIXED_WATER_AND_GLASS, true, false),
                Arguments.of("water+glass+cutout outside / all on", ALL_ON, true, true, true, true, REPLAY, MIXED_WATER_AND_GLASS, true, false),

                // Clear cutout glass only (no Pass 1 water/glass)
                Arguments.of("cutout only / all on", ALL_ON, false, false, true, false, REPLAY, NO_PASS1_OPTICS, true, false),
                Arguments.of("none / all on", ALL_ON, false, false, false, false, REPLAY, NO_PASS1_OPTICS, false, false)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("materialMatrix")
    void separatesWaterGlassAndClearCutoutsIndependently(String label, Flags flags,
            boolean water, boolean glass, boolean clearGlass, boolean cutoutsOutside,
            DepthSource expectedSource, FallbackReason expectedReason,
            boolean expectedClassifyAsGlass, boolean expectedOutside) {
        var decision = P0FOpticsDepthPolicy.decide(ownedPass(), flags,
                baseContext(water, glass, clearGlass), cutoutsOutside, DEPTH_TEX);
        assertEquals(expectedSource, decision.source(), label);
        assertEquals(expectedReason, decision.fallbackReason(), label);
        assertEquals(expectedClassifyAsGlass, decision.classifyAsGlass(), label);
        assertEquals(expectedOutside, decision.cutoutsOutside(), label);
        assertEquals(expectedSource != REPLAY, decision.reusesPassDepth(), label);
        assertEquals(expectedSource != REPLAY ? DEPTH_TEX : 0, decision.capturedDepth(), label);
    }

    @Test
    void rejectsUnknownMaterialUnresolvedDistantUnderwaterAndInvalidationSeparately() {
        var pass = ownedPass();
        assertEquals(NON_CELERITAS, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(false, false, false, false, true, true, true, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(CAMERA_UNDERWATER, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, true, false, false, true, true, true, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(DISTANT_TERRAIN, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, true, false, true, true, true, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(DEFERRED_FAILED, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, true, true, true, true, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(PRIMARY_TERRAIN_UNCOVERED, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, false, false, true, true, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(NO_PREVIEW_DEPTH, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, false, true, false, true, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(NOT_DEPTH_ONLY, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, false, true, true, false, true, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(INCOMPLETE_COVERAGE, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, false, true, true, true, false, true, false, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(FALLBACK_GEOMETRY, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, false, true, true, true, true, true, false, false, true, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(UNRESOLVED_SECTIONS, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                new Context(true, false, false, false, true, true, true, true, true, false, false, false, true),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(NO_CAPTURED_PASS_DEPTH, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                baseContext(true, false, false), false, 0).fallbackReason());
        // Physical glass must also be rejected for all guards.
        assertEquals(FALLBACK_GEOMETRY, P0FOpticsDepthPolicy.decide(pass, GLASS_ONLY,
                new Context(true, false, false, false, true, true, true, true, false, true, false, true, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(CAMERA_UNDERWATER, P0FOpticsDepthPolicy.decide(pass, GLASS_ONLY,
                new Context(true, true, false, false, true, true, true, true, false, true, false, false, false),
                false, DEPTH_TEX).fallbackReason());
        assertEquals(DISTANT_TERRAIN, P0FOpticsDepthPolicy.decide(pass, GLASS_ONLY,
                new Context(true, false, true, false, true, true, true, true, false, true, false, false, false),
                false, DEPTH_TEX).fallbackReason());
    }

    @Test
    void extraPass1RevokesOwnershipWhileEmptyPassStateMachineRemainsOwned() {
        var pass = ownedPass();
        assertEquals(WATER, P0FOpticsDepthPolicy.decide(pass, WATER_ONLY,
                baseContext(true, false, false), false, DEPTH_TEX).source());

        // Second non-empty Pass 1 calls requireHost() and permanently vetoes the frame.
        pass.requireHost();
        var afterExtra = P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                baseContext(true, false, false), false, DEPTH_TEX);
        assertEquals(REPLAY, afterExtra.source());
        assertEquals(PASS_NOT_OWNED, afterExtra.fallbackReason());

        // After reset (next frame), ownership can be acquired again.
        pass.reset();
        assertEquals(PASS_NOT_OWNED, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                baseContext(true, false, false), false, DEPTH_TEX).fallbackReason());
        assertTrue(pass.begin());
        assertEquals(PASS_NOT_OWNED, P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                baseContext(true, false, false), false, DEPTH_TEX).fallbackReason());
        pass.finish(OWNED);
        assertEquals(GLASS, P0FOpticsDepthPolicy.decide(pass, GLASS_ONLY,
                baseContext(false, true, false), false, DEPTH_TEX).source());

        // Non-owned coverage results never allow reuse.
        for (TranslucentCoverage coverage : new TranslucentCoverage[] {HOST_MATERIAL, DISABLED, UNAVAILABLE}) {
            pass.reset();
            assertTrue(pass.begin());
            pass.finish(coverage);
            var decision = P0FOpticsDepthPolicy.decide(pass, ALL_ON,
                    baseContext(true, false, false), false, DEPTH_TEX);
            assertEquals(REPLAY, decision.source(), coverage.name());
            assertEquals(PASS_NOT_OWNED, decision.fallbackReason(), coverage.name());
        }
    }

    @Test
    void skipsClearCutoutFrustumScanWhenNoCapturedPassDepthOrPreconditionFails() {
        var pass = ownedPass();
        var frustumCalls = new AtomicInteger();

        // Missing captured Pass 1 depth short-circuits BEFORE evaluating outsideView.
        var noDepth = P0FOpticsDepthPolicy.decide(pass, ALL_ON, baseContext(true, false, true),
                () -> {
                    frustumCalls.incrementAndGet();
                    return true;
                },
                () -> 0);
        assertEquals(REPLAY, noDepth.source());
        assertEquals(NO_CAPTURED_PASS_DEPTH, noDepth.fallbackReason());
        assertEquals(0, frustumCalls.get(), "must not scan clear cutouts without captured Pass 1 depth");

        // Mixed water+glass short-circuits before both capturedPassDepth and outsideView.
        var mixed = P0FOpticsDepthPolicy.decide(pass, ALL_ON, baseContext(true, true, true),
                () -> { fail("mixed must not call outsideView"); return false; },
                () -> { fail("mixed must not call capturedPassDepth"); return DEPTH_TEX; });
        assertEquals(MIXED_WATER_AND_GLASS, mixed.fallbackReason());

        // Disabled material flag short-circuits before both suppliers.
        var disabledGlass = P0FOpticsDepthPolicy.decide(pass, WATER_ONLY, baseContext(false, true, true),
                () -> { fail("disabled glass must not call outsideView"); return false; },
                () -> { fail("disabled glass must not call capturedPassDepth"); return DEPTH_TEX; });
        assertEquals(REUSE_DISABLED, disabledGlass.fallbackReason());

        // With water-only enabled (clear glass split off) and valid depth, outsideView IS checked
        // because an out-of-view cutout allows pure water reuse.
        var waterOutside = P0FOpticsDepthPolicy.decide(pass, WATER_ONLY, baseContext(true, false, true),
                () -> {
                    frustumCalls.incrementAndGet();
                    return true;
                },
                () -> DEPTH_TEX);
        assertEquals(WATER, waterOutside.source());
        assertTrue(waterOutside.cutoutsOutside());
        assertFalse(waterOutside.classifyAsGlass());
        assertEquals(1, frustumCalls.get());
    }

    @Test
    void reentrySequenceNeverCarriesStaleCutoutsOutsideFlagAcrossFrames() {
        var pass = ownedPass();
        // Outside -> grazing -> enter -> exit -> re-enter for both glass and water.
        boolean[] outsideSequence = {true, false, false, true, false};

        DepthSource[] expectedGlass = {GLASS, REPLAY, REPLAY, GLASS, REPLAY};
        FallbackReason[] expectedGlassReasons = {
                NONE, GLASS_WITH_VISIBLE_CLEAR_GLASS, GLASS_WITH_VISIBLE_CLEAR_GLASS, NONE, GLASS_WITH_VISIBLE_CLEAR_GLASS
        };
        for (int frame = 0; frame < outsideSequence.length; frame++) {
            var d = P0FOpticsDepthPolicy.decide(pass, GLASS_ONLY,
                    baseContext(false, true, true), outsideSequence[frame], DEPTH_TEX + frame);
            assertEquals(expectedGlass[frame], d.source(), "glass frame " + frame);
            assertEquals(expectedGlassReasons[frame], d.fallbackReason(), "glass reason " + frame);
            assertTrue(d.classifyAsGlass(), "glass class frame " + frame);
            assertEquals(outsideSequence[frame] && expectedGlass[frame] != REPLAY, d.cutoutsOutside());
        }

        DepthSource[] expectedWater = {WATER, WATER_WITH_CLEAR_GLASS, WATER_WITH_CLEAR_GLASS, WATER, WATER_WITH_CLEAR_GLASS};
        boolean[] expectedWaterClass = {false, true, true, false, true};
        for (int frame = 0; frame < outsideSequence.length; frame++) {
            var d = P0FOpticsDepthPolicy.decide(pass, WATER_AND_CLEAR,
                    baseContext(true, false, true), outsideSequence[frame], DEPTH_TEX + frame);
            assertEquals(expectedWater[frame], d.source(), "water frame " + frame);
            assertEquals(NONE, d.fallbackReason(), "water reason " + frame);
            assertEquals(expectedWaterClass[frame], d.classifyAsGlass(), "water class frame " + frame);
            assertEquals(outsideSequence[frame], d.cutoutsOutside());
        }

        // Same sequence with water-only (reuseWaterWithClearGlass=false) falls back cleanly on re-entry.
        DepthSource[] expectedWaterOnly = {WATER, REPLAY, REPLAY, WATER, REPLAY};
        FallbackReason[] expectedWaterOnlyReasons = {
                NONE, WATER_WITH_CLEAR_GLASS_DISABLED, WATER_WITH_CLEAR_GLASS_DISABLED, NONE, WATER_WITH_CLEAR_GLASS_DISABLED
        };
        for (int frame = 0; frame < outsideSequence.length; frame++) {
            var d = P0FOpticsDepthPolicy.decide(pass, WATER_ONLY,
                    baseContext(true, false, true), outsideSequence[frame], DEPTH_TEX + frame);
            assertEquals(expectedWaterOnly[frame], d.source(), "water-only frame " + frame);
            assertEquals(expectedWaterOnlyReasons[frame], d.fallbackReason(), "water-only reason " + frame);
        }
    }
}
