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

    public record StagedDraw(Mesh mesh, long blendPtr, int quadCount) {}

    /** Raised when a mid-batch failure also fails to remove an already-added native instance. */
    public static final class PartialRollbackException extends RuntimeException {
        public PartialRollbackException(String message, Throwable cause) {
            super(message, cause);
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
        var submittedMeshes = new ArrayList<Mesh>(staged.size());
        int totalQuads = 0;
        try {
            for (int i = 0, n = staged.size(); i < n; i++) {
                StagedDraw draw = staged.get(i);
                var instance = store.newInstance();
                instance.showDoubleSided(draw.mesh(), transform, category, draw.blendPtr());
                batchInstances.add(instance);
                submittedMeshes.add(draw.mesh());
                totalQuads += draw.quadCount();
            }
            activeInstances.addAll(batchInstances);
            activeMeshes.addAll(submittedMeshes);
            staged.clear();
            return totalQuads;
        } catch (RuntimeException | LinkageError failure) {
            RuntimeException rollbackError = null;
            for (int i = batchInstances.size() - 1; i >= 0; i--) {
                var instance = batchInstances.get(i);
                try {
                    instance.close();
                } catch (RuntimeException closeError) {
                    activeInstances.add(instance);
                    if (rollbackError == null) rollbackError = closeError;
                    else rollbackError.addSuppressed(closeError);
                }
            }
            for (int i = 0, n = staged.size(); i < n; i++) {
                Mesh mesh = staged.get(i).mesh();
                if (!mesh.available()) continue;
                boolean wasSubmitted = i < submittedMeshes.size();
                try {
                    if (wasSubmitted) {
                        mesh.retire();
                    } else {
                        mesh.discard();
                    }
                } catch (RuntimeException cleanupError) {
                    activeMeshes.add(mesh);
                    if (rollbackError == null) rollbackError = cleanupError;
                    else rollbackError.addSuppressed(cleanupError);
                }
            }
            staged.clear();
            if (rollbackError != null) {
                failure.addSuppressed(rollbackError);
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
        retireActive(activeInstances, activeMeshes);

        int totalQuads = 0;
        boolean linkSubmitted = false;
        RejectReason linkReason = linkInitialReason;
        if (linkReadyToCommit && allAvailable(stagedLinkDraws)) {
            try {
                totalQuads += commitBatch(store, stagedLinkDraws, transform, category, activeInstances, activeMeshes);
                linkSubmitted = true;
                linkReason = RejectReason.NONE;
            } catch (PartialRollbackException rollbackFailure) {
                discardStaged(stagedQuantumDraws);
                throw rollbackFailure;
            } catch (RuntimeException error) {
                linkSubmitted = false;
                linkReason = RejectReason.MESH_UPLOAD_FAILED;
                if (onTransientError != null) onTransientError.accept("link-commit", error);
            }
        } else {
            discardStaged(stagedLinkDraws);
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
                discardStaged(stagedQuantumDraws);
                throw rollbackFailure;
            } catch (RuntimeException error) {
                quantumSubmitted = false;
                quantumReason = RejectReason.MESH_UPLOAD_FAILED;
                if (onTransientError != null) onTransientError.accept("quantum-commit", error);
            }
        } else {
            discardStaged(stagedQuantumDraws);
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

    /** Removes every active scene instance first, then retires every active mesh. */
    public static void retireActive(List<Instance> activeInstances, List<Mesh> activeMeshes) {
        var actions = new ArrayList<Runnable>(activeInstances.size() + activeMeshes.size());
        for (int i = activeInstances.size() - 1; i >= 0; i--) {
            Instance instance = activeInstances.get(i);
            actions.add(instance::close);
        }
        activeInstances.clear();
        for (int i = 0, n = activeMeshes.size(); i < n; i++) {
            Mesh mesh = activeMeshes.get(i);
            actions.add(() -> {
                if (mesh.available()) mesh.retire();
            });
        }
        activeMeshes.clear();
        if (!actions.isEmpty()) {
            SceneCleanup.runAll(actions.toArray(Runnable[]::new));
        }
    }

    /** Discards unpublished staged meshes cleanly. */
    public static void discardStaged(List<StagedDraw> staged) {
        if (staged.isEmpty()) return;
        var meshes = new ArrayList<Mesh>(staged.size());
        for (int i = 0, n = staged.size(); i < n; i++) {
            meshes.add(staged.get(i).mesh());
        }
        staged.clear();
        var actions = new ArrayList<Runnable>(meshes.size());
        for (int i = 0, n = meshes.size(); i < n; i++) {
            Mesh mesh = meshes.get(i);
            actions.add(() -> {
                if (mesh.available()) mesh.discard();
            });
        }
        SceneCleanup.runAll(actions.toArray(Runnable[]::new));
    }
}
