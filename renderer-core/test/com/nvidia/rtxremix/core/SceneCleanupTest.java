package com.nvidia.rtxremix.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SceneCleanupTest {
    @Test
    void executesLaterOwnersEvenWhenEarlierNativeCleanupFails() {
        var events = new ArrayList<String>();
        var first = new IllegalStateException("finish frame");
        var second = new UnsatisfiedLinkError("release terrain");

        var error = assertThrows(IllegalStateException.class, () -> SceneCleanup.runAll(
                () -> { throw first; },
                () -> events.add("entities"),
                () -> { throw second; },
                () -> events.add("interop")));

        assertSame(first, error);
        assertArrayEquals(new Throwable[] {second}, error.getSuppressed());
        assertEquals(List.of("entities", "interop"), events);
    }
}
