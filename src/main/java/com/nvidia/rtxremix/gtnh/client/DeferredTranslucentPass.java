package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.core.ChunkManager.TranslucentCoverage;

/** A late scene can own at most one host draw. An unverified draw vetoes direct output for the frame. */
final class DeferredTranslucentPass {
    private enum State { EMPTY, CAPTURING, OWNED, MIXED, HOST }
    private State state = State.EMPTY;

    void reset() { state = State.EMPTY; }
    boolean untouched() { return state == State.EMPTY; }
    boolean permitsDirect() { return untouched() || state == State.OWNED; }
    boolean capturedMixed() { return state == State.MIXED; }

    // The final resident lists are collected after the second terrain preparation. A
    // changed or missing build must veto the reuse even if the original draw was owned.
    boolean canReuseDepth(boolean depthOnly, boolean complete, boolean water, boolean glass,
            boolean clearGlass, boolean fallback, boolean unresolved) {
        // Only a homogeneous Pass 1 can recover the surface class from a single
        // depth delta. Cutout clear glass has a distinct, potentially hidden mask.
        return state == State.OWNED && depthOnly && complete && water != glass
                && !clearGlass && !fallback && !unresolved;
    }
    void requireHost() { state = State.HOST; }

    boolean begin() {
        if (!untouched()) {
            requireHost();
            return false;
        }
        state = State.CAPTURING;
        return true;
    }

    boolean capturing() { return state == State.CAPTURING; }

    void finish(TranslucentCoverage coverage) {
        state = !capturing() ? State.HOST : switch (coverage) {
            case OWNED -> State.OWNED;
            case HOST_MATERIAL -> State.MIXED;
            default -> State.HOST;
        };
    }
}
