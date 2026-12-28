package com.nvidia.rtxremix.gtnh.client;

import java.util.function.ToIntBiFunction;

/** Tracks deferred Runtime preset changes using acquired images, never a pending UI value. */
final class ResolvedUpscaler {
    private static final int LAST_BURST_CHECK = 32;
    private static final int POLL_INTERVAL = 60;
    private final ToIntBiFunction<String, byte[]> read;
    private final byte[] buffer = new byte[2];
    private int acquired;
    private int resizeCooldown;
    private String mode;

    ResolvedUpscaler(ToIntBiFunction<String, byte[]> read) {
        this.read = read;
        refresh();
    }

    void settingsChanged() {
        acquired = 0;
    }

    boolean onImage(boolean dimensionsChanged) {
        // A changing primary resolution must not turn this into a JNI read on every frame.
        if (dimensionsChanged) {
            resizeCooldown = 2;
        } else if (resizeCooldown > 0 && --resizeCooldown == 0 && acquired >= LAST_BURST_CHECK) {
            settingsChanged();
        }
        // Writes and preset callbacks can resolve on different frames. Check 1, 2, 4, 8, 16, 32.
        if (acquired < LAST_BURST_CHECK) {
            if (Integer.bitCount(++acquired) == 1) refresh();
        } else if (++acquired == LAST_BURST_CHECK + POLL_INTERVAL) {
            // Debounce only the extra resize burst. Continuously changing depth dimensions
            // must not starve normal polling of Runtime-side changes (including native <-> DLAA).
            acquired = LAST_BURST_CHECK;
            refresh();
        }
        return reconstructed();
    }

    private void refresh() {
        // A partial response cannot inherit a digit or terminator from the previous sample.
        buffer[0] = 0;
        buffer[1] = -1;
        int size;
        try {
            size = read.applyAsInt(GraphicsSettings.Option.UPSCALER.key, buffer);
        } catch (RuntimeException | LinkageError unavailable) {
            // Preserve the last known mode. Later scheduled samples can still recover.
            return;
        }
        // RemixAPI reports the required size including NUL. A short buffer can contain old bytes.
        if (size != buffer.length || buffer[1] != 0) return;
        mode = switch (buffer[0]) {
            case '0' -> "0";
            case '1' -> "1";
            case '2' -> "2";
            case '3' -> "3";
            case '4' -> "4";
            default -> mode;
        };
    }

    boolean reconstructed() { return GraphicsSettings.reconstructedColor(mode); }

    String mode() { return mode == null ? "n/a" : mode; }
}
