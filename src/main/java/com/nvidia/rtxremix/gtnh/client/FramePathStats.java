package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.ChunkManager;

/** Optional CPU counters. Nothing crosses the GPU boundary and no visibility decision is cached. */
final class FramePathStats {
    private final long[] passes = new long[ChunkManager.TranslucentCoverage.values().length];
    enum Early { OPTICS, COVERAGE, VIEW, ENTITIES, TRANSLUCENT, TILES, NOT_READY, STAGING, FAILED, CANDIDATE }
    enum Opaque { QUERY, UNAVAILABLE, DISTANT, PREVIEW, TILE_BACKGROUND, COVERAGE, ALPHA, NATIVE, DEPTH_ONLY, SKIPPED }
    private final long[] early = new long[Early.values().length];
    private final long[] opaque = new long[Opaque.values().length];
    private long late, optics, models, host, weather, finalDepthCopies, borrowedDepth;

    void early(Early reason) { early[reason.ordinal()]++; }
    void opaque(Opaque mode) { opaque[mode.ordinal()]++; }

    void finalDepth(boolean borrowed, boolean copied) {
        if (borrowed) borrowedDepth++;
        else if (copied) finalDepthCopies++;
    }

    private static void summary(StringBuilder out, String label, Enum<?>[] keys, long[] counts) {
        out.append(label);
        for (var key : keys) {
            long n = counts[key.ordinal()];
            if (n != 0) out.append(' ').append(key.name()).append('=').append(n);
        }
    }
    private int peak, draining, longest;

    void begin(ChunkManager.CaptureStatus capture) {
        int queued = capture.pending() + capture.deferred(); // preparing is a subset of pending
        peak = Math.max(peak, queued);
        draining = queued == 0 ? 0 : draining + 1;
        longest = Math.max(longest, draining);
    }

    void translucent(ChunkManager.TranslucentCoverage coverage) {
        passes[coverage.ordinal()]++;
    }

    // Conditions can overlap, e.g. a chest behind glass.
    void late(boolean hasOptics, boolean hasModels, boolean needsHost, boolean hasWeather) {
        late++;
        if (hasOptics) optics++;
        if (hasModels) models++;
        if (needsHost) host++;
        if (hasWeather) weather++;
    }

    String status() {
        var result = new StringBuilder("terrain queue peak=").append(peak)
                .append(" longestBusyFrames=").append(longest).append(", late checks=").append(late)
                .append(" optics=").append(optics).append(" models=").append(models)
                .append(" host=").append(host).append(" weather=").append(weather).append(", translucent checks");
        for (var reason : ChunkManager.TranslucentCoverage.values()) {
            result.append(' ').append(reason).append('=').append(passes[reason.ordinal()]);
        }
        summary(result, ", early decisions", Early.values(), early);
        summary(result, ", opaque batches", Opaque.values(), opaque);
        return result.append(", finalDepthCopies=").append(finalDepthCopies)
                .append(" borrowedDepth=").append(borrowedDepth).append(", ").toString();
    }
}
