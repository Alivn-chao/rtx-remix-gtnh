/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.InstanceInfoBlendEXT;
import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.LightInfoRectEXT;
import com.nvidia.rtxremix.LightInfoSphereEXT;
import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.TextureBatchEntry;
import com.nvidia.rtxremix.TextureFormat;
import com.nvidia.rtxremix.TextureFromMemoryInfo;
import com.nvidia.rtxremix.TexturePatch;
import com.nvidia.rtxremix.TexturePatchInfo;
import com.nvidia.rtxremix.TexturePurpose;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.core.GtswnBatchCommitter;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.CleanupGuard;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.MixinTracker;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.PartialRollbackException;
import com.nvidia.rtxremix.core.GtswnBatchCommitter.StagedDraw;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.BatchKind;
import com.nvidia.rtxremix.core.GtswnOwnershipPolicy.RejectReason;
import com.nvidia.rtxremix.core.GtswnWirelessVisualMath;
import com.nvidia.rtxremix.core.MeshUploader;
import com.nvidia.rtxremix.core.RemixMaterialStore.Material;
import com.nvidia.rtxremix.core.RemixMeshStore.Instance;
import com.nvidia.rtxremix.core.RemixMeshStore.Mesh;
import com.nvidia.rtxremix.core.RendererScene;
import com.nvidia.rtxremix.core.RetainedLightRegistry;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.core.SceneCleanup;
import com.nvidia.rtxremix.gtnh.terrain.BlockLightIntensityControls;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Native RTX Remix pass for GT-Simple-Wireless-Network ({@code gtswn}):
 * converts {@code LinkNodeVisualHandler}'s animated hexagonal energy/dynamo link panels,
 * 3D extruded honeycomb relief walls, floating energy cubes, and
 * {@code QuantumVoxelParticleHandler}'s quantum voxel cubes from late OpenGL overlays into
 * ray-traced emissive RTX geometry with real colored {@link LightInfoRectEXT} area lights
 * and {@link LightInfoSphereEXT} quantum node lights.
 *
 * <p>Link-node visuals and quantum voxel particles are validated and staged independently as
 * all-or-nothing geometry batches before any native draw is issued or any host callback is
 * suppressed, preventing partial-RTX + host double drawing or silent truncation past the
 * node, variant, or shared cube budgets.</p>
 */
@Lwjgl3Aware
final class GtswnWirelessPass implements AutoCloseable {
    private static final boolean ENABLED = !Boolean.getBoolean("rtxremix.gtnh.disableGtswnVisuals");
    private static final int MAX_VISIBLE_NODES = GtswnOwnershipPolicy.MAX_VISIBLE_NODES;
    private static final int MAX_NODE_LIGHTS = GtswnOwnershipPolicy.MAX_NODE_LIGHTS;
    private static final int MAX_QUANTUM_LIGHTS = GtswnOwnershipPolicy.MAX_QUANTUM_LIGHTS;
    private static final int MAX_CUBES = GtswnOwnershipPolicy.MAX_CUBES;
    private static final int MAX_VARIANTS = GtswnOwnershipPolicy.MAX_VARIANTS;
    private static final double TEXTURE_UPDATE_MIN_DT = 1.0 / 60.0;
    private static final double RELIEF_UPDATE_MIN_DT = 1.0 / 20.0;
    private static final AtomicLong NEXT_HASH = new AtomicLong((1L << 55) + 0x7400L);

    private static final String LINK_MIXIN_METHOD = "remixGtnh$wrapHostLinkNodeRender";
    private static final String QUANTUM_MIXIN_METHOD = "remixGtnh$wrapHostQuantumParticles";

    private static final Comparator<NodeEntry> NEAREST_NODE =
            Comparator.comparingDouble(NodeEntry::distSq)
                    .thenComparingInt(NodeEntry::x)
                    .thenComparingInt(NodeEntry::y)
                    .thenComparingInt(NodeEntry::z)
                    .thenComparingInt(NodeEntry::side);

    private final RemixAPI api;
    private final MeshUploader uploader;
    private final RendererScene scene;
    private final Transform transform = new Transform();

    private final RetainedLightRegistry<NodeLightKey, NodeLightPlacement> nodeLights;
    private final RetainedLightRegistry<QuantumLightKey, QuantumLightPlacement> quantumLights;
    private final Map<NodeLightKey, NodeLightPlacement> selectedNodeLights = new HashMap<>();
    private final Map<QuantumLightKey, QuantumLightPlacement> selectedQuantumLights = new HashMap<>();

    private Bridge bridge;
    private boolean bridgeChecked;
    private boolean failed;
    private boolean loggedActive;
    private boolean loggedLinkTransientError;
    private boolean loggedQuantumTransientError;
    private boolean loggedLinkMixinMissing;
    private boolean loggedQuantumMixinMissing;
    private boolean loggedLightsTransientError;
    private boolean loggedCleanupFailure;

    // Session-level mixin verification state (runtimeMissing always overrides historical hits).
    private final MixinTracker mixinTracker = new MixinTracker();
    // Tracks unremoved native instances/meshes across frames with bounded automatic retries.
    private final CleanupGuard cleanupGuard = new CleanupGuard();

    // Cached static geometry derived from LinkNodeVisuals$Geometry whenever (depth, relief) changes.
    private double cachedDepth = Double.NaN;
    private double cachedRelief = Double.NaN;
    private float[][][] capCoords;    // [side 0..5][cellIdx][24]
    private float[][][][] wallCoords; // [side 0..5][cellIdx][edge 0..5][12] (x0,y0,z0 .. x3,y3,z3)
    private double[] cellDepths;
    private double[][] cellLightScratch;

    // Shared 1x1 white emissive materials & blends.
    private long whiteTexture;
    private Material reliefMaterial;
    private Material cubeCoreMaterial;
    private Material cubeHaloMaterial;
    private InstanceInfoBlendEXT alphaEmissiveBlend;
    private InstanceInfoBlendEXT additiveHaloBlend;
    private long alphaEmissiveBlendPtr;
    private long additiveHaloBlendPtr;

    // Per-variant animated 64x64 hex cap textures & materials.
    private final Map<Integer, VariantAsset> variants = new HashMap<>();
    private final List<VariantAsset> retiredVariants = new ArrayList<>();
    private final int[] baseArgbScratch = new int[GtswnWirelessVisualMath.HEX_TEX_PIXELS];
    private final int[] glowArgbScratch = new int[GtswnWirelessVisualMath.HEX_TEX_PIXELS];
    private final float[] lightRgbScratch = new float[3];

    private final NodeMeshCache reliefCache = new NodeMeshCache();
    private double lastReliefTime = Double.NaN;
    private int lastReliefVoltage;
    private float lastReliefOpacity;

    // Retire placements first, then dynamic meshes and evicted cache entries.
    private final List<Instance> activeInstances = new ArrayList<>();
    private final List<Mesh> activeMeshes = new ArrayList<>();
    private final List<StagedDraw> stagedLinkDraws = new ArrayList<>();
    private final List<StagedDraw> stagedQuantumDraws = new ArrayList<>();
    private final List<NodeEntry> frameNodes = new ArrayList<>();
    private final Map<Integer, List<NodeEntry>> nodesByVariant = new HashMap<>();
    private final Set<Integer> neededNewVariants = new HashSet<>();
    private final List<CubeEntry> frameLinkCubes = new ArrayList<>();
    private final List<CubeEntry> frameQuantumCubes = new ArrayList<>();
    private final List<PendingVariantPatch> pendingVariantPatches = new ArrayList<>();

    // Strictly per-frame ownership state (cleared every beginFrame / clearWorld / releaseTextures).
    private boolean framePrepared;
    private boolean frameSubmitted;
    private World preparedWorld;
    private World submittedWorld;
    private int stagedOriginX;
    private int stagedOriginZ;
    private int stagedVoltagePercent = 75;
    private boolean stagedLinkHighMode;
    private boolean stagedLinkWorldActive;
    private boolean stagedQuantumWorldActive;
    private boolean linkForcedHostThisFrame;
    private boolean quantumForcedHostThisFrame;
    private boolean linkStagedThisFrame;
    private boolean quantumStagedThisFrame;
    private boolean linkSubmittedThisFrame;
    private boolean quantumSubmittedThisFrame;
    private RejectReason linkRejectReason = RejectReason.FRAME_NOT_SUBMITTED;
    private RejectReason quantumRejectReason = RejectReason.FRAME_NOT_SUBMITTED;
    private int stagedLinkNodeCount;
    private int stagedLinkCubeCount;
    private int stagedQuantumCubeCount;

    private int lastNodeCount;
    private int lastCubeCount;
    private int lastLightCount;

    GtswnWirelessPass(RemixAPI api, MeshUploader uploader, RendererScene scene) {
        this.api = api;
        this.uploader = uploader;
        this.scene = scene;
        this.nodeLights = scene.terrainLights().registry(NodeLightPlacement::describe);
        this.quantumLights = scene.terrainLights().registry(QuantumLightPlacement::describe);
        transform.setIdentity();
    }

    void beginFrame() {
        Throwable retryFailure = cleanupGuard.retryAtFrameBoundary(
                activeInstances, activeMeshes, stagedLinkDraws, stagedQuantumDraws);
        if (retryFailure != null) {
            if (cleanupGuard.shouldLogExhausted()) {
                RemixClient.LOG.error(
                        "GTSWN native cleanup failed after {} automatic retries (unremovedInstances={}, remainingMeshes={}); "
                                + "keeping host renderer until world unload, resource reload, or shutdown.",
                        cleanupGuard.autoRetryCount(), activeInstances.size(), activeMeshes.size(), retryFailure);
            } else if (!loggedCleanupFailure) {
                loggedCleanupFailure = true;
                RemixClient.LOG.warn(
                        "GTSWN deferred native cleanup retry #{} failed (unremovedInstances={}, remainingMeshes={}).",
                        cleanupGuard.autoRetryCount(), activeInstances.size(), activeMeshes.size(), retryFailure);
            }
        } else if (!cleanupGuard.hasUnremovedInstances() && !cleanupGuard.isCleanupRetryPending()) {
            if (loggedCleanupFailure) {
                loggedCleanupFailure = false;
                RemixClient.LOG.info("GTSWN native remnants cleared cleanly; resuming normal rendering.");
            }
            if (!retiredVariants.isEmpty()) {
                drainRetiredVariants();
            }
        }
        resetFrameState();
    }

    private void resetFrameState() {
        framePrepared = false;
        frameSubmitted = false;
        preparedWorld = null;
        submittedWorld = null;
        stagedLinkHighMode = false;
        stagedLinkWorldActive = false;
        stagedQuantumWorldActive = false;
        mixinTracker.beginFrame();
        linkForcedHostThisFrame = false;
        quantumForcedHostThisFrame = false;
        linkStagedThisFrame = false;
        quantumStagedThisFrame = false;
        linkSubmittedThisFrame = false;
        quantumSubmittedThisFrame = false;
        linkRejectReason = RejectReason.FRAME_NOT_SUBMITTED;
        quantumRejectReason = RejectReason.FRAME_NOT_SUBMITTED;
        stagedLinkNodeCount = 0;
        stagedLinkCubeCount = 0;
        stagedQuantumCubeCount = 0;
    }

    boolean hasUnremovedNativeInstances() {
        return cleanupGuard.hasUnremovedInstances();
    }

    void endFrame(boolean completed, boolean renderLastReached) {
        int newlyMissing = mixinTracker.endFrame(completed, frameSubmitted, renderLastReached,
                linkSubmittedThisFrame, stagedLinkWorldActive,
                quantumSubmittedThisFrame, stagedQuantumWorldActive);
        if ((newlyMissing & 1) != 0 && !loggedLinkMixinMissing) {
            loggedLinkMixinMissing = true;
            RemixClient.LOG.warn("GTSWN LinkNodeVisualHandler mixin did not intercept RenderWorldLastEvent; keeping host renderer.");
        }
        if ((newlyMissing & 2) != 0 && !loggedQuantumMixinMissing) {
            loggedQuantumMixinMissing = true;
            RemixClient.LOG.warn("GTSWN QuantumVoxelParticleHandler mixin did not intercept RenderWorldLastEvent; keeping host renderer.");
        }
        if (!cleanupGuard.isCleanupRetryPending()) {
            discardAllStagedSafely("end-frame");
        }
    }

    void markMixinObserved(BatchKind kind) {
        mixinTracker.markObserved(kind);
    }

    void forceHostFallbackForFrame(BatchKind kind) {
        if (kind == BatchKind.LINK_NODES) {
            linkForcedHostThisFrame = true;
            linkStagedThisFrame = false;
            linkRejectReason = RejectReason.LATE_FALLBACK_UNSAFE;
            discardStagedSafely(stagedLinkDraws, "link-force-host");
        } else {
            quantumForcedHostThisFrame = true;
            quantumStagedThisFrame = false;
            quantumRejectReason = RejectReason.LATE_FALLBACK_UNSAFE;
            discardStagedSafely(stagedQuantumDraws, "quantum-force-host");
        }
    }

    boolean hasSubmittedThisFrame() { return frameSubmitted; }

    boolean ownsSubmittedBatch(BatchKind kind, World world) {
        if (!frameSubmitted || world == null || submittedWorld != world) return false;
        return kind == BatchKind.LINK_NODES ? linkSubmittedThisFrame : quantumSubmittedThisFrame;
    }

    int lastNodeCount() { return lastNodeCount; }
    int lastCubeCount() { return lastCubeCount; }
    int lastLightCount() { return lastLightCount; }
    RejectReason lastLinkRejectReason() { return linkRejectReason; }
    RejectReason lastQuantumRejectReason() { return quantumRejectReason; }

    /**
     * Publishes native GTSWN meshes and lights for the current frame.
     *
     * @param allowBeforeRenderLast {@code true} when scene submission runs before
     *        {@code RenderWorldLastEvent} (early Pass 0, immediate post-entities, or
     *        {@code beforeRenderLast}); {@code false} when {@code RenderWorldLastEvent}
     *        already ran and each batch must prove its optional mixin intercepted this frame.
     */
    int publish(Minecraft game, SceneCamera camera, float partialTicks, boolean allowBeforeRenderLast) {
        lastNodeCount = 0;
        lastCubeCount = 0;
        lastLightCount = 0;
        linkSubmittedThisFrame = false;
        quantumSubmittedThisFrame = false;
        frameSubmitted = true;
        submittedWorld = game == null ? null : game.theWorld;

        if (cleanupGuard.hasUnremovedInstances()) {
            linkStagedThisFrame = false;
            quantumStagedThisFrame = false;
            linkRejectReason = RejectReason.DISABLED_OR_FAILED;
            quantumRejectReason = RejectReason.DISABLED_OR_FAILED;
            return 0;
        }

        // Retire previous frame's active instances before any early return or new staging so
        // stale instances never remain in the native scene if this frame falls back to host.
        try {
            retireFrameMeshes();
        } catch (RuntimeException | LinkageError retireFailure) {
            var wrapped = new PartialRollbackException(
                    "Failed to retire previous GTSWN native instances before publishing next frame",
                    retireFailure);
            GtswnBatchCommitter.discardStagedSuppressing(stagedLinkDraws, wrapped);
            GtswnBatchCommitter.discardStagedSuppressing(stagedQuantumDraws, wrapped);
            handleCleanupFailure("retire", wrapped);
            return 0;
        }

        if (!ENABLED || failed || game == null || game.theWorld == null || camera == null) {
            discardAllStagedSafely("disabled");
            clearLightsSafely();
            linkRejectReason = RejectReason.DISABLED_OR_FAILED;
            quantumRejectReason = RejectReason.DISABLED_OR_FAILED;
            return 0;
        }
        Bridge b = ensureBridge();
        if (b == null) {
            discardAllStagedSafely("bridge-unavailable");
            clearLightsSafely();
            linkRejectReason = RejectReason.BRIDGE_UNAVAILABLE;
            quantumRejectReason = RejectReason.BRIDGE_UNAVAILABLE;
            return 0;
        }

        try {
            World world = game.theWorld;
            if (!framePrepared || preparedWorld != world) {
                prepareFrame(game, camera, partialTicks, allowBeforeRenderLast);
            }

            transform.setIdentity();
            transform.matrix[3] = (float) (stagedOriginX - camera.originX());
            transform.matrix[11] = (float) (stagedOriginZ - camera.originZ());

            boolean linkMixinAllowed = allowBeforeRenderLast || mixinTracker.isObservedThisFrame(BatchKind.LINK_NODES);
            if (!allowBeforeRenderLast && stagedLinkWorldActive && !mixinTracker.isObservedThisFrame(BatchKind.LINK_NODES)) {
                mixinTracker.markRuntimeMissing(BatchKind.LINK_NODES);
            }
            boolean linkReady = linkStagedThisFrame && !linkForcedHostThisFrame && linkMixinAllowed && preparedWorld == world;
            RejectReason linkInitialReason = !linkMixinAllowed && linkStagedThisFrame
                    ? RejectReason.MIXIN_NOT_APPLIED : linkRejectReason;

            boolean quantumMixinAllowed = allowBeforeRenderLast || mixinTracker.isObservedThisFrame(BatchKind.QUANTUM_PARTICLES);
            if (!allowBeforeRenderLast && stagedQuantumWorldActive
                    && !mixinTracker.isObservedThisFrame(BatchKind.QUANTUM_PARTICLES)) {
                mixinTracker.markRuntimeMissing(BatchKind.QUANTUM_PARTICLES);
            }
            boolean quantumReady = quantumStagedThisFrame && !quantumForcedHostThisFrame
                    && quantumMixinAllowed && preparedWorld == world;
            RejectReason quantumInitialReason = !quantumMixinAllowed && quantumStagedThisFrame
                    ? RejectReason.MIXIN_NOT_APPLIED : quantumRejectReason;

            List<StagedDraw> linkDrawsForPublish = (!linkReady && cleanupGuard.isAutoRetryExhausted())
                    ? List.of() : stagedLinkDraws;
            List<StagedDraw> quantumDrawsForPublish = (!quantumReady && cleanupGuard.isAutoRetryExhausted())
                    ? List.of() : stagedQuantumDraws;

            var outcome = GtswnBatchCommitter.publishBatches(
                    scene.entities(), transform, InstanceCategoryBit.PARTICLE,
                    activeInstances, activeMeshes,
                    linkReady, linkInitialReason, linkDrawsForPublish,
                    quantumReady, quantumInitialReason, quantumDrawsForPublish,
                    () -> {
                        selectedNodeLights.clear();
                        if (stagedLinkWorldActive) {
                            updateNodeLights(camera.originX(), camera.originZ(), stagedVoltagePercent);
                        }
                        reconcileLights();
                    },
                    (stage, error) -> {
                        if ("lights".equals(stage)) {
                            if (!loggedLightsTransientError) {
                                loggedLightsTransientError = true;
                                RemixClient.LOG.warn("GTSWN analytic light update failed; keeping committed geometry.", error);
                            }
                        } else if ("link-discard".equals(stage) || "quantum-discard".equals(stage)) {
                            cleanupGuard.recordStagedCleanupFailure();
                            if (!loggedCleanupFailure) {
                                loggedCleanupFailure = true;
                                RemixClient.LOG.warn("GTSWN unpublished staged mesh discard ({}) failed; retaining handle for retry.", stage, error);
                            }
                        } else if ("link-commit".equals(stage)) {
                            if (!loggedLinkTransientError) {
                                loggedLinkTransientError = true;
                                RemixClient.LOG.warn("GTSWN link-node native commit failed and rolled back; keeping host renderer.", error);
                            }
                        } else if (!loggedQuantumTransientError) {
                            loggedQuantumTransientError = true;
                            RemixClient.LOG.warn("GTSWN quantum native commit failed and rolled back; keeping host renderer.", error);
                        }
                    });

            linkSubmittedThisFrame = outcome.linkSubmitted();
            linkRejectReason = outcome.linkReason();
            if (!linkSubmittedThisFrame) linkStagedThisFrame = false;

            quantumSubmittedThisFrame = outcome.quantumSubmitted();
            quantumRejectReason = outcome.quantumReason();
            if (!quantumSubmittedThisFrame) quantumStagedThisFrame = false;
            if (outcome.lightsSucceeded()) loggedLightsTransientError = false;

            lastNodeCount = linkSubmittedThisFrame ? stagedLinkNodeCount : 0;
            lastCubeCount = (linkSubmittedThisFrame ? stagedLinkCubeCount : 0)
                    + (quantumSubmittedThisFrame ? stagedQuantumCubeCount : 0);
            lastLightCount = outcome.lightsSucceeded()
                    ? selectedNodeLights.size() + selectedQuantumLights.size() : 0;
            if (!loggedActive && (lastNodeCount > 0 || lastCubeCount > 0)) {
                RemixClient.LOG.info("RTX Remix native GTSWN wireless visuals active (nodes={}, cubes={}, lights={}).",
                        lastNodeCount, lastCubeCount, lastLightCount);
                loggedActive = true;
            }
            return outcome.totalQuads();
        } catch (PartialRollbackException rollbackFailure) {
            handleCleanupFailure("rollback", rollbackFailure);
            return 0;
        } catch (LinkageError error) {
            failPass(error);
            return 0;
        } catch (RuntimeException error) {
            discardAllStagedSafely("publish");
            linkStagedThisFrame = false;
            quantumStagedThisFrame = false;
            linkSubmittedThisFrame = false;
            quantumSubmittedThisFrame = false;
            linkRejectReason = RejectReason.MESH_UPLOAD_FAILED;
            quantumRejectReason = RejectReason.MESH_UPLOAD_FAILED;
            logTransientFailure("publish", error);
            return 0;
        }
    }

    private void prepareFrame(Minecraft game, SceneCamera camera, float partialTicks, boolean allowBeforeRenderLast) {
        if (!cleanupGuard.isCleanupRetryPending()) {
            discardAllStagedSafely("prepare");
        }
        framePrepared = true;
        preparedWorld = game == null ? null : game.theWorld;
        linkStagedThisFrame = false;
        quantumStagedThisFrame = false;
        stagedLinkNodeCount = 0;
        stagedLinkCubeCount = 0;
        stagedQuantumCubeCount = 0;
        stagedLinkHighMode = false;
        stagedLinkWorldActive = false;
        stagedQuantumWorldActive = false;

        frameNodes.clear();
        for (var list : nodesByVariant.values()) list.clear();
        neededNewVariants.clear();
        frameLinkCubes.clear();
        frameQuantumCubes.clear();
        selectedNodeLights.clear();
        selectedQuantumLights.clear();

        if (!ENABLED || failed || game == null || game.theWorld == null || camera == null) {
            linkRejectReason = RejectReason.DISABLED_OR_FAILED;
            quantumRejectReason = RejectReason.DISABLED_OR_FAILED;
            return;
        }
        Bridge b = ensureBridge();
        if (b == null) {
            linkRejectReason = RejectReason.BRIDGE_UNAVAILABLE;
            quantumRejectReason = RejectReason.BRIDGE_UNAVAILABLE;
            return;
        }

        try {
            World world = game.theWorld;
            double eyeX = camera.eyeX();
            double eyeY = camera.eyeY();
            double eyeZ = camera.eyeZ();
            int originX = camera.originX();
            int originZ = camera.originZ();
            stagedOriginX = originX;
            stagedOriginZ = originZ;

            long worldTime = world.getTotalWorldTime();
            // Promote partialTicks to double before addition so long-running worlds (>16.7M ticks)
            // never lose sub-tick animation precision for pulse brightness or hex texture updates.
            double timeSeconds = GtswnWirelessVisualMath.worldTimeSeconds(worldTime, partialTicks);

            // Determine before particle collection / variant grouping whether each batch can even
            // commit native geometry this frame; batches already forced to host (e.g. first-person
            // hand path) still gather analytic light inputs without building unused CubeEntry lists.
            boolean linkMixinOk = isLinkMixinVerified(b) && !linkForcedHostThisFrame
                    && (allowBeforeRenderLast || mixinTracker.isObservedThisFrame(BatchKind.LINK_NODES));
            boolean quantumMixinOk = isQuantumMixinVerified(b) && !quantumForcedHostThisFrame
                    && (allowBeforeRenderLast || mixinTracker.isObservedThisFrame(BatchKind.QUANTUM_PARTICLES));

            boolean linkWorldMatches = b.linkReady && b.linkWorld() == world;
            boolean linkUsesEffects = false;
            boolean highMode = false;
            float linkOpacity = 1.0f;
            int voltagePercent = 75;
            boolean voltageColors = true;

            if (linkWorldMatches) {
                String tapMaterial = b.tapMaterial();
                linkUsesEffects = b.usesEffects(tapMaterial);
                if (linkUsesEffects) {
                    stagedLinkWorldActive = true;
                    highMode = "high".equals(tapMaterial);
                    stagedLinkHighMode = highMode;
                    linkOpacity = Math.max(0.05f, Math.min(1.0f, b.linkNodeOpacity()));
                    voltageColors = b.tapVoltageColorsEnabled();
                    voltagePercent = b.tapVoltageColorPercent();
                    stagedVoltagePercent = voltagePercent;
                    int renderDist = Math.max(1, Math.min(256, b.tapRenderDistance()));
                    double maxDistSq = (double) renderDist * renderDist;

                    collectLinkNodes(b, world, worldTime, partialTicks, eyeX, eyeY, eyeZ, maxDistSq,
                            tapMaterial, highMode && linkMixinOk, voltageColors, voltagePercent);

                    if (linkMixinOk && b.tapParticleDensity() > 0.0 && game.gameSettings.particleSetting < 2) {
                        collectLinkParticles(b, partialTicks, eyeX, eyeY, eyeZ, maxDistSq,
                                highMode, voltageColors, voltagePercent);
                    }
                }
            }

            boolean quantumWorldMatches = b.quantumReady && b.quantumWorld() == world;
            if (quantumWorldMatches) {
                stagedQuantumWorldActive = true;
                if (quantumMixinOk && b.quantumParticleDensity() > 0.0 && game.gameSettings.particleSetting < 2) {
                    collectQuantumParticles(b, partialTicks, eyeX, eyeY, eyeZ);
                }
                collectQuantumLights(b, world, eyeX, eyeY, eyeZ, originX, originZ);
            }

            var plan = GtswnOwnershipPolicy.planBatches(
                    ENABLED, failed,
                    b.linkReady, linkMixinOk, linkWorldMatches, linkUsesEffects, highMode,
                    frameNodes.size(), variants.size(), neededNewVariants.size(), frameLinkCubes.size(),
                    b.quantumReady, quantumMixinOk, quantumWorldMatches, frameQuantumCubes.size());
            linkRejectReason = linkForcedHostThisFrame ? RejectReason.LATE_FALLBACK_UNSAFE : plan.linkReason();
            quantumRejectReason = quantumForcedHostThisFrame ? RejectReason.LATE_FALLBACK_UNSAFE : plan.quantumReason();

            if (plan.linkEligible()) {
                stageLinkBatch(b, timeSeconds, highMode, linkOpacity, voltagePercent, originX, originZ);
            }

            // If link staging failed (e.g. texture update or mesh upload failure), it consumes zero
            // cube slots so quantum particles can still claim up to MAX_CUBES independently.
            int usedLinkCubes = linkStagedThisFrame ? frameLinkCubes.size() : 0;
            int remainingCubes = Math.max(0, MAX_CUBES - usedLinkCubes);
            boolean quantumEligibleNow = plan.quantumEligible();
            if (!quantumEligibleNow && plan.quantumReason() == RejectReason.CUBE_BUDGET_EXCEEDED
                    && frameQuantumCubes.size() <= remainingCubes) {
                quantumEligibleNow = true;
                quantumRejectReason = RejectReason.NONE;
            }
            if (quantumEligibleNow) {
                stageQuantumBatch(originX, originZ);
            }
        } catch (LinkageError error) {
            failPass(error);
        } catch (RuntimeException error) {
            discardAllStagedSafely("prepare");
            linkStagedThisFrame = false;
            quantumStagedThisFrame = false;
            linkRejectReason = RejectReason.BRIDGE_UNAVAILABLE;
            quantumRejectReason = RejectReason.BRIDGE_UNAVAILABLE;
            logTransientFailure("prepare", error);
        }
    }

    private void stageLinkBatch(Bridge b, double timeSeconds, boolean highMode,
            float linkOpacity, int voltagePercent, int originX, int originZ) {
        if (!stagedLinkDraws.isEmpty()) {
            linkStagedThisFrame = false;
            linkRejectReason = RejectReason.MESH_UPLOAD_FAILED;
            return;
        }
        boolean needsLinkMeshes = (highMode && !frameNodes.isEmpty()) || !frameLinkCubes.isEmpty();
        if (!needsLinkMeshes) {
            linkStagedThisFrame = true;
            linkRejectReason = RejectReason.NONE;
            stagedLinkNodeCount = 0;
            stagedLinkCubeCount = 0;
            loggedLinkTransientError = false;
            return;
        }
        try {
            ensureSharedMaterials();
            if (highMode && !frameNodes.isEmpty()) {
                ensureGeometry(b, b.linkNodeDepth(), b.linkNodeRelief());
                if (!prepareAndUpdateHexTextures(b, timeSeconds, linkOpacity)) {
                    discardStagedDraws(stagedLinkDraws);
                    return;
                }
                if (!stageHexCapMeshes(b, originX, originZ)
                        || !stageReliefWallMesh(timeSeconds, linkOpacity, voltagePercent, originX, originZ)) {
                    discardStagedDraws(stagedLinkDraws);
                    linkRejectReason = RejectReason.MESH_UPLOAD_FAILED;
                    return;
                }
            }
            if (!frameLinkCubes.isEmpty()) {
                if (!stageCubeBatchMeshes(frameLinkCubes, originX, originZ, stagedLinkDraws)) {
                    discardStagedDraws(stagedLinkDraws);
                    linkRejectReason = RejectReason.MESH_UPLOAD_FAILED;
                    return;
                }
            }
            linkStagedThisFrame = true;
            linkRejectReason = RejectReason.NONE;
            stagedLinkNodeCount = highMode ? frameNodes.size() : 0;
            stagedLinkCubeCount = frameLinkCubes.size();
            loggedLinkTransientError = false;
        } catch (RuntimeException error) {
            discardStagedDraws(stagedLinkDraws);
            linkStagedThisFrame = false;
            if (linkRejectReason == RejectReason.NONE) {
                linkRejectReason = RejectReason.MESH_UPLOAD_FAILED;
            }
            if (!loggedLinkTransientError) {
                loggedLinkTransientError = true;
                RemixClient.LOG.warn("GTSWN link-node native staging failed ({}); falling back to host renderer this frame.",
                        linkRejectReason, error);
            }
        }
    }

    private void stageQuantumBatch(int originX, int originZ) {
        if (!stagedQuantumDraws.isEmpty()) {
            quantumStagedThisFrame = false;
            quantumRejectReason = RejectReason.MESH_UPLOAD_FAILED;
            return;
        }
        if (frameQuantumCubes.isEmpty()) {
            quantumStagedThisFrame = true;
            quantumRejectReason = RejectReason.NONE;
            stagedQuantumCubeCount = 0;
            loggedQuantumTransientError = false;
            return;
        }
        try {
            ensureSharedMaterials();
            if (!stageCubeBatchMeshes(frameQuantumCubes, originX, originZ, stagedQuantumDraws)) {
                discardStagedDraws(stagedQuantumDraws);
                quantumRejectReason = RejectReason.MESH_UPLOAD_FAILED;
                return;
            }
            quantumStagedThisFrame = true;
            quantumRejectReason = RejectReason.NONE;
            stagedQuantumCubeCount = frameQuantumCubes.size();
            loggedQuantumTransientError = false;
        } catch (RuntimeException error) {
            discardStagedDraws(stagedQuantumDraws);
            quantumStagedThisFrame = false;
            quantumRejectReason = RejectReason.MESH_UPLOAD_FAILED;
            if (!loggedQuantumTransientError) {
                loggedQuantumTransientError = true;
                RemixClient.LOG.warn("GTSWN quantum particle native staging failed; falling back to host renderer this frame.",
                        error);
            }
        }
    }

    private boolean isLinkMixinVerified(Bridge b) {
        return mixinTracker.isVerified(BatchKind.LINK_NODES, b.linkMixinInstalled);
    }

    private boolean isQuantumMixinVerified(Bridge b) {
        return mixinTracker.isVerified(BatchKind.QUANTUM_PARTICLES, b.quantumMixinInstalled);
    }

    private void collectLinkNodes(Bridge b, World world, long worldTime, float partialTicks,
            double eyeX, double eyeY, double eyeZ, double maxDistSq,
            String tapMaterial, boolean collectVariantGroups, boolean voltageColors, int voltagePercent) {
        List<?> visible = b.visibleSources();
        if (visible == null || visible.isEmpty()) return;

        for (int i = 0, n = visible.size(); i < n; i++) {
            Object src = visible.get(i);
            if (src == null) continue;
            TileEntity host = b.sourceHost(src);
            if (host == null || host.isInvalid() || host.getWorldObj() != world) continue;
            double dx = (host.xCoord + 0.5) - eyeX;
            double dy = (host.yCoord + 0.5) - eyeY;
            double dz = (host.zCoord + 0.5) - eyeZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > maxDistSq) continue;
            if (!b.sourceValid(src)) continue;

            int side = b.sourceSide(src);
            if (side < 0 || side >= 6) continue;
            boolean energy = b.sourceEnergy(src);
            int machineRgb = b.sourceMachineRgb(src);
            int voltageRgb = b.voltageRgb(tapMaterial, voltageColors, machineRgb);
            int rings = voltageRgb < 0 ? 3 : b.voltageRings(voltagePercent);
            int variantKey = (voltageRgb << 3) | ((rings - 1) << 1) | (energy ? 0 : 1);

            double elapsed = b.installElapsed(src, worldTime, partialTicks);
            float a0 = (float) b.installAlpha(0, elapsed);
            float a1 = (float) b.installAlpha(1, elapsed);
            float a2 = (float) b.installAlpha(2, elapsed);
            float a3 = (float) b.installAlpha(3, elapsed);
            if (a0 <= 0.001f && a1 <= 0.001f && a2 <= 0.001f && a3 <= 0.001f) continue;

            var entry = new NodeEntry(host.xCoord, host.yCoord, host.zCoord, side,
                    energy, voltageRgb, rings, variantKey, distSq, a0, a1, a2, a3);
            frameNodes.add(entry);
            if (collectVariantGroups) {
                nodesByVariant.computeIfAbsent(variantKey, k -> new ArrayList<>()).add(entry);
                if (!variants.containsKey(variantKey)) {
                    neededNewVariants.add(variantKey);
                }
            }
        }
    }

    private void collectLinkParticles(Bridge b, float partialTicks,
            double eyeX, double eyeY, double eyeZ, double maxDistSq,
            boolean highMode, boolean voltageColors, int voltagePercent) {
        List<?> particles = b.linkParticles();
        if (particles == null || particles.isEmpty()) return;
        int effectivePercent = (highMode && voltageColors) ? voltagePercent : 0;
        double depth = b.linkNodeDepth();
        double relief = b.linkNodeRelief();
        float radius = (float) (0.0357 * b.tapParticleSizePercent() / 100.0);
        if (radius <= 0.001f) return;

        for (int i = 0, n = particles.size(); i < n; i++) {
            Object p = particles.get(i);
            if (p == null) continue;
            Object src = b.particleSource(p);
            if (src == null) continue;
            TileEntity host = b.sourceHost(src);
            if (host == null || host.isInvalid()) continue;
            int life = b.particleLife(p);
            if (life <= 0) continue;
            double ageF = b.particleAge(p) + (double) partialTicks;
            double progress = ageF / life;
            if (progress < 0.0 || progress > 1.0) continue;

            double u = b.particleU(p);
            double v = b.particleV(p);
            Object cell = highMode ? b.ensureParticleCell(p, u, v) : null;
            boolean energy = b.sourceEnergy(src);
            int side = b.sourceSide(src);
            double pDepth = b.particleDepth(cell, depth, relief, energy, progress);
            double wx = host.xCoord + b.pointCoordinate(side, 0, u, v, pDepth);
            double wy = host.yCoord + b.pointCoordinate(side, 1, u, v, pDepth);
            double wz = host.zCoord + b.pointCoordinate(side, 2, u, v, pDepth);

            double dx = wx - eyeX;
            double dy = wy - eyeY;
            double dz = wz - eyeZ;
            if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;

            b.ensureParticleColor(p, effectivePercent);
            float r = b.particleRed(p);
            float g = b.particleGreen(p);
            float bl = b.particleBlue(p);
            float bodyA = (float) b.particleOpacity(ageF, life, false);
            float glowA = (float) b.particleOpacity(ageF, life, true);
            if (bodyA <= 0.01f && glowA <= 0.01f) continue;

            frameLinkCubes.add(new CubeEntry(wx, wy, wz, radius, r, g, bl, bodyA, glowA));
        }
    }

    private void collectQuantumParticles(Bridge b, float partialTicks, double eyeX, double eyeY, double eyeZ) {
        List<?> particles = b.quantumParticles();
        if (particles == null || particles.isEmpty()) return;
        int dist = Math.max(1, Math.min(256, b.quantumRenderDistance()));
        double maxDistSq = (double) dist * dist;
        double sizeMult = b.quantumSizeMultiplier(b.quantumParticleSizePercent());

        for (int i = 0, n = particles.size(); i < n; i++) {
            Object p = particles.get(i);
            if (p == null || !b.qParticleTickValid(p)) continue;
            int life = b.qParticleLifetime(p);
            if (life <= 0) continue;
            double wx = b.qParticlePrevX(p) + (b.qParticleX(p) - b.qParticlePrevX(p)) * (double) partialTicks;
            double wy = b.qParticlePrevY(p) + (b.qParticleY(p) - b.qParticlePrevY(p)) * (double) partialTicks;
            double wz = b.qParticlePrevZ(p) + (b.qParticleZ(p) - b.qParticlePrevZ(p)) * (double) partialTicks;
            double dx = wx - eyeX;
            double dy = wy - eyeY;
            double dz = wz - eyeZ;
            if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;

            double ageF = b.qParticleAge(p) + (double) partialTicks;
            double lifeFrac = ageF / (double) life;
            float baseA = (float) (Math.min(1.0, (ageF + 1.0) / 3.0) * Math.max(0.0, 1.0 - lifeFrac));
            float bodyA = baseA * 0.72f;
            float glowA = baseA * 0.20f;
            if (bodyA <= 0.01f && glowA <= 0.01f) continue;

            float radius = (float) (b.qParticleRadius(p) * sizeMult);
            if (radius <= 0.001f) continue;
            frameQuantumCubes.add(new CubeEntry(wx, wy, wz, radius,
                    b.qParticleRed(p), b.qParticleGreen(p), b.qParticleBlue(p), bodyA, glowA));
        }
    }

    private void collectQuantumLights(Bridge b, World world, double eyeX, double eyeY, double eyeZ,
            int originX, int originZ) {
        Set<?> nodes = b.quantumNodes();
        if (nodes == null || nodes.isEmpty()) return;
        float userScale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.DECORATIVE);
        if (userScale <= 0f) return;

        var candidates = new ArrayList<QuantumLightCandidate>(Math.min(nodes.size(), 32));
        for (Object obj : nodes) {
            if (!(obj instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != world) continue;
            double wx = tile.xCoord + 0.5;
            double wy = tile.yCoord + 0.5;
            double wz = tile.zCoord + 0.5;
            double dx = wx - eyeX;
            double dy = wy - eyeY;
            double dz = wz - eyeZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > 48.0 * 48.0) continue;
            candidates.add(new QuantumLightCandidate(tile.xCoord, tile.yCoord, tile.zCoord, distSq));
        }
        if (candidates.size() > MAX_QUANTUM_LIGHTS) {
            candidates.sort(Comparator.comparingDouble(QuantumLightCandidate::distSq));
        }
        int limit = Math.min(MAX_QUANTUM_LIGHTS, candidates.size());
        for (int i = 0; i < limit; i++) {
            var c = candidates.get(i);
            selectedQuantumLights.put(new QuantumLightKey(c.x(), c.y(), c.z()),
                    new QuantumLightPlacement(
                            (float) (c.x() + 0.5 - originX),
                            (float) (c.y() + 0.5),
                            (float) (c.z() + 0.5 - originZ),
                            0.38f, 0.88f, 1.0f,
                            0.22f, 145.0f * userScale));
        }
    }

    private boolean prepareAndUpdateHexTextures(Bridge b, double timeSeconds, float opacity) {
        var patchEntries = new ArrayList<TextureBatchEntry>();
        pendingVariantPatches.clear();

        for (var mapEntry : nodesByVariant.entrySet()) {
            List<NodeEntry> nodes = mapEntry.getValue();
            if (nodes.isEmpty()) continue;
            NodeEntry sample = nodes.get(0);
            VariantAsset asset;
            try {
                asset = ensureVariant(mapEntry.getKey());
            } catch (RuntimeException error) {
                linkRejectReason = RejectReason.TEXTURE_UPDATE_FAILED;
                pendingVariantPatches.clear();
                if (!loggedLinkTransientError) {
                    loggedLinkTransientError = true;
                    RemixClient.LOG.warn("GTSWN hex variant creation failed; keeping host renderer this frame.", error);
                }
                return false;
            }
            if (asset == null) {
                linkRejectReason = RejectReason.VARIANT_LIMIT_EXCEEDED;
                pendingVariantPatches.clear();
                return false;
            }
            if (Double.isNaN(asset.lastTime) || Math.abs(timeSeconds - asset.lastTime) >= TEXTURE_UPDATE_MIN_DT
                    || Math.abs(opacity - asset.lastOpacity) >= 0.01f) {
                b.writeFrame(timeSeconds, sample.energy(), sample.voltageRgb(), sample.rings() * 25,
                        baseArgbScratch, glowArgbScratch);
                float pulseAvg = GtswnWirelessVisualMath.packCombinedHexFrame(
                        baseArgbScratch, glowArgbScratch, opacity, asset.albedoScratch, asset.emissiveScratch);
                pendingVariantPatches.add(new PendingVariantPatch(asset, pulseAvg));
                patchEntries.add(singlePatchEntry(asset.albedoTex, asset.albedoFormat, asset.albedoScratch));
                patchEntries.add(singlePatchEntry(asset.emissiveTex, TextureFormat.RGBA8_UNORM, asset.emissiveScratch));
            }
        }

        if (!patchEntries.isEmpty()) {
            try {
                var patchInfo = new TexturePatchInfo();
                patchInfo.entries = patchEntries.toArray(new TextureBatchEntry[0]);
                api.updateTextureFromMemory(patchInfo);
            } catch (RuntimeException error) {
                linkRejectReason = RejectReason.TEXTURE_UPDATE_FAILED;
                pendingVariantPatches.clear();
                if (!loggedLinkTransientError) {
                    loggedLinkTransientError = true;
                    RemixClient.LOG.warn("GTSWN hex texture update failed; keeping host renderer this frame.", error);
                }
                return false;
            }
            for (int i = 0, n = pendingVariantPatches.size(); i < n; i++) {
                var applied = pendingVariantPatches.get(i);
                applied.asset().lastTime = timeSeconds;
                applied.asset().lastOpacity = opacity;
                applied.asset().pulseAvg = applied.pulseAvg();
            }
            pendingVariantPatches.clear();
        }
        return true;
    }

    private boolean stageHexCapMeshes(Bridge b, int originX, int originZ) {
        int cellCount = b.cellCount;
        int[] rings = b.cellRing;
        float[][] texU = b.cellTexU;
        float[][] texV = b.cellTexV;

        for (var mapEntry : nodesByVariant.entrySet()) {
            List<NodeEntry> nodes = mapEntry.getValue();
            if (nodes.isEmpty()) continue;
            VariantAsset asset = variants.get(mapEntry.getKey());
            if (asset == null || asset.material == null) {
                linkRejectReason = RejectReason.VARIANT_LIMIT_EXCEEDED;
                return false;
            }

            if (asset.caps.matches(nodes, originX, originZ)) {
                stagedLinkDraws.add(asset.caps.draw);
                continue;
            }
            asset.caps.evict(activeMeshes);
            int quadCount = 0;
            for (int n = 0; n < nodes.size(); n++) {
                NodeEntry node = nodes.get(n);
                for (int c = 0; c < cellCount; c++) {
                    if (node.ringAlpha(rings[c]) > 0.001f) quadCount += 2;
                }
            }
            if (quadCount == 0) continue;

            int vertexCount = quadCount * 4;
            var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, out -> {
                for (int n = 0; n < nodes.size(); n++) {
                    NodeEntry node = nodes.get(n);
                    float bx = node.x() - originX;
                    float by = node.y();
                    float bz = node.z() - originZ;
                    int side = node.side();
                    float[] axes = GtswnWirelessVisualMath.faceAxes(side);
                    float nx = axes[0], ny = axes[1], nz = axes[2];
                    float[][] sideCaps = capCoords[side];

                    for (int c = 0; c < cellCount; c++) {
                        float ringA = node.ringAlpha(rings[c]);
                        if (ringA <= 0.001f) continue;
                        int abgr = GtswnWirelessVisualMath.packAbgr(1.0f, 1.0f, 1.0f, ringA);
                        float[] pts = sideCaps[c];
                        float[] uArr = texU[c];
                        float[] vArr = texV[c];
                        // Quad 1: corners 1, 2, 3, 4
                        for (int k = 1; k <= 4; k++) {
                            int p = k * 3;
                            GtswnWirelessVisualMath.writeVertex(out,
                                    bx + pts[p], by + pts[p + 1], bz + pts[p + 2],
                                    nx, ny, nz, uArr[k], vArr[k], abgr);
                        }
                        // Quad 2: corners 4, 5, 6, 7
                        for (int k = 4; k <= 7; k++) {
                            int p = k * 3;
                            GtswnWirelessVisualMath.writeVertex(out,
                                    bx + pts[p], by + pts[p + 1], bz + pts[p + 2],
                                    nx, ny, nz, uArr[k], vArr[k], abgr);
                        }
                    }
                }
                out.flip();
                return new MeshUploader.WrittenSurface(vertexCount, asset.material);
            });

            Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
            if (mesh == null || !mesh.available()) {
                return false;
            }
            stagedLinkDraws.add(asset.caps.store(nodes, originX, originZ, mesh, alphaEmissiveBlendPtr, quadCount));
        }
        return true;
    }

    private boolean stageReliefWallMesh(double timeSeconds, float opacity, int voltagePercent,
                                        int originX, int originZ) {
        if (lastReliefVoltage == voltagePercent && lastReliefOpacity == opacity
                && timeSeconds >= lastReliefTime && timeSeconds - lastReliefTime < RELIEF_UPDATE_MIN_DT
                && reliefCache.matches(frameNodes, originX, originZ)) {
            stagedLinkDraws.add(reliefCache.draw);
            return true;
        }
        reliefCache.evict(activeMeshes);
        bridge.fillBrightness(timeSeconds, cellLightScratch);
        int cellCount = bridge.cellCount;
        int[] rings = bridge.cellRing;
        int quadCount = 0;
        for (int n = 0; n < frameNodes.size(); n++) {
            NodeEntry node = frameNodes.get(n);
            for (int c = 0; c < cellCount; c++) {
                if (node.ringAlpha(rings[c]) > 0.001f) quadCount += 6;
            }
        }
        if (quadCount == 0) return true;

        int vertexCount = quadCount * 4;
        var source = new MeshUploader.Source(vertexCount, false, MeshUploader.Topology.QUADS, out -> {
            for (int n = 0; n < frameNodes.size(); n++) {
                NodeEntry node = frameNodes.get(n);
                float bx = node.x() - originX;
                float by = node.y();
                float bz = node.z() - originZ;
                int side = node.side();
                float[] axes = GtswnWirelessVisualMath.faceAxes(side);
                float nx = axes[0], ny = axes[1], nz = axes[2];
                double[] lights = cellLightScratch[node.energy() ? 0 : 1];
                float[][][] sideWalls = wallCoords[side];

                for (int c = 0; c < cellCount; c++) {
                    int ring = rings[c];
                    float ringA = node.ringAlpha(ring);
                    if (ringA <= 0.001f) continue;

                    boolean isVolt = bridge.voltageCell(ring, node.voltageRgb(), voltagePercent);
                    float r, g, b;
                    if (isVolt) {
                        int rgb = bridge.cellRgb(ring, node.energy(), node.voltageRgb(), voltagePercent);
                        r = ((rgb >>> 16) & 0xFF) * (1.0f / 255.0f);
                        g = ((rgb >>> 8) & 0xFF) * (1.0f / 255.0f);
                        b = (rgb & 0xFF) * (1.0f / 255.0f);
                    } else if (node.energy()) {
                        r = 1.0f;
                        g = 0.70f;
                        b = 0.14f;
                    } else {
                        r = 0.87f;
                        g = 0.30f;
                        b = 1.0f;
                    }
                    float alpha = (float) (opacity * (0.25 + 0.60 * lights[c]) * ringA);
                    int abgr = GtswnWirelessVisualMath.packAbgr(r, g, b, alpha);
                    float[][] cellWalls = sideWalls[c];
                    for (int e = 0; e < 6; e++) {
                        float[] w = cellWalls[e];
                        GtswnWirelessVisualMath.writeQuad(out,
                                bx + w[0], by + w[1], bz + w[2],
                                bx + w[3], by + w[4], bz + w[5],
                                bx + w[6], by + w[7], bz + w[8],
                                bx + w[9], by + w[10], bz + w[11],
                                nx, ny, nz, abgr);
                    }
                }
            }
            out.flip();
            return new MeshUploader.WrittenSurface(vertexCount, reliefMaterial);
        });

        Mesh mesh = uploader.upload(scene.entities(), List.of(source), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (mesh == null || !mesh.available()) return false;
        stagedLinkDraws.add(reliefCache.store(frameNodes, originX, originZ, mesh, alphaEmissiveBlendPtr, quadCount));
        lastReliefTime = timeSeconds;
        lastReliefVoltage = voltagePercent;
        lastReliefOpacity = opacity;
        return true;
    }

    private boolean stageCubeBatchMeshes(List<CubeEntry> cubes, int originX, int originZ, List<StagedDraw> targetDraws) {
        int count = cubes.size();
        if (count == 0) return true;
        int quadsPerBatch = count * 6;
        int verticesPerBatch = quadsPerBatch * 4;

        // 1) Crisp glowing inner cube bodies
        var coreSource = new MeshUploader.Source(verticesPerBatch, false, MeshUploader.Topology.QUADS, out -> {
            for (int i = 0; i < count; i++) {
                CubeEntry c = cubes.get(i);
                GtswnWirelessVisualMath.writeCubeQuads(out,
                        (float) (c.x() - originX), (float) c.y(), (float) (c.z() - originZ),
                        c.radius(), c.r(), c.g(), c.b(), c.bodyAlpha(),
                        GtswnWirelessVisualMath.DEFAULT_CUBE_SHADE);
            }
            out.flip();
            return new MeshUploader.WrittenSurface(verticesPerBatch, cubeCoreMaterial);
        });
        Mesh coreMesh = uploader.upload(scene.entities(), List.of(coreSource), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (coreMesh == null || !coreMesh.available()) {
            return false;
        }
        targetDraws.add(new StagedDraw(coreMesh, alphaEmissiveBlendPtr, quadsPerBatch));

        // 2) Soft additive outer neon halo shells
        var haloSource = new MeshUploader.Source(verticesPerBatch, false, MeshUploader.Topology.QUADS, out -> {
            for (int i = 0; i < count; i++) {
                CubeEntry c = cubes.get(i);
                float ga = c.glowAlpha();
                GtswnWirelessVisualMath.writeCubeQuads(out,
                        (float) (c.x() - originX), (float) c.y(), (float) (c.z() - originZ),
                        c.radius() * GtswnWirelessVisualMath.PARTICLE_HALO_SCALE,
                        c.r() * ga, c.g() * ga, c.b() * ga, 1.0f,
                        GtswnWirelessVisualMath.DEFAULT_CUBE_SHADE);
            }
            out.flip();
            return new MeshUploader.WrittenSurface(verticesPerBatch, cubeHaloMaterial);
        });
        Mesh haloMesh = uploader.upload(scene.entities(), List.of(haloSource), MeshUploader.DepthWinding.REMIX, null).mesh();
        if (haloMesh == null || !haloMesh.available()) {
            return false;
        }
        targetDraws.add(new StagedDraw(haloMesh, additiveHaloBlendPtr, quadsPerBatch));
        return true;
    }

    private void discardAllStagedSafely(String stage) {
        discardStagedSafely(stagedLinkDraws, stage + "-link");
        discardStagedSafely(stagedQuantumDraws, stage + "-quantum");
    }

    private void discardStagedSafely(List<StagedDraw> staged, String stage) {
        if (staged.isEmpty()) return;
        try {
            GtswnBatchCommitter.discardStaged(staged);
        } catch (RuntimeException | LinkageError error) {
            cleanupGuard.recordStagedCleanupFailure();
            if (!loggedCleanupFailure) {
                loggedCleanupFailure = true;
                RemixClient.LOG.warn("GTSWN staged mesh discard ({}) failed; retaining handle for retry.", stage, error);
            }
        }
    }

    private void discardStagedDraws(List<StagedDraw> staged) {
        discardStagedSafely(staged, "stage");
    }

    private void clearLightsSafely() {
        try {
            clearLights();
        } catch (RuntimeException | LinkageError lightError) {
            if (!loggedLightsTransientError) {
                loggedLightsTransientError = true;
                RemixClient.LOG.warn("GTSWN analytic light cleanup failed.", lightError);
            }
        }
    }

    private void handleCleanupFailure(String stage, Throwable error) {
        cleanupGuard.recordFailure(activeInstances, activeMeshes, stagedLinkDraws, stagedQuantumDraws);
        linkStagedThisFrame = false;
        quantumStagedThisFrame = false;
        linkSubmittedThisFrame = false;
        quantumSubmittedThisFrame = false;
        linkRejectReason = RejectReason.MESH_UPLOAD_FAILED;
        quantumRejectReason = RejectReason.MESH_UPLOAD_FAILED;
        lastNodeCount = 0;
        lastCubeCount = 0;
        lastLightCount = 0;
        clearLightsSafely();
        if (!loggedCleanupFailure) {
            loggedCleanupFailure = true;
            RemixClient.LOG.warn(
                    "GTSWN native {} cleanup incomplete (unremovedInstances={}, remainingMeshes={}); "
                            + "aborting native frame submission until remnants clear.",
                    stage, activeInstances.size(), activeMeshes.size(), error);
        }
    }

    private void updateNodeLights(int originX, int originZ, int voltagePercent) {
        if (frameNodes.isEmpty()) return;
        float userScale = BlockLightIntensityControls.get(BlockLightIntensityControls.Category.DECORATIVE);
        if (userScale <= 0f) return;

        if (frameNodes.size() > MAX_NODE_LIGHTS) frameNodes.sort(NEAREST_NODE);
        int limit = Math.min(MAX_NODE_LIGHTS, frameNodes.size());
        for (int i = 0; i < limit; i++) {
            NodeEntry node = frameNodes.get(i);
            float avgInstall = (node.a0() + node.a1() + node.a2() + node.a3()) * 0.25f;
            if (avgInstall <= 0.05f) continue;

            GtswnWirelessVisualMath.computeNodeLightColor(node.energy(), node.voltageRgb(), voltagePercent, lightRgbScratch);
            VariantAsset asset = variants.get(node.variantKey());
            float pulseBoost = asset != null ? (0.85f + 0.35f * asset.pulseAvg) : 1.0f;
            float radiance = GtswnWirelessVisualMath.NODE_LIGHT_BASE_RADIANCE * userScale * avgInstall * pulseBoost;

            float[] axes = GtswnWirelessVisualMath.faceAxes(node.side());
            float px = (node.x() + 0.5f + axes[0] * GtswnWirelessVisualMath.NODE_LIGHT_NORMAL_OFFSET) - originX;
            float py = node.y() + 0.5f + axes[1] * GtswnWirelessVisualMath.NODE_LIGHT_NORMAL_OFFSET;
            float pz = (node.z() + 0.5f + axes[2] * GtswnWirelessVisualMath.NODE_LIGHT_NORMAL_OFFSET) - originZ;

            // Quantize radiance slightly to keep RetainedLightRegistry updates smooth without thrashing.
            float qRad = Math.round(radiance * 2.0f) * 0.5f;
            selectedNodeLights.put(
                    new NodeLightKey(node.x(), node.y(), node.z(), node.side()),
                    new NodeLightPlacement(
                            px, py, pz,
                            axes[0], axes[1], axes[2],
                            axes[3], axes[4], axes[5],
                            axes[6], axes[7], axes[8],
                            lightRgbScratch[0] * qRad,
                            lightRgbScratch[1] * qRad,
                            lightRgbScratch[2] * qRad));
        }
    }

    private void reconcileLights() {
        if (!selectedNodeLights.isEmpty() || nodeLights.size() > 0) {
            nodeLights.reconcile(selectedNodeLights);
            nodeLights.drawAll();
        }
        if (!selectedQuantumLights.isEmpty() || quantumLights.size() > 0) {
            quantumLights.reconcile(selectedQuantumLights);
            quantumLights.drawAll();
        }
    }

    private void clearLights() {
        selectedNodeLights.clear();
        selectedQuantumLights.clear();
        if (nodeLights.size() > 0) {
            nodeLights.reconcile(selectedNodeLights);
            nodeLights.drawAll();
        }
        if (quantumLights.size() > 0) {
            quantumLights.reconcile(selectedQuantumLights);
            quantumLights.drawAll();
        }
    }

    private void ensureGeometry(Bridge b, double depth, double relief) {
        if (capCoords != null && Double.compare(cachedDepth, depth) == 0 && Double.compare(cachedRelief, relief) == 0) {
            return;
        }
        evictNodeMeshes();
        Object geom = b.newGeometry(depth, relief);
        int cellCount = b.cellCount;
        capCoords = new float[6][cellCount][24];
        wallCoords = new float[6][cellCount][6][12];
        cellDepths = new double[cellCount];
        if (cellLightScratch == null || cellLightScratch[0].length != cellCount) {
            cellLightScratch = new double[2][cellCount];
        }
        for (int c = 0; c < cellCount; c++) {
            double d1 = b.geometryDepth(geom, c);
            cellDepths[c] = d1;
            for (int side = 0; side < 6; side++) {
                double[] surf = b.geometrySurface(geom, side, c);
                float[] dstCap = capCoords[side][c];
                for (int i = 0; i < 24; i++) dstCap[i] = (float) surf[i];

                for (int e = 0; e < 6; e++) {
                    double u0 = b.cellWallU[c][e];
                    double v0 = b.cellWallV[c][e];
                    double u1 = b.cellWallU[c][e + 1];
                    double v1 = b.cellWallV[c][e + 1];
                    float[] w = wallCoords[side][c][e];
                    w[0] = (float) b.pointCoordinate(side, 0, u0, v0, 0.001);
                    w[1] = (float) b.pointCoordinate(side, 1, u0, v0, 0.001);
                    w[2] = (float) b.pointCoordinate(side, 2, u0, v0, 0.001);
                    w[3] = (float) b.pointCoordinate(side, 0, u1, v1, 0.001);
                    w[4] = (float) b.pointCoordinate(side, 1, u1, v1, 0.001);
                    w[5] = (float) b.pointCoordinate(side, 2, u1, v1, 0.001);
                    w[6] = (float) b.pointCoordinate(side, 0, u1, v1, d1);
                    w[7] = (float) b.pointCoordinate(side, 1, u1, v1, d1);
                    w[8] = (float) b.pointCoordinate(side, 2, u1, v1, d1);
                    w[9] = (float) b.pointCoordinate(side, 0, u0, v0, d1);
                    w[10] = (float) b.pointCoordinate(side, 1, u0, v0, d1);
                    w[11] = (float) b.pointCoordinate(side, 2, u0, v0, d1);
                }
            }
        }
        cachedDepth = depth;
        cachedRelief = relief;
    }

    private void ensureSharedMaterials() {
        if (alphaEmissiveBlend == null) {
            alphaEmissiveBlend = InstanceInfoBlendEXT.textureTimesVertexColorAlphaBlend(6);
            alphaEmissiveBlend.alphaTestEnabled = 1;
            alphaEmissiveBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER;
            alphaEmissiveBlendPtr = alphaEmissiveBlend.allocNative(0);
            if (alphaEmissiveBlendPtr == 0) {
                alphaEmissiveBlend = null;
                throw new IllegalStateException("Unable to allocate GTSWN alpha-emissive blend state");
            }
        }
        if (additiveHaloBlend == null) {
            additiveHaloBlend = InstanceInfoBlendEXT.textureTimesVertexColor();
            additiveHaloBlend.alphaBlendEnabled = 1;
            additiveHaloBlend.srcColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveHaloBlend.dstColorBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveHaloBlend.srcAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ZERO;
            additiveHaloBlend.dstAlphaBlendFactor = InstanceInfoBlendEXT.VK_BLEND_FACTOR_ONE;
            additiveHaloBlend.alphaTestEnabled = 0;
            additiveHaloBlend.alphaTestCompareOp = InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS;
            additiveHaloBlendPtr = additiveHaloBlend.allocNative(0);
            if (additiveHaloBlendPtr == 0) {
                additiveHaloBlend = null;
                throw new IllegalStateException("Unable to allocate GTSWN additive halo blend state");
            }
        }
        if (whiteTexture == 0) {
            ByteBuffer px = MemoryUtil.memAlloc(4);
            try {
                px.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).flip();
                whiteTexture = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                        .hash(NEXT_HASH.getAndIncrement())
                        .size(1, 1)
                        .format(TextureFormat.RGBA8_UNORM)
                        .purpose(TexturePurpose.COLOR)
                        .pixelData(px)
                        .build());
            } finally {
                MemoryUtil.memFree(px);
            }
        }
        if (reliefMaterial == null) {
            reliefMaterial = createAlphaEmissiveMaterial(whiteTexture, whiteTexture,
                    GtswnWirelessVisualMath.RELIEF_WALL_EMISSIVE_INTENSITY, 0);
        }
        if (cubeCoreMaterial == null) {
            cubeCoreMaterial = createAlphaEmissiveMaterial(whiteTexture, whiteTexture,
                    GtswnWirelessVisualMath.PARTICLE_CORE_EMISSIVE_INTENSITY, 0);
        }
        if (cubeHaloMaterial == null) {
            var opaque = MaterialInfoOpaqueEXT.builder()
                    .albedoConstant(1f, 1f, 1f)
                    .roughnessConstant(1f)
                    .metallicConstant(0f)
                    .blendEnabled(true)
                    .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_COLOR_EMISSIVE)
                    .useDrawCallAlphaState(true)
                    .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_ALWAYS)
                    .alphaReferenceValue(0)
                    .build();
            cubeHaloMaterial = scene.entityMaterials().create(MaterialInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .albedoTexture(whiteTexture)
                    .emissiveTexture(whiteTexture)
                    .emissiveIntensity(GtswnWirelessVisualMath.PARTICLE_HALO_EMISSIVE_INTENSITY)
                    .filterMode(0)
                    .opaqueExt(opaque)
                    .build());
        }
    }

    private VariantAsset ensureVariant(int key) {
        VariantAsset existing = variants.get(key);
        if (existing != null) return existing;
        if (variants.size() >= MAX_VARIANTS) return null;

        int albedoFormat = RemixClient.angelicaLoaded() ? TextureFormat.RGBA8_UNORM : TextureFormat.RGBA8_SRGB;
        ByteBuffer albedoScratch = MemoryUtil.memCalloc(GtswnWirelessVisualMath.HEX_TEX_PIXELS * 4);
        ByteBuffer emissiveScratch = MemoryUtil.memCalloc(GtswnWirelessVisualMath.HEX_TEX_PIXELS * 4);
        long albedoTex = 0;
        long emissiveTex = 0;
        Material mat = null;
        try {
            albedoTex = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(GtswnWirelessVisualMath.HEX_TEX_SIZE, GtswnWirelessVisualMath.HEX_TEX_SIZE)
                    .format(albedoFormat)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(albedoScratch)
                    .build());
            emissiveTex = scene.textures().createFromMemory(TextureFromMemoryInfo.builder()
                    .hash(NEXT_HASH.getAndIncrement())
                    .size(GtswnWirelessVisualMath.HEX_TEX_SIZE, GtswnWirelessVisualMath.HEX_TEX_SIZE)
                    .format(TextureFormat.RGBA8_UNORM)
                    .purpose(TexturePurpose.COLOR)
                    .pixelData(emissiveScratch)
                    .build());
            mat = createAlphaEmissiveMaterial(albedoTex, emissiveTex,
                    GtswnWirelessVisualMath.HEX_CAP_EMISSIVE_INTENSITY, 1);
            var asset = new VariantAsset(albedoTex, emissiveTex, albedoFormat, mat, albedoScratch, emissiveScratch);
            variants.put(key, asset);
            return asset;
        } catch (RuntimeException | LinkageError error) {
            if (mat != null) try { mat.close(); } catch (RuntimeException ignored) {}
            if (albedoTex != 0) try { scene.textures().destroy(albedoTex); } catch (RuntimeException ignored) {}
            if (emissiveTex != 0) try { scene.textures().destroy(emissiveTex); } catch (RuntimeException ignored) {}
            MemoryUtil.memFree(albedoScratch);
            MemoryUtil.memFree(emissiveScratch);
            throw error;
        }
    }

    private Material createAlphaEmissiveMaterial(long albedoTex, long emissiveTex, float intensity, int filterMode) {
        var opaque = MaterialInfoOpaqueEXT.builder()
                .albedoConstant(1f, 1f, 1f)
                .roughnessConstant(0.25f)
                .metallicConstant(0f)
                .blendEnabled(true)
                .blendType(MaterialInfoOpaqueEXT.BLEND_TYPE_ALPHA_EMISSIVE)
                .useDrawCallAlphaState(true)
                .alphaTestType(InstanceInfoBlendEXT.VK_COMPARE_OP_GREATER)
                .alphaReferenceValue(6)
                .build();
        return scene.entityMaterials().create(MaterialInfo.builder()
                .hash(NEXT_HASH.getAndIncrement())
                .albedoTexture(albedoTex)
                .emissiveTexture(emissiveTex)
                .emissiveIntensity(intensity)
                .filterMode(filterMode)
                .opaqueExt(opaque)
                .build());
    }

    private static TextureBatchEntry singlePatchEntry(long handle, int format, ByteBuffer data) {
        var patch = new TexturePatch();
        patch.dstX = 0;
        patch.dstY = 0;
        patch.width = GtswnWirelessVisualMath.HEX_TEX_SIZE;
        patch.height = GtswnWirelessVisualMath.HEX_TEX_SIZE;
        patch.rowPitch = GtswnWirelessVisualMath.HEX_TEX_SIZE * 4;
        patch.format = format;
        patch.pixelData = data;
        var entry = new TextureBatchEntry();
        entry.handle = handle;
        entry.patches = new TexturePatch[]{patch};
        return entry;
    }

    private void evictNodeMeshes() {
        reliefCache.evict(activeMeshes);
        for (var asset : variants.values()) asset.caps.evict(activeMeshes);
    }

    private void retireFrameMeshes() {
        GtswnBatchCommitter.retireActive(activeInstances, activeMeshes);
    }

    private void releaseVariants() {
        pendingVariantPatches.clear();
        for (var asset : variants.values()) {
            if (!asset.tryRelease(scene)) {
                retiredVariants.add(asset);
            }
        }
        variants.clear();
        drainRetiredVariants();
    }

    private void drainRetiredVariants() {
        Iterator<VariantAsset> it = retiredVariants.iterator();
        while (it.hasNext()) {
            if (it.next().tryRelease(scene)) {
                it.remove();
            }
        }
    }

    private void clearScratchLists() {
        frameNodes.clear();
        for (var list : nodesByVariant.values()) list.clear();
        neededNewVariants.clear();
        frameLinkCubes.clear();
        frameQuantumCubes.clear();
        lastNodeCount = 0;
        lastCubeCount = 0;
        lastLightCount = 0;
    }

    private void closeSharedMaterials() {
        if (reliefMaterial != null) {
            try {
                reliefMaterial.close();
                reliefMaterial = null;
            } catch (RuntimeException | LinkageError ignored) {}
        }
        if (cubeCoreMaterial != null) {
            try {
                cubeCoreMaterial.close();
                cubeCoreMaterial = null;
            } catch (RuntimeException | LinkageError ignored) {}
        }
        if (cubeHaloMaterial != null) {
            try {
                cubeHaloMaterial.close();
                cubeHaloMaterial = null;
            } catch (RuntimeException | LinkageError ignored) {}
        }
    }

    private void destroyWhiteTexture() {
        if (whiteTexture != 0 && reliefMaterial == null && cubeCoreMaterial == null && cubeHaloMaterial == null) {
            try {
                scene.textures().destroy(whiteTexture);
                whiteTexture = 0;
            } catch (RuntimeException | LinkageError ignored) {}
        }
    }

    void clearWorld() {
        resetFrameState();
        evictNodeMeshes();
        SceneCleanup.runAll(
                () -> cleanupGuard.cleanupExplicitly(activeInstances, activeMeshes, stagedLinkDraws, stagedQuantumDraws),
                this::releaseVariants,
                this::clearLights,
                this::clearScratchLists);
    }

    void releaseTextures() {
        resetFrameState();
        evictNodeMeshes();
        SceneCleanup.runAll(
                () -> cleanupGuard.cleanupExplicitly(activeInstances, activeMeshes, stagedLinkDraws, stagedQuantumDraws),
                this::closeSharedMaterials,
                this::releaseVariants,
                this::destroyWhiteTexture);
    }

    @Override
    public void close() {
        SceneCleanup.runAll(this::clearWorld, this::releaseTextures, () -> {
            if (alphaEmissiveBlend != null) {
                alphaEmissiveBlend.freeNative();
                alphaEmissiveBlend = null;
                alphaEmissiveBlendPtr = 0;
            }
            if (additiveHaloBlend != null) {
                additiveHaloBlend.freeNative();
                additiveHaloBlend = null;
                additiveHaloBlendPtr = 0;
            }
        });
    }

    private void failPass(Throwable error) {
        if (!failed) {
            failed = true;
            RemixClient.LOG.warn("RTX Remix GTSWN wireless pass unavailable; falling back to host renderer.", error);
        }
        try {
            clearWorld();
        } catch (RuntimeException | LinkageError cleanup) {
            RemixClient.LOG.warn("RTX Remix GTSWN cleanup failed after pass error.", cleanup);
        }
    }

    private void logTransientFailure(String stage, RuntimeException error) {
        if (!loggedLinkTransientError || !loggedQuantumTransientError) {
            loggedLinkTransientError = true;
            loggedQuantumTransientError = true;
            RemixClient.LOG.warn("RTX Remix GTSWN {} failed; keeping host renderer this frame.", stage, error);
        }
    }

    private Bridge ensureBridge() {
        if (bridgeChecked) return bridge;
        bridgeChecked = true;
        bridge = Bridge.tryLoad();
        return bridge;
    }

    private record PendingVariantPatch(VariantAsset asset, float pulseAvg) {}

    @Lwjgl3Aware
    private static final class VariantAsset {
        long albedoTex;
        long emissiveTex;
        final int albedoFormat;
        Material material;
        final ByteBuffer albedoScratch;
        final ByteBuffer emissiveScratch;
        double lastTime = Double.NaN;
        float lastOpacity = -1f;
        float pulseAvg;
        boolean scratchFreed;
        final NodeMeshCache caps = new NodeMeshCache();

        VariantAsset(long albedoTex, long emissiveTex, int albedoFormat, Material material,
                ByteBuffer albedoScratch, ByteBuffer emissiveScratch) {
            this.albedoTex = albedoTex;
            this.emissiveTex = emissiveTex;
            this.albedoFormat = albedoFormat;
            this.material = material;
            this.albedoScratch = albedoScratch;
            this.emissiveScratch = emissiveScratch;
        }

        boolean tryRelease(RendererScene scene) {
            if (!scratchFreed) {
                scratchFreed = true;
                MemoryUtil.memFree(albedoScratch);
                MemoryUtil.memFree(emissiveScratch);
            }
            if (material != null) {
                try {
                    material.close();
                    material = null;
                } catch (RuntimeException | LinkageError ignored) {
                    return false;
                }
            }
            if (albedoTex != 0) {
                try {
                    scene.textures().destroy(albedoTex);
                    albedoTex = 0;
                } catch (RuntimeException | LinkageError ignored) {}
            }
            if (emissiveTex != 0) {
                try {
                    scene.textures().destroy(emissiveTex);
                    emissiveTex = 0;
                } catch (RuntimeException | LinkageError ignored) {}
            }
            return material == null && albedoTex == 0 && emissiveTex == 0;
        }
    }

    // Positions are relative to the render origin. Camera distance only orders lights.
    // Keep immutable node records and compare the geometry exactly, including the install fade.
    private static final class NodeMeshCache {
        private StagedDraw draw;
        private List<NodeEntry> layout = List.of();
        private int originX;
        private int originZ;

        boolean matches(List<NodeEntry> nodes, int x, int z) {
            return draw != null && draw.mesh().available() && originX == x && originZ == z
                    && sameLayout(layout, nodes);
        }

        StagedDraw store(List<NodeEntry> nodes, int x, int z, Mesh mesh, long blend, int quads) {
            layout = List.copyOf(nodes);
            originX = x;
            originZ = z;
            draw = new StagedDraw(mesh, blend, quads, true);
            return draw;
        }

        void evict(List<Mesh> retireAfterInstances) {
            if (draw == null) return;
            retireAfterInstances.add(draw.mesh());
            draw = null;
            layout = List.of();
        }
    }

    static boolean sameLayout(List<NodeEntry> previous, List<NodeEntry> current) {
        if (previous.size() != current.size()) return false;
        for (int i = 0; i < previous.size(); i++) {
            NodeEntry a = previous.get(i), b = current.get(i);
            if (a.x != b.x || a.y != b.y || a.z != b.z || a.side != b.side || a.energy != b.energy
                    || a.voltageRgb != b.voltageRgb || a.rings != b.rings || a.variantKey != b.variantKey
                    || a.a0 != b.a0 || a.a1 != b.a1 || a.a2 != b.a2 || a.a3 != b.a3) return false;
        }
        return true;
    }

    record NodeEntry(int x, int y, int z, int side, boolean energy, int voltageRgb, int rings,
                             int variantKey, double distSq, float a0, float a1, float a2, float a3) {
        float ringAlpha(int ring) {
            return switch (ring) {
                case 0 -> a0;
                case 1 -> a1;
                case 2 -> a2;
                case 3 -> a3;
                default -> 0f;
            };
        }
    }

    private record CubeEntry(double x, double y, double z, float radius,
                             float r, float g, float b, float bodyAlpha, float glowAlpha) {}

    private record NodeLightKey(int x, int y, int z, int side) {}

    private record NodeLightPlacement(
            float px, float py, float pz,
            float nx, float ny, float nz,
            float ux, float uy, float uz,
            float vx, float vy, float vz,
            float radR, float radG, float radB) {
        LightInfo describe() {
            var rect = LightInfoRectEXT.builder()
                    .position(px, py, pz)
                    .xAxis(ux, uy, uz).xSize(GtswnWirelessVisualMath.NODE_LIGHT_SIZE)
                    .yAxis(vx, vy, vz).ySize(GtswnWirelessVisualMath.NODE_LIGHT_SIZE)
                    .direction(nx, ny, nz)
                    .volumetricRadianceScale(GtswnWirelessVisualMath.NODE_LIGHT_VOLUMETRIC_SCALE)
                    .build();
            return LightInfo.builder()
                    .radiance(radR, radG, radB)
                    .rectExt(rect)
                    .build();
        }
    }

    private record QuantumLightCandidate(int x, int y, int z, double distSq) {}

    private record QuantumLightKey(int x, int y, int z) {}

    private record QuantumLightPlacement(float x, float y, float z,
                                         float r, float g, float b, float radius, float radiance) {
        LightInfo describe() {
            var sphere = LightInfoSphereEXT.builder()
                    .position(x, y, z)
                    .radius(radius)
                    .volumetricRadianceScale(0.35f)
                    .build();
            return LightInfo.builder()
                    .radiance(r * radiance, g * radiance, b * radiance)
                    .sphereExt(sphere)
                    .build();
        }
    }

    /** Zero-compile-dependency reflection bridge for verified gtswn 2.2.x client classes. */
    private static final class Bridge {
        final boolean linkReady;
        final boolean quantumReady;
        final boolean linkMixinInstalled;
        final boolean quantumMixinInstalled;

        // Config
        private final Field cfgTapMaterial;
        private final Field cfgVoltageEnabled;
        private final Field cfgVoltagePercent;
        private final Field cfgOpacity;
        private final Field cfgDepth;
        private final Field cfgRelief;
        private final Field cfgTapRenderDist;
        private final Field cfgTapParticleSize;
        private final Method cfgTapParticleDensity;
        private final Method cfgQuantumParticleDensity;
        private final Field cfgQuantumParticleSize;
        private final Field cfgQuantumRenderDist;

        // LinkNodeVisualHandler
        private final Object linkInstance;
        private final Field linkWorldField;
        private final Field linkVisibleField;
        private final Field linkParticlesField;
        private final Field linkInstallationsField;

        // LinkNodeVisualHandler$Source
        private final Field srcHostField;
        private final Field srcSideField;
        private final Field srcEnergyField;
        private final Field srcMachineRgbField;
        private final Field srcEmitterField;
        private final Field srcInstallKeyField;
        private final Method srcValidMethod;

        // LinkNodeVisualHandler$Particle
        private final Field pSourceField;
        private final Field pUField;
        private final Field pVField;
        private final Field pLifeField;
        private final Field pCellField;
        private final Field pAgeField;
        private final Field pTintPercentField;
        private final Field pRedField;
        private final Field pGreenField;
        private final Field pBlueField;
        private final Method pUpdateColorMethod;

        // LinkNodeVisuals & Geometry & InstallAnimation
        private final Method visUsesEffects;
        private final Method visVoltageRgb;
        private final Method visVoltageRings;
        private final Method visCellRgb;
        private final Method visVoltageCell;
        private final Method visFillBrightness;
        private final Method visWriteFrame;
        private final Method visNearestCell;
        private final Method visParticleDepth;
        private final Method visPointCoordinate;
        private final Method visParticleOpacity;
        private final Constructor<?> geomCtor;
        private final Method geomDepth;
        private final Method geomSurface;
        private final Method installElapsedMethod;
        private final Method installAlphaMethod;

        // Extracted constant cell layout
        final int cellCount;
        final int[] cellRing;
        final float[][] cellTexU;
        final float[][] cellTexV;
        final double[][] cellWallU;
        final double[][] cellWallV;

        // QuantumVoxelParticleHandler
        private final Object quantumInstance;
        private final Field qWorldField;
        private final Field qParticlesField;
        private final Field qNodesField;
        private final Method qSizeMultiplierMethod;
        private final Field qpPrevX, qpPrevY, qpPrevZ, qpX, qpY, qpZ, qpRadius;
        private final Field qpAge, qpLifetime, qpTickValid, qpRed, qpGreen, qpBlue;

        static Bridge tryLoad() {
            ClassLoader cl = GtswnWirelessPass.class.getClassLoader();
            try {
                Class<?> cfgCls = Class.forName("com.miaokatze.gtswn.config.Config", false, cl);
                Class<?> linkCls = Class.forName("com.miaokatze.gtswn.client.LinkNodeVisualHandler", false, cl);
                Class<?> srcCls = Class.forName("com.miaokatze.gtswn.client.LinkNodeVisualHandler$Source", false, cl);
                Class<?> pCls = Class.forName("com.miaokatze.gtswn.client.LinkNodeVisualHandler$Particle", false, cl);
                Class<?> visCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeVisuals", false, cl);
                Class<?> cellCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeVisuals$Cell", false, cl);
                Class<?> geomCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeVisuals$Geometry", false, cl);
                Class<?> instCls = Class.forName("com.miaokatze.gtswn.client.render.LinkNodeInstallAnimation", false, cl);

                Class<?> qCls = null;
                Class<?> qpCls = null;
                try {
                    qCls = Class.forName("com.miaokatze.gtswn.client.QuantumVoxelParticleHandler", false, cl);
                    qpCls = Class.forName("com.miaokatze.gtswn.client.QuantumVoxelParticleHandler$Particle", false, cl);
                } catch (ClassNotFoundException ignored) {}

                return new Bridge(cfgCls, linkCls, srcCls, pCls, visCls, cellCls, geomCls, instCls, qCls, qpCls);
            } catch (ClassNotFoundException ignored) {
                return null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                RemixClient.LOG.warn("RTX Remix could not bind GTSWN visual bridge.", error);
                return null;
            }
        }

        private Bridge(Class<?> cfgCls, Class<?> linkCls, Class<?> srcCls, Class<?> pCls,
                Class<?> visCls, Class<?> cellCls, Class<?> geomCls, Class<?> instCls,
                Class<?> qCls, Class<?> qpCls) throws ReflectiveOperationException {
            this.cfgTapMaterial = field(cfgCls, "tapMaterial");
            this.cfgVoltageEnabled = field(cfgCls, "tapVoltageColorsEnabled");
            this.cfgVoltagePercent = field(cfgCls, "tapVoltageColorPercent");
            this.cfgOpacity = field(cfgCls, "linkNodeOpacity");
            this.cfgDepth = field(cfgCls, "linkNodeDepth");
            this.cfgRelief = field(cfgCls, "linkNodeRelief");
            this.cfgTapRenderDist = field(cfgCls, "tapRenderDistance");
            this.cfgTapParticleSize = field(cfgCls, "tapParticleSizePercent");
            this.cfgTapParticleDensity = method(cfgCls, "tapParticleDensity");
            this.cfgQuantumParticleDensity = method(cfgCls, "quantumParticleDensity");
            this.cfgQuantumParticleSize = field(cfgCls, "quantumParticleSizePercent");
            this.cfgQuantumRenderDist = field(cfgCls, "quantumRenderDistance");

            this.linkInstance = field(linkCls, "INSTANCE").get(null);
            this.linkWorldField = field(linkCls, "world");
            this.linkVisibleField = field(linkCls, "visible");
            this.linkParticlesField = field(linkCls, "particles");
            this.linkInstallationsField = field(linkCls, "installations");

            this.srcHostField = field(srcCls, "host");
            this.srcSideField = field(srcCls, "side");
            this.srcEnergyField = field(srcCls, "energy");
            this.srcMachineRgbField = field(srcCls, "machineRgb");
            this.srcEmitterField = field(srcCls, "emitter");
            this.srcInstallKeyField = field(srcCls, "installationKey");
            this.srcValidMethod = method(srcCls, "valid");

            this.pSourceField = field(pCls, "source");
            this.pUField = field(pCls, "u");
            this.pVField = field(pCls, "v");
            this.pLifeField = field(pCls, "life");
            this.pCellField = field(pCls, "cell");
            this.pAgeField = field(pCls, "age");
            this.pTintPercentField = field(pCls, "tintPercent");
            this.pRedField = field(pCls, "red");
            this.pGreenField = field(pCls, "green");
            this.pBlueField = field(pCls, "blue");
            this.pUpdateColorMethod = method(pCls, "updateColor", int.class);

            this.visUsesEffects = method(visCls, "usesEffects", String.class);
            this.visVoltageRgb = method(visCls, "voltageRgb", String.class, boolean.class, int.class);
            this.visVoltageRings = method(visCls, "voltageRings", int.class);
            this.visCellRgb = method(visCls, "cellRgb", int.class, boolean.class, int.class, int.class);
            this.visVoltageCell = method(visCls, "voltageCell", int.class, int.class, int.class);
            this.visFillBrightness = method(visCls, "fillBrightness", double.class, double[][].class);
            this.visWriteFrame = method(visCls, "writeFrame",
                    double.class, boolean.class, int.class, int.class, int[].class, int[].class);
            this.visNearestCell = method(visCls, "nearestCell", double.class, double.class);
            this.visParticleDepth = method(visCls, "particleDepth",
                    cellCls, double.class, double.class, boolean.class, double.class);
            this.visPointCoordinate = method(visCls, "pointCoordinate",
                    int.class, int.class, double.class, double.class, double.class);
            this.visParticleOpacity = method(visCls, "particleOpacity",
                    double.class, double.class, boolean.class);
            this.geomCtor = geomCls.getDeclaredConstructor(double.class, double.class);
            this.geomCtor.setAccessible(true);
            this.geomDepth = method(geomCls, "depth", int.class);
            this.geomSurface = method(geomCls, "surface", int.class, int.class);
            this.installElapsedMethod = method(instCls, "elapsed", String.class, Object.class, long.class, float.class);
            this.installAlphaMethod = method(instCls, "alpha", int.class, double.class);

            List<?> cells = (List<?>) field(visCls, "CELLS").get(null);
            this.cellCount = cells.size();
            this.cellRing = new int[cellCount];
            this.cellTexU = new float[cellCount][8];
            this.cellTexV = new float[cellCount][8];
            this.cellWallU = new double[cellCount][7];
            this.cellWallV = new double[cellCount][7];
            Field fRing = field(cellCls, "ring");
            Method mTexU = method(cellCls, "textureU", int.class);
            Method mTexV = method(cellCls, "textureV", int.class);
            Method mWallU = method(cellCls, "wallU", int.class);
            Method mWallV = method(cellCls, "wallV", int.class);
            for (int i = 0; i < cellCount; i++) {
                Object cell = cells.get(i);
                cellRing[i] = fRing.getInt(cell);
                for (int k = 0; k < 8; k++) {
                    cellTexU[i][k] = ((Number) mTexU.invoke(cell, k)).floatValue();
                    cellTexV[i][k] = ((Number) mTexV.invoke(cell, k)).floatValue();
                }
                for (int k = 0; k < 7; k++) {
                    cellWallU[i][k] = ((Number) mWallU.invoke(cell, k)).doubleValue();
                    cellWallV[i][k] = ((Number) mWallV.invoke(cell, k)).doubleValue();
                }
            }
            this.linkReady = linkInstance != null && cellCount > 0;
            this.linkMixinInstalled = hasInjectedMixinMethod(linkCls, LINK_MIXIN_METHOD);

            Object qInst = null;
            Field qw = null, qp = null, qn = null;
            Method qsm = null;
            Field px = null, py = null, pz = null, cx = null, cy = null, cz = null, cr = null;
            Field pa = null, pl = null, ptv = null, pr = null, pg = null, pb = null;
            boolean qOk = false;
            boolean qMixinOk = false;
            if (qCls != null && qpCls != null) {
                try {
                    qInst = field(qCls, "INSTANCE").get(null);
                    qw = field(qCls, "currentWorld");
                    qp = field(qCls, "particles");
                    qn = field(qCls, "nodes");
                    qsm = method(qCls, "particleSizeMultiplier", int.class);
                    px = field(qpCls, "previousX");
                    py = field(qpCls, "previousY");
                    pz = field(qpCls, "previousZ");
                    cx = field(qpCls, "x");
                    cy = field(qpCls, "y");
                    cz = field(qpCls, "z");
                    cr = field(qpCls, "radius");
                    pa = field(qpCls, "age");
                    pl = field(qpCls, "lifetime");
                    ptv = field(qpCls, "tickValid");
                    pr = field(qpCls, "red");
                    pg = field(qpCls, "green");
                    pb = field(qpCls, "blue");
                    qOk = qInst != null;
                    qMixinOk = hasInjectedMixinMethod(qCls, QUANTUM_MIXIN_METHOD);
                } catch (ReflectiveOperationException ignored) {}
            }
            this.quantumReady = qOk;
            this.quantumMixinInstalled = qMixinOk;
            this.quantumInstance = qInst;
            this.qWorldField = qw;
            this.qParticlesField = qp;
            this.qNodesField = qn;
            this.qSizeMultiplierMethod = qsm;
            this.qpPrevX = px;
            this.qpPrevY = py;
            this.qpPrevZ = pz;
            this.qpX = cx;
            this.qpY = cy;
            this.qpZ = cz;
            this.qpRadius = cr;
            this.qpAge = pa;
            this.qpLifetime = pl;
            this.qpTickValid = ptv;
            this.qpRed = pr;
            this.qpGreen = pg;
            this.qpBlue = pb;
        }

        private static boolean hasInjectedMixinMethod(Class<?> target, String marker) {
            if (target == null) return false;
            try {
                for (Method m : target.getDeclaredMethods()) {
                    if (m.getName().contains(marker)) return true;
                }
            } catch (RuntimeException | LinkageError ignored) {}
            return false;
        }

        private static Field field(Class<?> cls, String name) throws NoSuchFieldException {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }

        private static Method method(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
            Method m = cls.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        }

        String tapMaterial() { return (String) getStatic(cfgTapMaterial); }
        boolean tapVoltageColorsEnabled() { return getStaticBool(cfgVoltageEnabled); }
        int tapVoltageColorPercent() { return getStaticInt(cfgVoltagePercent); }
        float linkNodeOpacity() { return getStaticFloat(cfgOpacity); }
        double linkNodeDepth() { return getStaticDouble(cfgDepth); }
        double linkNodeRelief() { return getStaticDouble(cfgRelief); }
        int tapRenderDistance() { return getStaticInt(cfgTapRenderDist); }
        int tapParticleSizePercent() { return getStaticInt(cfgTapParticleSize); }
        double tapParticleDensity() { return ((Number) invoke(cfgTapParticleDensity, null)).doubleValue(); }
        double quantumParticleDensity() { return ((Number) invoke(cfgQuantumParticleDensity, null)).doubleValue(); }
        int quantumParticleSizePercent() { return getStaticInt(cfgQuantumParticleSize); }
        int quantumRenderDistance() { return getStaticInt(cfgQuantumRenderDist); }

        World linkWorld() { return (World) getObj(linkWorldField, linkInstance); }
        List<?> visibleSources() { return (List<?>) getObj(linkVisibleField, linkInstance); }
        List<?> linkParticles() { return (List<?>) getObj(linkParticlesField, linkInstance); }

        TileEntity sourceHost(Object src) { return (TileEntity) getObj(srcHostField, src); }
        int sourceSide(Object src) { return getInt(srcSideField, src); }
        boolean sourceEnergy(Object src) { return getBool(srcEnergyField, src); }
        int sourceMachineRgb(Object src) { return getInt(srcMachineRgbField, src); }
        boolean sourceValid(Object src) { return (Boolean) invoke(srcValidMethod, src); }

        double installElapsed(Object src, long worldTime, float partialTicks) {
            Object inst = getObj(linkInstallationsField, linkInstance);
            String key = (String) getObj(srcInstallKeyField, src);
            Object emitter = getObj(srcEmitterField, src);
            return ((Number) invoke(installElapsedMethod, inst, key, emitter, worldTime, partialTicks)).doubleValue();
        }

        double installAlpha(int ring, double elapsed) {
            return ((Number) invoke(installAlphaMethod, null, ring, elapsed)).doubleValue();
        }

        boolean usesEffects(String mat) { return (Boolean) invoke(visUsesEffects, null, mat); }
        int voltageRgb(String mat, boolean enabled, int rgb) {
            return ((Number) invoke(visVoltageRgb, null, mat, enabled, rgb)).intValue();
        }
        int voltageRings(int pct) { return ((Number) invoke(visVoltageRings, null, pct)).intValue(); }
        int cellRgb(int ring, boolean energy, int voltRgb, int pct) {
            return ((Number) invoke(visCellRgb, null, ring, energy, voltRgb, pct)).intValue();
        }
        boolean voltageCell(int ring, int voltRgb, int pct) {
            return (Boolean) invoke(visVoltageCell, null, ring, voltRgb, pct);
        }
        void fillBrightness(double timeSeconds, double[][] out) { invoke(visFillBrightness, null, timeSeconds, out); }
        void writeFrame(double timeSeconds, boolean energy, int voltRgb, int pct, int[] base, int[] glow) {
            invoke(visWriteFrame, null, timeSeconds, energy, voltRgb, pct, base, glow);
        }
        double particleDepth(Object cell, double depth, double relief, boolean energy, double progress) {
            return ((Number) invoke(visParticleDepth, null, cell, depth, relief, energy, progress)).doubleValue();
        }
        double pointCoordinate(int side, int axis, double u, double v, double d) {
            return ((Number) invoke(visPointCoordinate, null, side, axis, u, v, d)).doubleValue();
        }
        double particleOpacity(double ageF, double life, boolean glow) {
            return ((Number) invoke(visParticleOpacity, null, ageF, life, glow)).doubleValue();
        }

        Object newGeometry(double depth, double relief) {
            try { return geomCtor.newInstance(depth, relief); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
        double geometryDepth(Object geom, int idx) { return ((Number) invoke(geomDepth, geom, idx)).doubleValue(); }
        double[] geometrySurface(Object geom, int side, int idx) { return (double[]) invoke(geomSurface, geom, side, idx); }

        Object particleSource(Object p) { return getObj(pSourceField, p); }
        double particleU(Object p) { return getDouble(pUField, p); }
        double particleV(Object p) { return getDouble(pVField, p); }
        int particleLife(Object p) { return getInt(pLifeField, p); }
        int particleAge(Object p) { return getInt(pAgeField, p); }
        float particleRed(Object p) { return getFloat(pRedField, p); }
        float particleGreen(Object p) { return getFloat(pGreenField, p); }
        float particleBlue(Object p) { return getFloat(pBlueField, p); }

        Object ensureParticleCell(Object p, double u, double v) {
            Object cell = getObj(pCellField, p);
            if (cell == null) {
                cell = invoke(visNearestCell, null, u, v);
                try { pCellField.set(p, cell); } catch (IllegalAccessException ignored) {}
            }
            return cell;
        }

        void ensureParticleColor(Object p, int effectivePercent) {
            if (getInt(pTintPercentField, p) != effectivePercent) {
                invoke(pUpdateColorMethod, p, effectivePercent);
            }
        }

        World quantumWorld() { return (World) getObj(qWorldField, quantumInstance); }
        List<?> quantumParticles() { return (List<?>) getObj(qParticlesField, quantumInstance); }
        Set<?> quantumNodes() { return (Set<?>) getObj(qNodesField, quantumInstance); }
        double quantumSizeMultiplier(int pct) { return ((Number) invoke(qSizeMultiplierMethod, null, pct)).doubleValue(); }
        boolean qParticleTickValid(Object p) { return getBool(qpTickValid, p); }
        double qParticlePrevX(Object p) { return getDouble(qpPrevX, p); }
        double qParticlePrevY(Object p) { return getDouble(qpPrevY, p); }
        double qParticlePrevZ(Object p) { return getDouble(qpPrevZ, p); }
        double qParticleX(Object p) { return getDouble(qpX, p); }
        double qParticleY(Object p) { return getDouble(qpY, p); }
        double qParticleZ(Object p) { return getDouble(qpZ, p); }
        double qParticleRadius(Object p) { return getDouble(qpRadius, p); }
        int qParticleAge(Object p) { return getInt(qpAge, p); }
        int qParticleLifetime(Object p) { return getInt(qpLifetime, p); }
        float qParticleRed(Object p) { return getFloat(qpRed, p); }
        float qParticleGreen(Object p) { return getFloat(qpGreen, p); }
        float qParticleBlue(Object p) { return getFloat(qpBlue, p); }

        private static Object getStatic(Field f) {
            try { return f.get(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static boolean getStaticBool(Field f) {
            try { return f.getBoolean(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static int getStaticInt(Field f) {
            try { return f.getInt(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static float getStaticFloat(Field f) {
            try { return f.getFloat(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static double getStaticDouble(Field f) {
            try { return f.getDouble(null); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static Object getObj(Field f, Object target) {
            try { return f.get(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static boolean getBool(Field f, Object target) {
            try { return f.getBoolean(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static int getInt(Field f, Object target) {
            try { return f.getInt(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static float getFloat(Field f, Object target) {
            try { return f.getFloat(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static double getDouble(Field f, Object target) {
            try { return f.getDouble(target); } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        private static Object invoke(Method m, Object target, Object... args) {
            try { return m.invoke(target, args); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
    }
}
