package com.nvidia.rtxremix.gtnh.client;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** One render-list walk shared by the terrain color decision and the early model pass. */
final class BlockEntityCandidates<T> {
    enum Kind { CULLED, TERRAIN_ONLY, MODEL, OPAQUE_MODEL, HOST_OPAQUE, UNKNOWN }
    enum Stop { NONE, INVALID, INSPECT_LIMIT, MODEL_LIMIT, UNKNOWN }

    private final ArrayList<T> models = new ArrayList<>();
    private boolean complete, machines, background, lateOnly;
    private int inspected, opaqueModels, hostOpaque;
    private Stop stop = Stop.NONE;
    private Class<?> blocker;

    void reset() {
        models.clear();
        complete = machines = background = lateOnly = false;
        inspected = opaqueModels = hostOpaque = 0;
        stop = Stop.NONE;
        blocker = null;
    }

    void collect(Iterator<T> candidates, int modelLimit, Function<T, Kind> classify) {
        collect(visitor -> {
            while (candidates.hasNext()) {
                if (!visitor.test(candidates.next())) return;
            }
        }, modelLimit, Integer.MAX_VALUE, classify);
    }

    void collect(Consumer<Predicate<T>> visit, int modelLimit, int maxInspect, Function<T, Kind> classify) {
        reset();
        try {
            visit.accept(candidate -> {
                if (stop != Stop.NONE) return false;
                if (candidate == null) return stopAt(null, Stop.INVALID);
                if (++inspected > maxInspect) return stopAt(candidate, Stop.INSPECT_LIMIT);
                switch (classify.apply(candidate)) {
                    case CULLED -> { return true; }
                    case TERRAIN_ONLY -> {
                        machines = true;
                        return true;
                    }
                    case OPAQUE_MODEL -> {
                        // The late draw still owns its geometry. Only the background check may
                        // omit staging it, and must keep walking in case another tile blends.
                        opaqueModels++;
                        if (lateOnly) return true;
                        if (models.size() >= modelLimit) {
                            if (background) return stopAt(candidate, Stop.MODEL_LIMIT);
                            // Never stage only a prefix. A full walk may still prove the
                            // terrain color unnecessary, even in a large chest room.
                            lateOnly = true;
                            models.clear();
                        } else {
                            models.add(candidate);
                        }
                        return true;
                    }
                    case HOST_OPAQUE -> {
                        // Non-blending host TESRs (e.g. stock signs) draw their own opaque board
                        // and alpha-tested text over depth-only terrain without needing full-color
                        // terrain behind them, but cannot be staged into Pass 0. Keep walking so
                        // any subsequent blending tile still forces full-color terrain.
                        hostOpaque++;
                        lateOnly = true;
                        models.clear();
                        return true;
                    }
                    case MODEL -> {
                        if (models.size() >= modelLimit) return stopAt(candidate, Stop.MODEL_LIMIT);
                        background = true;
                        if (!lateOnly) models.add(candidate);
                        return true;
                    }
                    case UNKNOWN -> { return stopAt(candidate, Stop.UNKNOWN); }
                }
                return stopAt(candidate, Stop.UNKNOWN);
            });
        } catch (RuntimeException | Error error) {
            reset();
            throw error;
        }
        complete = stop == Stop.NONE;
    }

    void rejectUnverified(T candidate) {
        if (!complete) return;
        complete = false;
        stopAt(candidate, Stop.UNKNOWN);
    }

    private boolean stopAt(T candidate, Stop reason) {
        stop = reason;
        blocker = candidate == null ? null : candidate.getClass();
        return false;
    }

    // TileEntityRendererDispatcher and Angelica's section-built path both require distance < limit.
    static boolean outsideDispatchRange(double distanceSquared, double limitSquared) {
        return Double.isFinite(distanceSquared) && Double.isFinite(limitSquared) && limitSquared > 0
                && distanceSquared >= limitSquared;
    }

    boolean complete() { return complete; }
    boolean stageable() { return complete && !lateOnly; }
    boolean needsBackground() { return !complete || background; }
    int opaqueModels() { return opaqueModels; }
    int hostOpaque() { return hostOpaque; }
    Stop stop() { return stop; }
    Class<?> blocker() { return blocker; }
    boolean machines() { return machines; }
    List<T> models() { return models; }
}
