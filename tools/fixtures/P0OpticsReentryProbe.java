package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.core.ChunkManager;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import com.nvidia.rtxremix.core.SceneCamera;
import com.nvidia.rtxremix.gtnh.terrain.DepthBounds;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_CORE_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_VISIBLE;
import static org.lwjgl.glfw.GLFW.glfwCreateWindow;
import static org.lwjgl.glfw.GLFW.glfwDestroyWindow;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwMakeContextCurrent;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.glfw.GLFW.glfwWindowHint;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Offscreen OpenGL 4.5 verification probe for Task F:
 * pure water, pure physical glass, water + clear cutouts, glass + clear cutouts,
 * screen-edge grazing reentry, section version swaps, occluder removal, target resize,
 * depth format switches (D24 / D32F / compositor rebuild), and partialOpticsDepth control.
 */
final class P0OpticsReentryProbe {
    private static final boolean REUSE_WATER = Boolean.getBoolean("rtxremix.gtnh.reuseWaterPassDepth");
    private static final boolean REUSE_WATER_CLEAR = REUSE_WATER
            && Boolean.getBoolean("rtxremix.gtnh.reuseWaterWithClearGlass");
    private static final boolean REUSE_GLASS = Boolean.getBoolean("rtxremix.gtnh.reuseGlassPassDepth");
    private static final boolean PARTIAL_OPTICS = Boolean.getBoolean("rtxremix.gtnh.partialOpticsDepth");
    private static final boolean MIXED_OPTICS = Boolean.getBoolean("rtxremix.gtnh.mixedOpticsRegions");

    private static final P0FOpticsDepthPolicy.Flags FLAGS =
            new P0FOpticsDepthPolicy.Flags(REUSE_WATER, REUSE_WATER_CLEAR, REUSE_GLASS);

    private static final int HOST_BG = 0x1e242b;
    private static final int HOST_OVERLAY = 0xffe600;
    private static final int RTX_COLOR = 0x26d96e;

    private static final class Metrics {
        long waterReuses;
        long glassReuses;
        long waterWithClearReuses;
        long offscreenCutouts;
        long protectiveFallbacks;
        long glassCutoutFallbacks;
        long mixedWaterGlassFallbacks;
        long extraPassFallbacks;
        long maskPrimitives;
        long referencePrimitives;
        long maskMeshes;
        long referenceMeshes;
        long maskDrawCalls;
        long referenceDrawCalls;
        long colorMismatches;
        long depthMismatches;
        long classMaskMismatches;
        long expiredAttachmentChecks;
        long framesCompared;
    }

    public static void main(String[] args) {
        require(glfwInit(), "GLFW init");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_CORE_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            long window = glfwCreateWindow(192, 108, "P0OpticsReentryProbe", 0, 0);
            require(window != 0, "hidden OpenGL 4.5 window");
            try {
                glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println("GPU=" + glGetString(GL_RENDERER) + " GL=" + glGetString(GL_VERSION));
                System.out.println("FLAGS reuseWater=" + REUSE_WATER
                        + " reuseWaterWithClearGlass=" + REUSE_WATER_CLEAR
                        + " reuseGlass=" + REUSE_GLASS
                        + " partialOpticsDepth=" + PARTIAL_OPTICS
                        + " mixedOpticsRegions=" + MIXED_OPTICS);

                int[] formats = {GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT32F};
                String[] names = {"D24", "D32F"};
                for (int i = 0; i < formats.length; i++) {
                    var metrics = runSuite(names[i], formats[i], false);
                    report(names[i], metrics);
                }
                var rebuildMetrics = runSuite("REBUILD", GL_DEPTH_COMPONENT24, true);
                report("REBUILD", rebuildMetrics);

                var partialMetrics = runPartialOpticsComparison();
                System.out.println("PARTIAL_COMPARE partialOpticsDepth=" + PARTIAL_OPTICS
                        + " frames=" + partialMetrics.framesCompared
                        + " candidatePrims=" + partialMetrics.maskPrimitives
                        + " referencePrims=" + partialMetrics.referencePrimitives
                        + " candidateMeshes=" + partialMetrics.maskMeshes
                        + " referenceMeshes=" + partialMetrics.referenceMeshes
                        + " candidateCalls=" + partialMetrics.maskDrawCalls
                        + " referenceCalls=" + partialMetrics.referenceDrawCalls
                        + " classMaskMismatches=" + partialMetrics.classMaskMismatches
                        + " depthMismatches=" + partialMetrics.depthMismatches);

                System.out.println("PENDING_LIVE_GAME far_water_striping near_water_reflection_refraction industrial_glass_borders");
                System.out.println("PASS P0OpticsReentryProbe");
            } finally {
                glfwDestroyWindow(window);
            }
        } finally {
            glfwTerminate();
        }
    }

    private static Metrics runSuite(String mode, int initialDepthFormat, boolean doRebuild) {
        var metrics = new Metrics();
        var stats = new FramePathStats();
        int quadWater = createQuadBuffer(2f, 2f, 0f, 14f, 14f, 0f);
        int quadGlass = createQuadBuffer(2f, 2f, 0f, 14f, 14f, 0f);
        int quadCutout = createQuadBuffer(1f, 1f, 0f, 13f, 13f, 0f);
        int primQuery = glCreateQueries(GL_PRIMITIVES_GENERATED);
        int fbo = glCreateFramebuffers();
        int hostColor = 0, hostDepth = 0, rtxColor = 0, rtxDepth = 0;
        TerrainComposite composite = new TerrainComposite(new CompositeDepthFrame<>());
        GeometryDepthMask mask = new GeometryDepthMask();
        GeometryDepthMask refMask = new GeometryDepthMask();
        var camera = new SceneCamera();
        var camParams = CameraInfoParameterizedEXT.builder()
                .forward(0, 0, -1).right(1, 0, 0).up(0, 1, 0).build();
        var pass = new DeferredTranslucentPass();
        var view = new Matrix4f();

        try {
            // Reentry phases:
            // 0: OUTSIDE (cutout outside left frustum edge)
            // 1: GRAZING (cutout overlaps left frustum edge by ~0.5 world unit)
            // 2: ENTER (cutout fully inside view, overlapping Pass 1 surface)
            // 3: VERSION_SWAP (new DepthGeometry instances at same coordinates & buffer)
            // 4: OCCLUDER_REMOVED (foreground opaque block cleared)
            // 5: EXIT (cutout moved back outside right frustum edge)
            // 6: REENTER (cutout re-enters center)
            // 7: EXTRA_PASS1 (second non-empty Pass 1 vetoes reuse)
            // 8: MIXED_WATER_GLASS (water + physical glass simultaneously)
            // 9: RESIZE_AND_FORMAT_SWITCH (192x108 + opposite depth format + optional rebuild)
            String[] phases = {
                    "OUTSIDE", "GRAZING", "ENTER", "VERSION_SWAP", "OCCLUDER_REMOVED",
                    "EXIT", "REENTER", "EXTRA_PASS1", "MIXED_WATER_GLASS", "RESIZE_AND_FORMAT_SWITCH"
            };
            // Run the full reentry sequence for both WATER-primary and GLASS-primary Pass 1.
            for (boolean glassPrimary : new boolean[] {false, true}) {
                int currentFormat = initialDepthFormat;
                int width = 160, height = 90;
                int[] res = rebuildTargets(fbo, hostColor, hostDepth, rtxColor, rtxDepth, width, height, currentFormat);
                hostColor = res[0];
                hostDepth = res[1];
                rtxColor = res[2];
                rtxDepth = res[3];
                if (doRebuild) {
                    composite.close();
                    mask.close();
                    refMask.close();
                    composite = new TerrainComposite(new CompositeDepthFrame<>());
                    mask = new GeometryDepthMask();
                    refMask = new GeometryDepthMask();
                }

                var waterBounds = new DepthBounds(2f, 2f, 0f, 14f, 14f, 0f);
                var glassBounds = new DepthBounds(2f, 2f, 0f, 14f, 14f, 0f);
                var cutoutBounds = new DepthBounds(1f, 1f, 0f, 13f, 13f, 0f);
                var grazingBounds = new DepthBounds(0.5f, 1f, 0f, 12.5f, 13f, 0f);

                for (int p = 0; p < phases.length; p++) {
                    String phase = phases[p];
                    if (p == 9) {
                        width = 192;
                        height = 108;
                        currentFormat = (currentFormat == GL_DEPTH_COMPONENT24)
                                ? GL_DEPTH_COMPONENT32F : GL_DEPTH_COMPONENT24;
                        res = rebuildTargets(fbo, hostColor, hostDepth, rtxColor, rtxDepth, width, height, currentFormat);
                        hostColor = res[0];
                        hostDepth = res[1];
                        rtxColor = res[2];
                        rtxDepth = res[3];
                        if (doRebuild) {
                            composite.close();
                            composite = new TerrainComposite(new CompositeDepthFrame<>());
                            mask.invalidateCache();
                            refMask.invalidateCache();
                        }
                    }

                    // Ortho frustum covers X in [-64, 64], Y in [-36, 36], Z in [-64, -1].
                    var proj = new Matrix4f().ortho(-64f, 64f, -36f, 36f, 1f, 64f);
                    camera.update(view, proj, 0, 0, 0);

                    boolean waterDrawn = !glassPrimary || p == 8;
                    boolean glassDrawn = glassPrimary || p == 8;
                    boolean includeCutout = true;
                    int cutoutX = switch (p) {
                        case 0 -> -90; // completely outside left edge (-64)
                        case 1 -> -76; // with grazingBounds [0.5..12.5] -> [-75.5..-63.5], grazing left edge by 0.5
                        case 2 -> -20; // inside left-center
                        case 3 -> -20; // same coords, new DepthGeometry version
                        case 4 -> -20; // foreground occluder removed
                        case 5 -> 90; // completely outside right edge (+64)
                        case 6, 7, 8, 9 -> -12; // re-entered center
                        default -> -90;
                    };
                    var waterList = waterDrawn
                            ? List.of(new TerrainScene.DepthGeometry(quadWater, 6, -32, -8, -28, 0, null, waterBounds))
                            : List.<TerrainScene.DepthGeometry>of();
                    var glassList = glassDrawn
                            ? List.of(new TerrainScene.DepthGeometry(quadGlass, 6, -8, -8, -22, 0, null, glassBounds))
                            : List.<TerrainScene.DepthGeometry>of();
                    var cutoutList = List.of(new TerrainScene.DepthGeometry(quadCutout, 6, cutoutX, -6, -16, 0, null,
                            p == 1 ? grazingBounds : cutoutBounds));

                    // Verify grazing frame is NOT prematurely culled by outsideView!
                    if (p == 1) {
                        require(!mask.outsideView(camera, cutoutList),
                                mode + " grazing edge must NOT be culled by outsideView (glassPrimary=" + glassPrimary + ")");
                    }
                    if (p == 0 || p == 5) {
                        require(mask.outsideView(camera, cutoutList),
                                mode + " outside cutout should be culled by outsideView phase=" + phase);
                    }

                    // Build opaque before-depth with optional foreground occluder removed at phase 4.
                    float[] beforeDepth = new float[width * height];
                    float[] afterDepth = new float[width * height];
                    float[] tracedDepth = new float[width * height];
                    Arrays.fill(beforeDepth, 0.85f);
                    boolean hasOccluder = (p < 4);
                    if (hasOccluder) {
                        fillRect(beforeDepth, width, height, width / 4, height / 4, width / 2, height * 3 / 4, 0.25f);
                    }

                    // Render exact reference RG32F mask and compute Pass 1 after-depth from actual GL geometry.
                    refMask.invalidateCache();
                    int refDraws = refMask.lastSectionDrawCalls(), refMeshes = refMask.lastSubmittedSections();
                    long refPrims = beginPrimQuery(primQuery);
                    int fullMaskTex = refMask.renderPhysicalTranslucency(width, height, camera,
                            waterList, glassList, includeCutout ? cutoutList : List.of(), 1, false);
                    refPrims = endPrimQuery(primQuery);
                    metrics.referencePrimitives += refPrims;
                    metrics.referenceDrawCalls += refMask.lastSectionDrawCalls() - refDraws;
                    metrics.referenceMeshes += refMask.lastSubmittedSections() - refMeshes;
                    require(fullMaskTex != 0, mode + " reference mask non-zero phase=" + phase);

                    // Compute actual Pass 1 depth (water/glass only, NOT Pass 0 clear cutouts).
                    float[] pass1DepthBuf = new float[width * height];
                    long pass1Prims = beginPrimQuery(primQuery);
                    int pass1OnlyTex = refMask.renderPhysicalTranslucency(width, height, camera,
                            waterList, glassList, List.of(), 0, false);
                    pass1Prims = endPrimQuery(primQuery);
                    float[] pass1Rg = readRgTexture(pass1OnlyTex, width, height);
                    for (int i = 0; i < width * height; i++) {
                        pass1DepthBuf[i] = pass1Rg[2 * i];
                        afterDepth[i] = Math.min(beforeDepth[i], pass1DepthBuf[i]);
                    }
                    // Also read full reference RG32F mask for traced depth (nearest of before, water, glass, cutout).
                    long refRestorePrims = beginPrimQuery(primQuery);
                    fullMaskTex = refMask.renderPhysicalTranslucency(width, height, camera,
                            waterList, glassList, cutoutList, 1, false);
                    refRestorePrims = endPrimQuery(primQuery);
                    float[] refRg = readRgTexture(fullMaskTex, width, height);
                    for (int i = 0; i < width * height; i++) {
                        tracedDepth[i] = Math.min(beforeDepth[i], refRg[2 * i]);
                    }

                    // Simulate host framebuffer before/after Pass 1 and verify expired attachment rejection.
                    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
                    glViewport(0, 0, width, height);
                    clearColor(hostColor, HOST_BG);
                    uploadDepth(hostDepth, beforeDepth, width, height);
                    clearColor(rtxColor, RTX_COLOR);
                    uploadFloatTex(rtxDepth, tracedDepth, width, height);

                    var target = TerrainComposite.currentTarget(fbo, width, height);
                    // Before phase 9 completes, ensure phase 8's old depth pair is rejected after resize/format switch.
                    if (p == 9) {
                        require(composite.translucentPassDepth(target) == 0,
                                mode + " resized/reformatted target must reject stale pass depth");
                        metrics.expiredAttachmentChecks++;
                    }
                    composite.captureTerrainPreview(target, true);
                    require(composite.checkpointLateRaster(target), mode + " checkpointLateRaster " + phase);
                    // Stale check before begin
                    require(composite.translucentPassDepth(target) == 0, "no stale pass depth before begin");
                    metrics.expiredAttachmentChecks++;

                    composite.captureDeferredTranslucency(target, false, false);
                    require(composite.translucentPassDepth(target) == 0, "no pass depth mid-capture");
                    metrics.expiredAttachmentChecks++;

                    uploadDepth(hostDepth, afterDepth, width, height);
                    composite.captureDeferredTranslucency(target, true, true);
                    int capturedDepthTex = composite.translucentPassDepth(target);
                    require(capturedDepthTex != 0, "paired Pass 1 depth present");

                    // Check scissor rejection
                    glEnable(GL_SCISSOR_TEST);
                    try {
                        require(composite.translucentPassDepth(target) == 0, "scissor must reject pass depth");
                        metrics.expiredAttachmentChecks++;
                    } finally {
                        glDisable(GL_SCISSOR_TEST);
                    }

                    // State machine lifecycle for this frame
                    pass.reset();
                    require(pass.begin(), "pass.begin");
                    pass.finish(ChunkManager.TranslucentCoverage.OWNED);
                    if (p == 7) {
                        // Extra non-empty Pass 1 revokes ownership!
                        pass.requireHost();
                    }

                    var ctx = new P0FOpticsDepthPolicy.Context(
                            true, false, false, false, true, true, true, true,
                            waterDrawn, glassDrawn, includeCutout, false, false);
                    boolean[] scannedCutouts = {false};
                    var activeMask = mask;
                    var activeComposite = composite;
                    var decision = P0FOpticsDepthPolicy.decide(pass, FLAGS, ctx,
                            () -> {
                                scannedCutouts[0] = true;
                                return activeMask.outsideView(camera, cutoutList);
                            },
                            () -> activeComposite.translucentPassDepth(target));

                    // Assert safety invariants!
                    if (p == 7) {
                        var expected = (REUSE_WATER || REUSE_GLASS)
                                ? P0FOpticsDepthPolicy.FallbackReason.PASS_NOT_OWNED
                                : P0FOpticsDepthPolicy.FallbackReason.REUSE_DISABLED;
                        require(!decision.reusesPassDepth() && decision.fallbackReason() == expected,
                                "extra Pass 1 must revoke reuse, got " + decision.fallbackReason());
                    }
                    if (p == 8) {
                        var expected = (REUSE_WATER || REUSE_GLASS)
                                ? P0FOpticsDepthPolicy.FallbackReason.MIXED_WATER_AND_GLASS
                                : P0FOpticsDepthPolicy.FallbackReason.REUSE_DISABLED;
                        require(!decision.reusesPassDepth() && decision.fallbackReason() == expected,
                                "mixed water+glass must fall back, got " + decision.fallbackReason());
                    }
                    if (glassPrimary && !waterDrawn && (p == 1 || p == 2 || p == 3 || p == 4 || p == 6 || p == 9) && REUSE_GLASS) {
                        require(!decision.reusesPassDepth()
                                && decision.fallbackReason() == P0FOpticsDepthPolicy.FallbackReason.GLASS_WITH_VISIBLE_CLEAR_GLASS,
                                "physical glass + visible clear cutouts must never reuse as water split");
                    }

                    // Execute candidate mask acquisition mirroring RemixSession.prepareDeferredTranslucentComposite
                    int candMask = 0;
                    int waterPassTex = 0;
                    boolean candGlass = ctx.baseGlass();
                    var fallbackReason = decision.fallbackReason();
                    long candPrims = 0;
                    int startDraws = mask.lastSectionDrawCalls(), startMeshes = mask.lastSubmittedSections();

                    if (decision.reusesPassDepth()) {
                        int cap = decision.capturedDepth();
                        if (decision.source() == DeferredTranslucentPass.DepthSource.WATER_WITH_CLEAR_GLASS) {
                            long q = beginPrimQuery(primQuery);
                            candMask = mask.renderPhysicalTranslucency(width, height, camera,
                                    List.of(), List.of(), cutoutList, 1, false);
                            candPrims = endPrimQuery(primQuery);
                            if (candMask != 0) waterPassTex = cap;
                            else fallbackReason = P0FOpticsDepthPolicy.FallbackReason.CLEAR_GLASS_MASK_FAILED;
                        } else {
                            candMask = cap;
                        }
                        if (candMask != 0) {
                            candGlass = decision.classifyAsGlass();
                            stats.passDepthReused(decision.source());
                            switch (decision.source()) {
                                case WATER -> metrics.waterReuses++;
                                case GLASS -> metrics.glassReuses++;
                                case WATER_WITH_CLEAR_GLASS -> metrics.waterWithClearReuses++;
                                case REPLAY -> { }
                            }
                            if (decision.cutoutsOutside()) {
                                metrics.offscreenCutouts++;
                                stats.offscreenCutouts();
                            }
                        }
                    }
                    if (candMask == 0) {
                        metrics.protectiveFallbacks++;
                        int replayStart = mask.lastSectionDrawCalls();
                        long hitStart = mask.reusedTranslucentMasks();
                        if (fallbackReason == P0FOpticsDepthPolicy.FallbackReason.GLASS_WITH_VISIBLE_CLEAR_GLASS) {
                            metrics.glassCutoutFallbacks++;
                        } else if (fallbackReason == P0FOpticsDepthPolicy.FallbackReason.MIXED_WATER_AND_GLASS) {
                            metrics.mixedWaterGlassFallbacks++;
                        } else if (fallbackReason == P0FOpticsDepthPolicy.FallbackReason.PASS_NOT_OWNED) {
                            metrics.extraPassFallbacks++;
                        }
                        long q = beginPrimQuery(primQuery);
                        candMask = mask.renderPhysicalTranslucency(width, height, camera,
                                waterList, glassList, cutoutList, 1, false);
                        candPrims = endPrimQuery(primQuery);
                        stats.passDepthFallback(fallbackReason, mask.lastSectionDrawCalls() - replayStart,
                                mask.reusedTranslucentMasks() != hitStart);
                    }
                    metrics.maskPrimitives += candPrims;
                    metrics.maskDrawCalls += mask.lastSectionDrawCalls() - startDraws;
                    metrics.maskMeshes += mask.lastSubmittedSections() - startMeshes;

                    // Verify RG32F classification parity when candidate uses a geometry mask directly
                    if (waterPassTex == 0 && !decision.reusesPassDepth()) {
                        float[] candRg = readRgTexture(candMask, width, height);
                        for (int i = 0; i < refRg.length; i++) {
                            if (Float.compare(candRg[i], refRg[i]) != 0) metrics.classMaskMismatches++;
                        }
                    }

                    // Overlay pixel confirms late host draws survive on both reference and candidate.
                    uploadOverlayPixel(hostColor, width - 2, height - 2, HOST_OVERLAY);
                    var refState = new TerrainComposite.DeferredTranslucency(fullMaskTex, 0, true, true, true,
                            camParams, 1f, 1f, true, false, 0);
                    var candState = new TerrainComposite.DeferredTranslucency(candMask, 0, true, candGlass, true,
                            camParams, 1f, 1f, true, false, waterPassTex);

                    // Draw reference
                    uploadDepth(hostDepth, afterDepth, width, height);
                    clearColor(hostColor, HOST_BG);
                    uploadOverlayPixel(hostColor, width - 2, height - 2, HOST_OVERLAY);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 1f, 64f, false, 0, 0, null,
                            true, true, refState, false, TerrainComposite.WorldOutput.CHECK_ALPHA,
                            TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false),
                            mode + " reference drawTerrain " + phase);
                    int[] refRgba = readColorBuffer(width, height);
                    float[] refDepthOut = readDepthBuffer(width, height);

                    // Draw candidate
                    uploadDepth(hostDepth, afterDepth, width, height);
                    clearColor(hostColor, HOST_BG);
                    uploadOverlayPixel(hostColor, width - 2, height - 2, HOST_OVERLAY);
                    require(composite.drawTerrain(target, rtxColor, rtxDepth, 1f, 64f, false, 0, 0, null,
                            true, true, candState, false, TerrainComposite.WorldOutput.CHECK_ALPHA,
                            TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false),
                            mode + " candidate drawTerrain " + phase);
                    int[] candRgba = readColorBuffer(width, height);
                    float[] candDepthOut = readDepthBuffer(width, height);

                    metrics.framesCompared++;
                    for (int i = 0; i < refRgba.length; i++) {
                        if (refRgba[i] != candRgba[i]) metrics.colorMismatches++;
                        if (Float.compare(refDepthOut[i], candDepthOut[i]) != 0) metrics.depthMismatches++;
                    }
                    require(candRgba[(height - 2) * width + (width - 2)] == (HOST_OVERLAY | 0xff000000),
                            mode + " late overlay lost phase=" + phase);

                    // Unpaired end / color pass rejection check at end of phase 9
                    if (p == 9) {
                        composite.captureDeferredTranslucency(target, true, true);
                        require(composite.translucentPassDepth(target) == 0, "unpaired end must clear pass depth");
                        metrics.expiredAttachmentChecks++;
                        composite.captureDeferredTranslucency(target, false, false);
                        composite.captureDeferredTranslucency(target, true, false);
                        require(composite.translucentPassDepth(target) == 0, "color pass cannot supply pass depth");
                        metrics.expiredAttachmentChecks++;
                    }
                }
            }

            require(metrics.colorMismatches == 0, mode + " color mismatches=" + metrics.colorMismatches);
            require(metrics.depthMismatches == 0, mode + " depth mismatches=" + metrics.depthMismatches);
            require(metrics.classMaskMismatches == 0, mode + " class mask mismatches=" + metrics.classMaskMismatches);
            require(glGetError() == GL_NO_ERROR, mode + " GL error");
            System.out.println("STATS " + mode + " " + stats.status().trim());
            return metrics;
        } finally {
            composite.close();
            mask.close();
            refMask.close();
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteQueries(primQuery);
            glDeleteBuffers(new int[] {quadWater, quadGlass, quadCutout});
            deleteTex(hostColor, hostDepth, rtxColor, rtxDepth);
        }
    }

    /**
     * Tests partialOpticsDepth (default OFF vs ON) on >= 32 visible sections with
     * version swaps and occluder removal, comparing exact RG32F mask & depth.
     */
    private static Metrics runPartialOpticsComparison() {
        var metrics = new Metrics();
        int width = 320, height = 160;
        int quad = createQuadBuffer(1f, 1f, 0f, 9f, 9f, 0f);
        var bounds = new DepthBounds(1f, 1f, 0f, 9f, 9f, 0f);
        int primQuery = glCreateQueries(GL_PRIMITIVES_GENERATED);
        var camera = new SceneCamera();
        camera.update(new Matrix4f(), new Matrix4f().ortho(0f, 160f, 0f, 80f, 1f, 64f), 0, 0, 0);

        try (var cand = new GeometryDepthMask(); var ref = new GeometryDepthMask()) {
            var water = new ArrayList<TerrainScene.DepthGeometry>();
            var glass = new ArrayList<TerrainScene.DepthGeometry>();
            var clear = new ArrayList<TerrainScene.DepthGeometry>();
            for (int i = 0; i < 32; i++) {
                int x = 16 * (i % 8) + 2;
                int y = 16 * (i / 8) + 2;
                water.add(new TerrainScene.DepthGeometry(quad, 6, x, y, -28, 0, null, bounds));
            }
            glass.add(new TerrainScene.DepthGeometry(quad, 6, 34, 18, -20, 0, null, bounds));
            clear.add(new TerrainScene.DepthGeometry(quad, 6, 34, 18, -14, 0, null, bounds));

            // Frame 0: warm up cache
            compareMaskFrame(cand, ref, primQuery, width, height, camera, water, glass, clear, metrics);
            // Frame 1: stationary hit
            compareMaskFrame(cand, ref, primQuery, width, height, camera, water, glass, clear, metrics);
            // Frame 2: single section version swap (same buffer & coords, new DepthGeometry object)
            water.set(5, new TerrainScene.DepthGeometry(quad, 6, 16 * 5 + 2, 2, -28, 0, null, bounds));
            compareMaskFrame(cand, ref, primQuery, width, height, camera, water, glass, clear, metrics);
            // Frame 3: clear glass removed (occluder removal)
            clear.clear();
            compareMaskFrame(cand, ref, primQuery, width, height, camera, water, glass, clear, metrics);
            // Frame 4: clear glass re-enters
            clear.add(new TerrainScene.DepthGeometry(quad, 6, 34, 18, -14, 0, null, bounds));
            compareMaskFrame(cand, ref, primQuery, width, height, camera, water, glass, clear, metrics);

            require(metrics.classMaskMismatches == 0, "partial optics mask mismatch=" + metrics.classMaskMismatches);
            require(glGetError() == GL_NO_ERROR, "partial optics GL error");
            System.out.println("PARTIAL_STATS " + cand.sectionRepairStats());
            return metrics;
        } finally {
            glDeleteQueries(primQuery);
            glDeleteBuffers(quad);
        }
    }

    private static void compareMaskFrame(GeometryDepthMask cand, GeometryDepthMask ref, int primQuery,
            int width, int height, SceneCamera camera,
            List<TerrainScene.DepthGeometry> water, List<TerrainScene.DepthGeometry> glass,
            List<TerrainScene.DepthGeometry> clear, Metrics metrics) {
        int startDraws = cand.lastSectionDrawCalls(), startMeshes = cand.lastSubmittedSections();
        int refDraws = ref.lastSectionDrawCalls(), refMeshes = ref.lastSubmittedSections();
        long cp = beginPrimQuery(primQuery);
        int candTex = cand.renderPhysicalTranslucency(width, height, camera, water, glass, clear, 1, false);
        cp = endPrimQuery(primQuery);

        ref.invalidateCache();
        long rp = beginPrimQuery(primQuery);
        int refTex = ref.renderPhysicalTranslucency(width, height, camera, water, glass, clear, 1, false);
        rp = endPrimQuery(primQuery);

        metrics.framesCompared++;
        metrics.maskPrimitives += cp;
        metrics.referencePrimitives += rp;
        int submitted = cand.lastSubmittedSections() - startMeshes;
        int draws = cand.lastSectionDrawCalls() - startDraws;
        require((cp == 0) == (draws == 0) && submitted >= draws, "unexpected mask draw counters");
        metrics.maskDrawCalls += draws;
        metrics.maskMeshes += submitted;
        metrics.referenceDrawCalls += ref.lastSectionDrawCalls() - refDraws;
        metrics.referenceMeshes += ref.lastSubmittedSections() - refMeshes;

        float[] actual = readRgTexture(candTex, width, height);
        float[] expected = readRgTexture(refTex, width, height);
        for (int i = 0; i < expected.length; i++) {
            if (Float.compare(actual[i], expected[i]) != 0) metrics.classMaskMismatches++;
        }
    }

    private static void report(String mode, Metrics m) {
        System.out.println("MODE=" + mode
                + " frames=" + m.framesCompared
                + " waterReuses=" + m.waterReuses
                + " glassReuses=" + m.glassReuses
                + " waterWithClearReuses=" + m.waterWithClearReuses
                + " offscreenCutouts=" + m.offscreenCutouts
                + " protectiveFallbacks=" + m.protectiveFallbacks
                + " glassCutoutFallbacks=" + m.glassCutoutFallbacks
                + " mixedWaterGlassFallbacks=" + m.mixedWaterGlassFallbacks
                + " extraPassFallbacks=" + m.extraPassFallbacks
                + " expiredChecks=" + m.expiredAttachmentChecks
                + " candidatePrims=" + m.maskPrimitives
                + " referencePrims=" + m.referencePrimitives
                + " candidateSubmittedMeshes=" + m.maskMeshes
                + " referenceSubmittedMeshes=" + m.referenceMeshes
                + " candidateCalls=" + m.maskDrawCalls
                + " referenceCalls=" + m.referenceDrawCalls
                + " colorMismatches=" + m.colorMismatches
                + " depthMismatches=" + m.depthMismatches
                + " classMaskMismatches=" + m.classMaskMismatches);
    }

    private static int createQuadBuffer(float x0, float y0, float z0, float x1, float y1, float z1) {
        int buf = glCreateBuffers();
        glNamedBufferStorage(buf, new float[] {
                x0, y0, z0, x1, y0, z0, x1, y1, z1,
                x0, y0, z0, x1, y1, z1, x0, y1, z1
        }, 0);
        return buf;
    }

    private static int[] rebuildTargets(int fbo, int hostColor, int hostDepth, int rtxColor, int rtxDepth,
            int w, int h, int depthFormat) {
        deleteTex(hostColor, hostDepth, rtxColor, rtxDepth);
        int hc = makeTex(GL_RGBA8, w, h);
        int hd = makeTex(depthFormat, w, h);
        int rc = makeTex(GL_RGBA8, w, h);
        int rd = makeTex(GL_R32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hc, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
        require(glCheckNamedFramebufferStatus(fbo, GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE,
                "target FBO incomplete");
        return new int[] {hc, hd, rc, rd};
    }

    private static int makeTex(int format, int w, int h) {
        int tex = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(tex, 1, format, w, h);
        glTextureParameteri(tex, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(tex, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(tex, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(tex, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return tex;
    }

    private static void deleteTex(int... textures) {
        for (int t : textures) if (t != 0) glDeleteTextures(t);
    }

    private static void clearColor(int tex, int rgb) {
        try (var stack = MemoryStack.stackPush()) {
            glClearTexImage(tex, 0, GL_RGBA, GL_UNSIGNED_BYTE, stack.bytes(
                    (byte) ((rgb >> 16) & 0xff), (byte) ((rgb >> 8) & 0xff),
                    (byte) (rgb & 0xff), (byte) 0xff));
        }
    }

    private static void uploadOverlayPixel(int tex, int x, int y, int rgb) {
        try (var stack = MemoryStack.stackPush()) {
            glTextureSubImage2D(tex, 0, x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, stack.bytes(
                    (byte) ((rgb >> 16) & 0xff), (byte) ((rgb >> 8) & 0xff),
                    (byte) (rgb & 0xff), (byte) 0xff));
        }
    }

    private static void uploadDepth(int tex, float[] values, int w, int h) {
        glTextureSubImage2D(tex, 0, 0, 0, w, h, GL_DEPTH_COMPONENT, GL_FLOAT, values);
    }

    private static void uploadFloatTex(int tex, float[] values, int w, int h) {
        glTextureSubImage2D(tex, 0, 0, 0, w, h, GL_RED, GL_FLOAT, values);
    }

    private static float[] readRgTexture(int tex, int w, int h) {
        float[] data = new float[w * h * 2];
        glGetTextureImage(tex, 0, GL_RG, GL_FLOAT, data);
        return data;
    }

    private static int[] readColorBuffer(int w, int h) {
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4);
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        int[] out = new int[w * h];
        for (int i = 0; i < out.length; i++) {
            int r = buf.get(i * 4) & 0xff;
            int g = buf.get(i * 4 + 1) & 0xff;
            int b = buf.get(i * 4 + 2) & 0xff;
            int a = buf.get(i * 4 + 3) & 0xff;
            out[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        return out;
    }

    private static float[] readDepthBuffer(int w, int h) {
        float[] out = new float[w * h];
        glReadPixels(0, 0, w, h, GL_DEPTH_COMPONENT, GL_FLOAT, out);
        return out;
    }

    private static void fillRect(float[] buf, int w, int h, int x0, int y0, int x1, int y1, float value) {
        for (int y = Math.max(0, y0); y < Math.min(h, y1); y++) {
            Arrays.fill(buf, y * w + Math.max(0, x0), y * w + Math.min(w, x1), value);
        }
    }

    private static long beginPrimQuery(int query) {
        glBeginQuery(GL_PRIMITIVES_GENERATED, query);
        return 0;
    }

    private static long endPrimQuery(int query) {
        glEndQuery(GL_PRIMITIVES_GENERATED);
        return glGetQueryObjecti64(query, GL_QUERY_RESULT);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
