/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.BatchKind;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.HostDecision;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.RejectReason;
import com.nvidia.rtxremix.core.RemixMeshStore.Instance;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Atomic per-batch instance submission, rollback, optional-mixin tracking, and host-callback
 * dispatch for GTSWN native RTX coverage.
 *
 * <p>Uses {@link RemixMeshStore.Instance#showDoubleSided} ({@code sceneInstanceAdd} /
 * {@code sceneInstanceRemove}) so a multi-draw batch that fails mid-commit can genuinely remove
 * its already-added native instances before {@code api.submit()} and retire submitted meshes
 * without calling {@link Mesh#discard()} on published meshes or swallowing rollback errors.</p>
 */
public final class GtswnBatchCommitter {

    /** Maximum automatic per-frame cleanup retries after an instance/mesh teardown failure. */
    public static final int MAX_AUTO_CLEANUP_RETRIES = 3;

    public record StagedDraw(Mesh mesh, long blendPtr, int quadCount, boolean cached) {
        public StagedDraw(Mesh mesh, long blendPtr, int quadCount) {
            this(mesh, blendPtr, quadCount, false);
        }
    }

    /** Raised when a mid-batch rollback or active-instance retirement fails to clear native state. */
    public static final class PartialRollbackException extends RuntimeException {
        public PartialRollbackException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Tracks unremoved native instances and failed mesh disposals across frames with bounded
     * automatic retries while keeping strong references for explicit lifecycle cleanup
     * ({@code clearWorld}, {@code releaseTextures}, {@code close}).
     */
    public static final class CleanupGuard {
        private final int maxAutoRetries;
        private boolean unremovedInstancesPending;
        private boolean cleanupRetryPending;
        private int autoRetryCount;
        private boolean retriesExhaustedLogged;

        public CleanupGuard() {
            this(MAX_AUTO_CLEANUP_RETRIES);
        }

        public CleanupGuard(int maxAutoRetries) {
            if (maxAutoRetries < 0) {
                throw new IllegalArgumentException("maxAutoRetries must be >= 0");
            }
            this.maxAutoRetries = maxAutoRetries;
        }

        /**
         * Returns {@code true} while at least one native GTSWN {@link Instance} failed removal
         * and may still be live in the RTX scene; callers must not submit/composite native frames
         * as a clean host fallback until this returns {@code false}.
         */
        public boolean hasUnremovedInstances() {
            return unremovedInstancesPending;
        }

        public boolean isCleanupRetryPending() {
            return cleanupRetryPending;
        }

        public int autoRetryCount() {
            return autoRetryCount;
        }

        public boolean isAutoRetryExhausted() {
            return cleanupRetryPending && autoRetryCount >= maxAutoRetries;
        }

        public boolean shouldLogExhausted() {
            if (!isAutoRetryExhausted() || retriesExhaustedLogged) return false;
            retriesExhaustedLogged = true;
            return true;
        }

        /** Records a rollback or retirement failure from the current frame. */
        public void recordFailure(
                List<Instance> activeInstances,
                List<Mesh> activeMeshes,
                List<StagedDraw> stagedLink,
                List<StagedDraw> stagedQuantum) {
            if (!activeInstances.isEmpty()) {
                unremovedInstancesPending = true;
            }
            cleanupRetryPending = unremovedInstancesPending
                    || (activeInstances.isEmpty() && !activeMeshes.isEmpty())
                    || !stagedLink.isEmpty()
                    || !stagedQuantum.isEmpty();
        }

        /** Records a failed discard of unpublished staged draws when no native instances are stranded. */
        public void recordStagedCleanupFailure() {
            cleanupRetryPending = true;
        }

        /**
         * Runs at the start of a frame: on a healthy frame discards any leftover unpublished staged
         * draws without touching healthy previous-frame instances; when a cleanup failure is pending,
         * executes at most one bounded retry up to {@code maxAutoRetries} frames.
         *
         * @return the cleanup failure if the attempt threw, or {@code null} when clean or skipped
         *         because automatic retries are exhausted
         */
        public Throwable retryAtFrameBoundary(
                List<Instance> activeInstances,
                List<Mesh> activeMeshes,
                List<StagedDraw> stagedLink,
                List<StagedDraw> stagedQuantum) {
            if (!unremovedInstancesPending && !cleanupRetryPending) {
                Throwable failure = null;
                failure = discardStagedCollecting(stagedLink, failure);
                failure = discardStagedCollecting(stagedQuantum, failure);
                if (failure != null) {
                    cleanupRetryPending = !stagedLink.isEmpty() || !stagedQuantum.isEmpty();
                }
                return failure;
            }
            if (autoRetryCount >= maxAutoRetries) {
                return null;
            }
            autoRetryCount++;
            Throwable failure = null;
            if (unremovedInstancesPending || (activeInstances.isEmpty() && !activeMeshes.isEmpty())) {
                try {
                    retireActive(activeInstances, activeMeshes);
                } catch (RuntimeException | LinkageError error) {
                    failure = combineFailure(failure, error);
                }
            }
            failure = discardStagedCollecting(stagedLink, failure);
            failure = discardStagedCollecting(stagedQuantum, failure);
            if (activeInstances.isEmpty()) {
                unremovedInstancesPending = false;
            }
            boolean pendingMeshes = activeInstances.isEmpty() && !activeMeshes.isEmpty();
            boolean pendingStaged = !stagedLink.isEmpty() || !stagedQuantum.isEmpty();
            cleanupRetryPending = unremovedInstancesPending || pendingMeshes || pendingStaged;
            if (!cleanupRetryPending && failure == null) {
                autoRetryCount = 0;
                retriesExhaustedLogged = false;
            }
            return failure;
        }

        /**
         * Explicit lifecycle teardown ({@code clearWorld}, {@code releaseTextures}, {@code close}):
         * always attempts to release remaining tracked instances, meshes, and staged draws even if
         * per-frame automatic retries were exhausted, updating state and rethrowing any failure.
         */
        public void cleanupExplicitly(
                List<Instance> activeInstances,
                List<Mesh> activeMeshes,
                List<StagedDraw> stagedLink,
                List<StagedDraw> stagedQuantum) {
            Throwable failure = null;
            try {
                retireActive(activeInstances, activeMeshes);
            } catch (RuntimeException | LinkageError error) {
                failure = combineFailure(failure, error);
            }
            failure = discardStagedCollecting(stagedLink, failure);
            failure = discardStagedCollecting(stagedQuantum, failure);
            unremovedInstancesPending = !activeInstances.isEmpty();
            cleanupRetryPending = unremovedInstancesPending
                    || !activeMeshes.isEmpty()
                    || !stagedLink.isEmpty()
                    || !stagedQuantum.isEmpty();
            if (!cleanupRetryPending) {
                autoRetryCount = 0;
                retriesExhaustedLogged = false;
            }
            rethrow(failure);
        }
    }

    @FunctionalInterface
    public interface Pass0FallbackRunner {
        /**
         * Wraps {@code hostDraw} in the active Pass 0 inverted conditional render query.
         * Returns {@code true} if the conditional draw executed on the matching Pass 0 target,
         * or {@code false} if the target/attachment no longer matches and caller must fall back.
         */
        boolean runConditional(Runnable hostDraw);
    }

    public record PublishOutcome(
            int totalQuads,
            boolean linkSubmitted,
            RejectReason linkReason,
            boolean quantumSubmitted,
            RejectReason quantumReason,
            boolean lightsSucceeded) {}

    /** Tracks session- and frame-level optional mixin verification per GTSWN batch. */
    public static final class MixinTracker {
        private boolean linkObservedEver;
        private boolean quantumObservedEver;
        private boolean linkObservedThisFrame;
        private boolean quantumObservedThisFrame;
        private boolean linkRuntimeMissing;
        private boolean quantumRuntimeMissing;

        public void beginFrame() {
            linkObservedThisFrame = false;
            quantumObservedThisFrame = false;
        }

        public void markObserved(BatchKind kind) {
            if (kind == BatchKind.LINK_NODES) {
                linkObservedThisFrame = true;
                linkObservedEver = true;
                linkRuntimeMissing = false;
            } else {
                quantumObservedThisFrame = true;
                quantumObservedEver = true;
                quantumRuntimeMissing = false;
            }
        }

        public void markRuntimeMissing(BatchKind kind) {
            if (kind == BatchKind.LINK_NODES) {
                linkRuntimeMissing = true;
            } else {
                quantumRuntimeMissing = true;
            }
        }

        public boolean isObservedThisFrame(BatchKind kind) {
            return kind == BatchKind.LINK_NODES ? linkObservedThisFrame : quantumObservedThisFrame;
        }

        public boolean isRuntimeMissing(BatchKind kind) {
            return kind == BatchKind.LINK_NODES ? linkRuntimeMissing : quantumRuntimeMissing;
        }

        public boolean isVerified(BatchKind kind, boolean installedByReflection) {
            if (kind == BatchKind.LINK_NODES) {
                return GtswnOwnershipPolicy.isMixinVerified(
                        linkRuntimeMissing, linkObservedEver, installedByReflection);
            }
            return GtswnOwnershipPolicy.isMixinVerified(
                    quantumRuntimeMissing, quantumObservedEver, installedByReflection);
        }

        /**
         * Updates runtime-missing flags at the end of a completed frame where {@code RenderWorldLastEvent}
         * ran. Returns a bitmask of newly detected missing mixins: bit 0 = LINK_NODES, bit 1 = QUANTUM_PARTICLES.
         */
        public int endFrame(
                boolean completed,
                boolean frameSubmitted,
                boolean renderLastReached,
                boolean linkSubmitted,
                boolean linkWorldActive,
                boolean quantumSubmitted,
                boolean quantumWorldActive) {
            if (!completed || !frameSubmitted || !renderLastReached) {
                return 0;
            }
            int newlyMissing = 0;
            if (linkSubmitted && linkWorldActive && !linkObservedThisFrame) {
                if (!linkRuntimeMissing) newlyMissing |= 1;
                linkRuntimeMissing = true;
            }
            if (quantumSubmitted && quantumWorldActive && !quantumObservedThisFrame) {
                if (!quantumRuntimeMissing) newlyMissing |= 2;
                quantumRuntimeMissing = true;
            }
            return newlyMissing;
        }
    }

    private GtswnBatchCommitter() {}

    /**
     * Commits all staged draws of a single batch as removable scene instances. If any draw fails,
     * every instance added earlier in the same batch is removed before returning, submitted meshes
     * are retired (never discarded), and unpublished meshes are discarded. If rollback itself fails,
     * unremoved instances/meshes remain tracked in {@code activeInstances}/{@code activeMeshes} for
     * later cleanup and {@link PartialRollbackException} is thrown rather than swallowed.
     */
    public static int commitBatch(
            RemixMeshStore store,
            List<StagedDraw> staged,
            Transform transform,
            int category,
            List<Instance> activeInstances,
            List<Mesh> activeMeshes) {
        if (staged.isEmpty()) {
            return 0;
        }
        var batchInstances = new ArrayList<Instance>(staged.size());
        int totalQuads = 0;
        try {
            for (int i = 0, n = staged.size(); i < n; i++) {
                StagedDraw draw = staged.get(i);
                var instance = store.newInstance();
                instance.showDoubleSided(draw.mesh(), transform, category, draw.blendPtr());
                batchInstances.add(instance);
                totalQuads += draw.quadCount();
            }
            activeInstances.addAll(batchInstances);
            // Every placement is removable. The cache owns its mesh until eviction, even on rollback.
            for (StagedDraw draw : staged) {
                if (!draw.cached()) activeMeshes.add(draw.mesh());
            }
            staged.clear();
            return totalQuads;
        } catch (RuntimeException | LinkageError failure) {
            Throwable rollbackError = null;
            for (int i = batchInstances.size() - 1; i >= 0; i--) {
                var instance = batchInstances.get(i);
                try {
                    instance.close();
                } catch (RuntimeException | LinkageError closeError) {
                    activeInstances.add(instance);
                    rollbackError = combineFailure(rollbackError, closeError);
                }
            }
            int submittedCount = batchInstances.size();
            int index = 0;
            Iterator<StagedDraw> stagedIt = staged.iterator();
            while (stagedIt.hasNext()) {
                StagedDraw draw = stagedIt.next();
                boolean wasSubmitted = index++ < submittedCount;
                if (draw.cached()) {
                    stagedIt.remove();
                    continue;
                }
                Mesh mesh = draw.mesh();
                try {
                    if (mesh.available()) {
                        if (wasSubmitted) {
                            mesh.retire();
                        } else {
                            mesh.discard();
                        }
                    }
                    stagedIt.remove();
                } catch (RuntimeException | LinkageError cleanupError) {
                    if (wasSubmitted) {
                        activeMeshes.add(mesh);
                        stagedIt.remove();
                    }
                    rollbackError = combineFailure(rollbackError, cleanupError);
                }
            }
            if (rollbackError != null) {
                if (rollbackError != failure) {
                    failure.addSuppressed(rollbackError);
                }
                throw new PartialRollbackException(
                        "Failed to roll back partially committed GTSWN native batch", failure);
            }
            throw failure;
        }
    }

    /**
     * Publishes both GTSWN batches independently and reconciles analytic lights in an isolated
     * error boundary so neither a second-batch draw failure nor a lighting exception can wipe out
     * an already-committed geometry batch.
     *
     * <p>If retiring previous active instances fails or a mid-batch rollback fails, any remaining
     * unpublished staged draws are still cleaned up while preserving both the primary failure and
     * any secondary cleanup exception via {@link Throwable#addSuppressed(Throwable)}.</p>
     */
    public static PublishOutcome publishBatches(
            RemixMeshStore store,
            Transform transform,
            int category,
            List<Instance> activeInstances,
            List<Mesh> activeMeshes,
            boolean linkReadyToCommit,
            RejectReason linkInitialReason,
            List<StagedDraw> stagedLinkDraws,
            boolean quantumReadyToCommit,
            RejectReason quantumInitialReason,
            List<StagedDraw> stagedQuantumDraws,
            Runnable reconcileLights,
            BiConsumer<String, RuntimeException> onTransientError) {
        try {
            retireActive(activeInstances, activeMeshes);
        } catch (RuntimeException | LinkageError retireFailure) {
            var wrapped = new PartialRollbackException(
                    "Failed to retire previous GTSWN native instances before publishing next frame",
                    retireFailure);
            discardStagedSuppressing(stagedLinkDraws, wrapped);
            discardStagedSuppressing(stagedQuantumDraws, wrapped);
            throw wrapped;
        }

        int totalQuads = 0;
        boolean linkSubmitted = false;
        RejectReason linkReason = linkInitialReason;
        if (linkReadyToCommit && allAvailable(stagedLinkDraws)) {
            try {
                totalQuads += commitBatch(store, stagedLinkDraws, transform, category, activeInstances, activeMeshes);
                linkSubmitted = true;
                linkReason = RejectReason.NONE;
            } catch (PartialRollbackException rollbackFailure) {
                discardStagedSuppressing(stagedQuantumDraws, rollbackFailure);
                throw rollbackFailure;
            } catch (RuntimeException error) {
                linkSubmitted = false;
                linkReason = RejectReason.MESH_UPLOAD_FAILED;
                if (onTransientError != null) onTransientError.accept("link-commit", error);
            }
        } else {
            try {
                discardStaged(stagedLinkDraws);
            } catch (RuntimeException error) {
                if (onTransientError != null) onTransientError.accept("link-discard", error);
            }
            if (linkReadyToCommit && linkReason == RejectReason.NONE) {
                linkReason = RejectReason.MESH_UPLOAD_FAILED;
            }
        }

        boolean quantumSubmitted = false;
        RejectReason quantumReason = quantumInitialReason;
        if (quantumReadyToCommit && allAvailable(stagedQuantumDraws)) {
            try {
                totalQuads += commitBatch(store, stagedQuantumDraws, transform, category, activeInstances, activeMeshes);
                quantumSubmitted = true;
                quantumReason = RejectReason.NONE;
            } catch (PartialRollbackException rollbackFailure) {
                throw rollbackFailure;
            } catch (RuntimeException error) {
                quantumSubmitted = false;
                quantumReason = RejectReason.MESH_UPLOAD_FAILED;
                if (onTransientError != null) onTransientError.accept("quantum-commit", error);
            }
        } else {
            try {
                discardStaged(stagedQuantumDraws);
            } catch (RuntimeException error) {
                if (onTransientError != null) onTransientError.accept("quantum-discard", error);
            }
            if (quantumReadyToCommit && quantumReason == RejectReason.NONE) {
                quantumReason = RejectReason.MESH_UPLOAD_FAILED;
            }
        }

        boolean lightsSucceeded = true;
        if (reconcileLights != null) {
            try {
                reconcileLights.run();
            } catch (RuntimeException error) {
                lightsSucceeded = false;
                if (onTransientError != null) onTransientError.accept("lights", error);
            }
        }

        return new PublishOutcome(totalQuads, linkSubmitted, linkReason,
                quantumSubmitted, quantumReason, lightsSucceeded);
    }

    /**
     * Executes the host {@code RenderWorldLastEvent} decision for one batch, guaranteeing that each
     * batch produces at most one visible result on the current frame (never both host and RTX, and
     * never neither when a deferred late path would destroy host world depth).
     */
    public static HostDecision executeHostCallback(
            boolean replayingFallback,
            boolean captureOnlyActive,
            boolean submittedThisFrame,
            boolean pass0CandidateThisFrame,
            boolean compositedThisFrame,
            boolean batchSubmittedThisFrame,
            boolean hasLateOpaqueCapture,
            boolean lateRecoveryGuaranteed,
            boolean batchStagedThisFrame,
            Pass0FallbackRunner pass0Runner,
            Runnable onForceHostFallback,
            Runnable hostDraw) {
        HostDecision decision = GtswnOwnershipPolicy.decideHostSuppression(
                replayingFallback, captureOnlyActive,
                submittedThisFrame, pass0CandidateThisFrame, compositedThisFrame, batchSubmittedThisFrame,
                hasLateOpaqueCapture, lateRecoveryGuaranteed, batchStagedThisFrame);
        switch (decision) {
            case SUPPRESS_ALREADY_COMPOSITED -> {
                return decision;
            }
            case RUN_HOST_UNDER_PASS0_FALLBACK -> {
                if (pass0Runner != null && pass0Runner.runConditional(hostDraw)) {
                    return decision;
                }
                hostDraw.run();
                return HostDecision.RUN_HOST_IMMEDIATELY;
            }
            case DEFER_HOST_UNTIL_LATE_SUBMIT -> {
                return decision;
            }
            case RUN_HOST_IMMEDIATELY -> {
                if (!submittedThisFrame && !replayingFallback && !captureOnlyActive && onForceHostFallback != null) {
                    onForceHostFallback.run();
                }
                hostDraw.run();
                return decision;
            }
        }
        return decision;
    }

    public static boolean allAvailable(List<StagedDraw> staged) {
        for (int i = 0, n = staged.size(); i < n; i++) {
            if (!staged.get(i).mesh().available()) return false;
        }
        return true;
    }

    /**
     * Removes every active scene instance first, then retires every active mesh, removing each
     * tracked handle only after its release succeeds so failed instances and pinned meshes remain
     * strongly referenced for subsequent retry without ever re-releasing already-freed items.
     */
    public static void retireActive(List<Instance> activeInstances, List<Mesh> activeMeshes) {
        Throwable failure = null;
        for (int i = activeInstances.size() - 1; i >= 0; i--) {
            Instance instance = activeInstances.get(i);
            try {
                instance.close();
                activeInstances.remove(i);
            } catch (RuntimeException | LinkageError error) {
                failure = combineFailure(failure, error);
            }
        }
        Iterator<Mesh> meshIt = activeMeshes.iterator();
        while (meshIt.hasNext()) {
            Mesh mesh = meshIt.next();
            try {
                if (mesh.available()) {
                    mesh.retire();
                }
                meshIt.remove();
            } catch (RuntimeException | LinkageError error) {
                failure = combineFailure(failure, error);
            }
        }
        rethrow(failure);
    }

    /**
     * Discards unpublished staged meshes cleanly, removing each tracked entry only after
     * {@link Mesh#discard()} succeeds so failed disposals remain tracked for retry.
     */
    public static void discardStaged(List<StagedDraw> staged) {
        if (staged.isEmpty()) return;
        Throwable failure = null;
        for (int i = staged.size() - 1; i >= 0; i--) {
            StagedDraw draw = staged.get(i);
            Mesh mesh = draw.mesh();
            try {
                if (!draw.cached() && mesh.available()) {
                    mesh.discard();
                }
                staged.remove(i);
            } catch (RuntimeException | LinkageError error) {
                failure = combineFailure(failure, error);
            }
        }
        rethrow(failure);
    }

    /**
     * Discards unpublished staged draws while attaching any secondary cleanup failure as a
     * suppressed exception on {@code primaryFailure}, never masking the original failure.
     */
    public static void discardStagedSuppressing(List<StagedDraw> staged, Throwable primaryFailure) {
        if (staged.isEmpty()) return;
        try {
            discardStaged(staged);
        } catch (RuntimeException | LinkageError cleanupError) {
            if (primaryFailure != null && cleanupError != primaryFailure) {
                primaryFailure.addSuppressed(cleanupError);
            }
        }
    }

    private static Throwable discardStagedCollecting(List<StagedDraw> staged, Throwable existing) {
        if (staged.isEmpty()) return existing;
        try {
            discardStaged(staged);
            return existing;
        } catch (RuntimeException | LinkageError cleanupError) {
            return combineFailure(existing, cleanupError);
        }
    }

    private static Throwable combineFailure(Throwable existing, Throwable next) {
        if (existing == null) return next;
        if (existing != next) existing.addSuppressed(next);
        return existing;
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof LinkageError error) throw error;
    }
}
