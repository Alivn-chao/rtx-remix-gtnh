package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class RetainedLightRegistryTest {
    @Test
    void reusesUnchangedHandlesAndUpdatesWithTheSameHash() {
        var events = new ArrayList<String>();
        var ids = new AtomicLong(10);
        var handles = new AtomicLong(100);
        var registry = new RetainedLightRegistry<String, Integer>(ids::getAndIncrement,
                value -> LightInfo.builder().radiance(value, value, value).build(),
                info -> {
                    events.add("create " + info.hash);
                    return handles.getAndIncrement();
                }, handle -> events.add("destroy " + handle), handle -> events.add("draw " + handle));

        registry.reconcile(Map.of("torch", 12));
        registry.reconcile(Map.of("torch", 12));
        registry.drawAll();
        registry.reconcile(Map.of("torch", 14));
        registry.draw("torch");
        registry.reconcile(Map.of());
        registry.reconcile(Map.of("torch", 14));
        registry.clear();

        assertEquals(List.of("create 10", "draw 100", "destroy 100", "create 10", "draw 101", "destroy 101",
                "create 11", "destroy 102"), events);
        assertEquals(0, registry.size());
    }

    @Test
    void failedReplacementDoesNotDrawOrDestroyAnAlreadyReleasedHandle() {
        var destroyed = new ArrayList<Long>();
        var drawn = new ArrayList<Long>();
        var attempts = new AtomicLong();
        var registry = new RetainedLightRegistry<String, Integer>(() -> 10,
                value -> LightInfo.builder().build(), info -> {
                    if (attempts.getAndIncrement() == 1) throw new IllegalStateException("create failed");
                    return 100;
                }, destroyed::add, drawn::add);

        registry.update("lamp", 1);
        assertThrows(IllegalStateException.class, () -> registry.update("lamp", 2));
        registry.drawAll();
        registry.clear();
        assertEquals(List.of(100L), destroyed);
        assertTrue(drawn.isEmpty());
    }
}
