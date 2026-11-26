package com.nvidia.rtxremix.core;

/** Runs independent scene cleanup actions in order and preserves the original failure. */
public final class SceneCleanup {
    private SceneCleanup() {}

    public static void runAll(Runnable... actions) {
        Throwable failure = null;
        for (var action : actions) {
            try {
                action.run();
            } catch (RuntimeException | LinkageError error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof LinkageError error) throw error;
    }
}
