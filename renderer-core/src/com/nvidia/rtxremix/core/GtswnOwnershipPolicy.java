/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

/**
 * Pure-Java ownership, budget, and same-frame host suppression policy for native RTX
 * coverage of GT-Simple-Wireless-Network ({@code gtswn}).
 *
 * <p>Link-node visuals (hex panels, relief walls, and link particles rendered by
 * {@code LinkNodeVisualHandler.render}) and quantum voxel particles (rendered by
 * {@code QuantumVoxelParticleHandler.render}) are evaluated independently as all-or-nothing
 * geometry batches. Analytic light budgets ({@link #MAX_NODE_LIGHTS},
 * {@link #MAX_QUANTUM_LIGHTS}) are deliberately excluded from geometry completeness checks.</p>
 */
public final class GtswnOwnershipPolicy {
    public static final int MAX_VISIBLE_NODES = 128;
    public static final int MAX_NODE_LIGHTS = 24;
    public static final int MAX_QUANTUM_LIGHTS = 12;
    public static final int MAX_CUBES = 512;
    public static final int MAX_VARIANTS = 24;

    public enum BatchKind {
        LINK_NODES,
        QUANTUM_PARTICLES
    }

    public enum RejectReason {
        NONE,
        DISABLED_OR_FAILED,
        BRIDGE_UNAVAILABLE,
        MIXIN_NOT_APPLIED,
        WORLD_MISMATCH,
        EFFECTS_DISABLED,
        NODE_LIMIT_EXCEEDED,
        VARIANT_LIMIT_EXCEEDED,
        CUBE_BUDGET_EXCEEDED,
        TEXTURE_UPDATE_FAILED,
        MESH_UPLOAD_FAILED,
        FRAME_NOT_SUBMITTED,
        LATE_FALLBACK_UNSAFE
    }

    public enum HostDecision {
        /** Let the host handler draw immediately; native geometry for this batch must stay off. */
        RUN_HOST_IMMEDIATELY,
        /**
         * Early Pass 0 submitted this batch into the RTX frame behind a GPU occlusion query that may
         * still evaluate to zero (discard). Wrap the host draw in the same inverted conditional render
         * query so the GPU skips host drawing iff Pass 0 actually wrote samples.
         */
        RUN_HOST_UNDER_PASS0_FALLBACK,
        /** RTX already submitted and synchronously composited this batch earlier in the same frame. */
        SUPPRESS_ALREADY_COMPOSITED,
        /**
         * Host callback runs before final late submit and a full same-frame recovery path is proven
         * guaranteed across every failure exit without corrupting host world depth.
         */
        DEFER_HOST_UNTIL_LATE_SUBMIT
    }

    public record BatchPlan(
            boolean linkEligible,
            RejectReason linkReason,
            int linkCubeBudgetUsed,
            boolean quantumEligible,
            RejectReason quantumReason,
            int quantumCubeBudgetUsed) {}

    private GtswnOwnershipPolicy() {}

    /**
     * Evaluates whether the link-node batch and the quantum-particle batch can each be
     * completely owned in RTX without silently truncating nodes, variants, or shared cube slots.
     *
     * <p>When the link batch is rejected for any reason (including node, variant, or cube
     * limits, or a missing optional mixin), it consumes zero cube slots so the quantum batch
     * keeps the full {@link #MAX_CUBES} budget independently.</p>
     */
    public static BatchPlan planBatches(
            boolean enabled,
            boolean passFailed,
            boolean linkBridgeReady,
            boolean linkMixinVerified,
            boolean linkWorldMatches,
            boolean linkUsesEffects,
            boolean linkHighMode,
            int linkNodeCount,
            int cachedVariantCount,
            int newVariantsNeeded,
            int linkCubeCount,
            boolean quantumBridgeReady,
            boolean quantumMixinVerified,
            boolean quantumWorldMatches,
            int quantumCubeCount) {
        RejectReason linkReason = evaluateLinkBatch(enabled, passFailed, linkBridgeReady, linkMixinVerified,
                linkWorldMatches, linkUsesEffects, linkHighMode, linkNodeCount,
                cachedVariantCount, newVariantsNeeded, linkCubeCount);
        boolean linkEligible = linkReason == RejectReason.NONE;
        int linkUsedCubes = linkEligible ? Math.max(0, linkCubeCount) : 0;

        int remainingCubes = Math.max(0, MAX_CUBES - linkUsedCubes);
        RejectReason quantumReason = evaluateQuantumBatch(enabled, passFailed, quantumBridgeReady,
                quantumMixinVerified, quantumWorldMatches, quantumCubeCount, remainingCubes);
        boolean quantumEligible = quantumReason == RejectReason.NONE;
        int quantumUsedCubes = quantumEligible ? Math.max(0, quantumCubeCount) : 0;

        return new BatchPlan(linkEligible, linkReason, linkUsedCubes,
                quantumEligible, quantumReason, quantumUsedCubes);
    }

    private static RejectReason evaluateLinkBatch(
            boolean enabled,
            boolean passFailed,
            boolean bridgeReady,
            boolean mixinVerified,
            boolean worldMatches,
            boolean usesEffects,
            boolean highMode,
            int nodeCount,
            int cachedVariantCount,
            int newVariantsNeeded,
            int cubeCount) {
        if (!enabled || passFailed) return RejectReason.DISABLED_OR_FAILED;
        if (!bridgeReady) return RejectReason.BRIDGE_UNAVAILABLE;
        if (!mixinVerified) return RejectReason.MIXIN_NOT_APPLIED;
        if (!worldMatches) return RejectReason.WORLD_MISMATCH;
        if (!usesEffects) return RejectReason.EFFECTS_DISABLED;
        if (highMode && nodeCount > MAX_VISIBLE_NODES) return RejectReason.NODE_LIMIT_EXCEEDED;
        if (highMode && nodeCount > 0 && (cachedVariantCount + Math.max(0, newVariantsNeeded)) > MAX_VARIANTS) {
            return RejectReason.VARIANT_LIMIT_EXCEEDED;
        }
        if (cubeCount > MAX_CUBES) return RejectReason.CUBE_BUDGET_EXCEEDED;
        return RejectReason.NONE;
    }

    private static RejectReason evaluateQuantumBatch(
            boolean enabled,
            boolean passFailed,
            boolean bridgeReady,
            boolean mixinVerified,
            boolean worldMatches,
            int cubeCount,
            int remainingCubeBudget) {
        if (!enabled || passFailed) return RejectReason.DISABLED_OR_FAILED;
        if (!bridgeReady) return RejectReason.BRIDGE_UNAVAILABLE;
        if (!mixinVerified) return RejectReason.MIXIN_NOT_APPLIED;
        if (!worldMatches) return RejectReason.WORLD_MISMATCH;
        if (cubeCount > remainingCubeBudget) return RejectReason.CUBE_BUDGET_EXCEEDED;
        return RejectReason.NONE;
    }

    /**
     * Returns whether an optional mixin is currently verified to intercept its host callback.
     * Once a runtime miss has been detected ({@code runtimeMissing == true}), neither historical
     * observations nor reflection checks may re-enable native ownership; the batch must wait until
     * the mixin callback actually intercepts a frame again.
     */
    public static boolean isMixinVerified(
            boolean runtimeMissing,
            boolean observedEver,
            boolean installedByReflection) {
        if (runtimeMissing) {
            return false;
        }
        return observedEver || installedByReflection;
    }

    /**
     * Decides how the host {@code RenderWorldLastEvent} callback should be handled for a single
     * batch based exclusively on the current frame's submission, Pass 0 query, and recovery state.
     */
    public static HostDecision decideHostSuppression(
            boolean replayingFallback,
            boolean captureOnlyActive,
            boolean submittedThisFrame,
            boolean pass0CandidateThisFrame,
            boolean compositedThisFrame,
            boolean batchSubmittedThisFrame,
            boolean hasLateOpaqueCapture,
            boolean lateRecoveryGuaranteed,
            boolean batchStagedThisFrame) {
        if (replayingFallback || captureOnlyActive) {
            return HostDecision.RUN_HOST_IMMEDIATELY;
        }
        if (submittedThisFrame) {
            if (!batchSubmittedThisFrame) {
                return HostDecision.RUN_HOST_IMMEDIATELY;
            }
            if (pass0CandidateThisFrame) {
                return HostDecision.RUN_HOST_UNDER_PASS0_FALLBACK;
            }
            return compositedThisFrame
                    ? HostDecision.SUPPRESS_ALREADY_COMPOSITED
                    : HostDecision.RUN_HOST_IMMEDIATELY;
        }
        return hasLateOpaqueCapture && lateRecoveryGuaranteed && batchStagedThisFrame
                ? HostDecision.DEFER_HOST_UNTIL_LATE_SUBMIT
                : HostDecision.RUN_HOST_IMMEDIATELY;
    }

    /**
     * Verifies whether a deferred host draw can be safely replayed later in the same frame when
     * final submission failed or never composited.
     */
    public static boolean canSafelyReplayDeferredHost(
            boolean frameCompleted,
            boolean compositedThisFrame,
            boolean batchSubmittedThisFrame,
            boolean handDepthCleared,
            boolean worldStillMatches,
            boolean targetAndMatricesMatch) {
        if (!frameCompleted || (compositedThisFrame && batchSubmittedThisFrame)) {
            return false;
        }
        return !handDepthCleared && worldStillMatches && targetAndMatricesMatch;
    }
}
