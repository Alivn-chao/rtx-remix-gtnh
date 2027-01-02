package com.nvidia.rtxremix.gtnh.client;

import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Pure decision policy for reusing a verified same-frame Pass 1 depth attachment
 * instead of replaying translucent terrain geometry into {@link GeometryDepthMask}.
 *
 * <p>Every non-reuse outcome carries an explicit {@link FallbackReason} so callers,
 * diagnostics, and tests never guess why a frame fell back to geometry replay.
 */
final class P0FOpticsDepthPolicy {
    enum FallbackReason {
        NONE,
        REUSE_DISABLED,
        WATER_WITH_CLEAR_GLASS_DISABLED,
        NON_CELERITAS,
        CAMERA_UNDERWATER,
        DISTANT_TERRAIN,
        DEFERRED_FAILED,
        PRIMARY_TERRAIN_UNCOVERED,
        NO_PREVIEW_DEPTH,
        PASS_NOT_OWNED,
        NOT_DEPTH_ONLY,
        INCOMPLETE_COVERAGE,
        FALLBACK_GEOMETRY,
        UNRESOLVED_SECTIONS,
        NO_PASS1_OPTICS,
        MIXED_WATER_AND_GLASS,
        GLASS_WITH_VISIBLE_CLEAR_GLASS,
        NO_CAPTURED_PASS_DEPTH,
        CLEAR_GLASS_MASK_FAILED
    }

    record Flags(boolean reuseWater, boolean reuseWaterWithClearGlass, boolean reuseGlass) {
        boolean effectiveWaterWithClearGlass() {
            return reuseWater && reuseWaterWithClearGlass;
        }
    }

    record Context(
            boolean celeritas,
            boolean cameraUnderwater,
            boolean distantTerrain,
            boolean deferredFailed,
            boolean primaryTerrainCovered,
            boolean hasPreviewDepth,
            boolean depthOnly,
            boolean completeCoverage,
            boolean waterDrawn,
            boolean glassDrawn,
            boolean hasClearGlass,
            boolean hasFallback,
            boolean hasUnresolved) {
        boolean baseGlass() {
            return hasClearGlass || glassDrawn;
        }
    }

    record Decision(
            DeferredTranslucentPass.DepthSource source,
            FallbackReason fallbackReason,
            boolean cutoutsOutside,
            boolean classifyAsGlass,
            int capturedDepth) {
        boolean reusesPassDepth() {
            return source != DeferredTranslucentPass.DepthSource.REPLAY && capturedDepth != 0;
        }

        static Decision replay(FallbackReason reason, boolean baseGlass) {
            return new Decision(DeferredTranslucentPass.DepthSource.REPLAY, reason, false, baseGlass, 0);
        }
    }

    private P0FOpticsDepthPolicy() {}

    static Decision decide(DeferredTranslucentPass pass, Flags flags, Context ctx,
            boolean cutoutsOutside, int capturedDepth) {
        return decide(pass, flags, ctx, () -> cutoutsOutside, () -> capturedDepth);
    }

    static Decision decide(DeferredTranslucentPass pass, Flags flags, Context ctx,
            BooleanSupplier clearCutoutsOutsideView, IntSupplier capturedPassDepth) {
        boolean baseGlass = ctx.baseGlass();
        if (!flags.reuseWater() && !flags.reuseGlass()) {
            return Decision.replay(FallbackReason.REUSE_DISABLED, baseGlass);
        }
        if (!ctx.celeritas()) return Decision.replay(FallbackReason.NON_CELERITAS, baseGlass);
        if (ctx.cameraUnderwater()) return Decision.replay(FallbackReason.CAMERA_UNDERWATER, baseGlass);
        if (ctx.distantTerrain()) return Decision.replay(FallbackReason.DISTANT_TERRAIN, baseGlass);
        if (ctx.deferredFailed()) return Decision.replay(FallbackReason.DEFERRED_FAILED, baseGlass);
        if (!ctx.primaryTerrainCovered()) return Decision.replay(FallbackReason.PRIMARY_TERRAIN_UNCOVERED, baseGlass);
        if (!ctx.hasPreviewDepth()) return Decision.replay(FallbackReason.NO_PREVIEW_DEPTH, baseGlass);
        if (!pass.isOwned()) return Decision.replay(FallbackReason.PASS_NOT_OWNED, baseGlass);
        if (!ctx.depthOnly()) return Decision.replay(FallbackReason.NOT_DEPTH_ONLY, baseGlass);
        if (!ctx.completeCoverage()) return Decision.replay(FallbackReason.INCOMPLETE_COVERAGE, baseGlass);
        if (ctx.hasFallback()) return Decision.replay(FallbackReason.FALLBACK_GEOMETRY, baseGlass);
        if (ctx.hasUnresolved()) return Decision.replay(FallbackReason.UNRESOLVED_SECTIONS, baseGlass);
        if (!ctx.waterDrawn() && !ctx.glassDrawn()) {
            return Decision.replay(FallbackReason.NO_PASS1_OPTICS, baseGlass);
        }
        if (ctx.waterDrawn() && ctx.glassDrawn()) {
            return Decision.replay(FallbackReason.MIXED_WATER_AND_GLASS, baseGlass);
        }
        boolean materialFlagEnabled = ctx.waterDrawn() ? flags.reuseWater() : flags.reuseGlass();
        if (!materialFlagEnabled) {
            return Decision.replay(FallbackReason.REUSE_DISABLED, baseGlass);
        }

        // Check cheap same-frame depth availability before evaluating clear-cutout frustum
        // exclusion, which may lazily allocate GeometryDepthMask and scan every cutout section.
        int captured = capturedPassDepth.getAsInt();
        if (captured == 0) {
            return Decision.replay(FallbackReason.NO_CAPTURED_PASS_DEPTH, baseGlass);
        }

        // Only clear cutouts are external to Pass 1. Evaluate frustum exclusion per frame
        // only after Pass 1 ownership, homogeneity, matching flags, and depth capture are verified.
        boolean cutoutsOutside = ctx.hasClearGlass() && clearCutoutsOutsideView.getAsBoolean();
        var source = pass.depthSource(ctx.depthOnly(), ctx.completeCoverage(),
                ctx.waterDrawn(), ctx.glassDrawn(), ctx.hasClearGlass() && !cutoutsOutside,
                ctx.hasFallback(), ctx.hasUnresolved());
        if (source == DeferredTranslucentPass.DepthSource.REPLAY) {
            // Single depth delta cannot classify Pass 1 glass alongside visible Pass 0 clear cutouts,
            // and water-only WATER_CLEAR_FRONT must never be applied to physical glass.
            return Decision.replay(FallbackReason.GLASS_WITH_VISIBLE_CLEAR_GLASS, baseGlass);
        }
        if (source == DeferredTranslucentPass.DepthSource.WATER_WITH_CLEAR_GLASS
                && !flags.effectiveWaterWithClearGlass()) {
            return Decision.replay(FallbackReason.WATER_WITH_CLEAR_GLASS_DISABLED, baseGlass);
        }
        boolean enabled = switch (source) {
            case WATER -> flags.reuseWater();
            case GLASS -> flags.reuseGlass();
            case WATER_WITH_CLEAR_GLASS -> flags.effectiveWaterWithClearGlass();
            case REPLAY -> false;
        };
        if (!enabled) {
            return Decision.replay(FallbackReason.REUSE_DISABLED, baseGlass);
        }
        // A homogeneous depth texture has no surface IDs. Classify it by the submitted
        // Pass 1 material, never by an out-of-view Pass 0 clear cutout.
        boolean classifyAsGlass = cutoutsOutside ? ctx.glassDrawn() : baseGlass;
        return new Decision(source, FallbackReason.NONE, cutoutsOutside, classifyAsGlass, captured);
    }
}
