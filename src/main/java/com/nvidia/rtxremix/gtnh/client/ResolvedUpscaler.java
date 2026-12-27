package com.nvidia.rtxremix.gtnh.client;

import java.util.function.Function;

/** Tracks deferred Runtime preset changes using acquired images, never a pending UI value. */
final class ResolvedUpscaler {
    private static final int LAST_CHECK = 32;
    private final Function<String, String> read;
    private int acquired;
    private int resizeCooldown;
    private String mode;

    ResolvedUpscaler(Function<String, String> read) {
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
        } else if (resizeCooldown > 0 && --resizeCooldown == 0 && acquired == LAST_CHECK) {
            settingsChanged();
        }
        // Writes and preset callbacks can resolve on different frames. Check 1, 2, 4, 8, 16, 32.
        if (acquired < LAST_CHECK && Integer.bitCount(++acquired) == 1) refresh();
        return reconstructed();
    }

    private void refresh() {
        String value;
        try {
            value = read.apply(GraphicsSettings.Option.UPSCALER.key);
        } catch (RuntimeException | LinkageError unavailable) {
            // Preserve the last known mode. Later scheduled samples can still recover.
            return;
        }
        if (value != null && switch (value) {
            case "0", "1", "2", "3", "4" -> true;
            default -> false;
        }) mode = value;
    }

    boolean reconstructed() { return GraphicsSettings.reconstructedColor(mode); }

    String mode() { return mode == null ? "n/a" : mode; }
}
