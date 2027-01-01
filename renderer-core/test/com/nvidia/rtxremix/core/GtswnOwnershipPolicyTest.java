/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.BatchPlan;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.HostDecision;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.RejectReason;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class GtswnOwnershipPolicyTest {

    @Test
    void nodeLimitBoundary128AcceptedAnd129FallsBackWithoutPoisoningQuantum() {
        BatchPlan atLimit = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                128, 0, 24, 100,
                true, true, true, 50);
        assertTrue(atLimit.linkEligible());
        assertEquals(RejectReason.NONE, atLimit.linkReason());
        assertEquals(100, atLimit.linkCubeBudgetUsed());
        assertTrue(atLimit.quantumEligible());
        assertEquals(50, atLimit.quantumCubeBudgetUsed());

        BatchPlan overLimit = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                129, 0, 4, 400,
                true, true, true, 500);
        assertFalse(overLimit.linkEligible());
        assertEquals(RejectReason.NODE_LIMIT_EXCEEDED, overLimit.linkReason());
        // Rejected link batch releases all cube slots so quantum particles retain the full 512 budget.
        assertEquals(0, overLimit.linkCubeBudgetUsed());
        assertTrue(overLimit.quantumEligible());
        assertEquals(RejectReason.NONE, overLimit.quantumReason());
        assertEquals(500, overLimit.quantumCubeBudgetUsed());
    }

    @Test
    void variantLimitBoundary24AcceptedAnd25Rejected() {
        BatchPlan at24 = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                24, 20, 4, 0,
                true, true, true, 16);
        assertTrue(at24.linkEligible());
        assertEquals(RejectReason.NONE, at24.linkReason());

        // Cached 24 variants with 0 new variants needed still fits.
        BatchPlan cached24Reuse = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                12, 24, 0, 0,
                true, true, true, 16);
        assertTrue(cached24Reuse.linkEligible());

        // Cached 24 variants needing a 25th variant falls back cleanly.
        BatchPlan at25 = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                25, 24, 1, 200,
                true, true, true, 512);
        assertFalse(at25.linkEligible());
        assertEquals(RejectReason.VARIANT_LIMIT_EXCEEDED, at25.linkReason());
        assertEquals(0, at25.linkCubeBudgetUsed());
        assertTrue(at25.quantumEligible());
    }

    @Test
    void sharedCubeBudget512AcceptedAnd513FallsBackPerBatch() {
        // Exact 512 shared budget across link (300) + quantum (212) -> both owned.
        BatchPlan exactShared = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                10, 2, 0, 300,
                true, true, true, 212);
        assertTrue(exactShared.linkEligible());
        assertTrue(exactShared.quantumEligible());
        assertEquals(300, exactShared.linkCubeBudgetUsed());
        assertEquals(212, exactShared.quantumCubeBudgetUsed());

        // 300 link + 213 quantum = 513 -> link stays owned, quantum falls back completely.
        BatchPlan quantumOverflow = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                10, 2, 0, 300,
                true, true, true, 213);
        assertTrue(quantumOverflow.linkEligible());
        assertEquals(300, quantumOverflow.linkCubeBudgetUsed());
        assertFalse(quantumOverflow.quantumEligible());
        assertEquals(RejectReason.CUBE_BUDGET_EXCEEDED, quantumOverflow.quantumReason());
        assertEquals(0, quantumOverflow.quantumCubeBudgetUsed());

        // 513 link + 10 quantum -> link falls back completely, quantum keeps full 512 budget.
        BatchPlan linkOverflow = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                10, 2, 0, 513,
                true, true, true, 10);
        assertFalse(linkOverflow.linkEligible());
        assertEquals(RejectReason.CUBE_BUDGET_EXCEEDED, linkOverflow.linkReason());
        assertEquals(0, linkOverflow.linkCubeBudgetUsed());
        assertTrue(linkOverflow.quantumEligible());
        assertEquals(10, linkOverflow.quantumCubeBudgetUsed());

        // 0 link + 513 quantum -> link owned, quantum falls back completely.
        BatchPlan quantumSoloOverflow = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                4, 1, 0, 0,
                true, true, true, 513);
        assertTrue(quantumSoloOverflow.linkEligible());
        assertFalse(quantumSoloOverflow.quantumEligible());
        assertEquals(RejectReason.CUBE_BUDGET_EXCEEDED, quantumSoloOverflow.quantumReason());
    }

    @Test
    void lightingBudgetsAndNonHighParticleOnlyModeDoNotTriggerFalseFallback() {
        // 80 visible nodes exceeds MAX_NODE_LIGHTS (24), but stays within MAX_VISIBLE_NODES (128).
        BatchPlan exceedsLightsOnly = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                80, 0, 8, 64,
                true, true, true, 64);
        assertTrue(exceedsLightsOnly.linkEligible());
        assertTrue(exceedsLightsOnly.quantumEligible());

        // In "old"/"oldplus" (highMode=false), host renders only link particles (not hex panels),
        // so >128 link nodes only compete for the 24-light budget and do not reject particle ownership.
        BatchPlan nonHighMode = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, false,
                200, 24, 5, 128,
                true, true, true, 64);
        assertTrue(nonHighMode.linkEligible());
        assertTrue(nonHighMode.quantumEligible());
    }

    @Test
    void missingOptionalMixinOrWorldMismatchRejectsOnlyAffectedBatch() {
        BatchPlan linkMixinMissing = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, false, true, true, true,
                8, 0, 2, 100,
                true, true, true, 400);
        assertFalse(linkMixinMissing.linkEligible());
        assertEquals(RejectReason.MIXIN_NOT_APPLIED, linkMixinMissing.linkReason());
        assertTrue(linkMixinMissing.quantumEligible());

        BatchPlan quantumWorldMismatch = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                8, 0, 2, 100,
                true, true, false, 100);
        assertTrue(quantumWorldMismatch.linkEligible());
        assertFalse(quantumWorldMismatch.quantumEligible());
        assertEquals(RejectReason.WORLD_MISMATCH, quantumWorldMismatch.quantumReason());
    }

    @Test
    void hostSuppressionUsesSameFrameSubmissionOrSafeLateDeferralOnly() {
        // Early submit succeeded & composited -> suppress host.
        assertEquals(HostDecision.SUPPRESS_ALREADY_COMPOSITED,
                GtswnOwnershipPolicy.decideHostSuppression(false, false, true, true, true, false, false, false));

        // Early submit ran, but compositeOpaque failed -> keep host!
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY,
                GtswnOwnershipPolicy.decideHostSuppression(false, false, true, false, true, false, false, false));

        // Early submit composited, but this batch failed staging/limits -> keep host!
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY,
                GtswnOwnershipPolicy.decideHostSuppression(false, false, true, true, false, false, false, false));

        // Submit never executed (e.g. resource reload frame, no late capture) -> keep host!
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY,
                GtswnOwnershipPolicy.decideHostSuppression(false, false, false, false, false, false, false, false));

        // Host callback runs before late submit, late submit is proven safe & batch is staged -> defer with fallback.
        assertEquals(HostDecision.DEFER_HOST_UNTIL_LATE_SUBMIT,
                GtswnOwnershipPolicy.decideHostSuppression(false, false, false, false, false, true, true, true));

        // Host callback runs before late submit, but safety cannot be proven (e.g. cold start / reload) -> run host now.
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY,
                GtswnOwnershipPolicy.decideHostSuppression(false, false, false, false, false, true, false, true));

        // Replaying deferred fallback always runs host immediately.
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY,
                GtswnOwnershipPolicy.decideHostSuppression(true, false, true, true, true, true, true, true));
    }

    @Test
    void deferredHostReplayRequiresUncompositedBatchAndIntactWorldDepthState() {
        // Already composited with batch submitted -> no replay.
        assertFalse(GtswnOwnershipPolicy.canSafelyReplayDeferredHost(true, true, true, false, true, true));
        // Final submit failed before hand cleared depth and world/matrices match -> safe same-frame replay!
        assertTrue(GtswnOwnershipPolicy.canSafelyReplayDeferredHost(true, false, false, false, true, true));
        // Composite succeeded, but this batch was dropped (e.g. mixin/world invalidated) before hand cleared depth -> replay!
        assertTrue(GtswnOwnershipPolicy.canSafelyReplayDeferredHost(true, true, false, false, true, true));
        // Hand already cleared depth -> unsafe to draw un-occluded overlay over hand.
        assertFalse(GtswnOwnershipPolicy.canSafelyReplayDeferredHost(true, false, false, true, true, true));
        // World changed or matrices drifted -> unsafe to replay.
        assertFalse(GtswnOwnershipPolicy.canSafelyReplayDeferredHost(true, false, false, false, false, true));
        assertFalse(GtswnOwnershipPolicy.canSafelyReplayDeferredHost(true, false, false, false, true, false));
    }
}
