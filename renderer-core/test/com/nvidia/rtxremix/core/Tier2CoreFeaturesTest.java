package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.InstanceCategoryBit;
import com.nvidia.rtxremix.MeshInfo;
import com.nvidia.rtxremix.Transform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class Tier2CoreFeaturesTest {

    @AfterEach
    void restoreUnfocusedPolicy() {
        UnfocusedFrameratePolicy.set(UnfocusedFrameratePolicy.DEFAULT);
    }

    @Test
    void fluidTopOcclusionDetectsHiddenAndExposedCells() {
        int[] stack = new int[25];
        var hidden = FluidTopOcclusion.classifyConnectedOrigin(2, stack, (dx, dz) -> FluidTopOcclusion.CONNECTED);
        assertEquals(FluidTopOcclusion.Exposure.HIDDEN, hidden);

        var visits = new AtomicInteger();
        var exposed = FluidTopOcclusion.classifyConnectedOrigin(2, stack, (dx, dz) -> {
            visits.incrementAndGet();
            return dx == 1 && dz == 0 ? FluidTopOcclusion.EXPOSED : FluidTopOcclusion.CONNECTED;
        });
        assertEquals(FluidTopOcclusion.Exposure.EXPOSED, exposed);
        assertTrue(visits.get() < 24, "Should terminate early on first exposed neighbor");

        var blocked = FluidTopOcclusion.classifyConnectedOrigin(2, stack, (dx, dz) -> {
            if (Math.abs(dx) + Math.abs(dz) == 1) return FluidTopOcclusion.BLOCKED;
            return FluidTopOcclusion.EXPOSED;
        });
        assertEquals(FluidTopOcclusion.Exposure.HIDDEN, blocked);

        assertThrows(IllegalArgumentException.class,
                () -> FluidTopOcclusion.classifyConnectedOrigin(2, new int[10], (dx, dz) -> FluidTopOcclusion.BLOCKED));
    }

    @Test
    void waterRapidMathComputesFoamFlowAndBudget() {
        float[] foam = WaterRapidMath.foamColorFromRgb(WaterRapidMath.DEFAULT_WATER_COLOR_RGB);
        assertTrue(foam[0] > 0.5f && foam[1] > 0.8f && foam[2] == 1.0f);

        assertTrue(WaterRapidMath.isVerticalColumn(true, true, 0.01, -0.02));
        assertFalse(WaterRapidMath.isVerticalColumn(false, true, 0.0, 0.0));
        assertFalse(WaterRapidMath.isVerticalColumn(true, false, 0.0, 0.0));
        assertFalse(WaterRapidMath.isVerticalColumn(true, true, 0.5, 0.0));

        assertEquals(6, WaterRapidMath.foamBurstCount(true, true, 0));
        assertEquals(4, WaterRapidMath.foamBurstCount(false, true, 1));
        assertEquals(3, WaterRapidMath.foamBurstCount(false, false, 1));
        assertEquals(3, WaterRapidMath.dotCountPerFoam(true));
        assertEquals(2, WaterRapidMath.dotCountPerFoam(false));

        assertEquals(1, WaterRapidMath.downstreamOffset(0.8, 1.0));
        assertEquals(-1, WaterRapidMath.downstreamOffset(-0.8, 1.0));

        var budget = new WaterRapidMath.SpawnBudget(2);
        assertTrue(budget.consume());
        assertTrue(budget.consume());
        assertFalse(budget.hasRemaining());
        assertFalse(budget.consume());
    }

    @Test
    void blockOutlinePassBuildsRibbonsSubmitsWorldUiAndRetiresWhenCleared() {
        var backend = new RecordingBackend();
        var materials = new RemixMaterialStore(info -> 11L, handle -> {});
        var meshes = new RemixMeshStore(backend, materials, false);
        var world = new Object();

        try (var indices = new QuadIndexBuffer(ByteBuffer::allocateDirect, ignored -> {});
             var pass = new RemixBlockOutlinePass(
                     new MeshUploader(indices, ByteBuffer::allocateDirect, ignored -> {}), meshes, materials)) {
            var edges = RemixBlockOutlinePass.edgesForBox(-0.5, -0.5, -2.5, 0.5, 0.5, -1.5);
            assertEquals(12, edges.size());

            // Also test camera-aligned edge degeneracy fallback (edge along Z toward camera)
            var aligned = new ArrayList<>(edges);
            aligned.add(new RemixBlockOutlinePass.OutlineEdge(0, 0, -2, 0, 0, -3));
            // Degenerate zero-length edge should be skipped
            aligned.add(new RemixBlockOutlinePass.OutlineEdge(1, 1, 1, 1, 1, 1));

            pass.beginFrame();
            pass.capture(world, 100.5, 65.2, -20.0, 0.7, 2.5, 1080, aligned);
            assertTrue(pass.hasPendingCapture());

            int emitted = pass.publish(world, 96, -32);
            assertEquals(13, emitted);
            assertEquals(13, pass.lastSubmittedEdges());
            assertEquals(1, backend.draws.size());
            var draw = backend.draws.get(0);
            assertEquals(InstanceCategoryBit.WORLD_UI, draw.category);
            assertEquals(1, draw.doubleSided);
            assertEquals(4.5f, draw.tx, 1e-4f);
            assertEquals(65.2f, draw.ty, 1e-4f);
            assertEquals(12.0f, draw.tz, 1e-4f);

            // World mismatch retires the mesh without drawing.
            pass.capture(world, 100.5, 65.2, -20.0, 0.7, 2.5, 1080, edges);
            assertEquals(0, pass.publish(new Object(), 96, -32));
            assertEquals(1, backend.destroyed);
        }
    }

    @Test
    void glyphPageMirrorBlitsIntensityAndTracksVersions() {
        var page = new GlyphPageMirror(8, 8, true);
        assertEquals(0L, page.version());
        ByteBuffer glyph = ByteBuffer.wrap(new byte[] {(byte) 200, (byte) 100, (byte) 50, (byte) 0});
        page.blit(2, 3, 2, 2, 1, glyph, 2);
        long v1 = page.version();
        assertTrue(v1 > 0L);

        int idx = (3 * 8 + 2) * 4;
        assertEquals((byte) 200, page.data()[idx]);
        assertEquals((byte) 200, page.data()[idx + 1]);
        assertEquals((byte) 200, page.data()[idx + 2]);
        assertEquals((byte) 200, page.data()[idx + 3]);

        // Unchanged replaceRgba keeps version; mutated bytes advance version.
        ByteBuffer copy = ByteBuffer.wrap(page.data().clone());
        assertFalse(page.replaceRgba(copy));
        assertEquals(v1, page.version());

        byte[] changed = page.data().clone();
        changed[0] = 42;
        assertTrue(page.replaceRgba(ByteBuffer.wrap(changed)));
        assertTrue(page.version() > v1);

        assertThrows(IllegalArgumentException.class, () -> page.blit(7, 7, 2, 2, 1, glyph, 2));
    }

    @Test
    void unfocusedFrameratePolicyCapsOnlyBelowUnlimited() {
        UnfocusedFrameratePolicy.set(10);
        assertEquals(10, UnfocusedFrameratePolicy.apply(260));
        assertEquals(10, UnfocusedFrameratePolicy.apply(120));
        assertEquals(5, UnfocusedFrameratePolicy.apply(5));

        UnfocusedFrameratePolicy.set(37);
        assertEquals(40, UnfocusedFrameratePolicy.get());
        assertEquals(40, UnfocusedFrameratePolicy.apply(144));

        UnfocusedFrameratePolicy.set(UnfocusedFrameratePolicy.UNLIMITED);
        assertEquals(260, UnfocusedFrameratePolicy.apply(260));
        assertEquals(144, UnfocusedFrameratePolicy.apply(144));
    }

    @Test
    void crashReportTagsFormatVersionCommitAndSanitizeInvalidValues() {
        assertEquals("game=rtx-remix-gtnh;version=0.1.0-alpha.1;mc_version=1.7.10;loader=forge-angelica",
                CrashReportTags.optionValue("0.1.0-alpha.1", "1.7.10", "forge-angelica"));
        assertEquals("game=rtx-remix-gtnh;version=0.2.0;commit=bf4d871-dirty;mc_version=1.7.10;loader=forge",
                CrashReportTags.optionValue("0.2.0-202612261645-bf4d871-dirty", "1.7.10", "forge"));
        assertEquals("game=rtx-remix-gtnh;mc_version=1.7.10",
                CrashReportTags.optionValue("bad value;drop", "1.7.10", "bad loader"));
    }

    private record DrawCall(long mesh, int category, int doubleSided, float tx, float ty, float tz) {}

    private static final class RecordingBackend implements RemixMeshStore.Backend {
        long nextMesh = 1;
        int destroyed;
        final List<DrawCall> draws = new ArrayList<>();

        @Override public long create(MeshInfo description) { return nextMesh++; }
        @Override public void destroy(long mesh) { destroyed++; }
        @Override public void draw(long mesh, Transform transform, int category, long blend) {
            draw(mesh, transform, category, 0, blend);
        }
        @Override public void draw(long mesh, Transform transform, int category, int doubleSided, long blend) {
            draws.add(new DrawCall(mesh, category, doubleSided, transform.matrix[3], transform.matrix[7], transform.matrix[11]));
        }
        @Override public long add(long mesh, Transform transform, int category, long blend) { return 0; }
        @Override public void update(long instance, long mesh, Transform transform, int category, long blend) {}
        @Override public void remove(long instance) {}
    }
}
