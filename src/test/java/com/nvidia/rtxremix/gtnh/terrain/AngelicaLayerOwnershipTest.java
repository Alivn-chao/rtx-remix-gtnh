package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reproducible offline layer-ownership regressions reusing the {@code f644bfe} AE2 QA scene
 * layout ({@code S0} Chunk (0,0) with Smart Cable + PartInterface + Water/Ice pool + Facade/TESR
 * fallback, and GT machine / grass coplanar overlays under Angelica Compact and Vanilla-like).
 */
class AngelicaLayerOwnershipTest {
    private static final CeleritasTranslucentCapture.SpriteBounds WATER_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.125f, 0.125f, 0.25f, 0.25f);
    private static final CeleritasTranslucentCapture.SpriteBounds ICE_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.25f, 0.25f, 0.375f, 0.375f);
    private static final CeleritasTranslucentCapture.SpriteBounds FACADE_STAINED_GLASS_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.50f, 0.50f, 0.625f, 0.625f);
    private static final CeleritasTranslucentCapture.SpriteBounds INDUSTRIAL_GLASS_SPRITE =
            new CeleritasTranslucentCapture.SpriteBounds(0.75f, 0.75f, 0.875f, 0.875f);

    @Test
    void ae2QaSectionS0SeparatesSmartCableAndInterfaceWhileLeavingWaterAndIcePhysical() {
        // Mirrors f644bfe AE2_RUNTIME_QA.md S0 (X=0..15, Y=64..79, Z=0..15):
        // - (8, 2, 8): PartCableSmart (3 coplanar layers: base + dark channels + lit channels)
        // - (9, 2, 8): PartInterface (2 coplanar layers: side base + status lights)
        // - (3, 1, 11): Water adjacent to (4, 1, 11): Ice
        // - (11, 2, 8): Stained Glass Facade (Pass 0 HOST_FALLBACK + Pass 1 TRANSLUCENT_FALLBACK)
        for (var format : new TerrainVertexFormat[]{TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE}) {
            int quadBytes = 4 * format.stride;
            // Pass 0 cutout_mipped: 3 layers for Smart Cable + 2 layers for PartInterface + 1 layer for Stone/Stained Facade
            var cutoutBytes = ByteBuffer.allocate(6 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 3; i++) {
                verticalNorthQuad(cutoutBytes, format, 8.3125f, 8.6875f, 2.3125f, 2.6875f, 8.0f, 0.05f, 0.05f);
            }
            for (int i = 0; i < 2; i++) {
                verticalNorthQuad(cutoutBytes, format, 9.3125f, 9.6875f, 2.3125f, 2.6875f, 8.125f, 0.05f, 0.05f);
            }
            verticalNorthQuad(cutoutBytes, format, 11.0f, 12.0f, 2.0f, 3.0f, 8.0f, 0.05f, 0.05f);
            cutoutBytes.flip();

            var snapshotBuilder = Ae2ModelCapture.SectionSnapshot.builder();
            snapshotBuilder.recordBlock(8, 2, 8, Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0);
            snapshotBuilder.recordBlock(9, 2, 8, Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0);
            snapshotBuilder.recordBlock(11, 2, 8, Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                    Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK);
            var snapshot = snapshotBuilder.build(7);

            // Presence of HOST_FALLBACK at (11, 2, 8) drops opaqueComplete for S0
            assertFalse(snapshot.coversOpaque(7), "Facade at (11,2,8) must prevent S0 opaqueComplete");

            var cutoutSplit = Ae2ModelCapture.captureCeleritasCutout(
                    new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, cutoutBytes), 7, snapshot);
            assertEquals(List.of(TerrainScene.Layer.MACHINE, TerrainScene.Layer.HOST_CUTOUT),
                    cutoutSplit.stream().map(TerrainScene.RawSurface::layer).toList());

            // Verify normal 3-layer cable and 2-layer interface in MACHINE separate cleanly with zero coplanar overlap
            var preparedMachine = Ae2ModelCapture.prepareMachineVertices(cutoutSplit.get(0));
            assertEquals(5 * 4, preparedMachine.remaining() / HardcodedVertex.STRIDE);
            float z0 = preparedMachine.getFloat(8);
            float z1 = preparedMachine.getFloat(4 * HardcodedVertex.STRIDE + 8);
            float z2 = preparedMachine.getFloat(8 * HardcodedVertex.STRIDE + 8);
            assertTrue(z0 != z1 && z1 != z2, "3-layer Smart Cable overlays must separate along normal");

            // Pass 1 translucent: Water at (3,1,11), Ice at (4,1,11), Stained Glass Facade at (11,2,8), Industrial Glass at (5,1,11)
            var translucentBytes = ByteBuffer.allocate(4 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
            // Water east face at x=4 touching Ice
            verticalEastQuad(translucentBytes, format, 4.0f, 1.0f, 2.0f, 11.0f, 12.0f, 0.15f, 0.15f);
            // Ice west face at x=4 touching Water
            verticalWestQuad(translucentBytes, format, 4.0f, 1.0f, 2.0f, 11.0f, 12.0f, 0.28f, 0.28f);
            // Stained Glass Facade Pass-1 quad at (11,2,8)
            verticalNorthQuad(translucentBytes, format, 11.0f, 12.0f, 2.0f, 3.0f, 8.0f, 0.52f, 0.52f);
            // Unwired Pass-1 Industrial Glass (e.g. BartWorks) at (5,1,11)
            verticalNorthQuad(translucentBytes, format, 5.0f, 6.0f, 1.0f, 2.0f, 11.0f, 0.78f, 0.78f);
            translucentBytes.flip();

            var iceSprite = new CeleritasTranslucentCapture.GlassSprite(TerrainScene.Layer.ICE, ICE_SPRITE, null);
            var translucentSplit = CeleritasTranslucentCapture.capture(
                    new CeleritasTranslucentCapture.Input(format, translucentBytes),
                    WATER_SPRITE, null,
                    (x, y, z) -> x == 3 && y == 1 && z == 11 ? TerrainScene.Layer.WATER : null,
                    (x, y, z) -> x == 4 && y == 1 && z == 11 ? iceSprite : null,
                    true);

            assertEquals(List.of(TerrainScene.Layer.WATER, TerrainScene.Layer.ICE, TerrainScene.Layer.TRANSLUCENT_FALLBACK),
                    translucentSplit.stream().map(TerrainScene.RawSurface::layer).toList());
            assertEquals(2 * quadBytes, translucentSplit.get(2).vertices().remaining(),
                    "Both Stained Glass Facade and unwired industrial glass must route to TRANSLUCENT_FALLBACK");

            // Water/Ice boundary media snapshot insets opposing faces by 1/4096 to prevent coplanar fighting in RTX
            var section = new TerrainSection(0, 64, 0, new Object(), () -> false);
            var media = TerrainMediaSnapshot.capture(section, (wx, wy, wz) -> {
                if (wx == 3 && wy == 65 && wz == 11) return TerrainMediaSnapshot.mediumId(TerrainScene.Layer.WATER, 0);
                if (wx == 4 && wy == 65 && wz == 11) return TerrainMediaSnapshot.mediumId(TerrainScene.Layer.ICE, 0);
                return TranslucentMediaBoundary.NO_MEDIUM;
            });
            var waterRemix = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
            format.transcode(translucentSplit.get(0).vertices().slice().order(ByteOrder.LITTLE_ENDIAN), waterRemix);
            media.separate(waterRemix, 4);
            var iceRemix = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
            format.transcode(translucentSplit.get(1).vertices().slice().order(ByteOrder.LITTLE_ENDIAN), iceRemix);
            media.separate(iceRemix, 4);

            assertTrue(waterRemix.getFloat(0) < 4.0f, "Water face at x=4 must inset toward x=3");
            assertTrue(iceRemix.getFloat(0) > 4.0f, "Ice face at x=4 must inset toward x=5");
        }
    }

    @Test
    void angelicaCutoutDoesNotRouteGtMachineOrGrassOverlaysIntoFaceLayerSeparation() {
        // Documents [OWN-DB-04]: Under Angelica, RenderRegionManagerMixin routes non-AE2 cutout_mipped quads
        // directly to Layer.CUTOUT, and TerrainScene.prepareSurface only calls TerrainFaceLayers.separate for
        // Layer.MACHINE || Layer.GRASS_BLOCK. Thus coplanar GT machine overlays (casing + overlay + glow) remain
        // strictly coplanar in Angelica unless routed to Layer.MACHINE.
        var format = TerrainVertexFormat.VANILLA_LIKE;
        int quadBytes = 4 * format.stride;
        var gtCutout = ByteBuffer.allocate(2 * quadBytes).order(ByteOrder.LITTLE_ENDIAN);
        verticalNorthQuad(gtCutout, format, 2.0f, 3.0f, 1.0f, 2.0f, 4.0f, 0.1f, 0.1f); // GT casing
        verticalNorthQuad(gtCutout, format, 2.0f, 3.0f, 1.0f, 2.0f, 4.0f, 0.2f, 0.2f); // GT RenderOverlay
        gtCutout.flip();

        var emptyAe2Snapshot = Ae2ModelCapture.SectionSnapshot.builder().build(1);
        var routed = Ae2ModelCapture.captureCeleritasCutout(
                new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, gtCutout), 1, emptyAe2Snapshot);
        assertEquals(1, routed.size());
        assertEquals(TerrainScene.Layer.CUTOUT, routed.get(0).layer(),
                "Non-AE2 GT machine overlay stays in Layer.CUTOUT under Angelica");

        var preparedCutout = Ae2ModelCapture.prepareMachineVertices(routed.get(0));
        float zLayer0 = preparedCutout.getFloat(8);
        float zLayer1 = preparedCutout.getFloat(4 * HardcodedVertex.STRIDE + 8);
        assertEquals(zLayer0, zLayer1, 0f,
                "Documents [OWN-DB-04]: Layer.CUTOUT skips TerrainFaceLayers.separate, leaving GT overlays coplanar");

        // Contrast: routing the exact same coplanar GT overlay into Layer.MACHINE separates it cleanly.
        var asMachine = Ae2ModelCapture.prepareMachineVertices(
                new TerrainScene.RawSurface(format, TerrainScene.Layer.MACHINE, gtCutout.duplicate()));
        assertNotEquals(asMachine.getFloat(8), asMachine.getFloat(4 * HardcodedVertex.STRIDE + 8),
                "Layer.MACHINE separates coplanar GT machine overlay quads");
    }

    private static void verticalNorthQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y0, float y1, float z, float u, float v) {
        // Normal points -Z (0, 0, -1): inward point moves +Z into block cell z
        vertex(out, format, x0, y0, z, u, v + 0.05f);
        vertex(out, format, x0, y1, z, u, v);
        vertex(out, format, x1, y1, z, u + 0.05f, v);
        vertex(out, format, x1, y0, z, u + 0.05f, v + 0.05f);
    }

    private static void verticalEastQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, float u, float v) {
        // Normal points +X (1, 0, 0): inward point moves -X into block cell (x - 1)
        vertex(out, format, x, y0, z0, u, v + 0.05f);
        vertex(out, format, x, y1, z0, u, v);
        vertex(out, format, x, y1, z1, u + 0.05f, v);
        vertex(out, format, x, y0, z1, u + 0.05f, v + 0.05f);
    }

    private static void verticalWestQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, float u, float v) {
        // Normal points -X (-1, 0, 0): inward point moves +X into block cell x
        vertex(out, format, x, y0, z1, u, v + 0.05f);
        vertex(out, format, x, y1, z1, u, v);
        vertex(out, format, x, y1, z0, u + 0.05f, v);
        vertex(out, format, x, y0, z0, u + 0.05f, v + 0.05f);
    }

    private static void vertex(ByteBuffer output, TerrainVertexFormat format, float x, float y, float z, float u, float v) {
        if (format == TerrainVertexFormat.VANILLA_LIKE) {
            output.putFloat(x).putFloat(y).putFloat(z).putInt(-1).putFloat(u).putFloat(v).putLong(0);
            return;
        }
        int px = (int) ((x + 8) * 65536), py = (int) ((y + 8) * 65536), pz = (int) ((z + 8) * 65536);
        output.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
        output.putShort((short) ((px & 31) | (py & 31) << 5 | (pz & 31) << 10));
        output.putInt(-1);
        int tu = Math.round(u * 131072), tv = Math.round(v * 131072);
        output.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
        output.putInt((tu & 3) << 4 | (tv & 3) << 6).putInt(0);
    }
}
