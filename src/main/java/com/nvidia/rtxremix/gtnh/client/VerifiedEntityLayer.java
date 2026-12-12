package com.nvidia.rtxremix.gtnh.client;

/** Tracks a single interned opaque Angelica layer, learned only on a normal host draw. */
final class VerifiedEntityLayer {
    private Object seen, approved;
    private boolean ambiguous, armed, handled;

    void observe(Object layer) {
        if (seen != null && seen != layer) ambiguous = true;
        seen = layer;
    }

    void approve(boolean matched) {
        approved = matched && !ambiguous ? seen : null;
    }

    boolean ready() { return approved != null; }

    void arm() { armed = true; }

    boolean accepts(Object layer) {
        return armed && approved != null && approved == layer;
    }

    void handled() { handled = true; }

    void beginFrame() {
        if (armed && !handled) approved = null;
        seen = null;
        ambiguous = armed = handled = false;
    }
}
