package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TerrainSectionStore;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reproducible offline test suite for GTNH 2.9.0 AE2 first-batch model capture:
 * ME Smart Cable ({@code PartCableSmart}) and ME Interface ({@code BlockInterface} and
 * {@code PartInterface}).
 *
 * <p>Covers cable connection topology changes, part removal &amp; retirement, and unknown overlay /
 * unsupported part / facade / TESR fallback across Forge, Celeritas Compact, and Celeritas
 * Vanilla-like vertex formats.
 */
class Ae2ModelCaptureTest {
    private static final float BASE_MIN = 5f / 16f;
    private static final float BASE_MAX = 11f / 16f;
    private static final float U0 = 0.125f, V0 = 0.125f, U1 = 0.25f, V1 = 0.25f;

    @Test
    void qualifiesFirstBatchAe2TargetsAndRejectsUnsupportedPartsFacadesAndTesr() {
        // Full-block ME Interface: Pass 0 opaque ISBRH, no TESR.
        assertEquals(Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_INTERFACE_ID, null));

        // Pure ME Smart Cable bus
        var smartOnly = new Ae2ModelCapture.BusSnapshot(
                List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS), false, false);
        assertEquals(Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_CABLE_BUS_ID, smartOnly));
        assertTrue(Ae2ModelCapture.classifyBus(smartOnly).isPass1NoOp());

        // ME Smart Cable + Part ME Interface on same bus
        var smartAndInterface = new Ae2ModelCapture.BusSnapshot(
                List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS, Ae2ModelCapture.PART_INTERFACE_CLASS), false, false);
        assertEquals(Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_CABLE_BUS_ID, smartAndInterface));

        // Empty bus after last part removal
        assertEquals(Ae2ModelCapture.CaptureDisposition.EMPTY_BUS,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_CABLE_BUS_ID, Ae2ModelCapture.BusSnapshot.empty()));
        assertTrue(Ae2ModelCapture.CaptureDisposition.EMPTY_BUS.isPass1NoOp());

        // Facades -> host fallback
        var withFacade = new Ae2ModelCapture.BusSnapshot(
                List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS), true, false);
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_CABLE_BUS_ID, withFacade));
        assertFalse(Ae2ModelCapture.classifyBus(withFacade).isPass1NoOp());

        // Dynamic TESR bus (TileCableBusTESR) -> host fallback
        var withTesr = new Ae2ModelCapture.BusSnapshot(
                List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS), false, true);
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_CABLE_BUS_ID, withTesr));

        // Unsupported AE2 part on same cable (e.g. Glass Cable, Terminal, Storage Monitor) -> host fallback
        var withUnknownPart = new Ae2ModelCapture.BusSnapshot(
                List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS, "appeng.parts.reporting.PartTerminal"), false, false);
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                Ae2ModelCapture.classify(Ae2ModelCapture.BLOCK_CABLE_BUS_ID, withUnknownPart));

        // Non-AE2 block stays untouched
        assertEquals(Ae2ModelCapture.CaptureDisposition.NOT_AE2,
                Ae2ModelCapture.classify("minecraft:stone", null));
    }

    @Test
    void cableConnectionTopologyChangesRebuildCleanlyAndSeparateCoplanarChannelAndStatusLayers() {
        var busDisposition = Ae2ModelCapture.classifyBus(new Ae2ModelCapture.BusSnapshot(
                List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS, Ae2ModelCapture.PART_INTERFACE_CLASS), false, false));
        Ae2ModelCapture.BlockDispositionAt at = (x, y, z) ->
                (x == 3 && y == 2 && z == 5) ? busDisposition : Ae2ModelCapture.CaptureDisposition.NOT_AE2;

        for (var format : TerrainVertexFormat.values()) {
            // Topology 1: isolated ME Smart Cable center cube [5..11]^3 (6 base quads, no connections)
            var isolatedRaw = emitSmartCable(format, 3, 2, 5, false, false, false, 0);
            var isolatedSplit = Ae2ModelCapture.splitPass0Surface(
                    new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, isolatedRaw), at);
            assertEquals(1, isolatedSplit.size(), "format=" + format);
            assertEquals(TerrainScene.Layer.MACHINE, isolatedSplit.get(0).layer());
            var isolatedRemix = Ae2ModelCapture.prepareMachineVertices(isolatedSplit.get(0));
            var isolatedReport = TranslucentGeometryValidator.inspect(isolatedRemix);
            assertTrue(isolatedReport.isClean(), "Isolated smart cable must be clean: " + isolatedReport);
            assertEquals(6, isolatedReport.quadCount());

            // Topology 2: 2-way connected smart cable along X (-X and +X arms), each arm emitting
            // 3 coplanar layers per exposed side (base + dark channel strip + lit channel strip).
            var connectedRaw = emitSmartCable(format, 3, 2, 5, true, true, false, 0);
            var connectedSplit = Ae2ModelCapture.splitPass0Surface(
                    new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, connectedRaw), at);
            assertEquals(1, connectedSplit.size(), "format=" + format);
            assertEquals(TerrainScene.Layer.MACHINE, connectedSplit.get(0).layer());
            // Before layer separation, 3-layer channel overlays are strictly coplanar (duplicates > 0).
            var unseparated = transcodeRaw(format, connectedSplit.get(0).vertices());
            assertTrue(TranslucentGeometryValidator.inspect(unseparated).duplicateFaces() > 0,
                    "Smart cable channel overlays must start coplanar before TerrainFaceLayers.separate");

            // After TerrainFaceLayers.separate via Layer.MACHINE, all 3 coplanar layers separate cleanly.
            var separated = Ae2ModelCapture.prepareMachineVertices(connectedSplit.get(0));
            var separatedReport = TranslucentGeometryValidator.inspect(separated);
            assertTrue(separatedReport.isClean(),
                    "Separated 2-way smart cable must have 0 duplicate coplanar faces for format=" + format
                            + ": " + separatedReport);
            assertTrue(separatedReport.quadCount() > isolatedReport.quadCount());

            // Verify layer order along +Y on the +X arm: base < darkChannel < litChannel by 1/2048 step.
            var armTopYs = collectFaceAxisValues(separated, 3f + BASE_MAX, 4f, 5f + BASE_MIN, 5f + BASE_MAX, 1);
            assertEquals(3, armTopYs.size(), "Expected 3 separated +Y layers on +X smart cable arm");
            assertEquals(2f + BASE_MAX, armTopYs.get(0), 1e-4f);
            assertEquals(2f + BASE_MAX + 1f / 2048f, armTopYs.get(1), 1e-4f);
            assertEquals(2f + BASE_MAX + 2f / 2048f, armTopYs.get(2), 1e-4f);

            // Topology 3: add part-form ME Interface on +Z (3 boxes + 4 coplanar status-light overlays)
            var withInterfaceRaw = emitSmartCable(format, 3, 2, 5, true, true, true, 0);
            var withInterfaceSplit = Ae2ModelCapture.splitPass0Surface(
                    new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, withInterfaceRaw), at);
            assertEquals(1, withInterfaceSplit.size(), "format=" + format);
            assertEquals(TerrainScene.Layer.MACHINE, withInterfaceSplit.get(0).layer());
            var withInterfaceRemix = Ae2ModelCapture.prepareMachineVertices(withInterfaceSplit.get(0));
            var withInterfaceReport = TranslucentGeometryValidator.inspect(withInterfaceRemix);
            assertTrue(withInterfaceReport.isClean(),
                    "Smart cable + PartInterface must separate cleanly for format=" + format
                            + ": " + withInterfaceReport);
            assertEquals(separatedReport.quadCount() + 18 + 4, withInterfaceReport.quadCount(),
                    "Expected 3 sub-boxes (18 quads) + 4 status light overlays for PartInterface");
        }
    }

    private record SectionAsset(int id, int quads) {}

    @Test
    void partRemovalAndEmptyBusRetireStaleMeshesCleanlyThroughSectionStore() {
        var format = TerrainVertexFormat.COMPACT;
        var builtCount = new AtomicInteger();
        var retiredNonEmptyCount = new AtomicInteger();
        var disposed = new AtomicBoolean(false);

        var store = new TerrainSectionStore<SectionAsset>(
                assets -> { if (assets.quads() > 0) retiredNonEmptyCount.incrementAndGet(); },
                assets -> { if (assets.quads() > 0) retiredNonEmptyCount.incrementAndGet(); },
                assets -> { if (assets.quads() > 0) retiredNonEmptyCount.incrementAndGet(); },
                (previous, replacement) -> {});

        var sectionKey = new Object();
        var section = new TerrainSection(0, 0, 0, sectionKey, disposed::get, true, true);
        Ae2ModelCapture.BlockDispositionAt activeBus = (x, y, z) ->
                (x == 3 && y == 2 && z == 5)
                        ? Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0
                        : Ae2ModelCapture.CaptureDisposition.NOT_AE2;

        // Build 1: Smart Cable + PartInterface present
        var build1 = Ae2ModelCapture.splitPass0Surface(
                new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT,
                        emitSmartCable(format, 3, 2, 5, true, true, true, 0)),
                activeBus);
        store.publish(section, 1, () -> buildTestSection(build1, builtCount));
        assertEquals(1, store.size());
        int quadsWithInterface = store.residents().iterator().next().assets().quads();
        assertTrue(quadsWithInterface > 22);
        assertEquals(1, builtCount.get());
        assertEquals(0, retiredNonEmptyCount.get());

        // Build 2: Remove PartInterface, keeping Smart Cable (triggers section rebuild + old mesh retirement)
        var build2 = Ae2ModelCapture.splitPass0Surface(
                new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT,
                        emitSmartCable(format, 3, 2, 5, true, true, false, 0)),
                activeBus);
        store.publish(section, 2, () -> buildTestSection(build2, builtCount));
        assertEquals(quadsWithInterface - 22, store.residents().iterator().next().assets().quads(),
                "Removing PartInterface must remove exactly its 18 box quads + 4 status overlays");
        assertEquals(2, builtCount.get());
        assertEquals(1, retiredNonEmptyCount.get(), "Previous section geometry must be retired on part removal");

        // Build 3a (Angelica empty buffer replacement): Remove last part -> EMPTY_BUS -> 0 quads retires old mesh
        var emptySnapshot = Ae2ModelCapture.BusSnapshot.empty();
        assertEquals(Ae2ModelCapture.CaptureDisposition.EMPTY_BUS, Ae2ModelCapture.classifyBus(emptySnapshot));
        store.publish(section, 3, () -> buildTestSection(List.of(), builtCount));
        assertEquals(0, store.residents().iterator().next().assets().quads());
        assertEquals(2, retiredNonEmptyCount.get(), "Removing final part must retire cable geometry with no leak");

        // Build 3b (Forge skipRenderPass[0] && skipRenderPass[1] disposal): pruneDisposed clears resident
        disposed.set(true);
        store.pruneDisposed();
        assertEquals(0, store.size(), "Disposed empty section must be pruned cleanly");
    }

    private static SectionAsset buildTestSection(
            List<TerrainScene.RawSurface> surfaces, AtomicInteger builtCount) {
        int quads = 0;
        for (var surface : surfaces) {
            var remix = Ae2ModelCapture.prepareMachineVertices(surface);
            var report = TranslucentGeometryValidator.inspect(remix);
            assertTrue(report.isClean(), "Built section must remain clean: " + report);
            quads += report.quadCount();
        }
        return new SectionAsset(builtCount.incrementAndGet(), quads);
    }

    @Test
    void unknownStackedOverlayUnsupportedBusAndFullBlockInterfaceSplitCorrectlyAcrossAllBackends() {
        for (var format : TerrainVertexFormat.values()) {
            // Section contains:
            // (2,2,5) = valid full-block ME Interface (NATIVE_OPAQUE_INTERFACE, 6 quads, stuck-red tint)
            // (3,2,5) = valid ME Smart Cable (NATIVE_CABLE_BUS_PASS0, 6 quads)
            // (4,2,5) = ME Smart Cable with an UNKNOWN 4th coplanar overlay on +Y -> whole block HOST_CUTOUT!
            // (5,2,5) = CableBus with unsupported part/facade/TESR (HOST_FALLBACK) -> HOST_CUTOUT!
            // (6,2,5) = ordinary non-AE2 cutout block (NOT_AE2) -> stays in CUTOUT!
            var raw = ByteBuffer.allocate(80 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putCube(raw, format, 2f, 3f, 2f, 3f, 5f, 6f, 0xff4040ff); // stuck-tinted BlockInterface (6 quads)
            putSmartCableRaw(raw, format, 3, 2, 5, false, false, false, 0); // valid cable (6 quads)
            putSmartCableRaw(raw, format, 4, 2, 5, true, false, false, 1); // +1 unknown 4th overlay on +X arm!
            putCube(raw, format, 5f + BASE_MIN, 5f + BASE_MAX, 2f + BASE_MIN, 2f + BASE_MAX,
                    5f + BASE_MIN, 5f + BASE_MAX, -1); // unsupported bus (6 quads)
            putCube(raw, format, 6f, 7f, 2f, 3f, 5f, 6f, -1); // non-AE2 cutout block (6 quads)
            raw.flip();

            Ae2ModelCapture.BlockDispositionAt at = (x, y, z) -> {
                if (y != 2 || z != 5) return Ae2ModelCapture.CaptureDisposition.NOT_AE2;
                return switch (x) {
                    case 2 -> Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE;
                    case 3, 4 -> Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0;
                    case 5 -> Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK;
                    default -> Ae2ModelCapture.CaptureDisposition.NOT_AE2;
                };
            };

            var split = Ae2ModelCapture.splitPass0Surface(
                    new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, raw), at);
            assertEquals(3, split.size(), "Expected CUTOUT + MACHINE + HOST_CUTOUT for format=" + format);

            var cutout = findLayer(split, TerrainScene.Layer.CUTOUT);
            var machine = findLayer(split, TerrainScene.Layer.MACHINE);
            var hostCutout = findLayer(split, TerrainScene.Layer.HOST_CUTOUT);

            // (6,2,5) stays in CUTOUT (6 quads = 24 vertices)
            assertEquals(24, vertexCount(cutout), "Non-AE2 block must remain in CUTOUT for format=" + format);

            // (2,2,5) BlockInterface (6 quads) + (3,2,5) valid SmartCable (6 quads) = 12 quads (48 vertices)
            assertEquals(48, vertexCount(machine), "Only valid BlockInterface + valid cable enter MACHINE");
            var machineRemix = Ae2ModelCapture.prepareMachineVertices(machine);
            assertTrue(TranslucentGeometryValidator.inspect(machineRemix).isClean());

            // (4,2,5) whole block with 4th unknown overlay (6 center + 16 arm + 1 extra = 23 quads)
            // + (5,2,5) unsupported HOST_FALLBACK bus (6 quads) = 29 quads (116 vertices)
            assertEquals(116, vertexCount(hostCutout),
                    "Unknown-overlay cable must fall back atomically as a whole block alongside HOST_FALLBACK bus");
        }
    }

    @Test
    void partialOverlapSmallerOverlayFallsBackWhileThreeLayerAndDisjointCoplanarStayMachine() {
        for (var format : TerrainVertexFormat.values()) {
            // Section cells on (x, 2, 5):
            // x=2: CONTROL — normal 3-layer full-size channel arm (+X) + center hub (edge-touching on y=11/16)
            // x=3: CONTROL — coplanar but disjoint/edge-touching quads on y=11/16 (center + both X arms + 2 gapped patches)
            // x=4: BUG REPRO — 3 full-size channel layers + 1 SMALLER contained coplanar overlay [12..15]x[6..10]
            // x=5: BUG REPRO — 3 full-size channel layers + 1 SMALLER straddling coplanar overlay [10..13]x[6..10]
            // x=6: BUG REPRO — 2 full-size layers + 1 SMALLER overlapping overlay (even depth<=3 cannot be separated!)
            var raw = ByteBuffer.allocate(160 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);

            // x=2: normal 3-layer smart cable (6 center + 16 east arm = 22 quads)
            putSmartCableRaw(raw, format, 2, 2, 5, true, false, false, 0);

            // x=3: coplanar non-overlapping control:
            //   - center [5..11] (1 layer on y=11/16), -X arm [0..5] (3 layers), +X arm [11..16] (3 layers)
            //   - plus 2 separated coplanar patches on y=12/16: [1..4]x[6..10] and [12..15]x[6..10] (disjoint!)
            putSmartCableRaw(raw, format, 3, 2, 5, true, true, false, 0);
            putYQuad(raw, format, 3f + 1f / 16f, 3f + 4f / 16f, 2f + 12f / 16f, 5f + 6f / 16f, 5f + 10f / 16f, true, -1);
            putYQuad(raw, format, 3f + 12f / 16f, 3f + 15f / 16f, 2f + 12f / 16f, 5f + 6f / 16f, 5f + 10f / 16f, true, -1);
            int x3Quads = 6 + 16 + 16 + 2; // 40 quads

            // x=4: 3 full-size channel layers + 1 SMALLER contained overlay on +Y of east arm
            putSmartCableRaw(raw, format, 4, 2, 5, true, false, false, 0);
            putYQuad(raw, format, 4f + 12f / 16f, 4f + 15f / 16f, 2f + BASE_MAX,
                    5f + 6f / 16f, 5f + 10f / 16f, true, 0xffff00ff);
            int x4Quads = 22 + 1;

            // x=5: 3 full-size channel layers + 1 SMALLER straddling overlay crossing x=11/16 seam
            putSmartCableRaw(raw, format, 5, 2, 5, true, false, false, 0);
            putYQuad(raw, format, 5f + 10f / 16f, 5f + 13f / 16f, 2f + BASE_MAX,
                    5f + 6f / 16f, 5f + 10f / 16f, true, 0xff00ffff);
            int x5Quads = 22 + 1;

            // x=6: 1 base quad + 1 smaller overlapping quad on y=11/16 (depth 2 <= 3, but mismatched bounds)
            putCube(raw, format, 6f + BASE_MIN, 6f + BASE_MAX, 2f + BASE_MIN, 2f + BASE_MAX,
                    5f + BASE_MIN, 5f + BASE_MAX, -1);
            putYQuad(raw, format, 6f + 6f / 16f, 6f + 10f / 16f, 2f + BASE_MAX,
                    5f + 6f / 16f, 5f + 10f / 16f, true, 0xff00ff00);
            int x6Quads = 6 + 1;
            raw.flip();

            Ae2ModelCapture.BlockDispositionAt at = (x, y, z) ->
                    (y == 2 && z == 5 && x >= 2 && x <= 6)
                            ? Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0
                            : Ae2ModelCapture.CaptureDisposition.NOT_AE2;

            var split = Ae2ModelCapture.splitPass0Surface(
                    new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, raw), at);
            assertEquals(2, split.size(), "Expected MACHINE (controls) + HOST_CUTOUT (partial overlaps) for format=" + format);

            var machine = findLayer(split, TerrainScene.Layer.MACHINE);
            var hostCutout = findLayer(split, TerrainScene.Layer.HOST_CUTOUT);

            assertEquals((22 + x3Quads) * 4, vertexCount(machine),
                    "Normal 3-layer cable and coplanar-disjoint cable must stay in MACHINE for format=" + format);
            assertEquals((x4Quads + x5Quads + x6Quads) * 4, vertexCount(hostCutout),
                    "All partially overlapping smaller-overlay blocks must fall back whole-block to HOST_CUTOUT for format=" + format);

            var machineRemix = Ae2ModelCapture.prepareMachineVertices(machine);
            assertTrue(TranslucentGeometryValidator.inspect(machineRemix).isClean(),
                    "Separated MACHINE controls must have 0 coplanar duplicates for format=" + format);
        }
    }

    @Test
    void staleMeshWithRemovedFacadeFallsBackWithVersionedSnapshotAndConservativeGuard() {
        for (var format : TerrainVertexFormat.values()) {
            // Section has:
            // (2,2,5): stateless full-block BlockInterface (6 quads)
            // (3,2,5): BlockCableBus that HAD a Facade at T0 (buildTime=10), producing 6 cable quads +
            //          1 uncovered facade face on -Y (does NOT trigger >3 layers or partial overlap!).
            var t0Raw = ByteBuffer.allocate(16 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putCube(t0Raw, format, 2f, 3f, 2f, 3f, 5f, 6f, -1); // BlockInterface
            putSmartCableRaw(t0Raw, format, 3, 2, 5, false, false, false, 0); // 6 smart cable quads
            putYQuad(t0Raw, format, 3f, 4f, 2f, 5f, 6f, false, -1); // 1 stale Facade quad on -Y
            t0Raw.flip();
            var t0Surface = new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, t0Raw);

            // Build-time snapshot recorded during T0 meshing (buildTime=10): facade was present -> HOST_FALLBACK.
            var t0Builder = Ae2ModelCapture.SectionSnapshot.builder();
            t0Builder.recordBlock(2, 2, 5,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE);
            t0Builder.recordBlock(3, 2, 5,
                    Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                    Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK);
            var t0Snapshot = t0Builder.build(10);

            // At T1 (BEFORE uploadMeshes runs for T0!), player removes the Facade from live world!
            Ae2ModelCapture.BlockDispositionAt liveWorldAtT1 = (x, y, z) -> {
                if (y != 2 || z != 5) return Ae2ModelCapture.CaptureDisposition.NOT_AE2;
                if (x == 2) return Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE;
                if (x == 3) return Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0;
                return Ae2ModelCapture.CaptureDisposition.NOT_AE2;
            };

            // 1) Demonstrate the race: naive live-world lookup leaks the stale T0 facade mesh into MACHINE!
            var naiveSplit = Ae2ModelCapture.splitPass0Surface(t0Surface, liveWorldAtT1);
            assertEquals(1, naiveSplit.size(), "Naive live lookup wrongly puts stale facade mesh into MACHINE");
            assertEquals(TerrainScene.Layer.MACHINE, naiveSplit.get(0).layer());
            assertEquals(13 * 4, vertexCount(naiveSplit.get(0)));

            // 2) Version-matched T0 snapshot keeps stale T0 facade bus in HOST_CUTOUT while BlockInterface enters MACHINE.
            var versionedSplit = Ae2ModelCapture.splitPass0SurfaceVersioned(t0Surface, 10, t0Snapshot, liveWorldAtT1);
            assertEquals(2, versionedSplit.size(), "format=" + format);
            assertEquals(6 * 4, vertexCount(findLayer(versionedSplit, TerrainScene.Layer.MACHINE)));
            assertEquals(7 * 4, vertexCount(findLayer(versionedSplit, TerrainScene.Layer.HOST_CUTOUT)));

            // 3) Missing (null) or mismatched-version snapshot conservatively forces cable bus to HOST_CUTOUT.
            var noSnapshotSplit = Ae2ModelCapture.splitPass0SurfaceVersioned(t0Surface, 10, null, liveWorldAtT1);
            assertEquals(6 * 4, vertexCount(findLayer(noSnapshotSplit, TerrainScene.Layer.MACHINE)));
            assertEquals(7 * 4, vertexCount(findLayer(noSnapshotSplit, TerrainScene.Layer.HOST_CUTOUT)));

            var mismatchedSnapshot = Ae2ModelCapture.SectionSnapshot.builder();
            mismatchedSnapshot.recordBlock(2, 2, 5,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_OPAQUE_INTERFACE);
            mismatchedSnapshot.recordBlock(3, 2, 5,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0);
            var t1Snapshot = mismatchedSnapshot.build(11);

            var mismatchSplit = Ae2ModelCapture.splitPass0SurfaceVersioned(t0Surface, 10, t1Snapshot, liveWorldAtT1);
            assertEquals(6 * 4, vertexCount(findLayer(mismatchSplit, TerrainScene.Layer.MACHINE)));
            assertEquals(7 * 4, vertexCount(findLayer(mismatchSplit, TerrainScene.Layer.HOST_CUTOUT)));

            // 4) Mid-draw concurrent tear (before != after) conservatively records HOST_FALLBACK.
            var tornBuilder = Ae2ModelCapture.SectionSnapshot.builder();
            tornBuilder.recordBlock(3, 2, 5,
                    Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                    Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0);
            assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK, tornBuilder.build(10).at(3, 2, 5));

            // 5) Once the T1 rebuild (buildTime=11, without facade quads) arrives with t1Snapshot, both enter MACHINE.
            var t1Raw = ByteBuffer.allocate(12 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
            putCube(t1Raw, format, 2f, 3f, 2f, 3f, 5f, 6f, -1);
            putSmartCableRaw(t1Raw, format, 3, 2, 5, false, false, false, 0);
            t1Raw.flip();
            var t1Surface = new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, t1Raw);
            var t1Split = Ae2ModelCapture.splitPass0SurfaceVersioned(t1Surface, 11, t1Snapshot, liveWorldAtT1);
            assertEquals(1, t1Split.size());
            assertEquals(TerrainScene.Layer.MACHINE, t1Split.get(0).layer());
            assertEquals(12 * 4, vertexCount(t1Split.get(0)));
        }
    }

    @Test
    void forgeCoverageValidatesOnlyTheVerticesWrittenByThatBlock() {
        var format = TerrainVertexFormat.FORGE;
        int quadInts = 4 * format.stride / Integer.BYTES;
        var data = ByteBuffer.allocate(10 * quadInts * Integer.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        putYQuad(data, format, 1f, 2f, 3f, 5f, 6f, true, -1);
        putSmartCableRaw(data, format, 3, 2, 5, false, false, false, 0);
        putYQuad(data, format, 3f + 6f / 16f, 3f + 10f / 16f, 2f + BASE_MAX,
                5f + 6f / 16f, 5f + 10f / 16f, true, -1);
        var raw = new int[data.position() / Integer.BYTES];
        data.flip().asIntBuffer().get(raw);
        var candidate = Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0;
        assertTrue(Ae2ModelCapture.coversForgeBlock(raw, quadInts, 7 * quadInts, 3, 2, 5, candidate));
        assertFalse(Ae2ModelCapture.coversForgeBlock(raw, quadInts, 8 * quadInts, 3, 2, 5, candidate));
        assertFalse(Ae2ModelCapture.coversForgeBlock(raw, 0, 7 * quadInts, 3, 2, 5, candidate));
    }

    @Test
    void celeritasCutoutRequiresMatchingMetadataEvenAfterTheBusDisappears() {
        for (var format : List.of(TerrainVertexFormat.COMPACT, TerrainVertexFormat.VANILLA_LIKE)) {
            var raw = emitSmartCable(format, 3, 2, 5, false, false, false, 0);
            var surface = new TerrainScene.RawSurface(format, TerrainScene.Layer.CUTOUT, raw);
            var builder = Ae2ModelCapture.SectionSnapshot.builder();
            var cable = Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0;
            builder.recordBlock(3, 2, 5, cable, cable);
            var snapshot = builder.build(11);

            assertEquals(TerrainScene.Layer.MACHINE, Ae2ModelCapture.captureCeleritasCutout(surface, 11, snapshot).get(0).layer());
            assertEquals(TerrainScene.Layer.HOST_CUTOUT, Ae2ModelCapture.captureCeleritasCutout(surface, 10, snapshot).get(0).layer());
            assertEquals(TerrainScene.Layer.HOST_CUTOUT, Ae2ModelCapture.captureCeleritasCutout(surface, 11, null).get(0).layer());
            assertSame(surface, Ae2ModelCapture.captureCeleritasCutout(surface, 11,
                    Ae2ModelCapture.SectionSnapshot.builder().build(11)).get(0));
        }
    }

    @Test
    void reflectionBridgeInspectsRealAe2MethodContractForSmartCableFacadeAndDynamicTesr() throws Exception {
        var loader = new SyntheticAe2ClassLoader(getClass().getClassLoader());
        Object smartCablePart = loader.newInstance(Ae2ModelCapture.PART_CABLE_SMART_CLASS);
        Object interfacePart = loader.newInstance(Ae2ModelCapture.PART_INTERFACE_CLASS);
        Object terminalPart = loader.newInstance("appeng.parts.reporting.PartTerminal");

        // 1) Pure ME Smart Cable on standard TileCableBus
        var smartContainer = new FakeCableBusContainer(false, true);
        smartContainer.setPart(ForgeDirection.UNKNOWN, smartCablePart);
        TileEntity smartTile = new FakeTileCableBus(smartContainer);

        var smartSnapshot = Ae2ModelCapture.snapshotFromTile(smartTile);
        assertNotNull(smartSnapshot);
        assertFalse(smartSnapshot.hasFacade());
        assertFalse(smartSnapshot.requiresDynamicRender());
        assertEquals(List.of(Ae2ModelCapture.PART_CABLE_SMART_CLASS), smartSnapshot.occupiedPartClassNames());
        assertEquals(Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                Ae2ModelCapture.classifyBus(smartSnapshot));

        // 2) Smart Cable + Part ME Interface on same TileCableBus
        smartContainer.setPart(ForgeDirection.SOUTH, interfacePart);
        var comboSnapshot = Ae2ModelCapture.snapshotFromTile(smartTile);
        assertNotNull(comboSnapshot);
        assertEquals(2, comboSnapshot.occupiedPartClassNames().size());
        assertEquals(Ae2ModelCapture.CaptureDisposition.NATIVE_CABLE_BUS_PASS0,
                Ae2ModelCapture.classifyBus(comboSnapshot));

        // 3) Smart Cable + Facade (IFacadeContainer.isEmpty() == false) -> HOST_FALLBACK
        var facadeContainer = new FakeCableBusContainer(false, false);
        facadeContainer.setPart(ForgeDirection.UNKNOWN, smartCablePart);
        var facadeSnapshot = Ae2ModelCapture.snapshotFromTile(new FakeTileCableBus(facadeContainer));
        assertNotNull(facadeSnapshot);
        assertTrue(facadeSnapshot.hasFacade());
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                Ae2ModelCapture.classifyBus(facadeSnapshot));

        // 4) Dynamic TESR bus (distinct TileCableBusTESR subclass, isRequiresDynamicRender() == true) -> HOST_FALLBACK
        var tesrContainer = new FakeCableBusContainer(true, true);
        tesrContainer.setPart(ForgeDirection.UNKNOWN, smartCablePart);
        TileEntity tesrTile = new FakeTileCableBusTESR(tesrContainer);
        var tesrSnapshot = Ae2ModelCapture.snapshotFromTile(tesrTile);
        assertNotNull(tesrSnapshot);
        assertTrue(tesrSnapshot.requiresDynamicRender());
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                Ae2ModelCapture.classifyBus(tesrSnapshot));

        // 5) Unsupported AE2 part on cable bus -> HOST_FALLBACK
        var terminalContainer = new FakeCableBusContainer(false, true);
        terminalContainer.setPart(ForgeDirection.UNKNOWN, smartCablePart);
        terminalContainer.setPart(ForgeDirection.NORTH, terminalPart);
        var terminalSnapshot = Ae2ModelCapture.snapshotFromTile(new FakeTileCableBus(terminalContainer));
        assertNotNull(terminalSnapshot);
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK,
                Ae2ModelCapture.classifyBus(terminalSnapshot));

        // 6) Non-AE2 TileEntity fails reflection cleanly -> null -> HOST_FALLBACK
        assertNull(Ae2ModelCapture.snapshotFromTile(new TileEntity()));
        assertEquals(Ae2ModelCapture.CaptureDisposition.HOST_FALLBACK, Ae2ModelCapture.classifyBus(null));
    }

    /** Public method contract matching {@code appeng.api.parts.IFacadeContainer}. */
    public static final class FakeFacadeContainer {
        private final boolean empty;
        FakeFacadeContainer(boolean empty) { this.empty = empty; }
        public boolean isEmpty() { return empty; }
    }

    /** Public method contract matching {@code appeng.parts.CableBusContainer}. */
    public static final class FakeCableBusContainer {
        private final boolean requiresDynamicRender;
        private final FakeFacadeContainer facades;
        private final Map<ForgeDirection, Object> parts = new EnumMap<>(ForgeDirection.class);

        FakeCableBusContainer(boolean requiresDynamicRender, boolean facadeEmpty) {
            this.requiresDynamicRender = requiresDynamicRender;
            this.facades = new FakeFacadeContainer(facadeEmpty);
        }

        void setPart(ForgeDirection dir, Object part) { parts.put(dir, part); }
        public boolean isRequiresDynamicRender() { return requiresDynamicRender; }
        public FakeFacadeContainer getFacadeContainer() { return facades; }
        public Object getPart(ForgeDirection dir) { return parts.get(dir); }
    }

    /** Public method contract matching {@code appeng.tile.networking.TileCableBus}. */
    public static class FakeTileCableBus extends TileEntity {
        private final FakeCableBusContainer container;
        FakeTileCableBus(FakeCableBusContainer container) { this.container = container; }
        public FakeCableBusContainer getCableBus() { return container; }
    }

    /** Distinct subclass matching {@code appeng.tile.networking.TileCableBusTESR} to test ClassValue caching. */
    public static final class FakeTileCableBusTESR extends FakeTileCableBus {
        FakeTileCableBusTESR(FakeCableBusContainer container) { super(container); }
    }

    /** Defines empty classes with exact AE2 FQCNs in-memory so reflection tests run offline without AE2 JAR. */
    private static final class SyntheticAe2ClassLoader extends ClassLoader {
        SyntheticAe2ClassLoader(ClassLoader parent) { super(parent); }

        Object newInstance(String fqcn) throws Exception {
            byte[] bytecode = emptyPublicClass(fqcn.replace('.', '/'));
            Class<?> defined = defineClass(fqcn, bytecode, 0, bytecode.length);
            return defined.getDeclaredConstructor().newInstance();
        }

        private static byte[] emptyPublicClass(String internalName) throws IOException {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(52); // Java 8 classfile
            out.writeShort(10); // constant pool count (1..9)
            writeUtf8(out, internalName);           // #1
            out.writeByte(7); out.writeShort(1);    // #2 Class -> #1
            writeUtf8(out, "java/lang/Object");     // #3
            out.writeByte(7); out.writeShort(3);    // #4 Class -> #3
            writeUtf8(out, "<init>");               // #5
            writeUtf8(out, "()V");                  // #6
            writeUtf8(out, "Code");                 // #7
            out.writeByte(12); out.writeShort(5); out.writeShort(6); // #8 NameAndType
            out.writeByte(10); out.writeShort(4); out.writeShort(8); // #9 Methodref Object.<init>
            out.writeShort(0x0021); // ACC_PUBLIC | ACC_SUPER
            out.writeShort(2);      // this_class
            out.writeShort(4);      // super_class
            out.writeShort(0);      // interfaces
            out.writeShort(0);      // fields
            out.writeShort(1);      // 1 method (<init>)
            out.writeShort(0x0001); // ACC_PUBLIC
            out.writeShort(5);      // name <init>
            out.writeShort(6);      // desc ()V
            out.writeShort(1);      // 1 attr (Code)
            out.writeShort(7);      // Code
            out.writeInt(17);       // attr len
            out.writeShort(1);      // max_stack
            out.writeShort(1);      // max_locals
            out.writeInt(5);        // code len
            out.writeByte(0x2A);    // aload_0
            out.writeByte(0xB7); out.writeShort(9); // invokespecial #9
            out.writeByte(0xB1);    // return
            out.writeShort(0);      // exception_table_length
            out.writeShort(0);      // code attrs
            out.writeShort(0);      // class attrs
            out.flush();
            return bytes.toByteArray();
        }

        private static void writeUtf8(DataOutputStream out, String value) throws IOException {
            out.writeByte(1);
            out.writeUTF(value);
        }
    }

    private static TerrainScene.RawSurface findLayer(List<TerrainScene.RawSurface> surfaces, TerrainScene.Layer layer) {
        return surfaces.stream().filter(s -> s.layer() == layer).findFirst().orElseThrow(
                () -> new AssertionError("Missing expected layer " + layer));
    }

    private static int vertexCount(TerrainScene.RawSurface surface) {
        return surface.vertices().remaining() / surface.format().stride;
    }

    private static ByteBuffer transcodeRaw(TerrainVertexFormat format, ByteBuffer raw) {
        var view = raw.slice().order(ByteOrder.LITTLE_ENDIAN);
        int count = view.remaining() / format.stride;
        var remix = ByteBuffer.allocate(count * HardcodedVertex.STRIDE).order(ByteOrder.nativeOrder());
        format.transcode(view, remix);
        return remix;
    }

    private static List<Float> collectFaceAxisValues(ByteBuffer remix,
            float minX, float maxX, float minZ, float maxZ, int axis) {
        var values = new ArrayList<Float>();
        int stride = HardcodedVertex.STRIDE;
        for (int first = 0; first + 4 * stride <= remix.limit(); first += 4 * stride) {
            float ny = remix.getFloat(first + 16);
            if (ny < 0.99f) continue;
            float cx = 0f, cz = 0f;
            for (int v = 0; v < 4; v++) {
                cx += remix.getFloat(first + v * stride);
                cz += remix.getFloat(first + v * stride + 8);
            }
            cx *= 0.25f;
            cz *= 0.25f;
            if (cx >= minX && cx <= maxX && cz >= minZ && cz <= maxZ) {
                values.add(remix.getFloat(first + axis * 4));
            }
        }
        return values;
    }

    private static ByteBuffer emitSmartCable(TerrainVertexFormat format, int x, int y, int z,
            boolean eastArm, boolean westArm, boolean southInterfacePart, int extraUnknownLayersOnEastTop) {
        var out = ByteBuffer.allocate(96 * 4 * format.stride).order(ByteOrder.LITTLE_ENDIAN);
        putSmartCableRaw(out, format, x, y, z, eastArm, westArm, southInterfacePart, extraUnknownLayersOnEastTop);
        out.flip();
        return out;
    }

    private static void putSmartCableRaw(ByteBuffer out, TerrainVertexFormat format, int x, int y, int z,
            boolean eastArm, boolean westArm, boolean southInterfacePart, int extraUnknownLayersOnEastTop) {
        // Center hub [5..11]^3 (6 base quads)
        putCube(out, format, x + BASE_MIN, x + BASE_MAX, y + BASE_MIN, y + BASE_MAX, z + BASE_MIN, z + BASE_MAX, -1);

        // +X smart cable arm [11..16] x [5..11] x [5..11]:
        // 4 side faces x 3 coplanar layers (base + black channel + white lit channel) + 1 end cap (+X) = 13 quads;
        // plus 3 more if end-cap has overlays, or 16 total (we emit 3 layers on the 4 side faces + 1 cap + 3 layers on cap = 16).
        if (eastArm) {
            putSmartArmX(out, format, x + BASE_MAX, x + 1f, y + BASE_MIN, y + BASE_MAX, z + BASE_MIN, z + BASE_MAX,
                    true, extraUnknownLayersOnEastTop);
        }
        if (westArm) {
            putSmartArmX(out, format, x, x + BASE_MIN, y + BASE_MIN, y + BASE_MAX, z + BASE_MIN, z + BASE_MAX,
                    false, 0);
        }
        if (southInterfacePart) {
            // PartInterface.renderStatic emits 3 boxes along +Z plus 4 coplanar status-light faces on box 3:
            // Box 1: [2..14, 2..14, 14..16]
            putCube(out, format, x + 2f / 16f, x + 14f / 16f, y + 2f / 16f, y + 14f / 16f,
                    z + 14f / 16f, z + 1f, -1);
            // Box 2: [5..11, 5..11, 12..13]
            putCube(out, format, x + BASE_MIN, x + BASE_MAX, y + BASE_MIN, y + BASE_MAX,
                    z + 12f / 16f, z + 13f / 16f, -1);
            // Box 3: [5..11, 5..11, 13..14]
            float b3z0 = z + 13f / 16f, b3z1 = z + 14f / 16f;
            putCube(out, format, x + BASE_MIN, x + BASE_MAX, y + BASE_MIN, y + BASE_MAX, b3z0, b3z1, -1);
            // PartBasicState.renderLights coplanar status light quads on EAST/WEST/UP/DOWN of Box 3
            int statusColor = 0xffffcc33;
            putYQuad(out, format, x + BASE_MIN, x + BASE_MAX, y + BASE_MAX, b3z0, b3z1, true, statusColor);
            putYQuad(out, format, x + BASE_MIN, x + BASE_MAX, y + BASE_MIN, b3z0, b3z1, false, statusColor);
            putXQuad(out, format, x + BASE_MAX, y + BASE_MIN, y + BASE_MAX, b3z0, b3z1, true, statusColor);
            putXQuad(out, format, x + BASE_MIN, y + BASE_MIN, y + BASE_MAX, b3z0, b3z1, false, statusColor);
        }
    }

    private static void putSmartArmX(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y0, float y1, float z0, float z1,
            boolean positiveXCap, int extraUnknownLayersOnTop) {
        // 3 coplanar layers per exposed side face (base, blackVariant dark channel, whiteVariant lit channel)
        int[] colors = {-1, 0xff202020, 0xff80d0ff};
        for (int color : colors) {
            putYQuad(out, format, x0, x1, y1, z0, z1, true, color);
            putYQuad(out, format, x0, x1, y0, z0, z1, false, color);
            putZQuad(out, format, x0, x1, y0, y1, z1, true, color);
            putZQuad(out, format, x0, x1, y0, y1, z0, false, color);
        }
        // End cap (1 base + 2 channel layers + 1 outer face = 4 quads total -> 16 quads for arm)
        for (int color : colors) {
            putXQuad(out, format, positiveXCap ? x1 : x0, y0, y1, z0, z1, positiveXCap, color);
        }
        // Inner join face (1 quad) -> total 16 quads for arm
        putXQuad(out, format, positiveXCap ? x0 : x1, y0, y1, z0, z1, !positiveXCap, -1);

        // Optional unknown 4th+ stacked overlay on +Y face to test atomic whole-block fallback
        for (int extra = 0; extra < extraUnknownLayersOnTop; extra++) {
            putYQuad(out, format, x0, x1, y1, z0, z1, true, 0xffff00ff);
        }
    }

    private static void putCube(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y0, float y1, float z0, float z1, int rgba) {
        putYQuad(out, format, x0, x1, y0, z0, z1, false, rgba);
        putYQuad(out, format, x0, x1, y1, z0, z1, true, rgba);
        putZQuad(out, format, x0, x1, y0, y1, z0, false, rgba);
        putZQuad(out, format, x0, x1, y0, y1, z1, true, rgba);
        putXQuad(out, format, x0, y0, y1, z0, z1, false, rgba);
        putXQuad(out, format, x1, y0, y1, z0, z1, true, rgba);
    }

    private static void putYQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y, float z0, float z1, boolean up, int rgba) {
        if (up) {
            putVertex(out, format, x0, y, z0, U0, V0, rgba);
            putVertex(out, format, x0, y, z1, U0, V1, rgba);
            putVertex(out, format, x1, y, z1, U1, V1, rgba);
            putVertex(out, format, x1, y, z0, U1, V0, rgba);
        } else {
            putVertex(out, format, x0, y, z0, U0, V0, rgba);
            putVertex(out, format, x1, y, z0, U1, V0, rgba);
            putVertex(out, format, x1, y, z1, U1, V1, rgba);
            putVertex(out, format, x0, y, z1, U0, V1, rgba);
        }
    }

    private static void putZQuad(ByteBuffer out, TerrainVertexFormat format,
            float x0, float x1, float y0, float y1, float z, boolean positiveZ, int rgba) {
        if (positiveZ) {
            putVertex(out, format, x0, y0, z, U0, V1, rgba);
            putVertex(out, format, x1, y0, z, U1, V1, rgba);
            putVertex(out, format, x1, y1, z, U1, V0, rgba);
            putVertex(out, format, x0, y1, z, U0, V0, rgba);
        } else {
            putVertex(out, format, x0, y0, z, U0, V1, rgba);
            putVertex(out, format, x0, y1, z, U0, V0, rgba);
            putVertex(out, format, x1, y1, z, U1, V0, rgba);
            putVertex(out, format, x1, y0, z, U1, V1, rgba);
        }
    }

    private static void putXQuad(ByteBuffer out, TerrainVertexFormat format,
            float x, float y0, float y1, float z0, float z1, boolean positiveX, int rgba) {
        if (positiveX) {
            putVertex(out, format, x, y0, z0, U0, V1, rgba);
            putVertex(out, format, x, y1, z0, U0, V0, rgba);
            putVertex(out, format, x, y1, z1, U1, V0, rgba);
            putVertex(out, format, x, y0, z1, U1, V1, rgba);
        } else {
            putVertex(out, format, x, y0, z0, U0, V1, rgba);
            putVertex(out, format, x, y0, z1, U1, V1, rgba);
            putVertex(out, format, x, y1, z1, U1, V0, rgba);
            putVertex(out, format, x, y1, z0, U0, V0, rgba);
        }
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
