package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.BlockAt;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.MetaAt;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTranslucentCapture.SpriteBounds;
import com.nvidia.rtxremix.gtnh.terrain.TerrainScene.Layer;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.util.IIcon;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Offline geometry and capture verification for direct BuildCraft oil vs vanilla water contact:
 * still/flowing horizontal seams, vertical stacking both ways, glass-separated controls,
 * horizontal and vertical section boundaries, enclosed water blocks, and fallback/stale guards.
 */
class WaterOilContactTest {
    private static final SpriteBounds WATER_STILL = new SpriteBounds(0.0f, 0.0f, 0.125f, 0.125f);
    private static final SpriteBounds WATER_FLOW = new SpriteBounds(0.125f, 0.0f, 0.25f, 0.125f);
    private static final SpriteBounds OIL_STILL = new SpriteBounds(0.25f, 0.25f, 0.5f, 0.5f);
    private static final SpriteBounds OIL_FLOW = new SpriteBounds(0.5f, 0.25f, 0.75f, 0.5f);
    private static final SpriteBounds UNKNOWN_SPRITE = new SpriteBounds(0.75f, 0.75f, 0.875f, 0.875f);

    private static final Block AIR = new Block(Material.air) {};
    private static final Block STONE = new Block(Material.rock) {};
    private static final Block GLASS = new Block(Material.glass) {};
    private static final Block WATER = new FluidTestBlock(Material.water, WATER_STILL, WATER_FLOW);
    private static final Block FLOWING_WATER = new FluidTestBlock(Material.water, WATER_STILL, WATER_FLOW);
    private static final Block OIL = new FluidTestBlock(Material.water, OIL_STILL, OIL_FLOW);

    @Test
    void stillWaterAndStillOilHorizontalContactFormsSeparatedOutwardVolumesInAllFourDirections() {
        int[][] directions = {
                {1, 0, 1, 0},   // +X (East): water at (5,5,5), oil at (6,5,5)
                {-1, 0, -1, 0}, // -X (West): water at (5,5,5), oil at (4,5,5)
                {0, 1, 0, 1},   // +Z (South): water at (5,5,5), oil at (5,5,6)
                {0, -1, 0, -1}  // -Z (North): water at (5,5,5), oil at (5,5,4)
        };
        var optics = defaultOptics();

        for (int[] dir : directions) {
            int dx = dir[0], dz = dir[1];
            // Enclosed in stone walls (y == 5 outside the 2-block pool) so corners match still 8/9 height;
            // also check open-air corners separately below.
            BlockAt basinBlocks = (x, y, z) -> {
                if (x == 5 && y == 5 && z == 5) return WATER;
                if (x == 5 + dx && y == 5 && z == 5 + dz) return OIL;
                return y <= 5 ? STONE : AIR;
            };
            BlockAt openAirBlocks = (x, y, z) -> {
                if (x == 5 && y == 5 && z == 5) return WATER;
                if (x == 5 + dx && y == 5 && z == 5 + dz) return OIL;
                return y == 4 ? STONE : AIR;
            };
            MetaAt metas = (x, y, z) -> 0;

            var collector = new WaterOilContactFaces.Collector();
            collector.appendWaterBlock(Layer.WATER, basinBlocks, metas, Set.of(OIL), 5, 5, 5);
            var surfaces = collector.buildSurfaces();
            assertEquals(1, surfaces.size());
            assertTrue(surfaces.get(0).synthesized());
            assertEquals(Layer.WATER, surfaces.get(0).layer());

            var waterSideRemix = transcode(surfaces.get(0));
            assertEquals(4 * HardcodedVertex.STRIDE, waterSideRemix.remaining());
            assertTrue(TranslucentGeometryValidator.inspect(waterSideRemix).isClean());
            assertEquals(dx, waterSideRemix.getFloat(12), 1e-5f);
            assertEquals(0f, waterSideRemix.getFloat(16), 1e-5f);
            assertEquals(dz, waterSideRemix.getFloat(20), 1e-5f);

            // Basin still-water corners match vanilla 8/9 - 0.001; open-air corners drop to 22/27 - 0.001.
            float expectedBasinTop = 5f + (8f / 9f) - WaterOilContactFaces.FLUID_INSET;
            assertEquals(5f, minAxis(waterSideRemix, 4), 1e-5f);
            assertEquals(expectedBasinTop, maxAxis(waterSideRemix, 4), 1e-5f);

            var openCollector = new WaterOilContactFaces.Collector();
            openCollector.appendWaterBlock(Layer.WATER, openAirBlocks, metas, Set.of(OIL), 5, 5, 5);
            var openSideRemix = transcode(openCollector.buildSurfaces().get(0));
            assertEquals(5f + (22f / 27f) - WaterOilContactFaces.FLUID_INSET, maxAxis(openSideRemix, 4), 1e-5f);

            // Compare water side plane against Forge oil outward side plane (0.001 inset on each side -> 0.002 gap).
            var media = captureMedia(section(0, 0, 0), basinBlocks, metas, optics, true);
            media.separate(waterSideRemix, 4, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));

            for (var format : TerrainVertexFormat.values()) {
                var oilRaw = ByteBuffer.allocate(8 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
                // Forge RenderBlockFluid emits both outward and inward quads for oil's contact side at 0.001 inset.
                emitFluidSideDouble(oilRaw, format, 5 + dx, 5, 5 + dz, -dx, -dz, 0.875f - WaterOilContactFaces.FLUID_INSET, OIL_FLOW);
                var oilRemix = ByteBuffer.allocate(8 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
                format.transcode(oilRaw.flip(), oilRemix);
                int kept = TerrainFaceLayers.retainOutwardFluidFaces(oilRemix, 8);
                assertEquals(4, kept);
                media.separate(oilRemix, kept);
                assertTrue(TranslucentGeometryValidator.inspect(oilRemix).isClean());
                assertEquals(-dx, oilRemix.getFloat(12), 1e-5f);
                assertEquals(-dz, oilRemix.getFloat(20), 1e-5f);

                int axis = dx != 0 ? 0 : 8;
                float waterPlane = waterSideRemix.getFloat(axis);
                float oilPlane = oilRemix.getFloat(axis);
                float signedGap = (oilPlane - waterPlane) * (dx != 0 ? dx : dz);
                assertEquals(2f * WaterOilContactFaces.FLUID_INSET, signedGap, 1e-4f,
                        "Expected 0.002 gap between water and oil sides for format=" + format);
            }
        }
    }

    @Test
    void flowingWaterNextToFlowingAndStillOilMatchesVanillaCornerHeightsWithoutSeamOrOverlap() {
        // Flowing water (meta 3) at (4,5,5), flowing oil (meta 5) at (5,5,5), still water (meta 0) at (3,5,5),
        // air at (4,5,6) and (5,5,6), oil diagonally above at (5,6,4) to test elevated corner clamping to 1.0.
        BlockAt blocks = (x, y, z) -> {
            if (x == 3 && y == 5 && z == 5) return WATER;
            if (x == 4 && y == 5 && z == 5) return FLOWING_WATER;
            if (x == 5 && y == 5 && z == 5) return OIL;
            if (x == 5 && y == 6 && z == 4) return OIL;
            return y == 4 ? STONE : AIR;
        };
        MetaAt metas = (x, y, z) -> {
            if (x == 3 && y == 5 && z == 5) return 0;
            if (x == 4 && y == 5 && z == 5) return 3;
            if (x == 5 && y == 5 && z == 5) return 5;
            if (x == 5 && y == 6 && z == 4) return 0;
            return 0;
        };

        var collector = new WaterOilContactFaces.Collector();
        collector.appendWaterBlock(Layer.WATER, blocks, metas, Set.of(OIL), 4, 5, 5);
        var surfaces = collector.buildSurfaces();
        assertEquals(1, surfaces.size());
        var waterSide = transcode(surfaces.get(0));
        assertTrue(TranslucentGeometryValidator.inspect(waterSide).isClean());

        // Corner (5,5,5) touches oil above at (5,6,4) -> vanilla getLiquidHeight returns 1.0, minus 0.001 = 0.999.
        float expectedNorthTop = 5f + 1.0f - WaterOilContactFaces.FLUID_INSET;
        // Corner (5,5,6) has cells (4,5,5)=meta3 (drop 4/9), (5,5,5)=meta5 (drop 6/9), (4,5,6)=air (drop 1), (5,5,6)=air (drop 1).
        // Vanilla getLiquidHeight = 1 - ((4/9 + 6/9 + 1 + 1) / 4) = 1 - (28/9)/4 = 1 - 7/9 = 2/9, minus 0.001.
        float expectedSouthTop = 5f + (2f / 9f) - WaterOilContactFaces.FLUID_INSET;

        assertEquals(expectedNorthTop, WaterOilContactFaces.vanillaCornerHeight(blocks, metas, 5, 5, 5) - WaterOilContactFaces.FLUID_INSET + 5f, 1e-5f);
        assertEquals(expectedSouthTop, WaterOilContactFaces.vanillaCornerHeight(blocks, metas, 5, 5, 6) - WaterOilContactFaces.FLUID_INSET + 5f, 1e-5f);
        // +X quad vertices: (x,y0,z0), (x,y0+h10,z0), (x,y0+h11,z1), (x,y0,z1)
        assertEquals(expectedNorthTop, waterSide.getFloat(HardcodedVertex.STRIDE + 4), 1e-5f);
        assertEquals(expectedSouthTop, waterSide.getFloat(2 * HardcodedVertex.STRIDE + 4), 1e-5f);
        assertEquals(4f + 1f - WaterOilContactFaces.FLUID_INSET, waterSide.getFloat(0), 1e-5f);
    }

    @Test
    void verticalStackingOilAboveWaterAndWaterAboveOilRemainWatertightAndSeparated() {
        var optics = defaultOptics();

        // Case A: Oil at (5,6,5) directly ABOVE Water at (5,5,5).
        BlockAt oilAboveBlocks = (x, y, z) -> (x == 5 && y == 5 && z == 5) ? WATER
                : (x == 5 && y == 6 && z == 5) ? OIL : (y == 4 ? STONE : AIR);
        MetaAt zeroMeta = (x, y, z) -> 0;

        var collectorA = new WaterOilContactFaces.Collector();
        collectorA.appendWaterBlock(Layer.WATER, oilAboveBlocks, zeroMeta, Set.of(OIL), 5, 5, 5);
        var waterTop = transcode(collectorA.buildSurfaces().get(0));
        assertEquals(1f, waterTop.getFloat(16), 1e-5f); // outward +Y

        // Combine with a vanilla water side quad whose top vertices reach y = 6.0 (since vanilla culled top).
        var waterSideRaw = ByteBuffer.allocate(4 * TerrainVertexFormat.FORGE.stride).order(ByteOrder.LITTLE_ENDIAN);
        emitSingleQuad(waterSideRaw, TerrainVertexFormat.FORGE,
                5f + 1f - WaterOilContactFaces.FLUID_INSET, 5f, 5f,
                5f + 1f - WaterOilContactFaces.FLUID_INSET, 6f, 5f,
                5f + 1f - WaterOilContactFaces.FLUID_INSET, 6f, 6f,
                5f + 1f - WaterOilContactFaces.FLUID_INSET, 5f, 6f, WATER_FLOW);
        var waterSide = ByteBuffer.allocate(4 * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        TerrainVertexFormat.FORGE.transcode(waterSideRaw.flip(), waterSide);

        var mediaA = captureMedia(section(0, 0, 0), oilAboveBlocks, zeroMeta, optics, true);
        mediaA.separate(waterTop, 4, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));
        mediaA.separate(waterSide, 4, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));

        // Both the synthesized water top cap and the side's top edge pull down together to 6.0 - MEDIA_GAP.
        float waterCapY = waterTop.getFloat(4);
        assertEquals(6f - TranslucentMediaBoundary.MEDIA_GAP, waterCapY, 1e-5f);
        assertEquals(waterCapY, maxAxis(waterSide, 4), 1e-5f);

        // Forge emits oil's sole bottom face at y = 6.001 (normal -Y).
        float oilBottomY = 6f + WaterOilContactFaces.FLUID_INSET;
        assertTrue(oilBottomY - waterCapY > 0.0012f);

        // Case B: Water at (5,6,5) directly ABOVE Oil at (5,5,5).
        BlockAt waterAboveBlocks = (x, y, z) -> (x == 5 && y == 6 && z == 5) ? WATER
                : (x == 5 && y == 5 && z == 5) ? OIL : (y == 4 ? STONE : AIR);

        var collectorB = new WaterOilContactFaces.Collector();
        collectorB.appendWaterBlock(Layer.WATER, waterAboveBlocks, zeroMeta, Set.of(OIL), 5, 6, 5);
        var waterBottom = transcode(collectorB.buildSurfaces().get(0));
        assertEquals(-1f, waterBottom.getFloat(16), 1e-5f); // outward -Y

        var mediaB = captureMedia(section(0, 0, 0), waterAboveBlocks, zeroMeta, optics, true);
        mediaB.separate(waterBottom, 4, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));

        float waterBottomY = waterBottom.getFloat(4);
        assertEquals(6f + TranslucentMediaBoundary.MEDIA_GAP, waterBottomY, 1e-5f);
        // Forge RenderBlockFluid#getFluidHeightForRender returns 1.0 under liquid, minus 0.001 = 5.999.
        float oilTopY = 6f - WaterOilContactFaces.FLUID_INSET;
        assertTrue(waterBottomY - oilTopY > 0.0012f);
    }

    @Test
    void onlyCapturedFluidsSharingWaterMaterialNeedAnExtraWaterFace() {
        Block honey = new FluidTestBlock(Material.water, OIL_STILL, OIL_FLOW);
        Block fuel = new FluidTestBlock(Material.lava, OIL_STILL, OIL_FLOW);
        Block unregistered = new FluidTestBlock(Material.water, OIL_STILL, OIL_FLOW);
        var contacts = WaterOilContactFaces.contactFluids(null, Set.of(honey, fuel));
        assertEquals(Set.of(honey), contacts);
        BlockAt blocks = (x, y, z) -> {
            if (x == 6 && y == 5 && z == 5) return honey;
            if (x == 4 && y == 5 && z == 5) return fuel;
            if (x == 5 && y == 5 && z == 6) return unregistered;
            if (x == 5 && y == 5 && z == 5) return WATER;
            return AIR;
        };
        var collector = new WaterOilContactFaces.Collector();
        collector.appendWaterBlock(Layer.WATER, blocks, (x, y, z) -> 0, contacts, 5, 5, 5);
        var surfaces = collector.buildSurfaces();
        assertEquals(1, surfaces.size());
        var side = transcode(surfaces.get(0));
        assertEquals(4 * HardcodedVertex.STRIDE, side.remaining());
        assertEquals(1f, side.getFloat(12), 1e-5f);
        assertTrue(TranslucentGeometryValidator.inspect(side).isClean());
        assertEquals(Set.of(OIL, honey), WaterOilContactFaces.contactFluids(OIL, Set.of(honey, fuel)));
        assertTrue(WaterOilContactFaces.contactFluids(null, Set.of()).isEmpty());
    }

    @Test
    void glassSeparatedWaterAndOilEmitZeroSyntheticContactFaces() {
        BlockAt blocks = (x, y, z) -> {
            if (x == 4 && y == 5 && z == 5) return WATER;
            if (x == 5 && y == 5 && z == 5) return GLASS;
            if (x == 6 && y == 5 && z == 5) return OIL;
            return y == 4 ? STONE : AIR;
        };
        var collector = new WaterOilContactFaces.Collector();
        collector.appendWaterBlock(Layer.WATER, blocks, (x, y, z) -> 0, Set.of(OIL), 4, 5, 5);
        assertTrue(collector.isEmpty());
        assertTrue(collector.buildSurfaces().isEmpty());
    }

    @Test
    void chunkAndVerticalSectionBoundariesCloseBothSidesWithoutOverlap() {
        var optics = defaultOptics();

        // Horizontal chunk boundary: water at world (15, 5, 5) in section (0,0,0), oil at world (16, 5, 5) in section (16,0,0).
        BlockAt worldHoriz = (wx, wy, wz) -> (wx == 15 && wy == 5 && wz == 5) ? WATER
                : (wx == 16 && wy == 5 && wz == 5) ? OIL : AIR;
        MetaAt zeroMeta = (wx, wy, wz) -> 0;

        var collectorH = new WaterOilContactFaces.Collector();
        collectorH.appendWaterBlock(Layer.WATER, worldHoriz, zeroMeta, Set.of(OIL), 15, 5, 5);
        var waterEast = transcode(collectorH.buildSurfaces().get(0));
        var mediaWest = captureMedia(section(0, 0, 0), worldHoriz, zeroMeta, optics, true);
        mediaWest.separate(waterEast, 4, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));
        assertEquals(15f + 1f - WaterOilContactFaces.FLUID_INSET, waterEast.getFloat(0), 1e-5f);
        assertEquals(1f, waterEast.getFloat(12), 1e-5f);
        // Neighbor section (16,0,0) has oil's -X outward face at local 0.001 => world 16.001 (gap = 0.002).
        float oilWestWorldX = 16f + WaterOilContactFaces.FLUID_INSET;
        assertEquals(2f * WaterOilContactFaces.FLUID_INSET, oilWestWorldX - waterEast.getFloat(0), 1e-5f);

        // Vertical section boundary: water at world (5, 15, 5) in section (0,0,0), oil at world (5, 16, 5) in section (0,16,0).
        BlockAt worldVert = (wx, wy, wz) -> (wx == 5 && wy == 15 && wz == 5) ? WATER
                : (wx == 5 && wy == 16 && wz == 5) ? OIL : AIR;
        var collectorV = new WaterOilContactFaces.Collector();
        collectorV.appendWaterBlock(Layer.WATER, worldVert, zeroMeta, Set.of(OIL), 5, 15, 5);
        var waterTop = transcode(collectorV.buildSurfaces().get(0));
        var mediaLower = captureMedia(section(0, 0, 0), worldVert, zeroMeta, optics, true);
        mediaLower.separate(waterTop, 4, TerrainMediaSnapshot.mediumId(Layer.WATER, 0));
        assertEquals(16f - TranslucentMediaBoundary.MEDIA_GAP, waterTop.getFloat(4), 1e-5f);
        assertEquals(1f, waterTop.getFloat(16), 1e-5f);
        // Upper section (0,16,0) has oil bottom at local 0.001 => world 16.001.
        assertTrue((16f + WaterOilContactFaces.FLUID_INSET) - waterTop.getFloat(4) > 0.0012f);
    }

    @Test
    void celeritasProvenanceCapturesTouchingOilAndWaterAndSynthesizesWaterContactAcrossFormats() {
        var optics = defaultOptics();
        BlockAt blocks = (x, y, z) -> (x == 4 && y == 5 && z == 5) ? WATER
                : (x == 5 && y == 5 && z == 5) ? OIL : AIR;
        MetaAt metas = (x, y, z) -> 0;

        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.captureNeighborhood(blocks, metas);
        builder.recordPass1Draw(4, 5, 5, WATER, 0, false, WATER, 0, false);
        builder.recordPass1Draw(5, 5, 5, OIL, 0, false, OIL, 0, false);

        for (var format : List.of(TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE)) {
            var faces = new CeleritasTranslucentFaces.Builder();
            var raw = ByteBuffer.allocate(12 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            // Quad 0: water top at (4,5,5)
            emitYQuad(raw, format, 4f, 5f, 5f + 8f / 9f - WaterOilContactFaces.FLUID_INSET, 5f, 6f, true, WATER_STILL);
            faces.record(0, 0, 4, 5, 5, WATER_STILL);
            // Quad 1: oil top at (5,5,5)
            emitYQuad(raw, format, 5f, 6f, 5f + 0.875f - WaterOilContactFaces.FLUID_INSET, 5f, 6f, true, OIL_STILL);
            faces.record(0, 4, 5, 5, 5, OIL_STILL);
            // Quad 2: oil -X side at (5,5,5) facing water
            emitSingleQuad(raw, format,
                    5f + WaterOilContactFaces.FLUID_INSET, 5f, 5f,
                    5f + WaterOilContactFaces.FLUID_INSET, 5f, 6f,
                    5f + WaterOilContactFaces.FLUID_INSET, 5f + 0.874f, 6f,
                    5f + WaterOilContactFaces.FLUID_INSET, 5f + 0.874f, 5f, OIL_FLOW);
            faces.record(0, 8, 5, 5, 5, OIL_FLOW);
            raw.flip();

            var snapshot = builder.build(11, faces.build(12));
            var input = new CeleritasTranslucentCapture.Input(format, raw, 11, snapshot, true);
            var surfaces = CeleritasTranslucentCapture.capture(input, true, true, true, optics,
                    WATER_STILL, WATER_FLOW, blocks, metas,
                    (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);

            // Expect: host WATER (1 quad), host BUILDCRAFT_OIL (2 quads), synthesized WATER contact (1 quad), zero fallback!
            assertEquals(3, surfaces.size(), "format=" + format);
            assertTrue(surfaces.stream().noneMatch(s -> s.layer() == Layer.TRANSLUCENT_FALLBACK));
            var hostWater = surfaces.stream().filter(s -> s.layer() == Layer.WATER && !s.synthesized()).findFirst().orElseThrow();
            var synthWater = surfaces.stream().filter(s -> s.layer() == Layer.WATER && s.synthesized()).findFirst().orElseThrow();
            var oilSurface = surfaces.stream().filter(s -> s.layer() == Layer.BUILDCRAFT_OIL && !s.synthesized()).findFirst().orElseThrow();
            assertEquals(4 * format.stride, hostWater.vertices().remaining());
            assertEquals(8 * format.stride, oilSurface.vertices().remaining());
            assertEquals(4 * TerrainVertexFormat.FORGE.stride, synthWater.vertices().remaining());

            // Non-synthesized bytes equal the original Celeritas translucent buffer length (preserves translucentComplete).
            long hostBytes = surfaces.stream().filter(s -> !s.synthesized())
                    .mapToLong(s -> s.vertices().remaining()).sum();
            assertEquals(raw.remaining(), hostBytes);

            // Synthesized water face points +X at x=4.999, opposite oil's -X face at x=5.001.
            var synthRemix = transcode(synthWater);
            assertEquals(1f, synthRemix.getFloat(12), 1e-5f);
            assertEquals(5f - WaterOilContactFaces.FLUID_INSET, synthRemix.getFloat(0), 1e-5f);
        }
    }

    @Test
    void enclosedWaterWithZeroHostQuadsCapturesContactFacesViaProvenance() {
        var optics = defaultOptics();
        // Water at (5,5,5) surrounded by stone on 5 sides and oil on +X (6,5,5) -> vanilla emits 0 water quads!
        BlockAt blocks = (x, y, z) -> (x == 5 && y == 5 && z == 5) ? WATER
                : (x == 6 && y == 5 && z == 5) ? OIL : STONE;
        MetaAt metas = (x, y, z) -> 0;

        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.captureNeighborhood(blocks, metas);
        builder.markEnclosedFluid();
        builder.recordPass1Draw(5, 5, 5, WATER, 0, false, WATER, 0, false);
        var snapshot = builder.build(19, CeleritasTranslucentFaces.EMPTY);
        assertTrue(snapshot.hasEnclosedFluid());

        var emptyInput = new CeleritasTranslucentCapture.Input(
                TerrainVertexFormat.FORGE, ByteBuffer.allocate(0), 19, snapshot, true);
        var surfaces = CeleritasTranslucentCapture.capture(emptyInput, true, true, true, optics,
                WATER_STILL, WATER_FLOW, blocks, metas,
                (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);

        assertEquals(1, surfaces.size());
        assertEquals(Layer.WATER, surfaces.get(0).layer());
        assertTrue(surfaces.get(0).synthesized());
        long hostBytes = surfaces.stream().filter(s -> !s.synthesized()).mapToLong(s -> s.vertices().remaining()).sum();
        assertEquals(0L, hostBytes);

        var remix = transcode(surfaces.get(0));
        assertEquals(4 * HardcodedVertex.STRIDE, remix.remaining());
        assertEquals(1f, remix.getFloat(12), 1e-5f);
        assertEquals(6f - WaterOilContactFaces.FLUID_INSET, remix.getFloat(0), 1e-5f);
    }

    @Test
    void fallbacksHoldWhenWaterDisabledProvenanceMissingStaleNeighborChangedOrSpriteUnknown() throws IOException {
        BlockAt blocks = (x, y, z) -> (x == 4 && y == 5 && z == 5) ? WATER
                : (x == 5 && y == 5 && z == 5) ? OIL : AIR;
        MetaAt metas = (x, y, z) -> 0;
        var optics = defaultOptics();

        var builder = CeleritasTranslucentProvenance.SectionSnapshot.builder();
        builder.captureNeighborhood(blocks, metas);
        builder.recordPass1Draw(4, 5, 5, WATER, 0, false, WATER, 0, false);
        builder.recordPass1Draw(5, 5, 5, OIL, 0, false, OIL, 0, false);

        var format = TerrainVertexFormat.COMPACT;
        var faces = new CeleritasTranslucentFaces.Builder();
        var raw = ByteBuffer.allocate(8 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        emitYQuad(raw, format, 4f, 5f, 5.88f, 5f, 6f, true, WATER_STILL);
        faces.record(0, 0, 4, 5, 5, WATER_STILL);
        emitYQuad(raw, format, 5f, 6f, 5.874f, 5f, 6f, true, OIL_STILL);
        faces.record(0, 4, 5, 5, 5, OIL_STILL);
        raw.flip();

        var snapshot = builder.build(7, faces.build(8));
        var input = new CeleritasTranslucentCapture.Input(format, raw, 7, snapshot, true);

        // 1. Water capture disabled -> oil touching vanilla water must fall back to host, zero synthesized water faces.
        var waterOff = CeleritasTranslucentCapture.capture(input, false, true, true, optics,
                WATER_STILL, WATER_FLOW, blocks, metas, (x, y, z) -> null);
        assertEquals(1, waterOff.size());
        assertEquals(Layer.TRANSLUCENT_FALLBACK, waterOff.get(0).layer());

        // 2. Vanilla water opted out via config rule -> oil touching water must fall back to host.
        var waterHostConfig = TranslucentMaterialConfig.parse(new StringReader("rule.minecraft:water=host_raster"));
        var waterHostOptics = new TerrainOptics(waterHostConfig, null, null, null, OIL, WATER, FLOWING_WATER);
        assertTrue(waterHostOptics.touchesUnsupportedVanillaWater(blocks, metas, true, 5, 5, 5));
        var waterHostResult = CeleritasTranslucentCapture.capture(input, true, true, true, waterHostOptics,
                WATER_STILL, WATER_FLOW, blocks, metas, (x, y, z) -> null);
        assertEquals(1, waterHostResult.size());
        assertEquals(Layer.TRANSLUCENT_FALLBACK, waterHostResult.get(0).layer());

        // 3. Oil opted out via fluid.oil=host_raster -> water still captures, oil stays host fallback, zero synthesized water faces.
        var oilHostConfig = TranslucentMaterialConfig.parse(new StringReader("fluid.oil=host_raster"));
        var oilHostOptics = new TerrainOptics(oilHostConfig, null, null, null, OIL, WATER, FLOWING_WATER);
        var oilHostResult = CeleritasTranslucentCapture.capture(input, true, true, true, oilHostOptics,
                WATER_STILL, WATER_FLOW, blocks, metas, (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);
        assertTrue(oilHostResult.stream().noneMatch(TerrainScene.RawSurface::synthesized));
        assertTrue(oilHostResult.stream().noneMatch(s -> s.layer() == Layer.BUILDCRAFT_OIL));
        assertTrue(oilHostResult.stream().anyMatch(s -> s.layer() == Layer.TRANSLUCENT_FALLBACK));

        // 4. Provenance OFF (requireProvenance=false) -> oil falls back cleanly, zero synthesized water faces.
        var noProvInput = new CeleritasTranslucentCapture.Input(format, raw);
        var noProvResult = CeleritasTranslucentCapture.capture(noProvInput, true, true, true, optics,
                WATER_STILL, WATER_FLOW, blocks, metas, (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);
        assertTrue(noProvResult.stream().noneMatch(TerrainScene.RawSurface::synthesized));
        assertTrue(noProvResult.stream().noneMatch(s -> s.layer() == Layer.BUILDCRAFT_OIL));

        // 5. Stale buildTime -> whole section falls back cleanly, zero synthesized water faces.
        var staleInput = new CeleritasTranslucentCapture.Input(format, raw, 8, snapshot, true);
        var staleResult = CeleritasTranslucentCapture.capture(staleInput, true, true, true, optics,
                WATER_STILL, WATER_FLOW, blocks, metas, (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);
        assertEquals(1, staleResult.size());
        assertEquals(Layer.TRANSLUCENT_FALLBACK, staleResult.get(0).layer());

        // 6. Live neighbor edited (oil metadata changed since meshing) -> both cells fail neighborhood check, zero synthetic faces.
        var neighborEdited = CeleritasTranslucentCapture.capture(input, true, true, true, optics,
                WATER_STILL, WATER_FLOW, blocks, (x, y, z) -> (x == 5 && y == 5 && z == 5) ? 2 : 0,
                (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);
        assertEquals(1, neighborEdited.size());
        assertEquals(Layer.TRANSLUCENT_FALLBACK, neighborEdited.get(0).layer());

        // 7. Unknown oil sprite -> oil falls back to host, while water still closes its own boundary cleanly.
        var badFaces = new CeleritasTranslucentFaces.Builder();
        badFaces.record(0, 0, 4, 5, 5, WATER_STILL);
        badFaces.record(0, 4, 5, 5, 5, UNKNOWN_SPRITE);
        var badOilInput = new CeleritasTranslucentCapture.Input(format, raw, 7, builder.build(7, badFaces.build(8)), true);
        var badOilResult = CeleritasTranslucentCapture.capture(badOilInput, true, true, true, optics,
                WATER_STILL, WATER_FLOW, blocks, metas, (x, y, z) -> blocks.at(x, y, z) == WATER ? Layer.WATER : null);
        assertTrue(badOilResult.stream().noneMatch(s -> s.layer() == Layer.BUILDCRAFT_OIL));
        assertTrue(badOilResult.stream().anyMatch(s -> s.layer() == Layer.TRANSLUCENT_FALLBACK));
        assertTrue(badOilResult.stream().anyMatch(s -> s.layer() == Layer.WATER && s.synthesized()));
    }

    private static TerrainOptics defaultOptics() {
        return new TerrainOptics(TranslucentMaterialRegistry.defaults(), null, null, null, OIL, WATER, FLOWING_WATER);
    }

    private static TerrainSection section(int x, int y, int z) {
        return new TerrainSection(x, y, z, new Object(), () -> false, true, true);
    }

    private static TerrainMediaSnapshot captureMedia(TerrainSection section, BlockAt blocks, MetaAt metas,
            TerrainOptics optics, boolean waterEnabled) {
        return TerrainMediaSnapshot.capture(section,
                (wx, wy, wz) -> TerrainMediaSnapshot.mediumFor(blocks.at(wx, wy, wz), metas.at(wx, wy, wz), optics, waterEnabled));
    }

    private static ByteBuffer transcode(TerrainScene.RawSurface surface) {
        var view = surface.vertices().slice().order(ByteOrder.LITTLE_ENDIAN);
        int count = view.remaining() / surface.format().stride;
        var remix = ByteBuffer.allocate(count * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        surface.format().transcode(view, remix);
        return remix;
    }

    private static float minAxis(ByteBuffer remix, int axisOffset) {
        float min = Float.POSITIVE_INFINITY;
        for (int off = 0; off < remix.limit(); off += HardcodedVertex.STRIDE) {
            min = Math.min(min, remix.getFloat(off + axisOffset));
        }
        return min;
    }

    private static float maxAxis(ByteBuffer remix, int axisOffset) {
        float max = Float.NEGATIVE_INFINITY;
        for (int off = 0; off < remix.limit(); off += HardcodedVertex.STRIDE) {
            max = Math.max(max, remix.getFloat(off + axisOffset));
        }
        return max;
    }

    private static void emitFluidSideDouble(ByteBuffer out, TerrainVertexFormat format,
            int bx, int by, int bz, int nx, int nz, float height, SpriteBounds sprite) {
        float y0 = by, y1 = by + height;
        if (nx == -1) {
            float x = bx + WaterOilContactFaces.FLUID_INSET;
            emitSingleQuad(out, format, x, y0, bz, x, y0, bz + 1f, x, y1, bz + 1f, x, y1, bz, sprite);
            emitSingleQuad(out, format, x, y1, bz, x, y1, bz + 1f, x, y0, bz + 1f, x, y0, bz, sprite);
        } else if (nx == 1) {
            float x = bx + 1f - WaterOilContactFaces.FLUID_INSET;
            emitSingleQuad(out, format, x, y0, bz, x, y1, bz, x, y1, bz + 1f, x, y0, bz + 1f, sprite);
            emitSingleQuad(out, format, x, y0, bz + 1f, x, y1, bz + 1f, x, y1, bz, x, y0, bz, sprite);
        } else if (nz == -1) {
            float z = bz + WaterOilContactFaces.FLUID_INSET;
            emitSingleQuad(out, format, bx, y0, z, bx, y1, z, bx + 1f, y1, z, bx + 1f, y0, z, sprite);
            emitSingleQuad(out, format, bx + 1f, y0, z, bx + 1f, y1, z, bx, y1, z, bx, y0, z, sprite);
        } else {
            float z = bz + 1f - WaterOilContactFaces.FLUID_INSET;
            emitSingleQuad(out, format, bx, y0, z, bx + 1f, y0, z, bx + 1f, y1, z, bx, y1, z, sprite);
            emitSingleQuad(out, format, bx, y1, z, bx + 1f, y1, z, bx + 1f, y0, z, bx, y0, z, sprite);
        }
    }

    private static void emitYQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y, float z0, float z1, boolean up, SpriteBounds sprite) {
        if (up) {
            emitSingleQuad(out, format, x0, y, z0, x0, y, z1, x1, y, z1, x1, y, z0, sprite);
        } else {
            emitSingleQuad(out, format, x0, y, z0, x1, y, z0, x1, y, z1, x0, y, z1, sprite);
        }
    }

    private static void emitSingleQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float y0, float z0, float x1, float y1, float z1,
            float x2, float y2, float z2, float x3, float y3, float z3, SpriteBounds sprite) {
        putVertex(out, format, x0, y0, z0, sprite.minU(), sprite.maxV());
        putVertex(out, format, x1, y1, z1, sprite.minU(), sprite.minV());
        putVertex(out, format, x2, y2, z2, sprite.maxU(), sprite.minV());
        putVertex(out, format, x3, y3, z3, sprite.maxU(), sprite.maxV());
    }

    private static void putVertex(ByteBuffer out, TerrainVertexFormat format,
            float x, float y, float z, float u, float v) {
        switch (format) {
            case FORGE -> out.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v).putInt(-1).putLong(0);
            case VANILLA_LIKE -> out.putFloat(x).putFloat(y).putFloat(z).putInt(-1).putFloat(u).putFloat(v).putLong(0);
            case COMPACT -> {
                int px = Math.round((x + 8f) * 65536f);
                int py = Math.round((y + 8f) * 65536f);
                int pz = Math.round((z + 8f) * 65536f);
                out.putShort((short) (px >>> 5)).putShort((short) (py >>> 5)).putShort((short) (pz >>> 5));
                out.putShort((short) ((px & 31) | ((py & 31) << 5) | ((pz & 31) << 10)));
                out.putInt(-1);
                int tu = Math.round(u * 131072f);
                int tv = Math.round(v * 131072f);
                out.putShort((short) (tu >>> 2)).putShort((short) (tv >>> 2));
                out.putInt(((tu & 3) << 4) | ((tv & 3) << 6)).putInt(0);
            }
        }
    }

    private static final class FluidTestBlock extends Block {
        private final IIcon still;
        private final IIcon flow;

        FluidTestBlock(Material material, SpriteBounds still, SpriteBounds flow) {
            super(material);
            this.still = new TestIcon(still);
            this.flow = new TestIcon(flow);
        }

        @Override
        public IIcon getIcon(int side, int meta) {
            return side != 0 && side != 1 ? flow : still;
        }
    }

    private static final class TestIcon implements IIcon {
        private final SpriteBounds bounds;

        TestIcon(SpriteBounds bounds) { this.bounds = bounds; }

        @Override public int getIconWidth() { return 16; }
        @Override public int getIconHeight() { return 16; }
        @Override public float getMinU() { return bounds.minU(); }
        @Override public float getMaxU() { return bounds.maxU(); }
        @Override public float getInterpolatedU(double d) { return bounds.minU() + (bounds.maxU() - bounds.minU()) * (float) (d / 16.0); }
        @Override public float getMinV() { return bounds.minV(); }
        @Override public float getMaxV() { return bounds.maxV(); }
        @Override public float getInterpolatedV(double d) { return bounds.minV() + (bounds.maxV() - bounds.minV()) * (float) (d / 16.0); }
        @Override public String getIconName() { return "water_oil_test"; }
    }
}
