package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class P0CDamageRectsTest {
    private static ShapeDepthRegion rect(int left, int bottom, int right, int top) {
        var r = new ShapeDepthRegion();
        r.left = left;
        r.bottom = bottom;
        r.right = right;
        r.top = top;
        return r;
    }

    private static void markPixels(BitSet set, int width, ShapeDepthRegion r) {
        for (int y = r.bottom; y < r.top; y++) {
            int row = y * width;
            for (int x = r.left; x < r.right; x++) set.set(row + x);
        }
    }

    private static void assertInvariants(ShapeDepthDamage dirty, List<ShapeDepthRegion> inputs,
            int width, int height, boolean allowSplit, boolean accepted) {
        var inputPixels = new BitSet(width * height);
        var outputPixels = new BitSet(width * height);
        var expectedBounds = new ShapeDepthRegion();
        expectedBounds.reset(width, height);
        for (var r : inputs) {
            if (r.isEmpty()) continue;
            expectedBounds.include(r);
            markPixels(inputPixels, width, r);
        }

        if (inputPixels.isEmpty()) {
            assertFalse(accepted);
            assertEquals(0, dirty.count());
            return;
        }

        var bounds = dirty.bounds();
        assertEquals(expectedBounds.left, bounds.left, "bounds.left");
        assertEquals(expectedBounds.bottom, bounds.bottom, "bounds.bottom");
        assertEquals(expectedBounds.right, bounds.right, "bounds.right");
        assertEquals(expectedBounds.top, bounds.top, "bounds.top");

        int count = dirty.count();
        assertTrue(count >= 1 && count <= ShapeDepthDamage.MAX_RECTS, "bounded rect count: " + count);
        if (!allowSplit) {
            assertEquals(1, count, "classified path must use exactly 1 rect");
            assertEquals(bounds.left, dirty.get(0).left);
            assertEquals(bounds.bottom, dirty.get(0).bottom);
            assertEquals(bounds.right, dirty.get(0).right);
            assertEquals(bounds.top, dirty.get(0).top);
            assertEquals(bounds.small(width, height), accepted);
        }

        long totalArea = 0;
        for (int i = 0; i < count; i++) {
            var a = dirty.get(i);
            assertFalse(a.isEmpty(), "output rect must be non-empty");
            assertTrue(a.left >= bounds.left && a.bottom >= bounds.bottom
                    && a.right <= bounds.right && a.top <= bounds.top, "rect inside bounds");
            totalArea += a.area();
            markPixels(outputPixels, width, a);
            for (int j = i + 1; j < count; j++) {
                var b = dirty.get(j);
                assertFalse(a.overlaps(b), "output rects must not overlap");
                assertFalse(a.touchesExact(b), "output rects must not exact-touch");
            }
        }

        assertEquals(totalArea, outputPixels.cardinality(), "disjoint union area matches pixels");
        assertTrue(totalArea <= bounds.area(), "bounded merge area <= single bbox area");
        for (int bit = inputPixels.nextSetBit(0); bit >= 0; bit = inputPixels.nextSetBit(bit + 1)) {
            assertTrue(outputPixels.get(bit), "dropped pixel at bit " + bit);
        }
        // Every non-empty input must also report overlap with the damage set.
        for (var r : inputs) {
            if (!r.isEmpty()) assertTrue(dirty.overlaps(r), "missing overlap for input");
        }
        if (accepted) {
            assertTrue(totalArea <= (long) width * height / 4, "accepted area exceeds 1/4 viewport");
        }
    }

    @Test void seededPropertyTestsOneToSixteenRects() {
        var rnd = new Random(0xC0202701L);
        var dirty = new ShapeDepthDamage();
        var scratch = new ShapeDepthRegion();
        int width = 128, height = 64;
        int splitSavedFallback = 0;

        for (int trial = 0; trial < 400; trial++) {
            int n = 1 + (trial % 16);
            var inputs = new ArrayList<ShapeDepthRegion>(n);
            for (int i = 0; i < n; i++) {
                int w = 1 + (rnd.nextInt(5) == 0 ? 1 : rnd.nextInt(14));
                int h = 1 + (rnd.nextInt(5) == 0 ? 1 : rnd.nextInt(10));
                int x = rnd.nextInt(width - w + 1);
                int y = rnd.nextInt(height - h + 1);
                inputs.add(rect(x, y, x + w, y + h));
            }
            for (boolean allowSplit : new boolean[]{true, false}) {
                dirty.reset(width, height);
                for (var r : inputs) {
                    scratch.set(r);
                    dirty.include(scratch);
                    // include must never mutate the caller's scratch.
                    assertEquals(r.left, scratch.left);
                    assertEquals(r.bottom, scratch.bottom);
                    assertEquals(r.right, scratch.right);
                    assertEquals(r.top, scratch.top);
                }
                boolean accepted = dirty.finish(width, height, allowSplit);
                assertInvariants(dirty, inputs, width, height, allowSplit, accepted);
                if (allowSplit && accepted && !dirty.bounds().small(width, height)) splitSavedFallback++;
            }
        }
        assertTrue(splitSavedFallback > 0, "expected seeded trials where split merge beats bbox fallback");
    }

    @Test void fifthRectIsEvaluatedAsMergeCandidate() {
        var dirty = new ShapeDepthDamage();
        dirty.reset(321, 137);
        var r0 = rect(10, 10, 20, 20);
        var r1 = rect(290, 10, 300, 20);
        var r2 = rect(10, 110, 20, 120);
        var r3 = rect(290, 110, 300, 120);
        // 5th rect sits just 2 px right of r0 — MUST merge with r0, not two corners.
        var r4 = rect(22, 10, 32, 20);
        var inputs = List.of(r0, r1, r2, r3, r4);
        for (var r : inputs) dirty.include(r);
        assertTrue(dirty.finish(321, 137, true));
        assertEquals(4, dirty.count());
        long area = 0;
        for (int i = 0; i < dirty.count(); i++) area += dirty.get(i).area();
        // (10..32)x(10..20) = 220 + 3 * 100 = 520.
        assertEquals(520L, area);
        assertInvariants(dirty, inputs, 321, 137, true, true);
    }

    @Test void allSixRegionPermutationsBeatSingleBoundingBox() {
        int width = 321, height = 137;
        // Three separated moving pairs matching P0RectBaseline's corner/edge pattern.
        var base = new ArrayList<>(List.of(
                rect(12, 10, 28, 25), rect(52, 10, 68, 25),
                rect(252, 10, 268, 25), rect(292, 10, 308, 25),
                rect(12, 110, 28, 125), rect(52, 110, 68, 125)
        ));
        var dirty = new ShapeDepthDamage();
        int[] perms = {0};
        long[] maxArea = {0};
        permute(base, 0, list -> {
            perms[0]++;
            dirty.reset(width, height);
            for (var r : list) dirty.include(r);
            assertTrue(dirty.finish(width, height, true), "permutation " + perms[0] + " should stay partial");
            assertInvariants(dirty, list, width, height, true, true);
            long area = 0;
            for (int i = 0; i < dirty.count(); i++) area += dirty.get(i).area();
            maxArea[0] = Math.max(maxArea[0], area);
            assertTrue(area < dirty.bounds().area() / 8, "area unexpectedly large: " + area);
        });
        assertEquals(720, perms[0]);
        assertTrue(maxArea[0] <= 2600L, "max area across all 720 permutations: " + maxArea[0]);
    }

    private interface ListVisitor { void visit(List<ShapeDepthRegion> list); }

    private static void permute(List<ShapeDepthRegion> list, int start, ListVisitor visitor) {
        if (start == list.size()) {
            visitor.visit(list);
            return;
        }
        for (int i = start; i < list.size(); i++) {
            Collections.swap(list, start, i);
            permute(list, start + 1, visitor);
            Collections.swap(list, start, i);
        }
    }

    @Test void cascadingMergeAvoidsTallTrapRect() {
        var dirty = new ShapeDepthDamage();
        dirty.reset(200, 120);
        // Merging A and B looks cheap directly (bbox [0,22)x[0,2), extra = 36),
        // but it overlaps tall C [10,12)x[0,80), cascading to area 1760!
        var a = rect(0, 0, 2, 2);
        var b = rect(20, 0, 22, 2);
        var c = rect(10, 0, 12, 80);
        var d = rect(180, 100, 182, 102);
        var e = rect(186, 100, 188, 102); // close to d: extra = 8!
        var inputs = List.of(a, b, c, d, e);
        for (var r : inputs) dirty.include(r);
        assertTrue(dirty.finish(200, 120, true));
        assertInvariants(dirty, inputs, 200, 120, true, true);
        long area = 0;
        for (int i = 0; i < dirty.count(); i++) area += dirty.get(i).area();
        // Optimal merges (d, e) -> area 16; total = 4 + 4 + 160 + 16 = 184 (vs trap 1760+).
        assertEquals(184L, area);

        // Also test direct cascade where C lies between A and B and is shorter than A+E.
        dirty.reset(200, 120);
        var x1 = rect(0, 0, 2, 2);
        var x2 = rect(20, 0, 22, 2);
        var mid = rect(10, 0, 12, 20); // tall enough to penalize (x1,x2) cascade -> 440
        var y1 = rect(100, 100, 102, 102);
        // direct extra = 16 -> total = 4 + 4 + 40 + 24 = 72 (vs cascade 440+).
        var y2 = rect(100, 110, 102, 112);
        var inputs2 = List.of(x1, x2, mid, y1, y2);
        for (var r : inputs2) dirty.include(r);
        assertTrue(dirty.finish(200, 120, true));
        assertInvariants(dirty, inputs2, 200, 120, true, true);
        area = 0;
        for (int i = 0; i < dirty.count(); i++) area += dirty.get(i).area();
        assertEquals(72L, area);
    }

    @Test void edgeTouchingThinStripsAndViewportEdges() {
        var dirty = new ShapeDepthDamage();
        dirty.reset(100, 100);
        // Four pairs of exact-edge-touching rects (8 inputs) coalesce to 4 with zero waste.
        var inputs = List.of(
                rect(0, 0, 5, 1), rect(5, 0, 10, 1),         // bottom-left horizontal strip
                rect(99, 0, 100, 5), rect(99, 5, 100, 10),   // bottom-right vertical strip
                rect(0, 99, 4, 100), rect(4, 99, 8, 100),    // top-left horizontal strip
                rect(90, 90, 100, 95), rect(90, 95, 100, 100) // top-right block
        );
        for (var r : inputs) dirty.include(r);
        assertTrue(dirty.finish(100, 100, true));
        assertEquals(4, dirty.count());
        assertInvariants(dirty, inputs, 100, 100, true, true);
        long area = 0;
        for (int i = 0; i < dirty.count(); i++) area += dirty.get(i).area();
        assertEquals(10 + 10 + 8 + 100, area);

        // Non-same-span L-shape stays separate while slots are free.
        dirty.reset(100, 100);
        dirty.include(rect(0, 0, 10, 10));
        dirty.include(rect(10, 0, 20, 5));
        assertTrue(dirty.finish(100, 100, true));
        assertEquals(1, dirty.count()); // finish collapses when small && area >= bounds.area()/2 (150 >= 100)

        // When split is kept, L-shape counts as 2 disjoint rects before finish.
        dirty.reset(100, 100);
        var l1 = rect(0, 0, 10, 10);
        var l2 = rect(10, 0, 20, 5);
        var far1 = rect(90, 0, 95, 5);
        var far2 = rect(0, 90, 5, 95);
        var lInputs = List.of(l1, l2, far1, far2);
        for (var r : lInputs) dirty.include(r);
        assertTrue(dirty.finish(100, 100, true));
        assertEquals(4, dirty.count());
        assertInvariants(dirty, lInputs, 100, 100, true, true);

        // Empty scratch is ignored without corrupting bounds or consuming a slot.
        dirty.reset(100, 100);
        dirty.include(rect(10, 10, 10, 20));
        dirty.include(rect(20, 20, 15, 25));
        assertFalse(dirty.finish(100, 100, true));
        assertEquals(0, dirty.count());
    }

    @Test void bridgingFifthRectCoalescesWithoutOverflow() {
        var dirty = new ShapeDepthDamage();
        dirty.reset(200, 100);
        var r0 = rect(0, 0, 10, 10);
        var r1 = rect(20, 0, 30, 10);
        var r2 = rect(180, 0, 190, 10);
        var r3 = rect(0, 80, 10, 90);
        // Bridges r0 and r1 directly.
        var bridge = rect(9, 2, 21, 8);
        var inputs = List.of(r0, r1, r2, r3, bridge);
        for (var r : inputs) dirty.include(r);
        assertTrue(dirty.finish(200, 100, true));
        assertEquals(3, dirty.count());
        assertInvariants(dirty, inputs, 200, 100, true, true);
    }

    @Test void quarterScreenBudgetExactBoundaryAndOversizedFallback() {
        var dirty = new ShapeDepthDamage();
        // 100x100 => quarter = 2500.
        dirty.reset(100, 100);
        dirty.include(rect(0, 0, 50, 25));   // 1250
        dirty.include(rect(50, 75, 100, 100)); // 1250 -> total 2500 exact!
        assertTrue(dirty.finish(100, 100, true));

        dirty.reset(100, 100);
        dirty.include(rect(0, 0, 51, 25));   // 1275
        dirty.include(rect(50, 75, 100, 100)); // 1250 -> total 2525 > 2500
        assertFalse(dirty.finish(100, 100, true));

        // Zero-sized viewport must always reject.
        dirty.reset(0, 100);
        dirty.include(rect(0, 0, 1, 1));
        assertFalse(dirty.finish(0, 100, true));
        assertFalse(dirty.finish(0, 100, false));
    }

    @Test void clearedOldRegionRevealsStaticOccluderAndSubmitsCrossRectOnce() {
        int width = 120, height = 80;
        record Draw(String name, ShapeDepthRegion bounds, float depth) {}
        // Static backdrop across the whole screen plus a cross-rect bar spanning two dirty pairs.
        var staticBg = new Draw("bg", rect(0, 0, width, height), 0.9f);
        var crossBar = new Draw("cross", rect(5, 5, 115, 20), 0.6f);
        var untouched = new Draw("untouched", rect(50, 40, 60, 50), 0.2f);
        var oldA = new Draw("oldA", rect(5, 5, 12, 12), 0.1f);
        var oldB = new Draw("oldB", rect(105, 5, 112, 12), 0.1f);
        var oldC = new Draw("oldC", rect(5, 65, 12, 72), 0.1f);
        var newA = new Draw("newA", rect(18, 5, 25, 12), 0.1f);
        var newB = new Draw("newB", rect(92, 5, 99, 12), 0.1f);
        var newC = new Draw("newC", rect(18, 65, 25, 72), 0.1f);

        var prevDraws = List.of(staticBg, crossBar, untouched, oldA, oldB, oldC);
        var nextDraws = List.of(staticBg, crossBar, untouched, newA, newB, newC);

        // Render cached previous depth.
        float[] depth = new float[width * height];
        Arrays.fill(depth, 1f);
        for (var d : prevDraws) rasterize(depth, width, d.bounds, d.depth, null);

        // Compute full reference depth.
        float[] ref = new float[width * height];
        Arrays.fill(ref, 1f);
        for (var d : nextDraws) rasterize(ref, width, d.bounds, d.depth, null);

        // Partial repair across 6 disjoint regions.
        var dirty = new ShapeDepthDamage();
        dirty.reset(width, height);
        for (var d : List.of(oldA, oldB, oldC, newA, newB, newC)) dirty.include(d.bounds);
        assertTrue(dirty.finish(width, height, true));
        assertTrue(dirty.count() <= 4);

        for (int i = 0; i < dirty.count(); i++) {
            rasterize(depth, width, dirty.get(i), 1f, null, true);
        }
        int crossSubmissions = 0;
        int untouchedSubmissions = 0;
        for (var d : nextDraws) {
            boolean modified = d == newA || d == newB || d == newC;
            if (!modified && !dirty.overlaps(d.bounds)) continue;
            if (d == crossBar) crossSubmissions++;
            if (d == untouched) untouchedSubmissions++;
            rasterize(depth, width, d.bounds, d.depth, dirty.bounds());
        }
        assertEquals(1, crossSubmissions, "cross-rect occluder must be submitted only once");
        assertEquals(0, untouchedSubmissions, "untouched occluder must be skipped");
        assertEquals(-1, Arrays.mismatch(ref, depth), "repaired depth must match full reference");
    }

    private static void rasterize(float[] buf, int width, ShapeDepthRegion r, float z, ShapeDepthRegion scissor) {
        rasterize(buf, width, r, z, scissor, false);
    }

    private static void rasterize(float[] buf, int width, ShapeDepthRegion r, float z,
            ShapeDepthRegion scissor, boolean forceClear) {
        int l = scissor == null ? r.left : Math.max(r.left, scissor.left);
        int b = scissor == null ? r.bottom : Math.max(r.bottom, scissor.bottom);
        int rr = scissor == null ? r.right : Math.min(r.right, scissor.right);
        int t = scissor == null ? r.top : Math.min(r.top, scissor.top);
        for (int y = b; y < t; y++) {
            int row = y * width;
            for (int x = l; x < rr; x++) {
                if (forceClear || z < buf[row + x]) buf[row + x] = z;
            }
        }
    }

    @Test void randomizedPermutationsMatchReferenceForManySeeds() {
        var rnd = new Random(0x5EED1234L);
        var dirty = new ShapeDepthDamage();
        for (int s = 0; s < 50; s++) {
            int n = 5 + rnd.nextInt(12);
            var inputs = new ArrayList<ShapeDepthRegion>(n);
            for (int i = 0; i < n; i++) {
                int w = 1 + rnd.nextInt(10);
                int h = 1 + rnd.nextInt(8);
                int x = rnd.nextInt(160 - w);
                int y = rnd.nextInt(90 - h);
                inputs.add(rect(x, y, x + w, y + h));
            }
            for (int p = 0; p < 5; p++) {
                Collections.shuffle(inputs, rnd);
                dirty.reset(160, 90);
                for (var r : inputs) dirty.include(r);
                boolean ok = dirty.finish(160, 90, true);
                assertInvariants(dirty, inputs, 160, 90, true, ok);
            }
        }
    }
}
