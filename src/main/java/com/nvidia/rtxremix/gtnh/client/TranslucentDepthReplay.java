package com.nvidia.rtxremix.gtnh.client;

import java.util.function.Consumer;

/** Replays the host's translucent draw with depth-only bindings. Host draw errors are never replayed. */
final class TranslucentDepthReplay {
    interface Pass extends AutoCloseable {
        void markDrawn();

        @Override
        void close();
    }

    private TranslucentDepthReplay() {}

    static boolean capture(Pass pass, Runnable draw, Consumer<Throwable> captureFailed) {
        boolean drew = false;
        try (pass) {
            draw.run();
            drew = true;
            pass.markDrawn();
            return true;
        } catch (RuntimeException | LinkageError error) {
            if (!drew) throw error;
            captureFailed.accept(error);
            return false;
        }
    }
}
