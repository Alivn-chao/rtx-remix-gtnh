package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.ChunkManager;

/** Optional diagnostics. Delayed proof samples never decide visibility. */
final class FramePathStats {
    private final long[] passes = new long[ChunkManager.TranslucentCoverage.values().length];
    enum Proof { EARLY, LATE, MIXED, HOST_OPTICS, OPAQUE_TERRAIN, HAND_CHECKPOINTS, HYBRID_COLOR }
    enum Early { OPTICS, COVERAGE, VIEW, HAND, PLAYER_SHADOW, ENTITIES, TRANSLUCENT, TILES, NOT_READY, STAGING, FAILED, CANDIDATE }
    enum Opaque { QUERY, UNAVAILABLE, DISTANT, PREVIEW, TILE_BACKGROUND, COVERAGE, ALPHA, NATIVE, DEPTH_ONLY, SKIPPED }
    private final long[] early = new long[Early.values().length];
    private final long[] opaque = new long[Opaque.values().length];
    private final long[] tileStops = new long[BlockEntityCandidates.Stop.values().length];
    private Class<?> lastBlocker;
    private long opaqueModelLists, hostOpaqueLists, backgroundReleased, largeOpaqueLists;
    private long pass0OpticsCandidates, pass0TranslucentConditional, ownedOpticsLate, hostOpticsLate;
    private long late, optics, models, host, weather, finalDepthCopies, borrowedDepth;

    private final int sampleInterval;
    private int untilSample, untilDraw;
    private long pass0Written, pass0Fallback;
    private long playerShadowStaged, playerShadowPublished;
    private long earlyPass, earlyReject, latePass, lateReject;
    private long regionalSamples, directGroups, totalGroups;
    private long handChecks, handSamples, handInvalid, handVerifiedGroups, handTotalGroups;
    private final MaskStats mixed = new MaskStats(), hostOnly = new MaskStats();
    private long terrainChecks, terrainFull, terrainPartial, terrainReject, terrainDirectGroups, terrainGroups;
    private long borrowedHandDepth, handDepthCopies, waterPassDepthFrames, glassPassDepthFrames, waterWithClearGlassFrames;
    private long finalColorCopies, tiledColorFrames, sampledColorTiles, writtenColorTiles;
    private long hybridColorFrames, sampledHybridTiles, writtenHybridTiles;
    private long weatherColorCopies, weatherBorrowedHandDepth, offscreenCutoutFrames;
    private long passDepthFallbackFrames, passDepthReplayFrames, passDepthReplayCalls, passDepthMaskHits;
    private final long[] passDepthFallbacks = new long[P0FOpticsDepthPolicy.FallbackReason.values().length];

    FramePathStats() { this(32); }
    FramePathStats(int interval) { sampleInterval = interval; }

    boolean sampleDue() {
        if (untilSample > 0) {
            untilSample--;
            return false;
        }
        untilSample = sampleInterval - 1;
        return true;
    }

    boolean drawSampleDue() {
        if (untilDraw > 0) {
            untilDraw--;
            return false;
        }
        untilDraw = sampleInterval - 1;
        return true;
    }

    void pass0Result(boolean written) {
        if (written) pass0Written++; else pass0Fallback++;
    }

    void check(Proof path) {
        if (path == Proof.HYBRID_COLOR) hybridColorFrames++;
        if (path == Proof.MIXED) mixed.checks++;
        if (path == Proof.HOST_OPTICS) hostOnly.checks++;
        if (path == Proof.OPAQUE_TERRAIN) terrainChecks++;
        if (path == Proof.HAND_CHECKPOINTS) handChecks++;
    }

    void proof(Proof path, int rejected, int completed, int expected) {
        if (path == Proof.HYBRID_COLOR) return;
        if (path == Proof.HAND_CHECKPOINTS) {
            // These groups reuse validation, not raw RTX color. Include fully
            // rejected frames in the denominator rather than overstating coverage.
            handSamples++;
            if (expected > 0) handTotalGroups += expected;
            if (expected <= 0 || completed != expected || rejected < 0 || rejected > expected) handInvalid++;
            else handVerifiedGroups += expected - rejected;
            return;
        }
        boolean early = path == Proof.EARLY;
        boolean accepted = expected > 0 && rejected == 0 && completed == expected;
        boolean partial = !early && rejected > 0 && rejected < expected && completed == expected;
        if (path == Proof.MIXED) mixed.sample(rejected, completed, expected);
        if (path == Proof.HOST_OPTICS) hostOnly.sample(rejected, completed, expected);
        if (path == Proof.OPAQUE_TERRAIN) {
            if (accepted) terrainFull++;
            else if (partial) terrainPartial++;
            else terrainReject++;
            // Include every group in the denominator, even when the entire proof was vetoed.
            if (expected > 0) terrainGroups += expected;
            if (accepted || partial) terrainDirectGroups += expected - rejected;
        }
        if (partial) {
            regionalSamples++;
            directGroups += expected - rejected;
            totalGroups += expected;
        } else if (early) {
            if (accepted) earlyPass++; else earlyReject++;
        } else {
            if (accepted) latePass++; else lateReject++;
        }
    }

    private static final class MaskStats {
        long checks, samples, invalid, directGroups, totalGroups;

        void sample(int rejected, int completed, int expected) {
            samples++;
            if (expected <= 0 || completed != expected || rejected < 0 || rejected > expected) {
                invalid++;
                return;
            }
            directGroups += expected - rejected;
            totalGroups += expected;
        }

        String status(String prefix) {
            return " " + prefix + "Checks=" + checks + " " + prefix + "Samples=" + samples
                    + " " + prefix + "Invalid=" + invalid + " " + prefix + "DirectGroups=" + directGroups
                    + " " + prefix + "TotalGroups=" + totalGroups;
        }
    }

    void finalColor(boolean tiled) {
        if (tiled) tiledColorFrames++;
        else finalColorCopies++;
    }

    void hybridColorTiles(int copied, int completed, int expected) {
        if (expected <= 0 || completed != expected || copied < 0 || copied > expected) return;
        sampledHybridTiles += expected;
        writtenHybridTiles += copied;
    }

    void colorTiles(int copied, int completed, int expected) {
        if (expected <= 0 || completed != expected || copied < 0 || copied > expected) return;
        sampledColorTiles += expected;
        writtenColorTiles += copied;
    }

    void early(Early reason) { early[reason.ordinal()]++; }
    void shadowStaged() { playerShadowStaged++; }
    void shadowPublished() { playerShadowPublished++; }
    void opaque(Opaque mode) { opaque[mode.ordinal()]++; }
    void offscreenCutouts() { offscreenCutoutFrames++; }
    void passDepthReused(DeferredTranslucentPass.DepthSource source) {
        switch (source) {
            case WATER -> waterPassDepthFrames++;
            case GLASS -> glassPassDepthFrames++;
            case WATER_WITH_CLEAR_GLASS -> waterWithClearGlassFrames++;
            case REPLAY -> { }
        }
    }
    void passDepthFallback(P0FOpticsDepthPolicy.FallbackReason reason, int sectionDraws, boolean maskHit) {
        if (reason == null || reason == P0FOpticsDepthPolicy.FallbackReason.NONE) return;
        passDepthFallbackFrames++;
        passDepthFallbacks[reason.ordinal()]++;
        if (sectionDraws > 0) {
            passDepthReplayFrames++;
            passDepthReplayCalls += sectionDraws;
        } else if (maskHit) {
            passDepthMaskHits++;
        }
    }
    void pass0Optics() { pass0OpticsCandidates++; }
    void pass0Translucent() { pass0TranslucentConditional++; }
    void lateOwnedOptics(boolean owned, boolean host) {
        if (owned) ownedOpticsLate++;
        if (host) hostOpticsLate++;
    }

    void tiles(BlockEntityCandidates<?> tiles) {
        tileStops[tiles.stop().ordinal()]++;
        if (tiles.blocker() != null) lastBlocker = tiles.blocker();
        if (tiles.opaqueModels() > 0) opaqueModelLists++;
        if (tiles.opaqueModels() > EarlyEntityProbe.LIMIT && !tiles.needsBackground()) largeOpaqueLists++;
        if (tiles.hostOpaque() > 0) hostOpaqueLists++;
        if (!tiles.needsBackground()) backgroundReleased++;
    }

    void weatherColorCopied() { weatherColorCopies++; }
    void weatherHandBorrowed() { weatherBorrowedHandDepth++; }

    void handDepth(boolean borrowed) {
        if (borrowed) borrowedHandDepth++; else handDepthCopies++;
    }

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
        if (playerShadowStaged != 0) {
            result.append(" shadowPublished=").append(playerShadowPublished).append('/').append(playerShadowStaged);
        }
        summary(result, ", opaque batches", Opaque.values(), opaque);
        summary(result, ", tile lists", BlockEntityCandidates.Stop.values(), tileStops);
        result.append(" opaqueModelLists=").append(opaqueModelLists)
                .append(" hostOpaqueLists=").append(hostOpaqueLists)
                .append(" backgroundReleased=").append(backgroundReleased)
                .append(" largeOpaqueLists=").append(largeOpaqueLists);
        if (lastBlocker != null) result.append(" lastTileBlocker=").append(lastBlocker.getName());
        result.append(", finalDepthCopies=").append(finalDepthCopies)
                .append(" borrowedDepth=").append(borrowedDepth)
                .append(" handDepthCopies=").append(handDepthCopies).append(" borrowedHandDepth=").append(borrowedHandDepth)
                .append(" finalColorCopies=").append(finalColorCopies).append(" tiledColorFrames=").append(tiledColorFrames)
                .append(" writtenColorTiles=").append(writtenColorTiles).append(" sampledColorTiles=").append(sampledColorTiles)
                .append(" hybridColorFrames=").append(hybridColorFrames)
                .append(" writtenHybridTiles=").append(writtenHybridTiles).append(" sampledHybridTiles=").append(sampledHybridTiles)
                .append(" weatherColorCopies=").append(weatherColorCopies)
                .append(" weatherBorrowedHandDepth=").append(weatherBorrowedHandDepth)
                .append(" waterPassDepthFrames=").append(waterPassDepthFrames)
                .append(" glassPassDepthFrames=").append(glassPassDepthFrames)
                .append(" waterWithClearGlassFrames=").append(waterWithClearGlassFrames)
                .append(" offscreenCutoutFrames=").append(offscreenCutoutFrames);
        if (passDepthFallbackFrames != 0) {
            result.append(" passDepthFallbacks=").append(passDepthFallbackFrames)
                    .append(" passDepthReplays=").append(passDepthReplayFrames)
                    .append(" passDepthReplayCalls=").append(passDepthReplayCalls)
                    .append(" passDepthMaskHits=").append(passDepthMaskHits);
            for (var reason : P0FOpticsDepthPolicy.FallbackReason.values()) {
                long n = passDepthFallbacks[reason.ordinal()];
                if (n != 0) result.append(" passDepthFallback_").append(reason.name()).append('=').append(n);
            }
        }
        return result
                .append(" pass0Optics=").append(pass0OpticsCandidates)
                .append(" pass0TransConditional=").append(pass0TranslucentConditional)
                .append(" pass0WrittenSamples=").append(pass0Written).append(" pass0FallbackSamples=").append(pass0Fallback)
                .append(" gpuProofEarlyPass=").append(earlyPass).append(" earlyReject=").append(earlyReject)
                .append(" gpuProofLatePass=").append(latePass).append(" lateReject=").append(lateReject)
                .append(" regionalSamples=").append(regionalSamples)
                .append(" directGroups=").append(directGroups).append(" regionalGroups=").append(totalGroups)
                .append(" lateOwnedOptics=").append(ownedOpticsLate)
                .append(" lateHostOptics=").append(hostOpticsLate)
                .append(mixed.status("mixed")).append(hostOnly.status("hostOnly"))
                .append(" handChecks=").append(handChecks).append(" handSamples=").append(handSamples)
                .append(" handInvalid=").append(handInvalid).append(" handVerifiedGroups=").append(handVerifiedGroups)
                .append(" handTotalGroups=").append(handTotalGroups)
                .append(" terrainChecks=").append(terrainChecks)
                .append(" terrainFull=").append(terrainFull).append(" terrainPartial=").append(terrainPartial)
                .append(" terrainReject=").append(terrainReject).append(" terrainDirectGroups=").append(terrainDirectGroups)
                .append(" terrainGroups=").append(terrainGroups)
                .append(", ").toString();
    }
}
