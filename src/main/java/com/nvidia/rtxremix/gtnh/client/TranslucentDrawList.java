package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TerrainSection.Build;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Render-thread scratch. The list returned by capture is borrowed until clear or the next capture. */
final class TranslucentDrawList implements Predicate<Build> {
    enum Match { EMPTY, SAME, CHANGED }

    private final Consumer<Throwable> onError;
    private final ArrayList<Build> entries = new ArrayList<>();
    private final List<Build> view = Collections.unmodifiableList(entries);
    private boolean active;
    private boolean rejected;
    private int cursor;

    TranslucentDrawList(Consumer<Throwable> onError) {
        this.onError = onError;
    }

    void clear() {
        if (active) rejected = true;
        entries.clear();
    }

    List<Build> capture(TerrainSection.TranslucentDraw source) {
        return visit(source, -1) ? view : null;
    }

    Match compare(TerrainSection.TranslucentDraw source) {
        if (!visit(source, 0)) return Match.CHANGED;
        if (cursor == 0) return Match.EMPTY;
        return cursor == entries.size() ? Match.SAME : Match.CHANGED;
    }

    boolean emptyPass(TerrainSection.TranslucentDraw source) {
        return read(source, ignored -> false);
    }

    private boolean read(TerrainSection.TranslucentDraw source, Predicate<Build> visitor) {
        try {
            return source.visit(visitor);
        } catch (RuntimeException | LinkageError error) {
            // A broken optional adapter cannot prove that this is an empty or owned pass.
            onError.accept(error);
            return false;
        }
    }

    private boolean visit(TerrainSection.TranslucentDraw source, int start) {
        if (active) {
            rejected = true;
            return false;
        }
        if (start < 0) entries.clear();
        active = true;
        rejected = false;
        cursor = start;
        boolean complete = false;
        try {
            complete = read(source, this) && !rejected;
            return complete;
        } finally {
            active = false;
            if (!complete && start < 0) entries.clear();
        }
    }

    @Override
    public boolean test(Build build) {
        if (!active || rejected) return false;
        if (build == null || build.owner() == null) rejected = true;
        else if (cursor < 0) entries.add(build);
        else if (cursor >= entries.size() || !sameBuild(entries.get(cursor++), build)) rejected = true;
        return !rejected;
    }

    private static boolean sameBuild(Build expected, Build actual) {
        // A replacement section can compare equal by position. ChunkManager requires owner identity.
        return expected == actual || (expected.owner() == actual.owner() && expected.version() == actual.version()
                && expected.x() == actual.x() && expected.y() == actual.y() && expected.z() == actual.z());
    }
}
