package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.CameraInfoParameterizedEXT;
import com.nvidia.rtxremix.core.CompositeDepthFrame;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Offscreen verification probe for Task D: hybrid frame and first-person hand
 * color snapshot reuse, tile tracking, unit-18 conflict, weather, invalid rays,
 * attachments/formats, single-axis resize, FBO rebuild, and full-copy fallback.
 */
public final class P0HybridColorProbe {
    private static final float OPAQUE = 0.50f;
    private static final float HAND_DEPTH = 0.25f;
    private static final float WATER_DEPTH = 0.40f;
    private static final float FAR_DEPTH = 1.0f;

    // Impossible sentinel RGBA8 written into rasterColor before each draw so we
    // can count the exact pixels actually overwritten (full copy vs sparse tiles).
    private static final int SENTINEL_R = 19, SENTINEL_G = 231, SENTINEL_B = 97, SENTINEL_A = 173;
    private static final float[] SENTINEL_F = {
            SENTINEL_R / 255f, SENTINEL_G / 255f, SENTINEL_B / 255f, SENTINEL_A / 255f
    };

    private static final int[][] SIZES = {
            {17, 17},
            {33, 33},
            {49, 17},
            {321, 137}
    };

    private static final boolean SPARSE_HAND = Boolean.getBoolean("rtxremix.gtnh.sparseHybridHandColor");
    private static final boolean SPARSE_HOST = Boolean.getBoolean("rtxremix.gtnh.sparseHostColor");
    private static final boolean BORROW_DEPTH = Boolean.parseBoolean(
            System.getProperty("rtxremix.gtnh.borrowHostDepth", "true"));

    private static final class Metrics {
        long draws;
        long fullColorCopies;
        long tiledColorFrames;
        long rasterColorWrittenPixels;
        long rasterColorTotalPixels;
        long sceneColorCopyPixels;
        long handColorCopyPixels;
        long weatherColorCopyPixels;
        long finalWritebackPixels;
        long computeDispatches;
        long copiedTiles;
        long totalTiles;
        long rgbaDiffs;
        long depthDiffs;

        void print(String label) {
            System.out.printf(
                    "METRICS %s draws=%d fullCopies=%d tiledFrames=%d rasterWrittenPx=%d/%d sceneCopyPx=%d handCopyPx=%d weatherCopyPx=%d writebackPx=%d computeDispatches=%d copiedTiles=%d/%d rgbaDiffs=%d depthDiffs=%d%n",
                    label, draws, fullColorCopies, tiledColorFrames,
                    rasterColorWrittenPixels, rasterColorTotalPixels,
                    sceneColorCopyPixels, handColorCopyPixels, weatherColorCopyPixels,
                    finalWritebackPixels, computeDispatches, copiedTiles, totalTiles,
                    rgbaDiffs, depthDiffs);
            System.out.flush();
        }
    }

    private static final class Capture {
        final byte[] rgba;
        final float[] depth;
        final int rasterWrittenPixels;
        final boolean dispatched;
        final int copiedTiles;
        final int totalTiles;
        final boolean tiledFlag;
        final int weatherTex;
        final byte[] weatherRgba;

        Capture(byte[] rgba, float[] depth, int rasterWrittenPixels,
                boolean dispatched, int copiedTiles, int totalTiles,
                boolean tiledFlag, int weatherTex, byte[] weatherRgba) {
            this.rgba = rgba;
            this.depth = depth;
            this.rasterWrittenPixels = rasterWrittenPixels;
            this.dispatched = dispatched;
            this.copiedTiles = copiedTiles;
            this.totalTiles = totalTiles;
            this.tiledFlag = tiledFlag;
            this.weatherTex = weatherTex;
            this.weatherRgba = weatherRgba;
        }
    }

    private static Field fRasterColor;
    private static Field fBeforeHandColor;
    private static Field fDirectProof;
    private static Field fDirectProofFailed;
    private static Field fPartialTerrainReady;
    private static Field fSectionBuffer;
    private static Field fSectionTexture;
    private static Field fUploadedSectionColumns;
    private static Field fTiledHostColor;
    private static Field fResultBuffer;

    public static void main(String[] args) throws Exception {
        initReflect();
        if (!glfwInit()) throw new IllegalStateException("GLFW init failed");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(64, 64, "P0HybridColorProbe", NULL, NULL);
            if (window == 0) throw new IllegalStateException("Failed to create offscreen GL 4.5 context");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();

            System.out.printf("ENV sparseHybridHandColor=%s sparseHostColor=%s borrowHostDepth=%s renderer=%s%n",
                    SPARSE_HAND, SPARSE_HOST, BORROW_DEPTH, glGetString(GL_RENDERER));
            printSnapshotInventory();

            var total = new Metrics();
            var hybridDrawn = new Metrics();
            var hybridNoDraw = new Metrics();
            var directDrawn = new Metrics();
            var directNoDraw = new Metrics();
            var directDlssDrawn = new Metrics();
            var directDlssNoDraw = new Metrics();
            var noHandLate = new Metrics();
            var weatherNative = new Metrics();
            var weatherHost = new Metrics();
            var unit18Conflict = new Metrics();

            // Reuse one TerrainComposite across the matrix to avoid 160+ shader compiles.
            try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
                // Pre-create one dummy section table for unit-18 conflict testing.
                int secCount = SectionColorCoverage.SIZE * SectionColorCoverage.SIZE * 2;
                int[] cols = new int[secCount];
                Arrays.fill(cols, 0x0000FFFF);
                int secBuf = glCreateBuffers();
                glNamedBufferData(secBuf, cols, GL_STATIC_DRAW);
                int secTex = glCreateTextures(GL_TEXTURE_BUFFER);
                glTextureBuffer(secTex, GL_RG32UI, secBuf);
                fSectionBuffer.setInt(composite, secBuf);
                fSectionTexture.setInt(composite, secTex);
                fUploadedSectionColumns.set(composite, cols);

                for (int[] sz : SIZES) {
                    int w = sz[0], h = sz[1];
                    runSizeSuite(composite, w, h, total, hybridDrawn, hybridNoDraw, directDrawn, directNoDraw,
                            directDlssDrawn, directDlssNoDraw, noHandLate, weatherNative, weatherHost, unit18Conflict);
                }

                verifyTransparentAndEmissive(composite);
                verifyInvalidRaysAndAlpha(composite);
                verifyHandDepthOnlyUnchangedRgb(composite);
                verifyResizeAndSameNameFbo(composite);
                verifyStateRestoration(composite);
                verifyMissingBeforeHandFallback(composite);
                verifyFallbackRejections(composite);
            }

            verifyDepth32F();
            verifySrgbAndMsaaRejection();

            require(glGetError() == GL_NO_ERROR, "Trailing OpenGL error");

            hybridDrawn.print("hybrid_hand_drawn");
            hybridNoDraw.print("hybrid_hand_not_drawn");
            directDrawn.print("direct_hand_drawn");
            directNoDraw.print("direct_hand_not_drawn");
            directDlssDrawn.print("direct_dlss_hand_drawn");
            directDlssNoDraw.print("direct_dlss_hand_not_drawn");
            noHandLate.print("no_hand_late_checkpoint");
            weatherNative.print("weather_native_sky");
            weatherHost.print("weather_host_sky");
            unit18Conflict.print("unit18_section_conflict");
            total.print("TOTAL");

            require(total.rgbaDiffs == 0 && total.depthDiffs == 0,
                    "Pixel or depth mismatch detected: rgba=" + total.rgbaDiffs + " depth=" + total.depthDiffs);
            System.out.println("PASS P0HybridColorProbe");
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void printSnapshotInventory() {
        System.out.println("SNAPSHOT terrainPreviewColor | moment=post-opaque-terrain | format=RGBA8 | readers=TerrainComposite:16,DirectFrameProof:16 | coverage=full | writer=host-opaque");
        System.out.println("SNAPSHOT beforeLateColor | moment=pre-late-raster | format=RGBA8 | readers=TerrainComposite:10,DirectFrameProof:10 | coverage=full | writer=host-pre-late");
        System.out.println("SNAPSHOT beforeWaterColor | moment=pre-pass1-translucent | format=RGBA8 | readers=TerrainComposite:12/13,DirectFrameProof:12/13 | coverage=full | writer=host-pre-pass1");
        System.out.println("SNAPSHOT afterWaterColor | moment=post-pass1-translucent | format=RGBA8 | readers=TerrainComposite:13,DirectFrameProof:13 | coverage=full | writer=host-post-pass1");
        System.out.println("SNAPSHOT beforeHandColor | moment=pre-renderHand | format=RGBA8 | readers=TerrainComposite:15,DirectFrameProof:15 | coverage=full | writer=host-pre-hand");
        System.out.println("SNAPSHOT rasterColor | moment=composite-time-or-post-composite-rain | format=RGBA8 | readers=TerrainComposite:6,weatherHostColor | coverage=full-or-sparse-tiles | writer=copyHostColor/DirectFrameProof/weatherHostColor");
    }

    private static void initReflect() throws Exception {
        fRasterColor = TerrainComposite.class.getDeclaredField("rasterColor");
        fBeforeHandColor = TerrainComposite.class.getDeclaredField("beforeHandColor");
        fDirectProof = TerrainComposite.class.getDeclaredField("directProof");
        fDirectProofFailed = TerrainComposite.class.getDeclaredField("directProofFailed");
        fPartialTerrainReady = TerrainComposite.class.getDeclaredField("partialTerrainReady");
        fSectionBuffer = TerrainComposite.class.getDeclaredField("sectionBuffer");
        fSectionTexture = TerrainComposite.class.getDeclaredField("sectionTexture");
        fUploadedSectionColumns = TerrainComposite.class.getDeclaredField("uploadedSectionColumns");
        fTiledHostColor = TerrainComposite.class.getDeclaredField("tiledHostColor");
        fResultBuffer = DirectFrameProof.class.getDeclaredField("result");
        for (Field f : new Field[]{fRasterColor, fBeforeHandColor, fDirectProof,
                fDirectProofFailed, fPartialTerrainReady, fSectionBuffer, fSectionTexture,
                fUploadedSectionColumns, fTiledHostColor, fResultBuffer}) {
            f.setAccessible(true);
        }
    }

    private static void runSizeSuite(TerrainComposite composite, int w, int h,
            Metrics total, Metrics hybridDrawn, Metrics hybridNoDraw,
            Metrics directDrawn, Metrics directNoDraw,
            Metrics directDlssDrawn, Metrics directDlssNoDraw, Metrics noHandLate,
            Metrics weatherNative, Metrics weatherHost, Metrics unit18Conflict) throws Exception {
        int fbo = glCreateFramebuffers();
        int hostColor = makeTex2D(GL_RGBA8, w, h);
        int hostDepth = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rayColor = makeTex2D(GL_RGBA8, w, h);
        int rayDepth = makeTex2D(GL_R32F, w, h);
        int rw = Math.max(1, w / 2), rh = Math.max(1, h / 2);
        int dlssDepth = makeTex2D(GL_R32F, rw, rh);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try {
            String[] modes = {"0pct", "1px_corner", "1tile", "alpha_only", "full"};
            for (String mode : modes) {
                checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                        "S1_" + mode, false, true, true, false, false, false, false, mode, hybridDrawn, total);
                checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                        "S3_" + mode, true, true, true, false, false, false, false, mode, directDrawn, total);
                checkPair(composite, fbo, hostColor, hostDepth, rayColor, dlssDepth, w, h,
                        "S8_" + mode, true, true, true, false, false, false, false, mode, directDlssDrawn, total);
            }
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S2_0pct", false, true, false, false, false, false, false, "0pct", hybridNoDraw, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S2_1px_corner", false, true, false, false, false, false, false, "1px_corner", hybridNoDraw, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S4_0pct", true, true, false, false, false, false, false, "0pct", directNoDraw, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S4_1px_corner", true, true, false, false, false, false, false, "1px_corner", directNoDraw, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, dlssDepth, w, h,
                    "S8_nd_0pct", true, true, false, false, false, false, false, "0pct", directDlssNoDraw, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, dlssDepth, w, h,
                    "S8_nd_1px_corner", true, true, false, false, false, false, false, "1px_corner", directDlssNoDraw, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S5_hybrid_0pct", false, false, false, false, false, false, false, "0pct", noHandLate, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S5_hybrid_1px", false, false, false, false, false, false, false, "1px_corner", noHandLate, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S5_direct_0pct", true, false, false, false, false, false, false, "0pct", noHandLate, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S5_direct_1px", true, false, false, false, false, false, false, "1px_corner", noHandLate, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S6_native_sky_rain", false, true, true, true, true, false, false, "1px_corner", weatherNative, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S6_host_sky_rain", false, true, true, true, false, false, false, "1px_corner", weatherHost, total);
            checkPair(composite, fbo, hostColor, hostDepth, rayColor, rayDepth, w, h,
                    "S7_unit18_sections", false, true, true, false, false, true, false, "1px_corner", unit18Conflict, total);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rayColor, rayDepth, dlssDepth});
        }
    }

    private static void checkPair(TerrainComposite composite, int fbo, int hostColor, int hostDepth,
            int rayColor, int rayDepth, int w, int h, String name, boolean directOutput,
            boolean withHandCheckpoint, boolean handDrawn, boolean weather, boolean nativeSky,
            boolean withSections, boolean invalidRay, String changeMode,
            Metrics bucket, Metrics total) throws Exception {
        Capture ref = runSingle(composite, fbo, hostColor, hostDepth, rayColor, rayDepth,
                w, h, false, directOutput, withHandCheckpoint, handDrawn,
                weather, nativeSky, withSections, invalidRay, changeMode, false);
        Capture actual = runSingle(composite, fbo, hostColor, hostDepth, rayColor, rayDepth,
                w, h, SPARSE_HAND, directOutput, withHandCheckpoint, handDrawn,
                weather, nativeSky, withSections, invalidRay, changeMode, false);

        int rgbaDiff = countByteDiffs(ref.rgba, actual.rgba);
        int depthDiff = countFloatDiffs(ref.depth, actual.depth);
        if (weather && ref.weatherTex != 0) {
            require(actual.weatherTex != 0, name + " " + w + "x" + h + ": weather lost host color");
            rgbaDiff += countByteDiffs(ref.weatherRgba, actual.weatherRgba);
        }
        require(rgbaDiff == 0 && depthDiff == 0,
                String.format("Mismatch %s %dx%d: rgbaDiff=%d depthDiff=%d (refTiled=%s actualTiled=%s)",
                        name, w, h, rgbaDiff, depthDiff, ref.tiledFlag, actual.tiledFlag));

        if (weather && !nativeSky) {
            require(!actual.tiledFlag && actual.weatherTex != 0,
                    name + " " + w + "x" + h + ": host-sky weather must retain full snapshot");
        }
        if (withSections) {
            require(!actual.tiledFlag && actual.rasterWrittenPixels == w * h,
                    name + " " + w + "x" + h + ": unit-18 conflict must keep full copy");
        }

        // Verify DLSS direct hand frames reuse the already-scheduled proof dispatch.
        if (name.startsWith("S8_") && SPARSE_HAND && BORROW_DEPTH) {
            require(actual.tiledFlag && actual.dispatched,
                    name + " " + w + "x" + h + ": direct DLSS hand must reuse proof dispatch for sparse color");
        }
        // Verify hybrid hand-not-drawn frames reuse beforeHandColor cleanly.
        if (name.startsWith("S2_") && SPARSE_HAND && BORROW_DEPTH) {
            require(actual.tiledFlag && actual.dispatched,
                    name + " " + w + "x" + h + ": hybrid hand-not-drawn must use sparse color");
        }

        record(bucket, w, h, withHandCheckpoint, weather && nativeSky, actual);
        record(total, w, h, withHandCheckpoint, weather && nativeSky, actual);
        bucket.rgbaDiffs += rgbaDiff;
        bucket.depthDiffs += depthDiff;
        total.rgbaDiffs += rgbaDiff;
        total.depthDiffs += depthDiff;
    }

    private static void record(Metrics m, int w, int h, boolean withHandCheckpoint, boolean nativeSkyWeather, Capture c) {
        long px = (long) w * h;
        m.draws++;
        if (c.tiledFlag) m.tiledColorFrames++;
        else m.fullColorCopies++;
        m.rasterColorWrittenPixels += c.rasterWrittenPixels;
        m.rasterColorTotalPixels += px;
        m.sceneColorCopyPixels += px;
        if (withHandCheckpoint) m.handColorCopyPixels += px;
        if (nativeSkyWeather && c.weatherTex != 0) m.weatherColorCopyPixels += px;
        m.finalWritebackPixels += px;
        if (c.dispatched) m.computeDispatches++;
        m.copiedTiles += c.copiedTiles;
        m.totalTiles += c.totalTiles;
    }

    private static Capture runSingle(TerrainComposite composite, int fbo, int hostColor, int hostDepth,
            int rayColor, int rayDepth, int w, int h, boolean sparseHand, boolean directOutput,
            boolean withHandCheckpoint, boolean handDrawn, boolean weather, boolean nativeSky,
            boolean withSections, boolean invalidRay, String changeMode, boolean nativeHandOwned) throws Exception {
        boolean forceReferenceCopy = !sparseHand && SPARSE_HAND;

        composite.discardLateRasterCheckpoint();
        composite.discardTerrainPreview();
        fPartialTerrainReady.setBoolean(composite, false);

        var target = TerrainComposite.currentTarget(fbo, w, h);
        require(target != null, "Target invalid for " + w + "x" + h);

        byte[] scene = buildScene(w, h, 40, 80, 160, 255);
        byte[] rtx = buildScene(w, h, 20, 200, 90, 255);
        if (invalidRay) {
            setPixel(rtx, w, 0, h - 1, 20, 200, 90, 0);
        }
        float[] baseDepth = new float[w * h];
        Arrays.fill(baseDepth, OPAQUE);
        baseDepth[w - 1] = FAR_DEPTH;

        uploadRgba(hostColor, w, h, scene);
        uploadDepth(hostDepth, w, h, baseDepth);
        uploadRgba(rayColor, w, h, rtx);
        int rdw = glGetTextureLevelParameteri(rayDepth, 0, GL_TEXTURE_WIDTH);
        int rdh = glGetTextureLevelParameteri(rayDepth, 0, GL_TEXTURE_HEIGHT);
        if (rdw == w && rdh == h) {
            uploadRed(rayDepth, w, h, baseDepth);
        } else {
            float[] reduced = new float[rdw * rdh];
            Arrays.fill(reduced, OPAQUE);
            uploadRed(rayDepth, rdw, rdh, reduced);
        }

        composite.captureTerrainPreview(target,
                withSections ? TerrainComposite.TerrainPreview.COVERED_WITH_COLOR
                        : TerrainComposite.TerrainPreview.DEPTH_ONLY);
        require(composite.checkpointLateRaster(target), "checkpointLateRaster");
        fPartialTerrainReady.setBoolean(composite, withSections);

        if (withHandCheckpoint) {
            require(composite.checkpointBeforeHand(target), "checkpointBeforeHand");
            if (handDrawn) {
                composite.markHandDrawn();
                composite.setNativeHandOwned(nativeHandOwned);
            }
        }

        byte[] after = scene.clone();
        float[] afterDepth = baseDepth.clone();
        // Match EntityRenderer.renderHand: glClear(GL_DEPTH_BUFFER_BIT) clears depth to 1.0
        // before drawing the hand, so untouched pixels are NOT flagged as hand pixels.
        if (withHandCheckpoint && handDrawn) {
            Arrays.fill(afterDepth, FAR_DEPTH);
        }
        applyChange(after, afterDepth, w, h, changeMode, withHandCheckpoint && handDrawn);
        uploadRgba(hostColor, w, h, after);
        uploadDepth(hostDepth, w, h, afterDepth);

        int rasterTex = fRasterColor.getInt(composite);
        if (rasterTex == 0) {
            rasterTex = makeTex2D(GL_RGBA8, w, h);
            fRasterColor.setInt(composite, rasterTex);
        }
        glClearTexImage(rasterTex, 0, GL_RGBA, GL_FLOAT, SENTINEL_F);

        var existingProof = (DirectFrameProof) fDirectProof.get(composite);
        if (existingProof != null) seedProofHeader(existingProof);

        composite.setNativeRtxSky(nativeSky);
        var stats = new FramePathStats(1);
        composite.frameStats(stats);

        var output = directOutput
                ? TerrainComposite.WorldOutput.DIRECT_IF_COVERED
                : TerrainComposite.WorldOutput.HYBRID;
        var access = forceReferenceCopy
                ? TerrainComposite.RasterAccess.COPIES
                : weather ? TerrainComposite.RasterAccess.WEATHER
                : TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH;

        boolean ok = composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f,
                false, 0, 0, null, true, true, null, false, output, access, false);
        require(ok, "drawTerrain failed");
        glFinish();

        byte[] outRgba = readRgba(hostColor, w, h);
        float[] outDepth = readDepth(hostDepth, w, h);
        byte[] rasterData = readRgba(rasterTex, w, h);
        int writtenPx = countNonSentinel(rasterData, w * h);
        boolean tiled = fTiledHostColor.getBoolean(composite);

        boolean dispatched = false;
        int copiedTiles = 0;
        int totalTiles = DirectFrameProof.groupCount(w, h);
        var proofAfter = (DirectFrameProof) fDirectProof.get(composite);
        if (proofAfter != null) {
            int[] hdr = readProofHeader(proofAfter);
            if (hdr[1] == totalTiles) {
                dispatched = true;
                copiedTiles = hdr[2];
            }
        }

        int weatherTex = 0;
        byte[] weatherRgba = null;
        if (weather) {
            weatherTex = composite.weatherHostColor();
            if (weatherTex != 0) weatherRgba = readRgba(weatherTex, w, h);
        }

        fPartialTerrainReady.setBoolean(composite, false);
        require(glGetError() == GL_NO_ERROR, "GL error in runSingle " + w + "x" + h);
        return new Capture(outRgba, outDepth, writtenPx, dispatched, copiedTiles, totalTiles,
                tiled, weatherTex, weatherRgba);
    }

    private static void verifyTransparentAndEmissive(TerrainComposite composite) throws Exception {
        int w = 49, h = 17;
        int fbo = glCreateFramebuffers();
        int hostColor = makeTex2D(GL_RGBA8, w, h);
        int hostDepth = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rayColor = makeTex2D(GL_RGBA8, w, h);
        int rayDepth = makeTex2D(GL_R32F, w, h);
        int waterMask = makeTex2D(GL_RG32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try (var stack = stackPush()) {
            byte[] refOut = null;
            for (boolean sparse : SPARSE_HAND ? new boolean[]{false, true} : new boolean[]{false}) {
                composite.discardLateRasterCheckpoint();
                composite.discardTerrainPreview();
                fPartialTerrainReady.setBoolean(composite, false);
                var target = TerrainComposite.currentTarget(fbo, w, h);
                byte[] base = buildScene(w, h, 30, 50, 90, 255);
                float[] d = new float[w * h];
                Arrays.fill(d, OPAQUE);
                uploadRgba(hostColor, w, h, base);
                uploadDepth(hostDepth, w, h, d);
                uploadRgba(rayColor, w, h, buildScene(w, h, 10, 180, 220, 255));
                uploadRed(rayDepth, w, h, d);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "transparent late ckpt");

                composite.captureDeferredTranslucency(target, false, false);
                glClearTexImage(waterMask, 0, GL_RG, GL_FLOAT, stack.floats(1f, 0f));
                byte[] waterScene = base.clone();
                setPixel(waterScene, w, 10, 5, 255, 230, 50, 180);
                float[] wd = d.clone();
                wd[5 * w + 10] = WATER_DEPTH;
                uploadRgba(hostColor, w, h, waterScene);
                uploadDepth(hostDepth, w, h, wd);
                glTextureSubImage2D(waterMask, 0, 10, 5, 1, 1, GL_RG, GL_FLOAT, stack.floats(WATER_DEPTH, 0f));
                composite.captureDeferredTranslucency(target, true, false);

                require(composite.checkpointBeforeHand(target), "transparent hand ckpt");
                composite.markHandDrawn();
                byte[] hud = waterScene.clone();
                setPixel(hud, w, w - 1, h - 1, 250, 240, 100, 128);
                uploadRgba(hostColor, w, h, hud);

                var late = new TerrainComposite.DeferredTranslucency(
                        waterMask, 0, true, false, true,
                        new CameraInfoParameterizedEXT(), 1f, 1f, false);
                var access = (!sparse && SPARSE_HAND)
                        ? TerrainComposite.RasterAccess.COPIES
                        : TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH;
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, late, false, TerrainComposite.WorldOutput.HYBRID, access, false),
                        "transparent draw");
                require(glGetError() == GL_NO_ERROR, "transparent GL error");
                byte[] out = readRgba(hostColor, w, h);
                require((out[((h - 1) * w + (w - 1)) * 4] & 255) == 250,
                        "corner HUD foreground preserved sparse=" + sparse);
                if (refOut == null) refOut = out;
                else require(countByteDiffs(refOut, out) == 0, "transparent + emissive RGBA mismatch");
            }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rayColor, rayDepth, waterMask});
        }
        System.out.println("PASS transparent + emissive + HUD corner");
    }

    private static void verifyInvalidRaysAndAlpha(TerrainComposite composite) throws Exception {
        int w = 33, h = 33;
        int fbo = glCreateFramebuffers();
        int hc = makeTex2D(GL_RGBA8, w, h);
        int hd = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rc = makeTex2D(GL_RGBA8, w, h);
        int rd = makeTex2D(GL_R32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hc, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try {
            byte[] refOut = null;
            for (boolean sparse : SPARSE_HAND ? new boolean[]{false, true} : new boolean[]{false}) {
                Capture c = runSingle(composite, fbo, hc, hd, rc, rd,
                        w, h, sparse, true, true, true, false, false, false, true, "1px_corner", false);
                if (refOut == null) refOut = c.rgba;
                else require(countByteDiffs(refOut, c.rgba) == 0, "invalid ray RGBA mismatch");
                require((c.rgba[0] & 255) == 40 && (c.rgba[1] & 255) == 80,
                        "invalid ray keeps host scene pixel");
            }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hc, hd, rc, rd});
        }
        System.out.println("PASS invalid ray preserves host scene and changed tiles");
    }

    private static void verifyHandDepthOnlyUnchangedRgb(TerrainComposite composite) throws Exception {
        int w = 33, h = 17;
        int fbo = glCreateFramebuffers();
        int hostColor = makeTex2D(GL_RGBA8, w, h);
        int hostDepth = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rayColor = makeTex2D(GL_RGBA8, w, h);
        int rayDepth = makeTex2D(GL_R32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try {
            for (boolean direct : new boolean[]{false, true}) {
                composite.discardLateRasterCheckpoint();
                composite.discardTerrainPreview();
                fPartialTerrainReady.setBoolean(composite, false);
                var target = TerrainComposite.currentTarget(fbo, w, h);
                byte[] scene = buildScene(w, h, 50, 60, 120, 255);
                byte[] rtx = buildScene(w, h, 10, 220, 40, 255);
                float[] d = new float[w * h];
                Arrays.fill(d, OPAQUE);
                uploadRgba(hostColor, w, h, scene);
                uploadDepth(hostDepth, w, h, d);
                uploadRgba(rayColor, w, h, rtx);
                uploadRed(rayDepth, w, h, d);
                composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                require(composite.checkpointLateRaster(target), "depth-only late");
                require(composite.checkpointBeforeHand(target), "depth-only hand");
                composite.markHandDrawn();
                // Simulate EntityRenderer.renderHand's glClear(GL_DEPTH_BUFFER_BIT):
                // non-hand pixels have depth 1.0, hand pixel at (2, 2) has HAND_DEPTH.
                Arrays.fill(d, FAR_DEPTH);
                d[2 * w + 2] = HAND_DEPTH;
                uploadDepth(hostDepth, w, h, d);
                var outMode = direct ? TerrainComposite.WorldOutput.DIRECT_IF_COVERED : TerrainComposite.WorldOutput.HYBRID;
                require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, outMode, TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false),
                        "depth-only hand draw");
                byte[] out = readRgba(hostColor, w, h);
                int idx = (2 * w + 2) * 4;
                require((out[idx] & 255) == 50 && (out[idx + 1] & 255) == 60 && (out[idx + 2] & 255) == 120,
                        "same-RGB depth-only hand pixel must be protected (direct=" + direct + ")");
                require((out[0] & 255) == 10 && (out[1] & 255) == 220,
                        "non-hand pixel uses RTX color (direct=" + direct + ")");
            }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rayColor, rayDepth});
        }
        System.out.println("PASS same-RGB depth-only hand pixel protection");
    }

    private static void verifyResizeAndSameNameFbo(TerrainComposite composite) throws Exception {
        int[][] seq = {{17, 17}, {17, 33}, {49, 33}, {49, 17}, {321, 137}, {17, 17}};
        int fbo = glCreateFramebuffers();
        try {
            for (int[] sz : seq) {
                int w = sz[0], h = sz[1];
                int hc = makeTex2D(GL_RGBA8, w, h);
                int hd = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
                int rc = makeTex2D(GL_RGBA8, w, h);
                int rd = makeTex2D(GL_R32F, w, h);
                try {
                    composite.discardLateRasterCheckpoint();
                    composite.discardTerrainPreview();
                    fPartialTerrainReady.setBoolean(composite, false);
                    glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hc, 0);
                    glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
                    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
                    glViewport(0, 0, w, h);
                    byte[] scene = buildScene(w, h, 70, 30, 140, 255);
                    float[] d = new float[w * h];
                    Arrays.fill(d, OPAQUE);
                    uploadRgba(hc, w, h, scene);
                    uploadDepth(hd, w, h, d);
                    uploadRgba(rc, w, h, buildScene(w, h, 15, 190, 110, 255));
                    uploadRed(rd, w, h, d);
                    var target = TerrainComposite.currentTarget(fbo, w, h);
                    composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
                    require(composite.checkpointLateRaster(target), "resize late " + w + "x" + h);
                    require(composite.checkpointBeforeHand(target), "resize hand " + w + "x" + h);
                    composite.markHandDrawn();
                    byte[] mod = scene.clone();
                    setPixel(mod, w, w - 1, h - 1, 255, 128, 0, 200);
                    uploadRgba(hc, w, h, mod);
                    require(composite.drawTerrain(target, rc, rd, 0.05f, 256f, false, 0, 0, null,
                            true, true, null, false, TerrainComposite.WorldOutput.HYBRID,
                            TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false),
                            "resize draw " + w + "x" + h);
                    byte[] out = readRgba(hc, w, h);
                    require((out[((h - 1) * w + (w - 1)) * 4] & 255) == 255, "resize corner pixel " + w + "x" + h);
                    require(glGetError() == GL_NO_ERROR, "resize GL error " + w + "x" + h);
                } finally {
                    glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, 0, 0);
                    glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, 0, 0);
                    glDeleteTextures(new int[]{hc, hd, rc, rd});
                }
            }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
        }
        System.out.println("PASS single-axis resize and same-name FBO rebuild");
    }

    private static void verifyStateRestoration(TerrainComposite composite) throws Exception {
        int w = 33, h = 17;
        int fbo = glCreateFramebuffers();
        int hc = makeTex2D(GL_RGBA8, w, h);
        int hd = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rc = makeTex2D(GL_RGBA8, w, h);
        int rd = makeTex2D(GL_R32F, w, h);
        int foreignImg = makeTex2D(GL_R32F, 4, 4);
        int foreignTex = makeTex2D(GL_RGBA8, 4, 4);
        int foreignSampler = glCreateSamplers();
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hc, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);

        var prevImg = ImageBinding.read(0);
        glBindImageTexture(0, foreignImg, 0, false, 0, GL_READ_WRITE, GL_R32F);
        var expectedImg = ImageBinding.read(0);
        glBindTextureUnit(6, foreignTex);
        glBindSampler(6, foreignSampler);
        int prevBuf18 = glGetIntegeri(GL_TEXTURE_BINDING_BUFFER, 18);
        try {
            composite.discardLateRasterCheckpoint();
            composite.discardTerrainPreview();
            fPartialTerrainReady.setBoolean(composite, false);
            var target = TerrainComposite.currentTarget(fbo, w, h);
            float[] d = new float[w * h];
            Arrays.fill(d, OPAQUE);
            uploadRgba(hc, w, h, buildScene(w, h, 40, 80, 160, 255));
            uploadDepth(hd, w, h, d);
            uploadRgba(rc, w, h, buildScene(w, h, 20, 200, 90, 255));
            uploadRed(rd, w, h, d);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "state late");
            require(composite.checkpointBeforeHand(target), "state hand");
            composite.markHandDrawn();
            require(composite.drawTerrain(target, rc, rd, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, TerrainComposite.WorldOutput.HYBRID,
                    TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false), "state draw");
            require(expectedImg.equals(ImageBinding.read(0)), "image unit 0 restored");
            require(glGetIntegeri(GL_TEXTURE_BINDING_2D, 6) == foreignTex, "unit 6 texture restored");
            require(glGetIntegeri(GL_SAMPLER_BINDING, 6) == foreignSampler, "unit 6 sampler restored");
            require(glGetIntegeri(GL_TEXTURE_BINDING_BUFFER, 18) == prevBuf18, "unit 18 buffer restored");
        } finally {
            prevImg.restore(0);
            glBindTextureUnit(6, 0);
            glBindSampler(6, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteSamplers(foreignSampler);
            glDeleteTextures(new int[]{hc, hd, rc, rd, foreignImg, foreignTex});
        }
        System.out.println("PASS image/texture/sampler/unit-18 state restoration");
    }

    private static void verifyMissingBeforeHandFallback(TerrainComposite composite) throws Exception {
        int w = 33, h = 17;
        int fbo = glCreateFramebuffers();
        int hc = makeTex2D(GL_RGBA8, w, h);
        int hd = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rc = makeTex2D(GL_RGBA8, w, h);
        int rd = makeTex2D(GL_R32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hc, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try {
            composite.discardLateRasterCheckpoint();
            composite.discardTerrainPreview();
            fPartialTerrainReady.setBoolean(composite, false);
            var target = TerrainComposite.currentTarget(fbo, w, h);
            float[] d = new float[w * h];
            Arrays.fill(d, OPAQUE);
            uploadRgba(hc, w, h, buildScene(w, h, 40, 80, 160, 255));
            uploadDepth(hd, w, h, d);
            uploadRgba(rc, w, h, buildScene(w, h, 20, 200, 90, 255));
            uploadRed(rd, w, h, d);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "missing-bh late");
            require(composite.checkpointBeforeHand(target), "missing-bh hand");
            composite.markHandDrawn();
            int savedBh = fBeforeHandColor.getInt(composite);
            fBeforeHandColor.setInt(composite, 0);
            try {
                require(composite.drawTerrain(target, rc, rd, 0.05f, 256f, false, 0, 0, null,
                        true, true, null, false, TerrainComposite.WorldOutput.HYBRID,
                        TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false), "missing-bh draw");
                require(!fTiledHostColor.getBoolean(composite), "missing beforeHandColor must keep full copy");
            } finally {
                fBeforeHandColor.setInt(composite, savedBh);
            }
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hc, hd, rc, rd});
        }
        System.out.println("PASS missing beforeHandColor fallback");
    }

    private static void verifyFallbackRejections(TerrainComposite composite) throws Exception {
        int w = 33, h = 17;
        int fbo = glCreateFramebuffers();
        int hostColor = makeTex2D(GL_RGBA8, w, h);
        int hostDepth = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        int rayColor = makeTex2D(GL_RGBA8, w, h);
        int rayDepth = makeTex2D(GL_R32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hostColor, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hostDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try {
            composite.discardLateRasterCheckpoint();
            composite.discardTerrainPreview();
            fPartialTerrainReady.setBoolean(composite, false);
            var target = TerrainComposite.currentTarget(fbo, w, h);
            uploadRgba(hostColor, w, h, buildScene(w, h, 40, 80, 160, 255));
            float[] d = new float[w * h];
            Arrays.fill(d, OPAQUE);
            uploadDepth(hostDepth, w, h, d);
            uploadRgba(rayColor, w, h, buildScene(w, h, 20, 200, 90, 255));
            uploadRed(rayDepth, w, h, d);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "swizzle late");
            require(composite.checkpointBeforeHand(target), "swizzle hand");
            composite.markHandDrawn();
            glTextureParameteri(hostColor, GL_TEXTURE_SWIZZLE_R, GL_BLUE);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, TerrainComposite.WorldOutput.HYBRID,
                    TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false), "swizzle draw");
            require(!fTiledHostColor.getBoolean(composite), "swizzled attachment must not use sparse tiles");

            glTextureParameteri(hostColor, GL_TEXTURE_SWIZZLE_R, GL_RED);
            fDirectProofFailed.setBoolean(composite, true);
            require(composite.drawTerrain(target, rayColor, rayDepth, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, TerrainComposite.WorldOutput.HYBRID,
                    TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false), "proofFailed draw");
            require(!fTiledHostColor.getBoolean(composite), "directProofFailed must fall back to full copy");
        } finally {
            fDirectProofFailed.setBoolean(composite, false);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hostColor, hostDepth, rayColor, rayDepth});
        }
        System.out.println("PASS swizzle and directProofFailed fallback rejections");
    }

    private static void verifyDepth32F() throws Exception {
        int w = 49, h = 17;
        int fbo = glCreateFramebuffers();
        int hc = makeTex2D(GL_RGBA8, w, h);
        int hd = makeTex2D(GL_DEPTH_COMPONENT32F, w, h);
        int rc = makeTex2D(GL_RGBA8, w, h);
        int rd = makeTex2D(GL_R32F, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, hc, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glViewport(0, 0, w, h);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, w, h);
            float[] d = new float[w * h];
            Arrays.fill(d, OPAQUE);
            uploadRgba(hc, w, h, buildScene(w, h, 40, 80, 160, 255));
            uploadDepth(hd, w, h, d);
            uploadRgba(rc, w, h, buildScene(w, h, 20, 200, 90, 255));
            uploadRed(rd, w, h, d);
            composite.captureTerrainPreview(target, TerrainComposite.TerrainPreview.DEPTH_ONLY);
            require(composite.checkpointLateRaster(target), "d32f late");
            require(composite.checkpointBeforeHand(target), "d32f hand");
            composite.markHandDrawn();
            require(composite.drawTerrain(target, rc, rd, 0.05f, 256f, false, 0, 0, null,
                    true, true, null, false, TerrainComposite.WorldOutput.HYBRID,
                    TerrainComposite.RasterAccess.LIVE_COLOR_AND_DEPTH, false), "d32f draw");
            require(glGetError() == GL_NO_ERROR, "d32f GL error");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{hc, hd, rc, rd});
        }
        System.out.println("PASS GL_DEPTH_COMPONENT32F");
    }

    private static void verifySrgbAndMsaaRejection() {
        int w = 17, h = 17;
        int fbo = glCreateFramebuffers();
        int srgb = makeTex2D(GL_SRGB8_ALPHA8, w, h);
        int hd = makeTex2D(GL_DEPTH_COMPONENT24, w, h);
        glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, srgb, 0);
        glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, hd, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        try (var composite = new TerrainComposite(new CompositeDepthFrame<>())) {
            var target = TerrainComposite.currentTarget(fbo, w, h);
            require(!composite.checkpointLateRaster(target), "sRGB attachment must be rejected");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(fbo);
            glDeleteTextures(new int[]{srgb, hd});
        }

        int msFbo = glCreateFramebuffers();
        int msColor = glCreateTextures(GL_TEXTURE_2D_MULTISAMPLE);
        int msDepth = glCreateTextures(GL_TEXTURE_2D_MULTISAMPLE);
        glTextureStorage2DMultisample(msColor, 4, GL_RGBA8, w, h, true);
        glTextureStorage2DMultisample(msDepth, 4, GL_DEPTH_COMPONENT24, w, h, true);
        glNamedFramebufferTexture(msFbo, GL_COLOR_ATTACHMENT0, msColor, 0);
        glNamedFramebufferTexture(msFbo, GL_DEPTH_ATTACHMENT, msDepth, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, msFbo);
        try {
            require(TerrainComposite.currentTarget(msFbo, w, h) == null, "MSAA FBO must be rejected");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(msFbo);
            glDeleteTextures(new int[]{msColor, msDepth});
        }
        System.out.println("PASS sRGB and MSAA rejection");
    }

    private static byte[] buildScene(int w, int h, int r, int g, int b, int a) {
        byte[] data = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                data[i] = (byte) r;
                data[i + 1] = (byte) g;
                data[i + 2] = (byte) b;
                data[i + 3] = (byte) a;
            }
        }
        return data;
    }

    private static void applyChange(byte[] rgba, float[] depth, int w, int h, String mode, boolean writeDepth) {
        switch (mode) {
            case "0pct" -> { }
            case "1px_corner" -> {
                setPixel(rgba, w, w - 1, h - 1, 210, 45, 30, 255);
                if (writeDepth) depth[(h - 1) * w + (w - 1)] = HAND_DEPTH;
            }
            case "1tile" -> {
                for (int y = 0; y < Math.min(16, h); y++) {
                    for (int x = 0; x < Math.min(16, w); x++) {
                        setPixel(rgba, w, x, y, 220, 60, 40, 255);
                        if (writeDepth) depth[y * w + x] = HAND_DEPTH;
                    }
                }
            }
            case "alpha_only" -> setPixel(rgba, w, w - 1, h - 1, 40, 80, 160, 128);
            case "full" -> {
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        setPixel(rgba, w, x, y, (x * 7 + 50) & 255, (y * 11 + 40) & 255, 190, 255);
                        if (writeDepth) depth[y * w + x] = HAND_DEPTH;
                    }
                }
            }
            default -> throw new IllegalArgumentException("Unknown mode: " + mode);
        }
    }

    private static void setPixel(byte[] data, int w, int x, int y, int r, int g, int b, int a) {
        int i = (y * w + x) * 4;
        data[i] = (byte) r;
        data[i + 1] = (byte) g;
        data[i + 2] = (byte) b;
        data[i + 3] = (byte) a;
    }

    private static int makeTex2D(int format, int w, int h) {
        int t = glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(t, 1, format, w, h);
        glTextureParameteri(t, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTextureParameteri(t, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTextureParameteri(t, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTextureParameteri(t, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        return t;
    }

    private static void uploadRgba(int tex, int w, int h, byte[] data) {
        ByteBuffer buf = MemoryUtil.memAlloc(data.length);
        try {
            buf.put(data).flip();
            glTextureSubImage2D(tex, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, buf);
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static void uploadDepth(int tex, int w, int h, float[] data) {
        FloatBuffer buf = MemoryUtil.memAllocFloat(data.length);
        try {
            buf.put(data).flip();
            glTextureSubImage2D(tex, 0, 0, 0, w, h, GL_DEPTH_COMPONENT, GL_FLOAT, buf);
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static void uploadRed(int tex, int w, int h, float[] data) {
        FloatBuffer buf = MemoryUtil.memAllocFloat(data.length);
        try {
            buf.put(data).flip();
            glTextureSubImage2D(tex, 0, 0, 0, w, h, GL_RED, GL_FLOAT, buf);
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    private static byte[] readRgba(int tex, int w, int h) {
        byte[] out = new byte[w * h * 4];
        ByteBuffer buf = MemoryUtil.memAlloc(out.length);
        try {
            glGetTextureImage(tex, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf);
            buf.get(out);
        } finally {
            MemoryUtil.memFree(buf);
        }
        return out;
    }

    private static float[] readDepth(int tex, int w, int h) {
        float[] out = new float[w * h];
        FloatBuffer buf = MemoryUtil.memAllocFloat(out.length);
        try {
            glGetTextureImage(tex, 0, GL_DEPTH_COMPONENT, GL_FLOAT, buf);
            buf.get(out);
        } finally {
            MemoryUtil.memFree(buf);
        }
        return out;
    }

    private static void seedProofHeader(DirectFrameProof proof) throws Exception {
        int buf = fResultBuffer.getInt(proof);
        try (MemoryStack stack = stackPush()) {
            glNamedBufferSubData(buf, 0, stack.ints(-1, -1, -1, -1));
        }
    }

    private static int[] readProofHeader(DirectFrameProof proof) throws Exception {
        int buf = fResultBuffer.getInt(proof);
        try (MemoryStack stack = stackPush()) {
            var ints = stack.mallocInt(4);
            glGetNamedBufferSubData(buf, 0, ints);
            return new int[]{ints.get(0), ints.get(1), ints.get(2), ints.get(3)};
        }
    }

    private static int countNonSentinel(byte[] rgba, int pixels) {
        int written = 0;
        for (int i = 0; i < pixels; i++) {
            int o = i * 4;
            if ((rgba[o] & 255) != SENTINEL_R || (rgba[o + 1] & 255) != SENTINEL_G
                    || (rgba[o + 2] & 255) != SENTINEL_B || (rgba[o + 3] & 255) != SENTINEL_A) {
                written++;
            }
        }
        return written;
    }

    private static int countByteDiffs(byte[] a, byte[] b) {
        int diffs = 0;
        for (int i = 0; i < a.length; i += 4) {
            if (a[i] != b[i] || a[i + 1] != b[i + 1] || a[i + 2] != b[i + 2] || a[i + 3] != b[i + 3]) {
                diffs++;
            }
        }
        return diffs;
    }

    private static int countFloatDiffs(float[] a, float[] b) {
        int diffs = 0;
        for (int i = 0; i < a.length; i++) {
            if (Math.abs(a[i] - b[i]) > 1e-6f) diffs++;
        }
        return diffs;
    }

    private static void require(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
