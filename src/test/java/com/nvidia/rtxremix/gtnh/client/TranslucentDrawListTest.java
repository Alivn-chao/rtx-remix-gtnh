package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.TerrainSection.Build;
import com.nvidia.rtxremix.core.TerrainSection.TranslucentDraw;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage.*;
import static com.nvidia.rtxremix.gtnh.client.TranslucentDrawList.Match.*;
import static org.junit.jupiter.api.Assertions.*;

class TranslucentDrawListTest {
    private record Owner(int id) {}
    private final Build a = new Build(-32, 0, 16, new Owner(5), 99);
    private final Build b = new Build(0, 16, 32, new Owner(6), 101);
    private final TranslucentDrawList snapshot = new TranslucentDrawList(error -> fail(error));

    private static TranslucentDraw draw(Build... builds) {
        return visitor -> {
            for (var build : builds) if (!visitor.test(build)) return false;
            return true;
        };
    }

    @Test
    void replacementEvenWithEqualOwnerValueIsNotTheSameMesh() {
        snapshot.capture(draw(a, b));
        assertEquals(SAME, snapshot.compare(draw(a, b)));
        assertEquals(SAME, snapshot.compare(draw(new Build(-32, 0, 16, a.owner(), 99), b)));
        var replacement = new Build(-32, 0, 16, new Owner(5), 99);
        assertEquals(a, replacement);
        assertEquals(CHANGED, snapshot.compare(draw(replacement, b)));
        assertEquals(CHANGED, snapshot.compare(draw(new Build(-32, 0, 16, a.owner(), 100), b)));
        assertEquals(CHANGED, snapshot.compare(draw(new Build(-16, 0, 16, a.owner(), 99), b)));
        assertEquals(CHANGED, snapshot.compare(draw(new Build(-32, 16, 16, a.owner(), 99), b)));
        assertEquals(CHANGED, snapshot.compare(draw(new Build(-32, 0, 0, a.owner(), 99), b)));
    }

    @Test
    void onlyRecognizedEmptyOrExactOrderedSequenceCanSkipWork() {
        var entries = snapshot.capture(draw(a, b));
        assertEquals(CHANGED, snapshot.compare(visitor -> false));
        assertEquals(CHANGED, snapshot.compare(draw(b, a)));
        assertEquals(CHANGED, snapshot.compare(draw(a)));
        assertEquals(CHANGED, snapshot.compare(draw(a, b, a)));
        assertEquals(CHANGED, snapshot.compare(visitor -> {
            assertTrue(visitor.test(a));
            assertTrue(visitor.test(b));
            return false;
        }));
        assertEquals(EMPTY, snapshot.compare(draw()));
        assertEquals(List.of(a, b), entries);
        assertSame(entries, snapshot.capture(draw()));
        assertEquals(CHANGED, snapshot.compare(draw(a)));
        assertEquals(EMPTY, snapshot.compare(draw()));
    }

    @Test
    void mismatchShortCircuitsAndRejectedVisitorCannotBeRevived() {
        snapshot.capture(draw(a, b));
        assertEquals(CHANGED, snapshot.compare(visitor -> {
            assertFalse(visitor.test(b));
            assertFalse(visitor.test(a));
            return true;
        }));
        assertEquals(SAME, snapshot.compare(draw(a, b)));
        assertNull(snapshot.capture(draw(a, null)));
        assertNull(snapshot.capture(draw(new Build(0, 0, 0, null, 0))));
    }

    @Test
    void adapterFailureKeepsHostAndDoesNotPoisonNextFrame() {
        var failures = new java.util.ArrayList<Throwable>();
        var lists = new TranslucentDrawList(failures::add);
        var borrowed = lists.capture(draw(a, b));
        assertEquals(CHANGED, lists.compare(visitor -> { throw new NoSuchMethodError(); }));
        assertFalse(lists.emptyPass(visitor -> { throw new IllegalArgumentException(); }));
        assertEquals(List.of(a, b), borrowed);
        assertNull(lists.capture(visitor -> {
            visitor.test(a);
            throw new IllegalStateException();
        }));
        assertTrue(borrowed.isEmpty());
        assertEquals(3, failures.size());
        assertEquals(List.of(b), lists.capture(draw(b)));
        assertTrue(lists.emptyPass(draw()));
        assertFalse(lists.emptyPass(draw(a)));
        assertEquals(List.of(b), borrowed);
    }

    @Test
    void failureAndReentryDropPartialDataWithoutLeakingIntoNextFrame() {
        var borrowed = snapshot.capture(draw(a, b));
        assertThrows(UnsupportedOperationException.class, borrowed::clear);
        assertNull(snapshot.capture(visitor -> {
            assertTrue(visitor.test(b));
            return false;
        }));
        assertTrue(borrowed.isEmpty());
        assertNull(snapshot.capture(visitor -> {
            visitor.test(a);
            assertNull(snapshot.capture(draw(a, b)));
            return true;
        }));
        assertTrue(borrowed.isEmpty());
        assertSame(borrowed, snapshot.capture(draw(b)));
        assertEquals(List.of(b), borrowed);
        snapshot.clear();
        assertTrue(borrowed.isEmpty());
    }

    @Test
    void largeEarlyAndLateListsStayIndependent() {
        var late = new TranslucentDrawList(error -> fail(error));
        TranslucentDraw many = visitor -> {
            for (int i = 0; i < 4096; i++) if (!visitor.test((i & 1) == 0 ? a : b)) return false;
            return true;
        };
        var earlyEntries = snapshot.capture(many);
        var lateEntries = late.capture(draw(b));
        for (int i = 0; i < 12; i++) {
            assertEquals(SAME, snapshot.compare(many));
            assertSame(earlyEntries, snapshot.capture(many));
        }
        snapshot.clear();
        assertEquals(List.of(b), lateEntries);
        assertEquals(SAME, late.compare(draw(b)));
    }

    @Test
    void missingPhysicalMaskCannotMasqueradeAsAHostOnlyPass() {
        var failed = new TerrainComposite.DeferredTranslucency(0, 7, true, false, true, null, 0, 0);
        assertFalse(failed.hostMaskOnly());
        var host = TerrainComposite.DeferredTranslucency.hostRegions(7);
        assertTrue(host.hostMaskOnly());
        assertTrue(host.writesDepth() && host.hostDrawCaptured() && !host.hostDepthOnly());
        assertEquals(7, host.fallbackMask());
        assertThrows(IllegalArgumentException.class, () -> TerrainComposite.DeferredTranslucency.hostRegions(0));
        for (int flag = 0; flag < 5; flag++) {
            int bit = flag;
            assertThrows(IllegalArgumentException.class, () -> new TerrainComposite.DeferredTranslucency(
                    bit == 0 ? 3 : 0, 7, bit != 1, bit == 2, bit != 3, null, 0, 0, bit == 4, true, 0));
        }
    }

    @Test
    void lateDirectRequiresOneFullyVerifiedDrawOrNoWrites() {
        var pass = new DeferredTranslucentPass();
        assertTrue(pass.permitsDirect());
        assertTrue(pass.begin());
        assertFalse(pass.permitsDirect());
        pass.finish(OWNED);
        assertTrue(pass.permitsDirect());
        assertFalse(pass.begin());
        assertFalse(pass.permitsDirect());
        pass.finish(OWNED);
        assertFalse(pass.permitsDirect());
        pass.reset();
        assertTrue(pass.begin());
        pass.finish(UNAVAILABLE);
        assertFalse(pass.permitsDirect());
    }

    @Test
    void waterDepthCannotStandInForTheClearGlassMask() {
        var split = new TerrainComposite.DeferredTranslucency(3, 0, true, true, true, null, 0, 0, true, false, 8);
        assertEquals(8, split.waterPass());
        for (int flag = 0; flag < 8; flag++) {
            int bit = flag;
            assertThrows(IllegalArgumentException.class, () -> new TerrainComposite.DeferredTranslucency(
                    bit == 0 ? 0 : 3, bit == 1 ? 7 : 0, bit != 2, bit != 3, bit != 4,
                    null, 0, 0, bit != 5, bit == 6, bit == 7 ? 3 : 8));
        }
    }

    @Test
    void onlySingleCompleteHomogeneousDrawCanReuseHostDepth() {
        var pass = new DeferredTranslucentPass();
        assertEquals(DeferredTranslucentPass.DepthSource.REPLAY, pass.depthSource(true, true, true, false, false, false, false));
        for (var coverage : com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage.values()) {
            pass.reset();
            assertTrue(pass.begin());
            assertEquals(DeferredTranslucentPass.DepthSource.REPLAY, pass.depthSource(true, true, true, false, false, false, false));
            pass.finish(coverage);
            for (int mask = 0; mask < 128; mask++) {
                var expected = switch (coverage == OWNED ? mask : 0) {
                    case 7 -> DeferredTranslucentPass.DepthSource.WATER;
                    case 11 -> DeferredTranslucentPass.DepthSource.GLASS;
                    case 23 -> DeferredTranslucentPass.DepthSource.WATER_WITH_CLEAR_GLASS;
                    default -> DeferredTranslucentPass.DepthSource.REPLAY;
                };
                assertEquals(expected, pass.depthSource(
                        (mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, (mask & 8) != 0,
                        (mask & 16) != 0, (mask & 32) != 0, (mask & 64) != 0), coverage + "/" + mask);
            }
            assertFalse(pass.begin());
            assertEquals(DeferredTranslucentPass.DepthSource.REPLAY, pass.depthSource(true, true, true, false, false, false, false));
        }
    }

    @Test
    void mixedPassNeedsItsOwnProofAndASecondDrawRevokesIt() {
        var pass = new DeferredTranslucentPass();
        assertTrue(pass.begin());
        pass.finish(HOST_MATERIAL);
        assertTrue(pass.capturedMixed());
        assertFalse(pass.permitsDirect());
        pass.requireHost();
        assertFalse(pass.capturedMixed());
        pass.finish(HOST_MATERIAL);
        assertFalse(pass.capturedMixed());
        pass.reset();
        assertTrue(pass.begin());
        pass.finish(DISABLED);
        assertFalse(pass.capturedMixed());
        assertFalse(pass.permitsDirect());
    }

    @Test
    void unknownOrNestedHostWorkCannotBeUndoneByALaterSuccess() {
        var pass = new DeferredTranslucentPass();
        pass.requireHost();
        assertFalse(pass.begin());
        assertFalse(pass.permitsDirect());
        pass.reset();
        assertTrue(pass.begin());
        pass.requireHost();
        assertFalse(pass.capturing());
        pass.finish(OWNED);
        assertFalse(pass.permitsDirect());
        pass.reset();
        assertTrue(pass.untouched());
        assertTrue(pass.permitsDirect());
    }
}
