package com.nvidia.rtxremix.core;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Limits captured vertex data while preserving a rebuild request for each deferred section. */
final class TerrainCapturePressure {
    private static final int MAX_SNAPSHOTS = 768;
    private static final long MAX_BYTES = 96L * 1024 * 1024;
    private static final int RECAPTURES_PER_FRAME = 4;

    private final Map<Long, Deferred> deferred = new LinkedHashMap<>();
    private int recapturesRemaining = RECAPTURES_PER_FRAME;

    void beginFrame() { recapturesRemaining = RECAPTURES_PER_FRAME; }

    boolean fits(int count, long bytes) {
        return count == 1 || (count <= MAX_SNAPSHOTS && bytes <= MAX_BYTES);
    }

    boolean hasNewerBuild(TerrainSection section, int buildTime) {
        var prior = deferred.get(section.key());
        return prior != null && prior.section().owner() == section.owner() && prior.buildTime() > buildTime;
    }

    void defer(TerrainSection section, int buildTime) {
        deferred.put(section.key(), new Deferred(section, buildTime));
    }

    void accepted(long key) { deferred.remove(key); }

    void drain(int queued, long queuedBytes, boolean uploadAllowed, Consumer<TerrainSection> rebuild) {
        if (deferred.isEmpty()) return;
        boolean retry = recapturesRemaining > 0 && uploadAllowed
                && queued <= MAX_SNAPSHOTS / 2 && queuedBytes <= MAX_BYTES / 2;
        List<Deferred> requests = retry ? new ArrayList<>(recapturesRemaining) : null;
        for (var it = deferred.values().iterator(); it.hasNext();) {
            var request = it.next();
            if (request.section().isDisposed()) {
                it.remove();
            } else if (requests != null && requests.size() < recapturesRemaining) {
                requests.add(request);
            }
        }
        if (requests == null) return;
        // A host rebuild can complete immediately or invalidate this scene through a reload.
        for (var request : requests) {
            if (recapturesRemaining == 0) break;
            long key = request.section().key();
            if (deferred.get(key) != request) continue;
            recapturesRemaining--;
            rebuild.accept(request.section());
            if (deferred.get(key) == request) deferred.remove(key);
        }
    }

    int size() { return deferred.size(); }

    void clear() { deferred.clear(); }

    private record Deferred(TerrainSection section, int buildTime) {}
}
