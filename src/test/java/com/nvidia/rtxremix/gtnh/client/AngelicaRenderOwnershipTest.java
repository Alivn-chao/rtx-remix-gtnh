package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reproducible offscreen composite regression suite auditing {@link TerrainComposite}'s pixel
 * ownership, double-blending / double-transmittance risks, and host fallback controls across
 * Water -> Glass, Glass -> Water, Clear Glass <-> Water, foreground physical vs. background
 * host fallback, shadowed MACHINE (AE2/GT) pixels, and second-pass alpha-blended entities.
 */
class AngelicaRenderOwnershipTest {
    private static final float NEAR = 0.05f;
    private static final float FAR = 256.0f;

    // Distinct RGB signatures so any host/vanilla bleed into RTX output is unambiguously detectable.
    private static final float[] OPAQUE_BG = {0.20f, 0.20f, 0.20f};
    private static final float[] HOST_WATER_BLENDED = {0.10f, 0.35f, 0.85f};
    private static final float[] HOST_GLASS_BLENDED = {0.85f, 0.15f, 0.15f};
    private static final float[] HOST_DOUBLE_BLENDED = {0.55f, 0.25f, 0.55f};
    private static final float[] HOST_FALLBACK_ONLY = {0.90f, 0.80f, 0.10f};
    private static final float[] RTX_PURE_TRANSMITTED = {0.15f, 0.90f, 0.30f};

    @Test
    void shaderSourceContainsAuditedOwnershipAndBlendingClauses() throws Exception {
        String fragment = readTerrainCompositeFragment();
        assertTrue(fragment.contains("if (shoreSamples > 0.0) result = mix(result, shoreline / shoreSamples, 0.20);"),
                "Audit [OWN-DB-01]: shoreline mixes host rasterColor into RTX water output");
        assertTrue(fragment.contains("if (hasTranslucentFallback && texelFetch(translucentFallbackDepth, pixel, 0).r < before) return 1.0;"),
                "Audit [OWN-DB-01]: visiblePhysicalSurface compares fallbackDepth against opaque `before` rather than `surfaceDepth`");
        assertTrue(fragment.contains("if (hasTranslucentFallback && texelFetch(translucentFallbackDepth, pixel, 0).r < background) return false;"),
                "Audit [OWN-DB-01]: visibleClearGlass compares fallbackDepth against opaque `background` rather than clear glass `depth`");
        assertTrue(fragment.contains("result = mix(result, original, blend);"),
                "Audit [OWN-DB-02]: matchesShape mixes up to 72% host/early rasterColor into shadowed MACHINE pixels");
    }

    @Test
    void waterOverGlassAndGlassOverWaterDetectDoubleBlendingAndPreserveUncoveredHostControl() {
        // 5x3 offscreen framebuffer with distinct pixel scenarios along row y = 1:
        // x=0: Opaque shore wall (depth 0.50) adjacent to water at x=1 (triggers shoreline bleed)
        // x=1: Water (depth 0.52) in front of Stained Glass (depth 0.65) -> Water -> Glass (shoreline-adjacent)
        // x=2: Water (depth 0.52) in front of Stained Glass (depth 0.65) -> Water -> Glass (interior, clean match)
        // x=3: Stained Glass (depth 0.45) in front of Water (depth 0.60), RTX traced refracted depth 0.72 -> Glass -> Water
        // x=4: Uncovered host translucent control (no physical mask; host raster must stay intact)
        var fb = new OffscreenCompositeBuffer(5, 3);
        fb.deferredWater = true;
        fb.deferredWaterWritesDepth = true;
        fb.hasGlass = true;
        fb.preserveLaterRaster = true;
        fb.repairEdges = true;

        float dOpaque = ndcDepth(12.0f);
        float dShore = ndcDepth(4.0f);
        float dWaterFront = ndcDepth(5.0f);
        float dGlassFront = ndcDepth(4.5f);
        float dRefractedHit = ndcDepth(9.5f); // refracted ray hits deeper floor than glass (4.5m) or straight bg (12.0m)

        // Fill background defaults
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 5; x++) {
                fb.setOpaquePixel(x, y, dOpaque, OPAQUE_BG, RTX_PURE_TRANSMITTED, dOpaque);
            }
        }

        // x=0, y=1: Opaque wall closer than water, carrying bright red host color to expose shoreline bleed
        fb.setOpaquePixel(0, 1, dShore, HOST_GLASS_BLENDED, OPAQUE_BG, dShore);

        // x=1, y=1: Water -> Glass (adjacent to x=0 shore). Host blended water+glass, RTX traced water+glass.
        fb.setDeferredTranslucentPixel(1, 1, dOpaque, dWaterFront, 0.0f,
                OPAQUE_BG, HOST_DOUBLE_BLENDED, RTX_PURE_TRANSMITTED, ndcDepth(8.0f));

        // x=2, y=1: Water -> Glass (interior, surrounded by water so no shore neighbor).
        fb.setDeferredTranslucentPixel(2, 1, dOpaque, dWaterFront, 0.0f,
                OPAQUE_BG, HOST_DOUBLE_BLENDED, RTX_PURE_TRANSMITTED, ndcDepth(8.0f));
        // Surround (2,1) vertically with water so inward/shore checks stay inside water.
        fb.setDeferredTranslucentPixel(2, 0, dOpaque, dWaterFront, 0.0f,
                OPAQUE_BG, HOST_WATER_BLENDED, RTX_PURE_TRANSMITTED, ndcDepth(8.0f));
        fb.setDeferredTranslucentPixel(2, 2, dOpaque, dWaterFront, 0.0f,
                OPAQUE_BG, HOST_WATER_BLENDED, RTX_PURE_TRANSMITTED, ndcDepth(8.0f));
        fb.setDeferredTranslucentPixel(1, 0, dOpaque, dWaterFront, 0.0f,
                OPAQUE_BG, HOST_WATER_BLENDED, RTX_PURE_TRANSMITTED, ndcDepth(8.0f));
        fb.setDeferredTranslucentPixel(1, 2, dOpaque, dWaterFront, 0.0f,
                OPAQUE_BG, HOST_WATER_BLENDED, RTX_PURE_TRANSMITTED, ndcDepth(8.0f));

        // x=3, y=1: Glass -> Water. Front stained glass (4.5m) over water (6.0m) over floor (12.0m).
        // RTX writes refracted hit depth (9.5m) which matches neither glass surface (4.5m) nor straight background (12.0m).
        fb.setDeferredTranslucentPixel(3, 1, dOpaque, dGlassFront, 1.0f,
                OPAQUE_BG, HOST_DOUBLE_BLENDED, RTX_PURE_TRANSMITTED, dRefractedHit);

        // x=4, y=1: Uncovered host translucent control (e.g. industrial glass or unsupported fluid; no physical mask entry).
        fb.setUncoveredTranslucentPixel(4, 1, dOpaque, ndcDepth(5.5f), OPAQUE_BG, HOST_FALLBACK_ONLY, RTX_PURE_TRANSMITTED, dOpaque);

        // Evaluate pixel x=2, y=1 (interior Water -> Glass): pure RTX owns final color, zero host bleed.
        var interiorWaterOverGlass = fb.evaluatePixel(2, 1);
        assertTrue(interiorWaterOverGlass.wroteRtx, "Interior Water -> Glass must be owned by RTX");
        assertRgbEquals(RTX_PURE_TRANSMITTED, interiorWaterOverGlass.finalRgb, 1e-4f,
                "Interior Water -> Glass must not contain host double-blended color");

        // Evaluate pixel x=1, y=1 (shore-adjacent Water -> Glass): detects [OWN-DB-01] 20% host rasterColor bleed!
        var shoreWaterOverGlass = fb.evaluatePixel(1, 1);
        assertTrue(shoreWaterOverGlass.wroteRtx);
        float expectedRedWithBleed = RTX_PURE_TRANSMITTED[0] * 0.80f + HOST_GLASS_BLENDED[0] * 0.20f;
        assertEquals(expectedRedWithBleed, shoreWaterOverGlass.finalRgb[0], 1e-4f,
                "Documents [OWN-DB-01]: waterColor mixes 20% host rasterColor into RTX water along shore neighbors");
        assertTrue(Math.abs(shoreWaterOverGlass.finalRgb[0] - RTX_PURE_TRANSMITTED[0]) > 0.10f,
                "Double-blending detector must flag >=10% host color contamination");

        // Evaluate pixel x=3, y=1 (Glass -> Water with refracted remixDepth): detects [OWN-DB-01] discard exposing host double-blend!
        var glassOverWater = fb.evaluatePixel(3, 1);
        assertFalse(glassOverWater.wroteRtx,
                "Documents [OWN-DB-01]: refracted Glass -> Water depth fails depthMatches(traced, nearest/background) and discards");
        assertRgbEquals(HOST_DOUBLE_BLENDED, glassOverWater.finalRgb, 1e-4f,
                "Discarded Glass -> Water exposes host double-blended vanilla water+glass color over PBR");

        // Evaluate pixel x=4, y=1 (Uncovered host translucent control): must discard and preserve host raster intact.
        var uncoveredControl = fb.evaluatePixel(4, 1);
        assertFalse(uncoveredControl.wroteRtx, "Uncovered translucent pixel must defer to host raster");
        assertRgbEquals(HOST_FALLBACK_ONLY, uncoveredControl.finalRgb, 1e-4f,
                "Uncovered translucent pixel must preserve host color without corruption");
    }

    @Test
    void clearGlassOverWaterAndForegroundPhysicalOverBackgroundFallbackExposeHostBlendedColor() {
        var fb = new OffscreenCompositeBuffer(3, 1);
        fb.deferredWater = true;
        fb.deferredWaterWritesDepth = true;
        fb.hasGlass = true;
        fb.hasTranslucentFallback = true;
        fb.preserveLaterRaster = true;
        fb.repairEdges = false;

        float dOpaque = ndcDepth(14.0f);
        float dClearGlass = ndcDepth(4.0f);
        float dWater = ndcDepth(6.0f);
        float dFallbackBehind = ndcDepth(9.0f);
        float dFallbackFront = ndcDepth(3.0f);
        float dRefracted = ndcDepth(10.0f);

        // x=0: Clear Glass (4m) in front of Water (6m), no fallback.
        // Host Pass 1 blended water into afterWaterColor/afterWaterDepth; RTX traced clearGlass -> water (depth 10m).
        // visibleClearGlass fails because traced (10m) matches neither clearGlass (4m) nor opaque background (14m),
        // AND `else if (deferredWater && physical.g < 1.5)` is skipped, so both clear glass and water fall back to host!
        fb.setClearGlassOverWaterPixel(0, 0, dOpaque, dClearGlass, dWater,
                OPAQUE_BG, HOST_WATER_BLENDED, RTX_PURE_TRANSMITTED, dRefracted, 1.0f);

        var clearOverWater = fb.evaluatePixel(0, 0);
        assertFalse(clearOverWater.wroteRtx,
                "Documents [OWN-DB-01]: Clear Glass -> Water with refracted depth discards and does not fall through to deferredWater");
        assertRgbEquals(HOST_WATER_BLENDED, clearOverWater.finalRgb, 1e-4f,
                "Clear Glass -> Water fallback leaves host-blended water color on screen");

        // x=1: Foreground Stained Glass (4m) in front of a BACKGROUND TRANSLUCENT_FALLBACK (9m, e.g. industrial glass/facade)
        // in front of opaque floor (14m). Even though physical glass is IN FRONT of fallback, L169 checks
        // `fallbackDepth < before` (9m < 14m == true) and forces the foreground physical glass to discard!
        fb.setDeferredTranslucentPixel(1, 0, dOpaque, dClearGlass, 1.0f,
                OPAQUE_BG, HOST_DOUBLE_BLENDED, RTX_PURE_TRANSMITTED, dClearGlass);
        fb.translucentFallbackDepth[0][1] = dFallbackBehind;

        var physicalInFrontOfFallback = fb.evaluatePixel(1, 0);
        assertFalse(physicalInFrontOfFallback.wroteRtx,
                "Documents [OWN-DB-01]: fallbackDepth < opaque `before` discards foreground physical glass even when fallback is behind it");
        assertRgbEquals(HOST_DOUBLE_BLENDED, physicalInFrontOfFallback.finalRgb, 1e-4f,
                "Foreground physical glass erroneously exposes host-blended pixels because fallback sits behind it");

        // x=2: Uncovered foreground TRANSLUCENT_FALLBACK (3m) in front of Water (6m): MUST discard and preserve host fallback!
        fb.setDeferredTranslucentPixel(2, 0, dOpaque, dWater, 0.0f,
                OPAQUE_BG, HOST_FALLBACK_ONLY, RTX_PURE_TRANSMITTED, dWater);
        fb.translucentFallbackDepth[0][2] = dFallbackFront;

        var fallbackInFrontOfWater = fb.evaluatePixel(2, 0);
        assertFalse(fallbackInFrontOfWater.wroteRtx,
                "Foreground TRANSLUCENT_FALLBACK must preserve host rasterization");
        assertRgbEquals(HOST_FALLBACK_ONLY, fallbackInFrontOfWater.finalRgb, 1e-4f,
                "Foreground fallback pixel must retain host raster color");
    }

    @Test
    void machineShapePreserveColorWashesOutShadowedAe2OrGtPixelsWithHostOrEarlyTerrainColor() {
        var fb = new OffscreenCompositeBuffer(2, 1);
        fb.preserveColor = true;
        fb.preserveLaterRaster = true;

        float dMachine = ndcDepth(5.0f);
        float[] brightHostOrEarlyPrimary = {0.80f, 0.80f, 0.80f}; // unshadowed early primary terrain or vanilla raster
        float[] shadowedRtxLate = {0.10f, 0.10f, 0.10f};          // late RTX frame with real entity shadow over AE2 cable

        // x=0: Shadowed MACHINE pixel (matchesShape = true)
        fb.setOpaquePixel(0, 0, dMachine, brightHostOrEarlyPrimary, shadowedRtxLate, dMachine);
        fb.shapeDepth[0][0] = dMachine;

        // x=1: Regular opaque terrain pixel with identical shadow (matchesShape = false)
        fb.setOpaquePixel(1, 0, dMachine, brightHostOrEarlyPrimary, shadowedRtxLate, dMachine);
        fb.shapeDepth[0][1] = 1.0f;

        var machinePixel = fb.evaluatePixel(0, 0);
        var plainPixel = fb.evaluatePixel(1, 0);

        assertTrue(machinePixel.wroteRtx);
        assertTrue(plainPixel.wroteRtx);
        assertRgbEquals(shadowedRtxLate, plainPixel.finalRgb, 1e-4f,
                "Plain terrain pixel preserves true RTX shadowed luminance");
        assertTrue(machinePixel.finalRgb[0] > 0.55f,
                "Documents [OWN-DB-02]: matchesShape mixes up to 72% rasterColor into shadowed AE2/GT MACHINE pixel, "
                        + "raising luminance from 0.10 to " + machinePixel.finalRgb[0]);
    }

    @Test
    void lateSecondPassAlphaEntityIsAlwaysDiscardedByPreserveLaterRaster() {
        var fb = new OffscreenCompositeBuffer(1, 1);
        fb.preserveLaterRaster = true;

        float dTerrain = ndcDepth(8.0f);
        // Host Pass 1 / second entity pass blended a translucent entity onto rasterColor without writing depth
        fb.setOpaquePixel(0, 0, dTerrain, OPAQUE_BG, RTX_PURE_TRANSMITTED, dTerrain);
        fb.rasterColor[0][0] = HOST_GLASS_BLENDED.clone();

        var secondPassEntity = fb.evaluatePixel(0, 0);
        assertFalse(secondPassEntity.wroteRtx,
                "Documents [OWN-DB-03]: preserveLaterRaster discards any pixel modified after beforeLateColor checkpoint");
        assertRgbEquals(HOST_GLASS_BLENDED, secondPassEntity.finalRgb, 1e-4f,
                "Second-pass alpha entity keeps host raster color even if captured into RTX");
    }

    private static String readTerrainCompositeFragment() throws Exception {
        Field field = TerrainComposite.class.getDeclaredField("FRAGMENT");
        field.setAccessible(true);
        return (String) field.get(null);
    }

    private static float ndcDepth(float viewDistance) {
        return FAR * (viewDistance - NEAR) / (viewDistance * (FAR - NEAR));
    }

    private static void assertRgbEquals(float[] expected, float[] actual, float eps, String message) {
        assertEquals(expected[0], actual[0], eps, message + " (R)");
        assertEquals(expected[1], actual[1], eps, message + " (G)");
        assertEquals(expected[2], actual[2], eps, message + " (B)");
    }

    private record PixelResult(boolean wroteRtx, float[] finalRgb) {}

    /**
     * Exact CPU mirror of the audited branches in {@code TerrainComposite.FRAGMENT} (lines 56-386)
     * operating on synthetic 2D offscreen buffers so double-blending and fallback bugs reproduce
     * deterministically in standard offline JVM test runs.
     */
    private static final class OffscreenCompositeBuffer {
        final int width;
        final int height;
        final float[][][] remixColor;
        final float[][] remixDepth;
        final float[][] terrainDepth;
        final float[][] opaqueDepth;      // beforeWaterDepth when deferredWater
        final float[][] terrainBeforeEntities; // afterWaterDepth when deferredWater
        final float[][][] waterMask;      // (surfaceDepth, class: 0=water/1=glass/2=clear, previewDepth)
        final float[][][] rasterColor;
        final float[][][] beforeLateColor;
        final float[][] beforeLateDepth;
        final float[][][] beforeWaterColor;
        final float[][][] afterWaterColor;
        final float[][] translucentFallbackDepth;
        final float[][] shapeDepth;

        boolean deferredWater;
        boolean deferredWaterWritesDepth;
        boolean hasGlass;
        boolean hasTranslucentFallback;
        boolean preserveLaterRaster;
        boolean preserveColor;
        boolean repairEdges;

        OffscreenCompositeBuffer(int width, int height) {
            this.width = width;
            this.height = height;
            remixColor = new float[height][width][3];
            remixDepth = new float[height][width];
            terrainDepth = new float[height][width];
            opaqueDepth = new float[height][width];
            terrainBeforeEntities = new float[height][width];
            waterMask = new float[height][width][3];
            rasterColor = new float[height][width][3];
            beforeLateColor = new float[height][width][3];
            beforeLateDepth = new float[height][width];
            beforeWaterColor = new float[height][width][3];
            afterWaterColor = new float[height][width][3];
            translucentFallbackDepth = new float[height][width];
            shapeDepth = new float[height][width];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    waterMask[y][x][0] = 1.0f;
                    waterMask[y][x][2] = 1.0f;
                    translucentFallbackDepth[y][x] = 1.0f;
                    shapeDepth[y][x] = 1.0f;
                }
            }
        }

        void setOpaquePixel(int x, int y, float depth, float[] hostRgb, float[] rtxRgb, float rtxDepth) {
            terrainDepth[y][x] = depth;
            opaqueDepth[y][x] = depth;
            terrainBeforeEntities[y][x] = depth;
            beforeLateDepth[y][x] = depth;
            rasterColor[y][x] = hostRgb.clone();
            beforeLateColor[y][x] = hostRgb.clone();
            beforeWaterColor[y][x] = hostRgb.clone();
            afterWaterColor[y][x] = hostRgb.clone();
            remixColor[y][x] = rtxRgb.clone();
            remixDepth[y][x] = rtxDepth;
            waterMask[y][x][0] = 1.0f;
            waterMask[y][x][1] = 0.0f;
            waterMask[y][x][2] = 1.0f;
        }

        void setDeferredTranslucentPixel(int x, int y, float bgDepth, float surfDepth, float surfaceClass,
                float[] beforeRgb, float[] afterRgb, float[] rtxRgb, float rtxDepth) {
            beforeLateDepth[y][x] = bgDepth;
            opaqueDepth[y][x] = bgDepth;
            terrainBeforeEntities[y][x] = surfDepth;
            terrainDepth[y][x] = surfDepth;
            beforeLateColor[y][x] = beforeRgb.clone();
            beforeWaterColor[y][x] = beforeRgb.clone();
            afterWaterColor[y][x] = afterRgb.clone();
            rasterColor[y][x] = afterRgb.clone();
            waterMask[y][x][0] = surfDepth;
            waterMask[y][x][1] = surfaceClass;
            waterMask[y][x][2] = 1.0f;
            remixColor[y][x] = rtxRgb.clone();
            remixDepth[y][x] = rtxDepth;
        }

        void setClearGlassOverWaterPixel(int x, int y, float bgDepth, float clearGlassDepth, float waterDepth,
                float[] beforeRgb, float[] afterWaterRgb, float[] rtxRgb, float rtxDepth, float fallbackDepth) {
            beforeLateDepth[y][x] = bgDepth;
            opaqueDepth[y][x] = bgDepth;
            terrainBeforeEntities[y][x] = waterDepth;
            terrainDepth[y][x] = waterDepth;
            beforeLateColor[y][x] = beforeRgb.clone();
            beforeWaterColor[y][x] = beforeRgb.clone();
            afterWaterColor[y][x] = afterWaterRgb.clone();
            rasterColor[y][x] = afterWaterRgb.clone();
            waterMask[y][x][0] = clearGlassDepth;
            waterMask[y][x][1] = 2.0f;
            waterMask[y][x][2] = bgDepth; // previewDepth
            remixColor[y][x] = rtxRgb.clone();
            remixDepth[y][x] = rtxDepth;
            translucentFallbackDepth[y][x] = fallbackDepth;
        }

        void setUncoveredTranslucentPixel(int x, int y, float bgDepth, float surfDepth,
                float[] beforeRgb, float[] afterRgb, float[] rtxRgb, float rtxDepth) {
            setDeferredTranslucentPixel(x, y, bgDepth, surfDepth, 0.0f, beforeRgb, afterRgb, rtxRgb, rtxDepth);
            waterMask[y][x][0] = 1.0f; // no physical mask entry
        }

        PixelResult evaluatePixel(int x, int y) {
            float traced = remixDepth[y][x];
            if (deferredWater || hasGlass) {
                float[] physical = waterMask[y][x];
                if (hasGlass && physical[1] > 1.5f) {
                    float background = beforeLateDepth[y][x];
                    if (surface(physical[0]) && (physical[0] <= background
                            || viewDepth(physical[0]) - viewDepth(background) <= 0.006f)) {
                        if (!visibleClearGlass(x, y, physical[0], physical[2], traced, background)) {
                            return new PixelResult(false, rasterColor[y][x].clone());
                        }
                        return new PixelResult(true, remixColor[y][x].clone());
                    }
                } else if (deferredWater && physical[1] < 1.5f) {
                    float nearest = visiblePhysicalSurface(x, y, physical[0]);
                    if (surface(nearest)) {
                        if (hasGlass && physical[1] > 0.5f) {
                            float background = opaqueDepth[y][x];
                            if (!depthMatches(traced, nearest)
                                    && !(surface(background) && depthMatches(traced, background))
                                    && !(background >= 1.0f && traced >= 1.0f)) {
                                return new PixelResult(false, rasterColor[y][x].clone());
                            }
                            return new PixelResult(true, remixColor[y][x].clone());
                        } else {
                            float[] water = waterColor(x, y, nearest);
                            if (water == null) return new PixelResult(false, rasterColor[y][x].clone());
                            return new PixelResult(true, water);
                        }
                    }
                }
            }
            if (preserveLaterRaster) {
                if (beforeLateDepth[y][x] != terrainDepth[y][x]
                        || !rgbEqual(beforeLateColor[y][x], rasterColor[y][x])) {
                    return new PixelResult(false, rasterColor[y][x].clone());
                }
            }
            float raster = terrainDepth[y][x];
            if (!surface(raster)) return new PixelResult(false, rasterColor[y][x].clone());
            float distance = viewDepth(raster);
            boolean matchesShape = false;
            if (preserveColor) {
                float shape = shapeDepth[y][x];
                matchesShape = surface(shape) && Math.abs(viewDepth(shape) - distance) <= Math.max(0.008f, 0.001f * distance);
            }
            if (!depthMatches(traced, raster)) return new PixelResult(false, rasterColor[y][x].clone());
            float[] result = remixColor[y][x].clone();
            float[] original = rasterColor[y][x];
            if (matchesShape) {
                float rayLuma = 0.2126f * result[0] + 0.7152f * result[1] + 0.0722f * result[2];
                float origLuma = 0.2126f * original[0] + 0.7152f * original[1] + 0.0722f * original[2];
                float blend = clamp((0.72f * origLuma - rayLuma) / Math.max(0.001f, origLuma - rayLuma), 0.0f, 0.72f);
                for (int c = 0; c < 3; c++) result[c] = mix(result[c], original[c], blend);
            }
            return new PixelResult(true, result);
        }

        private float visiblePhysicalSurface(int x, int y, float surfaceDepth) {
            if (!surface(surfaceDepth)) return 1.0f;
            float before = opaqueDepth[y][x];
            float after = terrainBeforeEntities[y][x];
            if (surfaceDepth >= before) return 1.0f;
            if (deferredWaterWritesDepth && (after >= before
                    || Math.abs(viewDepth(after) - viewDepth(surfaceDepth))
                    > Math.max(0.006f, viewDepth(surfaceDepth) * 0.0004f))) return 1.0f;
            if (hasTranslucentFallback && translucentFallbackDepth[y][x] < before) return 1.0f;
            if (rgbEqual(beforeWaterColor[y][x], afterWaterColor[y][x])
                    || !rgbEqual(beforeWaterColor[y][x], beforeLateColor[y][x])
                    || !rgbEqual(afterWaterColor[y][x], rasterColor[y][x])
                    || before != beforeLateDepth[y][x]
                    || after != terrainDepth[y][x]) return 1.0f;
            return surfaceDepth;
        }

        private boolean visibleClearGlass(int x, int y, float depth, float previewDepth, float traced, float background) {
            float finalDepth = terrainDepth[y][x];
            float[] finalColor = rasterColor[y][x];
            float[] backgroundColor = beforeLateColor[y][x];
            if (deferredWater) {
                if (hasTranslucentFallback && translucentFallbackDepth[y][x] < background) return false;
                if (background != opaqueDepth[y][x]
                        || finalDepth != terrainBeforeEntities[y][x]
                        || !rgbEqual(backgroundColor, beforeWaterColor[y][x])
                        || !rgbEqual(finalColor, afterWaterColor[y][x])) return false;
            } else if (background != finalDepth || !rgbEqual(backgroundColor, finalColor)) {
                return false;
            }
            if (surface(background) && depthMatches(traced, background)) return true;
            return background == previewDepth && (depthMatches(traced, depth)
                    || (background >= 1.0f && traced >= 1.0f));
        }

        private float visibleWaterAt(int x, int y) {
            int cx = Math.max(0, Math.min(width - 1, x));
            int cy = Math.max(0, Math.min(height - 1, y));
            float[] physical = waterMask[cy][cx];
            if (physical[1] > 0.5f) return 1.0f;
            return visiblePhysicalSurface(cx, cy, physical[0]);
        }

        private boolean validWaterRay(int x, int y, float water) {
            int cx = Math.max(0, Math.min(width - 1, x));
            int cy = Math.max(0, Math.min(height - 1, y));
            float traced = remixDepth[cy][cx];
            float distance = viewDepth(water);
            return surface(traced) && viewDepth(traced) >= distance - depthTolerance(distance);
        }

        private float[] waterColor(int x, int y, float water) {
            boolean centerValid = validWaterRay(x, y, water);
            if (!repairEdges) return centerValid ? remixColor[y][x].clone() : null;
            int[][] axes = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
            int inX = 0, inY = 0;
            float[] shoreline = {0, 0, 0};
            float shoreSamples = 0;
            for (int[] axis : axes) {
                int nx = Math.max(0, Math.min(width - 1, x + axis[0]));
                int ny = Math.max(0, Math.min(height - 1, y + axis[1]));
                if (!surface(visibleWaterAt(nx, ny))) {
                    inX -= axis[0];
                    inY -= axis[1];
                }
                float neighborDepth = opaqueDepth[ny][nx];
                if (surface(neighborDepth) && neighborDepth <= water && !surface(visibleWaterAt(nx, ny))) {
                    for (int c = 0; c < 3; c++) shoreline[c] += rasterColor[ny][nx][c];
                    shoreSamples += 1.0f;
                }
            }
            int sx = x, sy = y;
            if ((inX != 0 || inY != 0) || !centerValid) {
                int cx = Math.max(0, Math.min(width - 1, x + Integer.signum(inX)));
                int cy = Math.max(0, Math.min(height - 1, y + Integer.signum(inY)));
                float nearby = visibleWaterAt(cx, cy);
                if (surface(nearby) && validWaterRay(cx, cy, nearby)) {
                    sx = cx;
                    sy = cy;
                    centerValid = true;
                }
            }
            if (!centerValid) return null;
            float[] result = remixColor[sy][sx].clone();
            if (shoreSamples > 0.0f) {
                for (int c = 0; c < 3; c++) result[c] = mix(result[c], shoreline[c] / shoreSamples, 0.20f);
            }
            return result;
        }

        private static float viewDepth(float depth) {
            return NEAR * FAR / (FAR - depth * (FAR - NEAR));
        }

        private static float depthTolerance(float distance) {
            return Math.min(0.24f, 0.035f + 0.004f * distance);
        }

        private static boolean depthMatches(float traced, float raster) {
            if (!surface(traced)) return false;
            float distance = viewDepth(raster);
            return Math.abs(viewDepth(traced) - distance) <= depthTolerance(distance);
        }

        private static boolean surface(float depth) { return depth > 0.0f && depth < 1.0f; }
        private static float mix(float a, float b, float t) { return a + (b - a) * t; }
        private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
        private static boolean rgbEqual(float[] a, float[] b) {
            return a[0] == b[0] && a[1] == b[1] && a[2] == b[2];
        }
    }
}
