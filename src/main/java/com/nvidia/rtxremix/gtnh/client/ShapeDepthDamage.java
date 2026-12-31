package com.nvidia.rtxremix.gtnh.client;

/**
 * Old and new footprints of moving parts in a cached depth-only mask. Clear
 * disjoint rectangles separately but build one replay list for all of them.
 */
final class ShapeDepthDamage {
    private static final int MAX_RECTS = 4;
    private final ShapeDepthRegion[] rectangles = new ShapeDepthRegion[MAX_RECTS];
    private final ShapeDepthRegion bounds = new ShapeDepthRegion();
    private int count;
    private boolean single;

    ShapeDepthDamage() {
        for (int i = 0; i < rectangles.length; i++) rectangles[i] = new ShapeDepthRegion();
    }

    void reset(int width, int height) {
        bounds.reset(width, height);
        count = 0;
        single = false;
    }

    // Takes the caller's projection scratch, never a cached model projection.
    void include(ShapeDepthRegion scratch) {
        bounds.include(scratch);
        if (single) return;
        for (int i = 0; i < count;) {
            if (!scratch.overlaps(rectangles[i])) {
                i++;
                continue;
            }
            // A merge can bridge two earlier groups. Recheck the enlarged box.
            var merged = rectangles[i];
            scratch.include(merged);
            rectangles[i] = rectangles[--count];
            rectangles[count] = merged;
            i = 0;
        }
        if (count == rectangles.length) {
            single = true;
            return;
        }
        rectangles[count++].set(scratch);
    }

    boolean finish(int width, int height, boolean allowSplit) {
        if (count == 0) return false;
        long area = 0;
        for (int i = 0; i < count; i++) area += rectangles[i].area();
        // Keep the original single clear for nearby motion or too many groups.
        // The quarter-frame budget applies to the area actually cleared.
        boolean small = bounds.small(width, height);
        if (!allowSplit || single || count == 1 || (small && area >= bounds.area() / 2)) {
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
