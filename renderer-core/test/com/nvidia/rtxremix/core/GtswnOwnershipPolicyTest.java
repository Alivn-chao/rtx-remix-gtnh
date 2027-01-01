/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.Transform;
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
        int failOnAddCall = -1;
        boolean failNextRemove;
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
                    if (failNextRemove) {
                        failNextRemove = false;
                        throw new IllegalStateException("Simulated sceneInstanceRemove failure for " + instance);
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
}
