package com.nvidia.rtxremix.gtnh.client;

/**
 * Old and new footprints of moving parts in a cached depth-only mask. Clear
 * disjoint rectangles separately (up to MAX_RECTS) but build one replay list
 * for all of them. When a 5th disjoint footprint arrives, merge the pair
 * (including the incoming footprint) whose post-coalesce total area is minimal.
 */
final class ShapeDepthDamage {
    static final int MAX_RECTS = 4;
    private final ShapeDepthRegion[] rectangles = new ShapeDepthRegion[MAX_RECTS];
    private final ShapeDepthRegion[] candidates = new ShapeDepthRegion[MAX_RECTS + 1];
    private final ShapeDepthRegion[] trial = new ShapeDepthRegion[MAX_RECTS];
    private final ShapeDepthRegion[] best = new ShapeDepthRegion[MAX_RECTS];
    private final ShapeDepthRegion incoming = new ShapeDepthRegion();
    private final ShapeDepthRegion bounds = new ShapeDepthRegion();
    private int count;

    ShapeDepthDamage() {
        for (int i = 0; i < MAX_RECTS; i++) {
            rectangles[i] = new ShapeDepthRegion();
            trial[i] = new ShapeDepthRegion();
            best[i] = new ShapeDepthRegion();
        }
        for (int i = 0; i < candidates.length; i++) candidates[i] = new ShapeDepthRegion();
    }

    void reset(int width, int height) {
        bounds.reset(width, height);
        count = 0;
    }

    // Copies the caller's projection scratch without mutating it.
    void include(ShapeDepthRegion scratch) {
        if (scratch.isEmpty()) return;
        bounds.include(scratch);
        incoming.set(scratch);
        for (int i = 0; i < count;) {
            if (!incoming.canCoalesceZeroWaste(rectangles[i])) {
                i++;
                continue;
            }
            // A merge can bridge two earlier groups. Recheck the enlarged box.
            incoming.include(rectangles[i]);
            rectangles[i].set(rectangles[--count]);
            i = 0;
        }
        if (count < rectangles.length) {
            rectangles[count++].set(incoming);
            return;
        }
        mergeOverflow(incoming);
    }

    private void mergeOverflow(ShapeDepthRegion extra) {
        int existing = rectangles.length;
        for (int i = 0; i < existing; i++) candidates[i].set(rectangles[i]);
        candidates[existing].set(extra);
        int n = existing + 1;

        long bestArea = Long.MAX_VALUE;
        int bestCount = n;
        long bestDirectExtra = Long.MAX_VALUE;
        long bestDirectUnion = Long.MAX_VALUE;

        for (int a = 0; a < n; a++) {
            for (int b = a + 1; b < n; b++) {
                int trialCount = 0;
                for (int i = 0; i < n; i++) {
                    if (i == a || i == b) continue;
                    trial[trialCount++].set(candidates[i]);
                }
                var merged = trial[trialCount++];
                merged.set(candidates[a]);
                merged.include(candidates[b]);
                long directUnion = merged.area();
                long directExtra = directUnion - candidates[a].area() - candidates[b].area();
                trialCount = coalesce(trial, trialCount);

                long trialArea = 0;
                for (int i = 0; i < trialCount; i++) trialArea += trial[i].area();
                if (isBetter(trialArea, trialCount, directExtra, directUnion,
                        bestArea, bestCount, bestDirectExtra, bestDirectUnion)) {
                    bestArea = trialArea;
                    bestCount = trialCount;
                    bestDirectExtra = directExtra;
                    bestDirectUnion = directUnion;
                    for (int i = 0; i < trialCount; i++) best[i].set(trial[i]);
                }
            }
        }
        count = bestCount;
        for (int i = 0; i < bestCount; i++) rectangles[i].set(best[i]);
    }

    private static int coalesce(ShapeDepthRegion[] list, int n) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < n && !changed; i++) {
                for (int j = i + 1; j < n; j++) {
                    if (list[i].canCoalesceZeroWaste(list[j])) {
                        list[i].include(list[j]);
                        list[j].set(list[--n]);
                        changed = true;
                        break;
                    }
                }
            }
        }
        return n;
    }

    private static boolean isBetter(long area, int rectCount, long directExtra, long directUnion,
            long bestArea, int bestCount, long bestDirectExtra, long bestDirectUnion) {
        if (area != bestArea) return area < bestArea;
        if (rectCount != bestCount) return rectCount < bestCount;
        if (directExtra != bestDirectExtra) return directExtra < bestDirectExtra;
        return directUnion < bestDirectUnion;
    }

    boolean finish(int width, int height, boolean allowSplit) {
        if (count == 0) return false;
        long area = 0;
        for (int i = 0; i < count; i++) area += rectangles[i].area();
        // Keep the original single clear for nearby motion or classified layers.
        // The quarter-frame budget applies to the area actually cleared.
        boolean small = bounds.small(width, height);
        if (!allowSplit || count == 1 || (small && area >= bounds.area() / 2)) {
            count = 1;
            rectangles[0].set(bounds);
            return small;
        }
        return area <= (long) width * height / 4;
    }

    boolean overlaps(ShapeDepthRegion projection) {
        if (!bounds.overlaps(projection)) return false;
        for (int i = 0; i < count; i++) {
            if (rectangles[i].overlaps(projection)) return true;
        }
        return false;
    }

    int count() { return count; }
    ShapeDepthRegion get(int index) { return rectangles[index]; }
    ShapeDepthRegion bounds() { return bounds; }
}
