package com.nvidia.rtxremix.gtnh.terrain;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Limits captured vertex data while preserving a rebuild request for each deferred section. */
final class TerrainCapturePressure {
    private static final int MAX_SNAPSHOTS = 768;
    private static final long MAX_BYTES = 96L * 1024 * 1024;
    private static final int RECAPTURES_PER_FRAME = 4;

    private final Map<Long, Deferred> deferred = new LinkedHashMap<>();

    boolean fits(int count, long bytes) {
        return count == 1 || (count <= MAX_SNAPSHOTS && bytes <= MAX_BYTES);
    }

    boolean hasNewerBuild(TerrainScene.Section section, int buildTime) {
        var prior = deferred.get(section.key());
        return prior != null && prior.section().owner() == section.owner() && prior.buildTime() > buildTime;
    }

    void defer(TerrainScene.Section section, int buildTime) {
        deferred.put(section.key(), new Deferred(section, buildTime));
    }

    void accepted(long key) { deferred.remove(key); }

    void drain(int queued, long queuedBytes, boolean uploadAllowed, Consumer<TerrainScene.Section> rebuild) {
        if (deferred.isEmpty()) return;
        boolean retry = uploadAllowed && queued <= MAX_SNAPSHOTS / 2 && queuedBytes <= MAX_BYTES / 2;
        int remaining = RECAPTURES_PER_FRAME;
        for (var it = deferred.values().iterator(); it.hasNext();) {
            var section = it.next().section();
            if (section.isDisposed()) {
                it.remove();
            } else if (retry && remaining > 0) {
                rebuild.accept(section);
                it.remove();
                remaining--;
            }
        }
    }

    int size() { return deferred.size(); }

    void clear() { deferred.clear(); }

    private record Deferred(TerrainScene.Section section, int buildTime) {}
}
