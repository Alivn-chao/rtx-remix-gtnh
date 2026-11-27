package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.MaterialClass;
import com.nvidia.rtxremix.core.TranslucentFallbackPolicy;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Automated geometry and vertex-format validation across Forge, Celeritas Compact,
 * and Celeritas Vanilla-like for connected glass panes, multi-medium interfaces,
 * GregTech {@code gt.blockglass1@10} overlay detection, and {@code meta 6} grate fallback.
 */
class TranslucentGeometryPipelineTest {
    private static final float LOW = 7f / 16f;
    private static final float HIGH = 9f / 16f;
    private static final float PANE_WIDTH = HIGH - LOW; // 2/16 = 0.125
    private static final float UV_STEP = 1f / 131072f;
    private static final CeleritasTranslucentCapture.SpriteBounds GT_META10_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.125f, 0.125f, 0.25f, 0.25f);
    private static final CeleritasTranslucentCapture.SpriteBounds GT_OVERLAY_DIFFERENT_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.5f, 0.5f, 0.625f, 0.625f);
    private static final CeleritasTranslucentCapture.SpriteBounds GT_META6_GRATE_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.75f, 0.125f, 0.875f, 0.25f);

    @Test
    void validatesAllSixteenHorizontalPaneConnectionTopologiesAcrossAllThreeBackends() {
        for (var format : TerrainVertexFormat.values()) {
            for (int mask = 0; mask < 16; mask++) {
                boolean north = (mask & 1) != 0; // -Z
                boolean south = (mask & 2) != 0; // +Z
                boolean west = (mask & 4) != 0;  // -X
                boolean east = (mask & 8) != 0;  // +X

                ByteBuffer raw = emitVanillaPaneHorizontalCaps(format, 3, 2, 5, north, south, west, east);
                int vertexCount = raw.remaining() / format.stride;
                var remix = ByteBuffer.allocate(vertexCount * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
                format.transcode(raw, remix);

                int remaining = StainedGlassPaneFaces.removeOverlappingCaps(remix);
                assertTrue(remaining > 0 && remaining % 4 == 0,
                        "Invalid vertex count for format=" + format + " mask=" + mask);

                var report = TranslucentGeometryValidator.inspect(remix);
                assertTrue(report.isClean(),
                        "Geometry defects for format=" + format + " mask=" + mask + ": " + report);

                // Expected top+bottom projected horizontal area of the connected pane union
                double expectedSingleFaceArea = expectedPaneFootprintArea(north, south, west, east);
                assertEquals(expectedSingleFaceArea * 2.0, report.horizontalProjectedArea(), 1e-4,
                        "Projected area mismatch for format=" + format + " mask=" + mask);
            }
        }
    }

    @Test
    void separatesMixedGlassWaterAndIceFacesConsistentlyAcrossAllVertexFormats() {
        int clearGlass = TranslucentMediaBoundary.encodeMediumId(0, 0);
        int water = TranslucentMediaBoundary.encodeMediumId(1, 0);
        int ice = TranslucentMediaBoundary.encodeMediumId(2, 0);

        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> {
            if (y != 1 || z != 4) return TranslucentMediaBoundary.NO_MEDIUM;
            if (x == 5) return clearGlass;
            if (x == 6) return water;
            if (x == 7) return ice;
            return TranslucentMediaBoundary.NO_MEDIUM;
        };

        for (var format : TerrainVertexFormat.values()) {
            // Emit +X face of clearGlass at x=6 and -X face of water at x=6 (coplanar interface)
            var raw = ByteBuffer.allocate(8 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putXQuad(raw, format, 6f, 1f, 2f, 4f, 5f, true);
            putXQuad(raw, format, 6f, 1f, 2f, 4f, 5f, false);
            raw.flip();

            var remix = ByteBuffer.allocate(8 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
            format.transcode(raw, remix);

            int adjusted = TranslucentMediaBoundary.separateMedia(remix, 8, 0, 0, 0, media);
            assertEquals(8, adjusted, "Expected both coincident faces separated for format=" + format);

            float glassX = remix.getFloat(0);
            float waterX = remix.getFloat(4 * HardcodedVertex.STRIDE);
            assertEquals(6f - TranslucentMediaBoundary.MEDIA_GAP, glassX, 1e-5f);
            assertEquals(6f + TranslucentMediaBoundary.MEDIA_GAP, waterX, 1e-5f);
            assertTrue(waterX - glassX >= 2f * TranslucentMediaBoundary.MEDIA_GAP - 1e-6f);

            var report = TranslucentGeometryValidator.inspect(remix);
            assertTrue(report.isClean(), "Separated faces should remain clean for format=" + format + ": " + report);
        }
    }

    @Test
    void gtMeta10WithoutOverlayCapturesCleanlyWithSbrWorldContextUlpNudges() {
        var registry = TranslucentMaterialRegistry.defaults();
        var match = registry.resolve("gregtech:gt.blockglass1", 10);
        assertTrue(match.isEligibleForNativeCapture());
        assertEquals("gtnh:gt_reinforced_glass", match.profile().id());
        assertEquals(1, match.expectedRenderPass());

        var meta10Glass = new CeleritasTranslucentCapture.GlassSprite(
                TerrainScene.Layer.STAINED_GLASS, GT_META10_SPRITE, null);
        CeleritasTranslucentCapture.GlassAt glassAt = (x, y, z) -> (x == 3 && y == 2 && z == 5) ? meta10Glass : null;

        for (var format : TerrainVertexFormat.values()) {
            // SBRWorldContext nudges base face bounds outward by 1 double ULP (Math.nextDown(0.0)/Math.nextUp(1.0)).
            ByteBuffer raw = emitFullCube(format, 3, 2, 5, GT_META10_SPRITE, 1, -1);
            var surfaces = CeleritasTranslucentCapture.capture(
                    new CeleritasTranslucentCapture.Input(format, raw),
                    null, null, (x, y, z) -> null, glassAt, true);

            assertEquals(1, surfaces.size(), "Expected only native glass for format=" + format);
            assertEquals(TerrainScene.Layer.STAINED_GLASS, surfaces.get(0).layer());
            assertEquals(24, vertexCount(surfaces.get(0)));

            var remix = transcode(format, surfaces.get(0).vertices());
            assertTrue(TranslucentGeometryValidator.inspect(remix).isClean(), "format=" + format);
            var audit = TranslucentGeometryValidator.inspectOverlaySafety(remix,
                    GT_META10_SPRITE.minU(), GT_META10_SPRITE.minV(),
                    GT_META10_SPRITE.maxU(), GT_META10_SPRITE.maxV(), UV_STEP);
            assertTrue(audit.safeForVolumetricCapture(), "Clean meta 10 should pass overlay audit: " + audit);
            assertEquals(6, audit.quadCount());
            assertEquals(0, audit.uvMismatchQuads());
            assertEquals(0, audit.duplicateCardinalFaceQuads());
        }
    }

    @Test
    void gtMeta10WithDifferentSpriteOverlayIsRejectedWholeBlockByUvCheck() {
        var meta10Glass = new CeleritasTranslucentCapture.GlassSprite(
                TerrainScene.Layer.STAINED_GLASS, GT_META10_SPRITE, null);
        CeleritasTranslucentCapture.GlassAt glassAt = (x, y, z) -> (x == 3 && y == 2 && z == 5) ? meta10Glass : null;

        for (var format : TerrainVertexFormat.values()) {
            // 6 base meta 10 quads + 1 Pass-1 RenderOverlay quad on +Z using a different sprite UV.
            var raw = ByteBuffer.allocate(7 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(raw, format, 3, 2, 5, GT_META10_SPRITE, 1, -1);
            putZQuad(raw, format, 3f, 4f, 2f, 3f, 5f + (float) nudgeMax(1.0, 2), true,
                    GT_OVERLAY_DIFFERENT_SPRITE, -1);
            raw.flip();

            var surfaces = CeleritasTranslucentCapture.capture(
                    new CeleritasTranslucentCapture.Input(format, raw),
                    null, null, (x, y, z) -> null, glassAt, true);

            // Different-sprite overlay triggers incompleteGlass -> all 7 quads of the block fall back to host.
            assertEquals(1, surfaces.size(), "Expected whole-block host fallback for format=" + format);
            assertEquals(TerrainScene.Layer.TRANSLUCENT_FALLBACK, surfaces.get(0).layer());
            assertEquals(28, vertexCount(surfaces.get(0)));

            var remix = transcode(format, raw);
            var audit = TranslucentGeometryValidator.inspectOverlaySafety(remix,
                    GT_META10_SPRITE.minU(), GT_META10_SPRITE.minV(),
                    GT_META10_SPRITE.maxU(), GT_META10_SPRITE.maxV(), UV_STEP);
            assertTrue(audit.uvOnlyRejected());
            assertFalse(audit.safeForVolumetricCapture());
            assertEquals(1, audit.uvMismatchQuads());
            assertEquals(1, audit.duplicateCardinalFaceQuads());
        }
    }

    @Test
    void gtMeta10WithSameSpriteOverlayEvadesUvOnlyCaptureAndRequiresDuplicateFaceOrOverlayGuard() {
        var meta10Glass = new CeleritasTranslucentCapture.GlassSprite(
                TerrainScene.Layer.STAINED_GLASS, GT_META10_SPRITE, null);
        CeleritasTranslucentCapture.GlassAt glassAt = (x, y, z) -> (x == 3 && y == 2 && z == 5) ? meta10Glass : null;
        int tintedRgba = 0xff4080ff; // Non-white overlay tint (e.g. tinted/glowing GTRenderedTexture copy)

        for (var format : TerrainVertexFormat.values()) {
            // Counterexample: RenderOverlay stacks a second quad on +Z with the SAME sprite UV as meta 10,
            // shifted outward by a second double ULP (Math.nextUp) as SBRWorldContext does.
            var raw = ByteBuffer.allocate(7 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(raw, format, 3, 2, 5, GT_META10_SPRITE, 1, -1);
            putZQuad(raw, format, 3f, 4f, 2f, 3f, 5f + (float) nudgeMax(1.0, 2), true,
                    GT_META10_SPRITE, tintedRgba);
            raw.flip();

            // Proves UV-only capture DOES NOT catch same-UV overlays: all 7 quads leak into native glass!
            var surfaces = CeleritasTranslucentCapture.capture(
                    new CeleritasTranslucentCapture.Input(format, raw),
                    null, null, (x, y, z) -> null, glassAt, true);
            assertEquals(1, surfaces.size(), "UV-only capture falsely accepts same-UV overlay for format=" + format);
            assertEquals(TerrainScene.Layer.STAINED_GLASS, surfaces.get(0).layer());
            assertEquals(28, vertexCount(surfaces.get(0)));

            // Both duplicate-coplanar validation and cardinal-face uniqueness reliably catch the leaked overlay.
            var remix = transcode(format, surfaces.get(0).vertices());
            var report = TranslucentGeometryValidator.inspect(remix);
            assertFalse(report.isClean(), "Coplanar duplicate face must be detected for format=" + format);
            assertEquals(1, report.duplicateFaces());

            var audit = TranslucentGeometryValidator.inspectOverlaySafety(remix,
                    GT_META10_SPRITE.minU(), GT_META10_SPRITE.minV(),
                    GT_META10_SPRITE.maxU(), GT_META10_SPRITE.maxV(), UV_STEP);
            assertFalse(audit.uvOnlyRejected(), "UV-only audit confirms blind spot on same-UV overlay");
            assertFalse(audit.safeForVolumetricCapture(), "Duplicate-face guard must reject same-UV overlay");
            assertEquals(0, audit.uvMismatchQuads());
            assertEquals(1, audit.duplicateCardinalFaceQuads());
            assertEquals(1, audit.tintedQuads());
        }
    }

    @Test
    void gtMeta6GrateRemainsHostFallbackEvenWhenAdjacentToMeta10InSamePass1Chunk() {
        var registry = TranslucentMaterialRegistry.defaults();
        var grateMatch = registry.resolve("gregtech:gt.blockglass1", 6);
        assertEquals(MaterialClass.CUTOUT, grateMatch.materialClass());
        assertEquals(TranslucentFallbackPolicy.CUTOUT, grateMatch.fallbackPolicy());
        assertFalse(grateMatch.isEligibleForNativeCapture());
        assertNull(grateMatch.profile());

        var meta10Match = registry.resolve("gregtech:gt.blockglass1", 10);
        assertTrue(meta10Match.isEligibleForNativeCapture());

        var meta10Glass = new CeleritasTranslucentCapture.GlassSprite(
                TerrainScene.Layer.STAINED_GLASS, GT_META10_SPRITE, null);
        // Block (3,2,5) is gt.blockglass1@10 (eligible); Block (4,2,5) is gt.blockglass1@6 (grate -> null/fallback).
        CeleritasTranslucentCapture.GlassAt glassAt = (x, y, z) -> {
            if (x == 3 && y == 2 && z == 5 && meta10Match.isEligibleForNativeCapture()) return meta10Glass;
            if (x == 4 && y == 2 && z == 5 && grateMatch.isEligibleForNativeCapture()) {
                return new CeleritasTranslucentCapture.GlassSprite(
                        TerrainScene.Layer.STAINED_GLASS, GT_META6_GRATE_SPRITE, null);
            }
            return null;
        };

        int meta10Medium = TranslucentMediaBoundary.encodeMediumId(10, 10);
        int meta0Medium = TranslucentMediaBoundary.encodeMediumId(10, 0);
        TranslucentMediaBoundary.MediumAt media = (x, y, z) -> {
            if (y != 2 || z != 5) return TranslucentMediaBoundary.NO_MEDIUM;
            if (x == 2) return meta0Medium; // different glass medium on -X -> should separate
            if (x == 3) return meta10Medium;
            // x == 4 is meta 6 grate -> NOT a physical translucent medium (NO_MEDIUM)
            return TranslucentMediaBoundary.NO_MEDIUM;
        };

        for (var format : TerrainVertexFormat.values()) {
            // Both blocks are Pass 1 and emit all 6 faces (BlockGlass1.shouldSideBeRendered does not cull meta 10 vs 6).
            var raw = ByteBuffer.allocate(12 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putFullCube(raw, format, 3, 2, 5, GT_META10_SPRITE, 1, -1);
            putFullCube(raw, format, 4, 2, 5, GT_META6_GRATE_SPRITE, 1, -1);
            raw.flip();

            var surfaces = CeleritasTranslucentCapture.capture(
                    new CeleritasTranslucentCapture.Input(format, raw),
                    null, null, (x, y, z) -> null, glassAt, true);
            assertEquals(2, surfaces.size(), "Expected native meta 10 + fallback meta 6 for format=" + format);

            var nativeGlass = surfaces.stream()
                    .filter(s -> s.layer() == TerrainScene.Layer.STAINED_GLASS).findFirst().orElseThrow();
            var hostFallback = surfaces.stream()
                    .filter(s -> s.layer() == TerrainScene.Layer.TRANSLUCENT_FALLBACK).findFirst().orElseThrow();
            assertEquals(24, vertexCount(nativeGlass), "Only meta 10 (6 quads) should enter native glass");
            assertEquals(24, vertexCount(hostFallback), "All 6 quads of meta 6 grate must stay in host fallback");

            var nativeRemix = transcode(format, nativeGlass.vertices());
            assertTrue(TranslucentGeometryValidator.inspect(nativeRemix).isClean());

            // Media separation pulls the watertight -X edge plane (12 vertices across -X and adjacent sides)
            // inward by MEDIA_GAP against meta 0, while leaving the +X plane bordering meta 6 untouched at x=4.
            int adjusted = TranslucentMediaBoundary.separateMedia(nativeRemix, 24, 0, 0, 0, media);
            assertEquals(12, adjusted, "Only the -X plane bordering meta 0 should separate, not the +X plane bordering meta 6 grate");
            float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            for (int v = 0; v < 24; v++) {
                float vx = nativeRemix.getFloat(v * HardcodedVertex.STRIDE);
                minX = Math.min(minX, vx);
                maxX = Math.max(maxX, vx);
            }
            assertEquals(3f + TranslucentMediaBoundary.MEDIA_GAP, minX, 1e-5f);
            assertEquals(4f, maxX, 1e-5f);
        }
    }

    private static int vertexCount(TerrainScene.RawSurface surface) {
        return surface.vertices().remaining() / surface.format().stride;
    }

    private static ByteBuffer transcode(TerrainVertexFormat format, ByteBuffer raw) {
        var view = raw.slice().order(ByteOrder.LITTLE_ENDIAN);
        int vertexCount = view.remaining() / format.stride;
        var remix = ByteBuffer.allocate(vertexCount * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        format.transcode(view, remix);
        return remix;
    }

    private static double nudgeMin(double base, int steps) {
        double v = base;
        for (int i = 0; i < steps; i++) v = Math.nextDown(v);
        return v;
    }

    private static double nudgeMax(double base, int steps) {
        double v = base;
        for (int i = 0; i < steps; i++) v = Math.nextUp(v);
        return v;
    }

    private static ByteBuffer emitFullCube(TerrainVertexFormat format, int x, int y, int z,
            CeleritasTranslucentCapture.SpriteBounds sprite, int ulpSteps, int rgba) {
        var out = ByteBuffer.allocate(6 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        putFullCube(out, format, x, y, z, sprite, ulpSteps, rgba);
        out.flip();
        return out;
    }

    private static void putFullCube(ByteBuffer out, TerrainVertexFormat format, int x, int y, int z,
            CeleritasTranslucentCapture.SpriteBounds sprite, int ulpSteps, int rgba) {
        float x0 = x + (float) nudgeMin(0.0, ulpSteps);
        float x1 = x + (float) nudgeMax(1.0, ulpSteps);
        float y0 = y + (float) nudgeMin(0.0, ulpSteps);
        float y1 = y + (float) nudgeMax(1.0, ulpSteps);
        float z0 = z + (float) nudgeMin(0.0, ulpSteps);
        float z1 = z + (float) nudgeMax(1.0, ulpSteps);
        putYQuad(out, format, x, x + 1f, y0, z, z + 1f, false, sprite, rgba);
        putYQuad(out, format, x, x + 1f, y1, z, z + 1f, true, sprite, rgba);
        putZQuad(out, format, x, x + 1f, y, y + 1f, z0, false, sprite, rgba);
        putZQuad(out, format, x, x + 1f, y, y + 1f, z1, true, sprite, rgba);
        putXQuad(out, format, x0, y, y + 1f, z, z + 1f, false, sprite, rgba);
        putXQuad(out, format, x1, y, y + 1f, z, z + 1f, true, sprite, rgba);
    }

    private static double expectedPaneFootprintArea(boolean north, boolean south, boolean west, boolean east) {
        double center = PANE_WIDTH * PANE_WIDTH;
        double armLength = LOW; // 7/16
        double arm = PANE_WIDTH * armLength;
        // Vanilla 1.7.10 isolated pane (no connections) renders as a full cross in RenderBlocks,
        // whereas our helper models the actual emitted cap primitives of the connected arms + center.
        int arms = (north ? 1 : 0) + (south ? 1 : 0) + (west ? 1 : 0) + (east ? 1 : 0);
        return center + arms * arm;
    }

    /**
     * Emits the top (y + 0.999) and bottom (y + 0.001) horizontal caps following Minecraft 1.7.10
     * RenderBlocks.renderBlockStainedGlassPane semantics (including the duplicate center cap when
     * straight X/Z bars or 4-way crosses are emitted).
     */
    private static ByteBuffer emitVanillaPaneHorizontalCaps(TerrainVertexFormat format, int x, int y, int z,
            boolean north, boolean south, boolean west, boolean east) {
        var out = ByteBuffer.allocate(20 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        for (boolean up : new boolean[]{true, false}) {
            float fy = y + (up ? 0.999f : 0.001f);
            // Center pillar cap is always emitted in vanilla RenderBlocks
            putYQuad(out, format, x + LOW, x + HIGH, fy, z + LOW, z + HIGH, up);
            if (west && east) {
                putYQuad(out, format, x, x + 1f, fy, z + LOW, z + HIGH, up);
            } else {
                if (west) putYQuad(out, format, x, x + LOW, fy, z + LOW, z + HIGH, up);
                if (east) putYQuad(out, format, x + HIGH, x + 1f, fy, z + LOW, z + HIGH, up);
            }
            if (north && south) {
                putYQuad(out, format, x + LOW, x + HIGH, fy, z, z + 1f, up);
            } else {
                if (north) putYQuad(out, format, x + LOW, x + HIGH, fy, z, z + LOW, up);
                if (south) putYQuad(out, format, x + LOW, x + HIGH, fy, z + HIGH, z + 1f, up);
            }
        }
        out.flip();
        return out;
    }

    private static void putYQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y, float z0, float z1, boolean up) {
        if (up) {
            putVertex(out, format, x0, y, z0, x0 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
            putVertex(out, format, x0, y, z1, x0 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z1, x1 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z0, x1 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
        } else {
            putVertex(out, format, x0, y, z0, x0 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z0, x1 - (float) Math.floor(x0), z0 - (float) Math.floor(z0));
            putVertex(out, format, x1, y, z1, x1 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
            putVertex(out, format, x0, y, z1, x0 - (float) Math.floor(x0), z1 - (float) Math.floor(z0));
        }
    }

    private static void putYQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y, float z0, float z1, boolean up,
            CeleritasTranslucentCapture.SpriteBounds s, int rgba) {
        if (up) {
            putVertex(out, format, x0, y, z0, s.minU(), s.minV(), rgba);
            putVertex(out, format, x0, y, z1, s.minU(), s.maxV(), rgba);
            putVertex(out, format, x1, y, z1, s.maxU(), s.maxV(), rgba);
            putVertex(out, format, x1, y, z0, s.maxU(), s.minV(), rgba);
        } else {
            putVertex(out, format, x0, y, z0, s.minU(), s.minV(), rgba);
            putVertex(out, format, x1, y, z0, s.maxU(), s.minV(), rgba);
            putVertex(out, format, x1, y, z1, s.maxU(), s.maxV(), rgba);
            putVertex(out, format, x0, y, z1, s.minU(), s.maxV(), rgba);
        }
    }

    private static void putZQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y0, float y1, float z, boolean positiveZ,
            CeleritasTranslucentCapture.SpriteBounds s, int rgba) {
        if (positiveZ) {
            putVertex(out, format, x0, y0, z, s.minU(), s.maxV(), rgba);
            putVertex(out, format, x1, y0, z, s.maxU(), s.maxV(), rgba);
            putVertex(out, format, x1, y1, z, s.maxU(), s.minV(), rgba);
            putVertex(out, format, x0, y1, z, s.minU(), s.minV(), rgba);
        } else {
            putVertex(out, format, x0, y0, z, s.minU(), s.maxV(), rgba);
            putVertex(out, format, x0, y1, z, s.minU(), s.minV(), rgba);
            putVertex(out, format, x1, y1, z, s.maxU(), s.minV(), rgba);
            putVertex(out, format, x1, y0, z, s.maxU(), s.maxV(), rgba);
        }
    }

    private static void putXQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, boolean positiveX) {
        putXQuad(out, format, x, y0, y1, z0, z1, positiveX,
                new CeleritasTranslucentCapture.SpriteBounds(0f, 0f, 1f, 1f), -1);
    }

    private static void putXQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, boolean positiveX,
            CeleritasTranslucentCapture.SpriteBounds s, int rgba) {
        if (positiveX) {
            putVertex(out, format, x, y0, z0, s.minU(), s.maxV(), rgba);
            putVertex(out, format, x, y1, z0, s.minU(), s.minV(), rgba);
            putVertex(out, format, x, y1, z1, s.maxU(), s.minV(), rgba);
            putVertex(out, format, x, y0, z1, s.maxU(), s.maxV(), rgba);
        } else {
            putVertex(out, format, x, y0, z0, s.minU(), s.maxV(), rgba);
            putVertex(out, format, x, y0, z1, s.maxU(), s.maxV(), rgba);
            putVertex(out, format, x, y1, z1, s.maxU(), s.minV(), rgba);
            putVertex(out, format, x, y1, z0, s.minU(), s.minV(), rgba);
        }
    }

    private static void putVertex(ByteBuffer out, TerrainVertexFormat format, float x, float y, float z, float u, float v) {
        putVertex(out, format, x, y, z, u, v, -1);
    }

    private static void putVertex(ByteBuffer out, TerrainVertexFormat format,
            float x, float y, float z, float u, float v, int rgba) {
        switch (format) {
            case FORGE -> out.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v).putInt(rgba).putInt(0).putInt(0);
            case VANILLA_LIKE -> out.putFloat(x).putFloat(y).putFloat(z).putInt(rgba).putFloat(u).putFloat(v).putLong(0);
            case COMPACT -> {
                int px = Math.round((x + 8f) * 65536f);
                int py = Math.round((y + 8f) * 65536f);
                int pz = Math.round((z + 8f) * 65536f);
                out.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
                out.putShort((short) ((px & 31) | ((py & 31) << 5) | ((pz & 31) << 10)));
                out.putInt(rgba);
                int tu = Math.round(u * 131072f);
                int tv = Math.round(v * 131072f);
                out.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
                out.putInt(((tu & 3) << 4) | ((tv & 3) << 6)).putInt(0);
            }
        }
    }
}
