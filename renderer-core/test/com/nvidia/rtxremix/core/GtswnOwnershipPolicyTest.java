/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.CameraInfo;
import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InteropInfo;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.CleanupGuard;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.MixinTracker;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.PartialRollbackException;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.StagedDraw;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.BatchKind;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.BatchPlan;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.HostDecision;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.RejectReason;
import com.nvidia.rtxremix.core.RemixMeshStore.Instance;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class GtswnOwnershipPolicyTest {

    /** Deterministic recording mesh backend exercising real RemixMeshStore.Mesh & Instance invariants. */
    private static final class RecordingMeshHarness {
        final Set<Long> liveMeshes = new LinkedHashSet<>();
        final Map<Long, Long> activeInstances = new LinkedHashMap<>(); // instanceHandle -> meshHandle
        final List<Long> removedInstances = new ArrayList<>();
        final List<Long> destroyedMeshes = new ArrayList<>();
        final List<Integer> addedDoubleSidedFlags = new ArrayList<>();
        int addCalls;
        int removeAttempts;
        int destroyAttempts;
        int failOnAddCall = -1;
        boolean failNextRemove;
        int failNextRemoveCount;
        final Map<Long, Integer> failRemoveForHandle = new LinkedHashMap<>();
        final Map<Long, Integer> failDestroyForMesh = new LinkedHashMap<>();
        private long nextMesh = 100L;
        private long nextInstance = 1000L;
        final RemixMaterialStore materials;
        final RemixMaterialStore.Material material;
        final RemixMeshStore store;

        RecordingMeshHarness() {
            var textures = new RemixTextureStore(info -> 1L, path -> 1L, h -> {});
            materials = new RemixMaterialStore(info -> 1L, h -> {}, textures);
            material = materials.create(new MaterialInfo());
            var backend = new RemixMeshStore.Backend() {
                @Override
                public long create(MeshInfo description) {
                    long handle = nextMesh++;
                    liveMeshes.add(handle);
                    return handle;
                }

                @Override
                public void destroy(long mesh) {
                    destroyAttempts++;
                    int remaining = failDestroyForMesh.getOrDefault(mesh, 0);
                    if (remaining > 0) {
                        if (remaining == 1) failDestroyForMesh.remove(mesh);
                        else failDestroyForMesh.put(mesh, remaining - 1);
                        throw new IllegalStateException("Simulated destroyMesh failure for " + mesh);
                    }
                    assertTrue(liveMeshes.remove(mesh), "double destroy of mesh " + mesh);
                    destroyedMeshes.add(mesh);
                }

                @Override
                public void draw(long mesh, Transform transform, int category, long blend) {
                    fail("GTSWN batches must commit via removable scene instances, not unrevocable draw()");
                }

                @Override
                public long add(long mesh, Transform transform, int category, long blend) {
                    return add(mesh, transform, category, 0, blend);
                }

                @Override
                public long add(long mesh, Transform transform, int category, int doubleSided, long blend) {
                    addCalls++;
                    if (addCalls == failOnAddCall) {
                        throw new IllegalStateException("Simulated sceneInstanceAdd failure at call #" + addCalls);
                    }
                    long handle = nextInstance++;
                    activeInstances.put(handle, mesh);
                    addedDoubleSidedFlags.add(doubleSided);
                    return handle;
                }

                @Override
                public void update(long instance, long mesh, Transform transform, int category, long blend) {}

                @Override
                public void remove(long instance) {
                    removeAttempts++;
                    if (failNextRemove) {
                        failNextRemove = false;
                        throw new IllegalStateException("Simulated sceneInstanceRemove failure for " + instance);
                    }
                    if (failNextRemoveCount > 0) {
                        failNextRemoveCount--;
                        throw new IllegalStateException(
                                "Simulated sceneInstanceRemove failure #" + removeAttempts + " for " + instance);
                    }
                    int remaining = failRemoveForHandle.getOrDefault(instance, 0);
                    if (remaining > 0) {
                        if (remaining == 1) failRemoveForHandle.remove(instance);
                        else failRemoveForHandle.put(instance, remaining - 1);
                        throw new IllegalStateException(
                                "Simulated targeted sceneInstanceRemove failure for " + instance);
                    }
                    assertNotNull(activeInstances.remove(instance), "double remove of instance " + instance);
                    removedInstances.add(instance);
                }
            };
            store = new RemixMeshStore(backend, materials, false);
        }

        StagedDraw stageDraw(long blendPtr, int quadCount) {
            var info = new MeshInfo(1);
            info.surfaces = new MeshInfoSurfaceTriangles[]{new MeshInfoSurfaceTriangles()};
            Mesh mesh = store.create(info, List.of(material), 256);
            return new StagedDraw(mesh, blendPtr, quadCount);
        }
    }

    /**
     * Drives real {@link RendererFrameCoordinator}, {@link RemixMeshStore}, and
     * {@link GtswnBatchCommitter} together with non-zero terrain sections so tests verify whether
     * terrain would otherwise push a frame with unremoved native GTSWN remnants to submit/composite.
     */
    private static final class FrameSessionHarness {
        final RecordingMeshHarness mesh = new RecordingMeshHarness();
        final CleanupGuard cleanupGuard = new CleanupGuard();
        final Transform transform = new Transform();
        final List<Instance> activeInstances = new ArrayList<>();
        final List<Mesh> activeMeshes = new ArrayList<>();
        final List<StagedDraw> stagedLink = new ArrayList<>();
        final List<StagedDraw> stagedQuantum = new ArrayList<>();
        final List<Set<Long>> submittedInstanceSnapshots = new ArrayList<>();
        final RendererFrameCoordinator<String> coordinator;
        final CameraInfo camera = new CameraInfo();
        int submitCount;
        int compositeCount;
        int linkHostDraws;
        int quantumHostDraws;
        boolean submittedThisFrame;
        boolean compositedThisFrame;
        boolean linkSubmittedThisFrame;
        boolean quantumSubmittedThisFrame;
        Throwable lastPublishRollbackFailure;
        Throwable lastBoundaryRetryFailure;

        FrameSessionHarness() {
            transform.setIdentity();
            var nativeFrame = new RemixFrameState(
                    () -> {
                        submitCount++;
                        submittedInstanceSnapshots.add(new LinkedHashSet<>(mesh.activeInstances.keySet()));
                    },
                    InteropInfo::new,
                    images -> {},
                    (acquired, show) -> {});
            coordinator = new RendererFrameCoordinator<>(
                    false, nativeFrame, new CompositeDepthFrame<>(), () -> false, cam -> {});
        }

        void runFrame(List<StagedDraw> nextLinkDraws, List<StagedDraw> nextQuantumDraws) {
            submittedThisFrame = false;
            compositedThisFrame = false;
            linkSubmittedThisFrame = false;
            quantumSubmittedThisFrame = false;
            lastPublishRollbackFailure = null;
            lastBoundaryRetryFailure = cleanupGuard.retryAtFrameBoundary(
                    activeInstances, activeMeshes, stagedLink, stagedQuantum);

            coordinator.beginWorld();
            if (!cleanupGuard.hasUnremovedInstances()) {
                stagedLink.addAll(nextLinkDraws);
                stagedQuantum.addAll(nextQuantumDraws);
                var host = new RendererFrameCoordinator.OpaqueHost<String, String>() {
                    @Override public String prepareTarget(String frame) { return "framebuffer"; }
                    @Override public CameraInfo captureCamera(String frame) { return camera; }
                    @Override public int publishTerrain(String frame, String target, boolean capturedTranslucency) {
                        // Non-zero terrain sections ensure renderScene would proceed to submit()
                        // unless publishEntities aborts the frame via coordinator.invalidate().
                        return 16;
                    }
                    @Override public int publishEntities(String frame) {
                        submittedThisFrame = true;
                        try {
                            var outcome = GtswnBatchCommitter.publishBatches(
                                    mesh.store, transform, InstanceCategoryBit.PARTICLE,
                                    activeInstances, activeMeshes,
                                    true, RejectReason.NONE, stagedLink,
                                    true, RejectReason.NONE, stagedQuantum,
                                    () -> {}, null);
                            linkSubmittedThisFrame = outcome.linkSubmitted();
                            quantumSubmittedThisFrame = outcome.quantumSubmitted();
                            return outcome.totalQuads();
                        } catch (PartialRollbackException rollbackFailure) {
                            lastPublishRollbackFailure = rollbackFailure;
                            cleanupGuard.recordFailure(activeInstances, activeMeshes, stagedLink, stagedQuantum);
                            linkSubmittedThisFrame = false;
                            quantumSubmittedThisFrame = false;
                            if (cleanupGuard.hasUnremovedInstances()) {
                                coordinator.invalidate();
                            }
                            return 0;
                        }
                    }
                    @Override public void prepareEnvironment(String frame, String target) {}
                    @Override public boolean hasTranslucentGeometry() { return false; }
                    @Override public boolean compositeOpaque(String target, InteropInfo images,
                            int terrainSections, boolean keepHostDepth, boolean preserveLaterRaster) {
                        compositeCount++;
                        compositedThisFrame = true;
                        return true;
                    }
                };
                coordinator.beginOpaqueCapture(host, "world");
                coordinator.submitCapturedOpaque();
            }

            // Host RenderWorldLastEvent runs for both batches; when frame submission was aborted or
            // skipped due to native remnants, host renders cleanly while RTX never composited.
            GtswnBatchCommitter.executeHostCallback(
                    false, false, submittedThisFrame, false, compositedThisFrame, linkSubmittedThisFrame,
                    false, false, false, null, null, () -> linkHostDraws++);
            GtswnBatchCommitter.executeHostCallback(
                    false, false, submittedThisFrame, false, compositedThisFrame, quantumSubmittedThisFrame,
                    false, false, false, null, null, () -> quantumHostDraws++);
            coordinator.endWorld();
        }
    }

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

        BatchPlan cached24Reuse = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                12, 24, 0, 0,
                true, true, true, 16);
        assertTrue(cached24Reuse.linkEligible());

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
        BatchPlan exactShared = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                10, 2, 0, 300,
                true, true, true, 212);
        assertTrue(exactShared.linkEligible());
        assertTrue(exactShared.quantumEligible());
        assertEquals(300, exactShared.linkCubeBudgetUsed());
        assertEquals(212, exactShared.quantumCubeBudgetUsed());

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
        BatchPlan exceedsLightsOnly = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, true,
                80, 0, 8, 64,
                true, true, true, 64);
        assertTrue(exceedsLightsOnly.linkEligible());
        assertTrue(exceedsLightsOnly.quantumEligible());

        BatchPlan nonHighMode = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, true, true, true, false,
                200, 24, 5, 128,
                true, true, true, 64);
        assertTrue(nonHighMode.linkEligible());
        assertTrue(nonHighMode.quantumEligible());
    }

    @Test
    void firstPersonLatePathDrawsHostImmediatelyBeforeHandClearsDepthAndRecoversNextFrame() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var activeInstances = new ArrayList<Instance>();
        var activeMeshes = new ArrayList<Mesh>();

        // Frame 1: First-person visible hand path. RenderWorldLastEvent runs BEFORE final late submit,
        // and checkpointBeforeHand + renderHand will clear world depth so lateRecoveryGuaranteed=false.
        var linkHostDraws = new AtomicInteger();
        var quantumHostDraws = new AtomicInteger();
        boolean[] forcedHost = {false, false};

        HostDecision linkDecision = GtswnBatchCommitter.executeHostCallback(
                false, false, false, false, false, false,
                true, false, false, null,
                () -> forcedHost[0] = true, linkHostDraws::incrementAndGet);
        HostDecision quantumDecision = GtswnBatchCommitter.executeHostCallback(
                false, false, false, false, false, false,
                true, false, false, null,
                () -> forcedHost[1] = true, quantumHostDraws::incrementAndGet);

        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY, linkDecision);
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY, quantumDecision);
        assertTrue(forcedHost[0] && forcedHost[1], "both batches must forbid native geometry this frame");
        assertEquals(1, linkHostDraws.get(), "link host must draw immediately while world depth is intact");
        assertEquals(1, quantumHostDraws.get(), "quantum host must draw immediately while world depth is intact");

        // Later, hand clears depth and final submit either runs (with forcedHost=true) OR fails/skips:
        // even if staged draws existed, publishBatches discards them and emits zero native instances.
        var stagedLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12)));
        var stagedQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6)));
        var outcome1 = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                !forcedHost[0], RejectReason.LATE_FALLBACK_UNSAFE, stagedLink,
                !forcedHost[1], RejectReason.LATE_FALLBACK_UNSAFE, stagedQuantum,
                () -> {}, null);

        assertFalse(outcome1.linkSubmitted());
        assertFalse(outcome1.quantumSubmitted());
        assertEquals(RejectReason.LATE_FALLBACK_UNSAFE, outcome1.linkReason());
        assertEquals(RejectReason.LATE_FALLBACK_UNSAFE, outcome1.quantumReason());
        assertTrue(harness.activeInstances.isEmpty(), "zero native instances may appear alongside host draw");
        assertTrue(harness.liveMeshes.isEmpty(), "unsubmitted staged meshes must be cleanly discarded");
        // Single visible result per batch: Host=1, Native=0, regardless of whether drawTerrain later fails!

        // Frame 2: Synchronous beforeRenderLast submit (e.g. F1 / 3rd person) recovers native ownership cleanly.
        linkHostDraws.set(0);
        quantumHostDraws.set(0);
        var f2Link = new ArrayList<>(List.of(harness.stageDraw(10L, 12)));
        var f2Quantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6)));
        var outcome2 = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, f2Link,
                true, RejectReason.NONE, f2Quantum,
                () -> {}, null);

        assertTrue(outcome2.linkSubmitted());
        assertTrue(outcome2.quantumSubmitted());
        assertEquals(2, harness.activeInstances.size());

        HostDecision f2LinkHost = GtswnBatchCommitter.executeHostCallback(
                false, false, true, false, true, outcome2.linkSubmitted(),
                false, false, false, null, null, linkHostDraws::incrementAndGet);
        HostDecision f2QuantumHost = GtswnBatchCommitter.executeHostCallback(
                false, false, true, false, true, outcome2.quantumSubmitted(),
                false, false, false, null, null, quantumHostDraws::incrementAndGet);

        assertEquals(HostDecision.SUPPRESS_ALREADY_COMPOSITED, f2LinkHost);
        assertEquals(HostDecision.SUPPRESS_ALREADY_COMPOSITED, f2QuantumHost);
        assertEquals(0, linkHostDraws.get());
        assertEquals(0, quantumHostDraws.get());

        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
    }

    @Test
    void earlyPass0UsesGpuConditionalFallbackForZeroSamplesNonZeroSamplesAndTargetMismatch() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var activeInstances = new ArrayList<Instance>();
        var activeMeshes = new ArrayList<Mesh>();

        // Pass 0 submits both batches, composite.drawPass0 returns true (pass0Candidate=true, composited=false).
        var stagedLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12)));
        var stagedQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6)));
        var outcome = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, stagedLink,
                true, RejectReason.NONE, stagedQuantum,
                () -> {}, null);
        assertTrue(outcome.linkSubmitted() && outcome.quantumSubmitted());
        assertEquals(2, harness.activeInstances.size());

        // Case A: Pass 0 shader discarded on GPU -> GL_ANY_SAMPLES_PASSED query == 0 ->
        // GL_QUERY_WAIT_INVERTED executes hostDraw so user sees host visuals (no dropped draw!).
        var gpuLinkDraws = new AtomicInteger();
        var gpuQuantumDraws = new AtomicInteger();
        boolean[] pass0QueryNonZero = {false};
        GtswnBatchCommitter.Pass0FallbackRunner gpuConditional = draw -> {
            if (!pass0QueryNonZero[0]) {
                draw.run();
            }
            return true;
        };

        assertEquals(HostDecision.RUN_HOST_UNDER_PASS0_FALLBACK, GtswnBatchCommitter.executeHostCallback(
                false, false, true, true, false, outcome.linkSubmitted(),
                false, false, false, gpuConditional, null, gpuLinkDraws::incrementAndGet));
        assertEquals(HostDecision.RUN_HOST_UNDER_PASS0_FALLBACK, GtswnBatchCommitter.executeHostCallback(
                false, false, true, true, false, outcome.quantumSubmitted(),
                false, false, false, gpuConditional, null, gpuQuantumDraws::incrementAndGet));
        assertEquals(1, gpuLinkDraws.get(), "0-sample Pass 0 query must let GPU execute link host draw");
        assertEquals(1, gpuQuantumDraws.get(), "0-sample Pass 0 query must let GPU execute quantum host draw");

        // Case B: Pass 0 shader wrote samples -> query == 1 -> GPU skips hostDraw (only RTX visible!).
        gpuLinkDraws.set(0);
        gpuQuantumDraws.set(0);
        pass0QueryNonZero[0] = true;
        assertEquals(HostDecision.RUN_HOST_UNDER_PASS0_FALLBACK, GtswnBatchCommitter.executeHostCallback(
                false, false, true, true, false, outcome.linkSubmitted(),
                false, false, false, gpuConditional, null, gpuLinkDraws::incrementAndGet));
        assertEquals(HostDecision.RUN_HOST_UNDER_PASS0_FALLBACK, GtswnBatchCommitter.executeHostCallback(
                false, false, true, true, false, outcome.quantumSubmitted(),
                false, false, false, gpuConditional, null, gpuQuantumDraws::incrementAndGet));
        assertEquals(0, gpuLinkDraws.get(), "non-zero Pass 0 query must skip link host draw on GPU");
        assertEquals(0, gpuQuantumDraws.get(), "non-zero Pass 0 query must skip quantum host draw on GPU");

        // Case C: Pass 0 target changed / drawPass0Fallback returned false -> unconditional host fallback.
        assertEquals(HostDecision.RUN_HOST_IMMEDIATELY, GtswnBatchCommitter.executeHostCallback(
                false, false, true, true, false, outcome.linkSubmitted(),
                false, false, false, draw -> false, null, gpuLinkDraws::incrementAndGet));
        assertEquals(1, gpuLinkDraws.get());

        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
    }

    @Test
    void secondDrawFailureInsideFirstBatchRollsBackCleanlyWithoutAffectingSecondBatch() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var activeInstances = new ArrayList<Instance>();
        var activeMeshes = new ArrayList<Mesh>();
        var errors = new ArrayList<String>();

        // Link batch has 2 draws (cap + relief/halo); fail on 2nd sceneInstanceAdd.
        // Quantum batch has 2 draws (core + halo); succeeds on calls #3 and #4.
        harness.failOnAddCall = 2;
        var stagedLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12), harness.stageDraw(11L, 8)));
        var stagedQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6), harness.stageDraw(21L, 6)));

        var outcome = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, stagedLink,
                true, RejectReason.NONE, stagedQuantum,
                () -> {}, (stage, err) -> errors.add(stage));

        assertFalse(outcome.linkSubmitted(), "failed link batch must not claim native ownership");
        assertEquals(RejectReason.MESH_UPLOAD_FAILED, outcome.linkReason());
        assertTrue(outcome.quantumSubmitted(), "independent quantum batch must remain committed");
        assertEquals(RejectReason.NONE, outcome.quantumReason());
        assertEquals(List.of("link-commit"), errors);

        // Verify true rollback of draw #1 (handle 1000 removed, mesh 100 retired, mesh 101 discarded)
        // and that ONLY quantum's 2 instances (meshes 102, 103) remain visible in the native scene!
        assertEquals(List.of(1000L), harness.removedInstances);
        assertEquals(2, harness.activeInstances.size());
        assertEquals(Set.of(102L, 103L), new LinkedHashSet<>(harness.activeInstances.values()));
        assertEquals(Set.of(102L, 103L), harness.liveMeshes);
        assertEquals(List.of(100L, 101L), harness.destroyedMeshes);
        assertEquals(List.of(1, 1, 1), harness.addedDoubleSidedFlags, "all instances must be double-sided");

        // Host callbacks: link draws host (1x), quantum suppressed (0x).
        var linkHost = new AtomicInteger();
        var quantumHost = new AtomicInteger();
        GtswnBatchCommitter.executeHostCallback(false, false, true, false, true, outcome.linkSubmitted(),
                false, false, false, null, null, linkHost::incrementAndGet);
        GtswnBatchCommitter.executeHostCallback(false, false, true, false, true, outcome.quantumSubmitted(),
                false, false, false, null, null, quantumHost::incrementAndGet);
        assertEquals(1, linkHost.get());
        assertEquals(0, quantumHost.get());

        // Next frame recovers cleanly with both batches native and old resources freed.
        harness.failOnAddCall = -1;
        var nextLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12), harness.stageDraw(11L, 8)));
        var nextQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6), harness.stageDraw(21L, 6)));
        var nextOutcome = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, nextLink,
                true, RejectReason.NONE, nextQuantum,
                () -> {}, null);
        assertTrue(nextOutcome.linkSubmitted() && nextOutcome.quantumSubmitted());
        assertEquals(4, harness.activeInstances.size());
        assertEquals(4, harness.liveMeshes.size());

        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
    }

    @Test
    void secondBatchFailurePreservesAlreadyCommittedFirstBatchAndCleansUpSecondBatch() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var activeInstances = new ArrayList<Instance>();
        var activeMeshes = new ArrayList<Mesh>();

        // Link batch succeeds on adds #1 and #2; quantum fails on add #4 (2nd draw of quantum).
        harness.failOnAddCall = 4;
        var stagedLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12), harness.stageDraw(11L, 8)));
        var stagedQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6), harness.stageDraw(21L, 6)));

        var outcome = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, stagedLink,
                true, RejectReason.NONE, stagedQuantum,
                () -> {}, null);

        assertTrue(outcome.linkSubmitted(), "completed link batch must NOT be wiped when quantum fails");
        assertEquals(RejectReason.NONE, outcome.linkReason());
        assertFalse(outcome.quantumSubmitted(), "failed quantum batch must roll back completely");
        assertEquals(RejectReason.MESH_UPLOAD_FAILED, outcome.quantumReason());
        assertEquals(Set.of(100L, 101L), new LinkedHashSet<>(harness.activeInstances.values()));
        assertEquals(Set.of(100L, 101L), harness.liveMeshes);
        assertEquals(List.of(102L, 103L), harness.destroyedMeshes);

        var linkHost = new AtomicInteger();
        var quantumHost = new AtomicInteger();
        GtswnBatchCommitter.executeHostCallback(false, false, true, false, true, outcome.linkSubmitted(),
                false, false, false, null, null, linkHost::incrementAndGet);
        GtswnBatchCommitter.executeHostCallback(false, false, true, false, true, outcome.quantumSubmitted(),
                false, false, false, null, null, quantumHost::incrementAndGet);
        assertEquals(0, linkHost.get(), "committed link batch must stay suppressed on host");
        assertEquals(1, quantumHost.get(), "rolled-back quantum batch must draw on host");

        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
    }

    @Test
    void lightingFailureDoesNotWipeCommittedGeometryOwnershipOrCauseDoubleDrawing() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var activeInstances = new ArrayList<Instance>();
        var activeMeshes = new ArrayList<Mesh>();
        var errors = new ArrayList<String>();

        var stagedLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12)));
        var stagedQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6)));

        var outcome = GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, stagedLink,
                true, RejectReason.NONE, stagedQuantum,
                () -> { throw new IllegalStateException("Simulated reconcileLights failure"); },
                (stage, err) -> errors.add(stage));

        assertTrue(outcome.linkSubmitted(), "light failure must not clear link geometry ownership");
        assertTrue(outcome.quantumSubmitted(), "light failure must not clear quantum geometry ownership");
        assertFalse(outcome.lightsSucceeded());
        assertEquals(List.of("lights"), errors);
        assertEquals(2, harness.activeInstances.size());

        var linkHost = new AtomicInteger();
        var quantumHost = new AtomicInteger();
        GtswnBatchCommitter.executeHostCallback(false, false, true, false, true, outcome.linkSubmitted(),
                false, false, false, null, null, linkHost::incrementAndGet);
        GtswnBatchCommitter.executeHostCallback(false, false, true, false, true, outcome.quantumSubmitted(),
                false, false, false, null, null, quantumHost::incrementAndGet);
        assertEquals(0, linkHost.get());
        assertEquals(0, quantumHost.get());

        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
    }

    @Test
    void optionalMixinThatPreviouslyHitThenMissesBlocksBypassUntilCallbackFiresAgain() {
        var tracker = new MixinTracker();

        // Initially installed by reflection -> verified.
        assertTrue(tracker.isVerified(BatchKind.LINK_NODES, true));
        assertTrue(tracker.isVerified(BatchKind.QUANTUM_PARTICLES, true));

        // Frame 1: both mixins observed & submitted -> healthy.
        tracker.beginFrame();
        tracker.markObserved(BatchKind.LINK_NODES);
        tracker.markObserved(BatchKind.QUANTUM_PARTICLES);
        assertEquals(0, tracker.endFrame(true, true, true, true, true, true, true));
        assertTrue(tracker.isVerified(BatchKind.LINK_NODES, true));
        assertTrue(tracker.isVerified(BatchKind.QUANTUM_PARTICLES, true));

        // Frame 2: LINK_NODES mixin stops firing while QUANTUM_PARTICLES still fires.
        tracker.beginFrame();
        tracker.markObserved(BatchKind.QUANTUM_PARTICLES);
        assertEquals(1, tracker.endFrame(true, true, true, true, true, true, true));
        assertTrue(tracker.isRuntimeMissing(BatchKind.LINK_NODES));
        assertFalse(tracker.isRuntimeMissing(BatchKind.QUANTUM_PARTICLES));

        // Frame 3: Historical observedEver AND reflection installation MUST NOT bypass runtimeMissing!
        assertFalse(tracker.isVerified(BatchKind.LINK_NODES, true));
        assertFalse(GtswnOwnershipPolicy.isMixinVerified(true, true, true));
        assertTrue(tracker.isVerified(BatchKind.QUANTUM_PARTICLES, true));

        BatchPlan frame3Plan = GtswnOwnershipPolicy.planBatches(
                true, false,
                true, tracker.isVerified(BatchKind.LINK_NODES, true), true, true, true,
                8, 0, 2, 100,
                true, tracker.isVerified(BatchKind.QUANTUM_PARTICLES, true), true, 100);
        assertFalse(frame3Plan.linkEligible());
        assertEquals(RejectReason.MIXIN_NOT_APPLIED, frame3Plan.linkReason());
        assertTrue(frame3Plan.quantumEligible());

        // Frame 4: LINK_NODES callback genuinely fires again -> clears runtimeMissing and recovers!
        tracker.beginFrame();
        tracker.markObserved(BatchKind.LINK_NODES);
        tracker.markObserved(BatchKind.QUANTUM_PARTICLES);
        assertFalse(tracker.isRuntimeMissing(BatchKind.LINK_NODES));
        assertTrue(tracker.isVerified(BatchKind.LINK_NODES, true));
    }

    @Test
    void rollbackFailureIsPropagatedNotSwallowedAndRetainsHandlesForLaterCleanup() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var activeInstances = new ArrayList<Instance>();
        var activeMeshes = new ArrayList<Mesh>();

        harness.failOnAddCall = 2;
        harness.failNextRemove = true;
        var stagedLink = new ArrayList<>(List.of(harness.stageDraw(10L, 12), harness.stageDraw(11L, 8)));
        var stagedQuantum = new ArrayList<>(List.of(harness.stageDraw(20L, 6)));

        assertThrows(PartialRollbackException.class, () -> GtswnBatchCommitter.publishBatches(
                harness.store, transform, InstanceCategoryBit.PARTICLE,
                activeInstances, activeMeshes,
                true, RejectReason.NONE, stagedLink,
                true, RejectReason.NONE, stagedQuantum,
                () -> {}, null));

        // Quantum staged mesh (102) and unsubmitted link mesh (101) were discarded;
        // unremoved link instance (1000) and mesh (100) remain tracked for subsequent cleanup.
        assertEquals(1, activeInstances.size());
        assertEquals(1, activeMeshes.size());
        assertEquals(Set.of(100L), harness.liveMeshes);

        // Once remove succeeds during clearWorld/close, every handle is reclaimed with zero leaks.
        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
    }

    @Test
    void twoConsecutiveRemoveFailuresRetainTrackingBlockResidualSubmitAndRecoverOnThirdAttempt() {
        var session = new FrameSessionHarness();

        // Frame 1: draw #1 adds instance 1000 (mesh 100), draw #2 add fails, and remove fails TWICE.
        session.mesh.failOnAddCall = 2;
        session.mesh.failNextRemoveCount = 2;
        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 12), session.mesh.stageDraw(11L, 8)),
                List.of(session.mesh.stageDraw(20L, 6)));

        assertInstanceOf(PartialRollbackException.class, session.lastPublishRollbackFailure);
        assertTrue(session.cleanupGuard.hasUnremovedInstances());
        assertEquals(0, session.submitCount, "terrain must not submit RTX frame while stale instance 1000 remains live");
        assertEquals(0, session.compositeCount, "stale native instance must not be composited alongside host draw");
        assertEquals(1, session.linkHostDraws);
        assertEquals(1, session.quantumHostDraws);
        assertEquals(1, session.activeInstances.size(), "failed instance must stay strongly tracked");
        assertEquals(1, session.activeMeshes.size(), "pinned mesh must stay strongly tracked");
        assertEquals(Map.of(1000L, 100L), session.mesh.activeInstances);
        assertEquals(Set.of(100L), session.mesh.liveMeshes);
        assertEquals(List.of(101L, 102L), session.mesh.destroyedMeshes);
        assertEquals(1, session.mesh.removeAttempts);

        // Frame 2: 1st bounded retry hits the 2nd consecutive remove failure -> still tracked, still blocks RTX submit.
        session.runFrame(List.of(), List.of());

        assertNotNull(session.lastBoundaryRetryFailure);
        assertTrue(session.cleanupGuard.hasUnremovedInstances());
        assertEquals(1, session.cleanupGuard.autoRetryCount());
        assertEquals(2, session.mesh.removeAttempts);
        assertEquals(1, session.activeInstances.size(), "2nd remove failure must NOT clear tracking list");
        assertEquals(1, session.activeMeshes.size(), "2nd remove failure must NOT drop pinned mesh");
        assertEquals(Map.of(1000L, 100L), session.mesh.activeInstances);
        assertEquals(Set.of(100L), session.mesh.liveMeshes);
        assertEquals(0, session.submitCount, "frame 2 must still block RTX submit while instance 1000 is live");
        assertEquals(0, session.compositeCount);
        assertEquals(2, session.linkHostDraws);
        assertEquals(2, session.quantumHostDraws);

        // Frame 3: 3rd remove attempt succeeds -> instance 1000 & mesh 100 released exactly once, RTX resumes cleanly.
        session.mesh.failOnAddCall = -1;
        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 12)),
                List.of(session.mesh.stageDraw(20L, 6)));

        assertNull(session.lastBoundaryRetryFailure);
        assertFalse(session.cleanupGuard.hasUnremovedInstances());
        assertEquals(0, session.cleanupGuard.autoRetryCount());
        assertEquals(3, session.mesh.removeAttempts);
        assertEquals(List.of(1000L), session.mesh.removedInstances);
        assertEquals(List.of(101L, 102L, 100L), session.mesh.destroyedMeshes);
        assertEquals(1, session.submitCount, "recovered frame must resume normal RTX submission");
        assertEquals(1, session.compositeCount);
        assertEquals(List.of(Set.of(1001L, 1002L)), session.submittedInstanceSnapshots);
        assertEquals(2, session.linkHostDraws, "recovered native link batch must suppress host draw");
        assertEquals(2, session.quantumHostDraws, "recovered native quantum batch must suppress host draw");

        // Final explicit close reclaims Frame 3's instances and meshes with exact release counts.
        session.cleanupGuard.cleanupExplicitly(
                session.activeInstances, session.activeMeshes, session.stagedLink, session.stagedQuantum);
        assertTrue(session.activeInstances.isEmpty());
        assertTrue(session.activeMeshes.isEmpty());
        assertTrue(session.mesh.activeInstances.isEmpty());
        assertTrue(session.mesh.liveMeshes.isEmpty());
        assertEquals(List.of(1000L, 1002L, 1001L), session.mesh.removedInstances);
        assertEquals(Set.of(100L, 101L, 102L, 103L, 104L), new LinkedHashSet<>(session.mesh.destroyedMeshes));
        assertEquals(5, session.mesh.destroyedMeshes.size(), "every created mesh must be destroyed exactly once");
    }

    @Test
    void normalFrameRetirementWithSingleRemoveFailureReleasesIndependentItemsBlocksStaleSubmitAndRecovers() {
        var session = new FrameSessionHarness();

        // Frame 1: commit 3 instances across both batches (link: 1000/100, 1001/101; quantum: 1002/102).
        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 12), session.mesh.stageDraw(11L, 8)),
                List.of(session.mesh.stageDraw(20L, 6)));

        assertEquals(1, session.submitCount);
        assertEquals(1, session.compositeCount);
        assertEquals(Set.of(1000L, 1001L, 1002L), session.mesh.activeInstances.keySet());
        assertEquals(Set.of(100L, 101L, 102L), session.mesh.liveMeshes);

        // Frame 2: normal frame transition retires 1002, 1001, 1000; ONLY 1001 fails remove once.
        session.mesh.failRemoveForHandle.put(1001L, 1);
        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 4)),
                List.of(session.mesh.stageDraw(20L, 4)));

        assertInstanceOf(PartialRollbackException.class, session.lastPublishRollbackFailure);
        assertTrue(session.cleanupGuard.hasUnremovedInstances());
        assertEquals(1, session.submitCount, "frame 2 must NOT submit while stale instance 1001 remains live");
        assertEquals(1, session.compositeCount);
        assertEquals(1, session.linkHostDraws);
        assertEquals(1, session.quantumHostDraws);

        // Independent instances (1002, 1000) and their meshes (100, 102) plus frame 2 staged meshes (103, 104)
        // were released immediately; ONLY failed instance 1001 and pinned mesh 101 remain live & tracked.
        assertEquals(Map.of(1001L, 101L), session.mesh.activeInstances);
        assertEquals(Set.of(101L), session.mesh.liveMeshes);
        assertEquals(1, session.activeInstances.size());
        assertEquals(1, session.activeMeshes.size());
        assertEquals(List.of(1002L, 1000L), session.mesh.removedInstances);
        assertEquals(Set.of(100L, 102L, 103L, 104L), new LinkedHashSet<>(session.mesh.destroyedMeshes));
        assertEquals(4, session.mesh.destroyedMeshes.size());

        // Frame 3: retry releases ONLY 1001 / 101 (never double-releasing 1000 or 1002) and resumes RTX.
        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 6)),
                List.of(session.mesh.stageDraw(20L, 6)));

        assertNull(session.lastBoundaryRetryFailure);
        assertFalse(session.cleanupGuard.hasUnremovedInstances());
        assertEquals(2, session.submitCount);
        assertEquals(2, session.compositeCount);
        assertEquals(List.of(1002L, 1000L, 1001L), session.mesh.removedInstances);
        assertEquals(Set.of(100L, 101L, 102L, 103L, 104L), new LinkedHashSet<>(session.mesh.destroyedMeshes));
        assertEquals(5, session.mesh.destroyedMeshes.size());
        assertEquals(Set.of(1003L, 1004L), session.submittedInstanceSnapshots.get(1));
        assertEquals(1, session.linkHostDraws);
        assertEquals(1, session.quantumHostDraws);

        // Final close releases Frame 3's instances and meshes cleanly.
        session.cleanupGuard.cleanupExplicitly(
                session.activeInstances, session.activeMeshes, session.stagedLink, session.stagedQuantum);
        assertTrue(session.mesh.activeInstances.isEmpty());
        assertTrue(session.mesh.liveMeshes.isEmpty());
        assertEquals(5, session.mesh.removedInstances.size());
        assertEquals(7, session.mesh.destroyedMeshes.size());
    }

    @Test
    void cleanupFailurePreservesOriginalExceptionWhenDiscardingOtherBatchAlsoThrows() {
        // Case A: Mid-batch link rollback fails remove(1000) AND discarding staged quantum mesh 102 also throws.
        var session = new FrameSessionHarness();
        session.mesh.failOnAddCall = 2;
        session.mesh.failRemoveForHandle.put(1000L, 1);
        session.mesh.failDestroyForMesh.put(102L, 1);

        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 12), session.mesh.stageDraw(11L, 8)),
                List.of(session.mesh.stageDraw(20L, 6), session.mesh.stageDraw(21L, 6)));

        assertNotNull(session.lastPublishRollbackFailure);
        assertInstanceOf(PartialRollbackException.class, session.lastPublishRollbackFailure,
                "discardStaged error must NOT mask PartialRollbackException");
        Throwable addCause = session.lastPublishRollbackFailure.getCause();
        assertNotNull(addCause);
        assertTrue(addCause.getMessage().contains("sceneInstanceAdd failure at call #2"));
        assertTrue(addCause.getSuppressed().length >= 1,
                "rollback remove failure must stay preserved on the original add failure");
        assertTrue(addCause.getSuppressed()[0].getMessage().contains("sceneInstanceRemove failure for 1000"));
        assertEquals(1, session.lastPublishRollbackFailure.getSuppressed().length,
                "secondary quantum discard failure must be attached as suppressed, not replace PartialRollbackException");
        assertTrue(session.lastPublishRollbackFailure.getSuppressed()[0].getMessage().contains("destroyMesh failure for 102"));

        // Independent meshes (101 unsubmitted link, 103 second quantum draw) were discarded immediately;
        // unremoved link instance 1000 / mesh 100 AND failed-discard quantum mesh 102 remain tracked.
        assertEquals(0, session.submitCount, "stale instance 1000 must block native submission");
        assertEquals(Map.of(1000L, 100L), session.mesh.activeInstances);
        assertEquals(Set.of(100L, 102L), session.mesh.liveMeshes);
        assertEquals(1, session.activeInstances.size());
        assertEquals(1, session.activeMeshes.size());
        assertTrue(session.stagedLink.isEmpty());
        assertEquals(1, session.stagedQuantum.size(), "failed-discard quantum draw must stay tracked for retry");
        assertEquals(List.of(101L, 103L), session.mesh.destroyedMeshes);

        // Next explicit close/retry cleans ALL remaining handles cleanly with exact release counts.
        session.cleanupGuard.cleanupExplicitly(
                session.activeInstances, session.activeMeshes, session.stagedLink, session.stagedQuantum);
        assertFalse(session.cleanupGuard.hasUnremovedInstances());
        assertFalse(session.cleanupGuard.isCleanupRetryPending());
        assertTrue(session.activeInstances.isEmpty());
        assertTrue(session.activeMeshes.isEmpty());
        assertTrue(session.stagedQuantum.isEmpty());
        assertTrue(session.mesh.activeInstances.isEmpty());
        assertTrue(session.mesh.liveMeshes.isEmpty());
        assertEquals(List.of(1000L), session.mesh.removedInstances);
        assertEquals(Set.of(100L, 101L, 102L, 103L), new LinkedHashSet<>(session.mesh.destroyedMeshes));
        assertEquals(4, session.mesh.destroyedMeshes.size());

        // Case B: Retiring a previously committed batch fails remove(1000) AND discarding next frame's
        // staged quantum draw (102) also throws -> original retire failure preserved, both handles recovered on close.
        var retireSession = new FrameSessionHarness();
        retireSession.runFrame(List.of(retireSession.mesh.stageDraw(10L, 8)), List.of());
        assertEquals(1, retireSession.submitCount);

        retireSession.mesh.failRemoveForHandle.put(1000L, 1);
        retireSession.mesh.failDestroyForMesh.put(102L, 1);
        retireSession.runFrame(
                List.of(retireSession.mesh.stageDraw(10L, 4)),
                List.of(retireSession.mesh.stageDraw(20L, 4)));

        assertInstanceOf(PartialRollbackException.class, retireSession.lastPublishRollbackFailure);
        assertTrue(retireSession.lastPublishRollbackFailure.getCause().getMessage().contains("1000"));
        assertEquals(1, retireSession.lastPublishRollbackFailure.getSuppressed().length);
        assertTrue(retireSession.lastPublishRollbackFailure.getSuppressed()[0].getMessage().contains("102"));
        assertEquals(1, retireSession.submitCount, "stale frame 1 instance must block frame 2 submission");
        assertEquals(Map.of(1000L, 100L), retireSession.mesh.activeInstances);
        assertEquals(Set.of(100L, 102L), retireSession.mesh.liveMeshes);
        assertEquals(List.of(101L), retireSession.mesh.destroyedMeshes);

        retireSession.cleanupGuard.cleanupExplicitly(
                retireSession.activeInstances, retireSession.activeMeshes,
                retireSession.stagedLink, retireSession.stagedQuantum);
        assertTrue(retireSession.mesh.activeInstances.isEmpty());
        assertTrue(retireSession.mesh.liveMeshes.isEmpty());
        assertEquals(List.of(1000L), retireSession.mesh.removedInstances);
        assertEquals(Set.of(100L, 101L, 102L), new LinkedHashSet<>(retireSession.mesh.destroyedMeshes));
        assertEquals(3, retireSession.mesh.destroyedMeshes.size());
    }

    @Test
    void persistentRemoveFailureBoundsAutoRetriesBlocksStaleFramesAndStillAllowsExplicitCleanupOnClose() {
        var session = new FrameSessionHarness();

        // Fail rollback remove + all 3 bounded automatic retries (4 consecutive failures).
        session.mesh.failOnAddCall = 2;
        session.mesh.failNextRemoveCount = 1 + GtswnBatchCommitter.MAX_AUTO_CLEANUP_RETRIES;
        session.runFrame(
                List.of(session.mesh.stageDraw(10L, 12), session.mesh.stageDraw(11L, 8)),
                List.of());
        assertEquals(1, session.mesh.removeAttempts);
        assertEquals(0, session.submitCount);

        for (int retry = 1; retry <= GtswnBatchCommitter.MAX_AUTO_CLEANUP_RETRIES; retry++) {
            session.runFrame(List.of(), List.of());
            assertNotNull(session.lastBoundaryRetryFailure);
            assertEquals(retry, session.cleanupGuard.autoRetryCount());
            assertEquals(1 + retry, session.mesh.removeAttempts);
            assertTrue(session.cleanupGuard.hasUnremovedInstances());
            assertEquals(0, session.submitCount);
        }
        assertTrue(session.cleanupGuard.isAutoRetryExhausted());

        // Subsequent frames must NOT spin in an infinite retry loop, yet must continue blocking stale submits.
        int attemptsAtExhaustion = session.mesh.removeAttempts;
        session.runFrame(List.of(), List.of());
        session.runFrame(List.of(), List.of());
        assertEquals(attemptsAtExhaustion, session.mesh.removeAttempts,
                "exhausted auto-retries must stop per-frame remove attempts");
        assertTrue(session.cleanupGuard.hasUnremovedInstances());
        assertEquals(0, session.submitCount);
        assertEquals(Map.of(1000L, 100L), session.mesh.activeInstances);
        assertEquals(Set.of(100L), session.mesh.liveMeshes);

        // Explicit lifecycle teardown (clearWorld / close) still holds strong references and cleans up cleanly.
        session.cleanupGuard.cleanupExplicitly(
                session.activeInstances, session.activeMeshes, session.stagedLink, session.stagedQuantum);
        assertEquals(attemptsAtExhaustion + 1, session.mesh.removeAttempts);
        assertFalse(session.cleanupGuard.hasUnremovedInstances());
        assertFalse(session.cleanupGuard.isCleanupRetryPending());
        assertEquals(0, session.cleanupGuard.autoRetryCount());
        assertTrue(session.mesh.activeInstances.isEmpty());
        assertTrue(session.mesh.liveMeshes.isEmpty());
        assertEquals(List.of(1000L), session.mesh.removedInstances);
        assertEquals(Set.of(100L, 101L), new LinkedHashSet<>(session.mesh.destroyedMeshes));
        assertEquals(2, session.mesh.destroyedMeshes.size());
    }

    @Test
    void reusableNodesStillUseRemovableInstancesAndSurviveHostFallback() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var instances = new ArrayList<Instance>();
        var transientMeshes = new ArrayList<Mesh>();
        var cache = new StagedDraw(harness.stageDraw(10L, 12).mesh(), 10L, 12, true);
        var staged = new ArrayList<>(List.of(cache));
        GtswnBatchCommitter.discardStaged(staged);
        assertTrue(staged.isEmpty());
        assertTrue(cache.mesh().available());

        for (int frame = 0; frame < 2; frame++) {
            staged.add(cache);
            staged.add(harness.stageDraw(11L, 3));
            assertEquals(15, GtswnBatchCommitter.commitBatch(harness.store, staged, transform,
                    InstanceCategoryBit.PARTICLE, instances, transientMeshes));
            assertEquals(2, harness.activeInstances.size());
            assertEquals(1, transientMeshes.size());
            GtswnBatchCommitter.retireActive(instances, transientMeshes);
            assertTrue(harness.activeInstances.isEmpty());
            assertEquals(Set.of(100L), harness.liveMeshes);
        }
        transientMeshes.add(cache.mesh());
        GtswnBatchCommitter.retireActive(instances, transientMeshes);
        assertTrue(harness.liveMeshes.isEmpty());
        assertEquals(3, harness.destroyedMeshes.size());
    }

    @Test
    void failedMixedBatchKeepsCachedMeshUntilOutstandingPlacementIsRemoved() {
        var harness = new RecordingMeshHarness();
        var transform = new Transform();
        transform.setIdentity();
        var instances = new ArrayList<Instance>();
        var meshes = new ArrayList<Mesh>();
        var guard = new CleanupGuard();
        var cache = new StagedDraw(harness.stageDraw(10L, 12).mesh(), 10L, 12, true);
        var staged = new ArrayList<>(List.of(cache, harness.stageDraw(11L, 4), harness.stageDraw(12L, 7)));
        harness.failOnAddCall = 3;
        harness.failRemoveForHandle.put(1000L, 2);
        assertThrows(PartialRollbackException.class, () -> GtswnBatchCommitter.commitBatch(
                harness.store, staged, transform, InstanceCategoryBit.PARTICLE, instances, meshes));
        assertTrue(staged.isEmpty());
        assertEquals(1, instances.size());
        assertTrue(meshes.isEmpty());
        assertEquals(Set.of(100L), harness.liveMeshes);
        meshes.add(cache.mesh()); // Explicit eviction during a world change.
        assertThrows(IllegalStateException.class,
                () -> guard.cleanupExplicitly(instances, meshes, staged, List.of()));
        assertTrue(guard.hasUnremovedInstances());
        assertTrue(cache.mesh().available());
        assertNull(guard.retryAtFrameBoundary(instances, meshes, staged, List.of()));
        assertFalse(guard.hasUnremovedInstances());
        assertTrue(harness.activeInstances.isEmpty());
        assertTrue(harness.liveMeshes.isEmpty());
        assertEquals(3, harness.destroyedMeshes.size());
    }
}
