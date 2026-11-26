package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class RetainedLightRegistryTest {
    @Test
    void reusesUnchangedHandlesAndUpdatesWithTheSameHash() {
        var events = new ArrayList<String>();
        var handles = new AtomicLong(100);
        var lights = new RemixLightStore(null, 10,
                info -> {
                    events.add("create " + info.hash);
                    return handles.getAndIncrement();
                }, handle -> events.add("destroy " + handle), handle -> events.add("draw " + handle));
        var registry = lights.<String, Integer>registry(value -> LightInfo.builder().radiance(value, value, value).build());

        registry.reconcile(Map.of("torch", 12));
        registry.reconcile(Map.of("torch", 12));
        registry.drawAll();
        registry.reconcile(Map.of("torch", 14));
        registry.draw("torch");
        registry.reconcile(Map.of());
        registry.reconcile(Map.of("torch", 14));
        lights.clear();

        assertEquals(List.of("create 10", "draw 100", "destroy 100", "create 10", "draw 101", "destroy 101",
                "create 11", "destroy 102"), events);
        assertEquals(0, registry.size());
    }

    @Test
    void failedReplacementDoesNotDrawOrDestroyAnAlreadyReleasedHandle() {
        var destroyed = new ArrayList<Long>();
        var drawn = new ArrayList<Long>();
        var attempts = new AtomicLong();
        var lights = new RemixLightStore(null, 10, info -> {
                    if (attempts.getAndIncrement() == 1) throw new IllegalStateException("create failed");
                    return 100;
                }, destroyed::add, drawn::add);
        var registry = lights.<String, Integer>registry(value -> LightInfo.builder().build());

        registry.update("lamp", 1);
        assertThrows(IllegalStateException.class, () -> registry.update("lamp", 2));
        registry.drawAll();
        lights.clear();
        assertEquals(List.of(100L), destroyed);
        assertTrue(drawn.isEmpty());
    }

    @Test
    void environmentTextureSurvivesAFailedLightCleanup() {
        var events = new ArrayList<String>();
        var failDestroy = new java.util.concurrent.atomic.AtomicBoolean(true);
        var textures = new RemixTextureStore(info -> 20, file -> 20, handle -> events.add("destroy texture"));
        var lights = new RemixLightStore(textures, 10, info -> 21, handle -> {
            if (failDestroy.get()) throw new IllegalStateException("destroy light failed");
            events.add("destroy light");
        }, handle -> events.add("draw light"));
        var dome = new RemixDomeLight(info -> events.add("patch texture"), textures, lights);
        var layout = new RemixDomeLight.ImageLayout(1, 1, 0, 4);
        var pixels = ByteBuffer.allocateDirect(4);

        assertTrue(dome.upload(layout, 1f, pixels));
        assertFalse(dome.upload(layout, 1f, pixels));
        dome.draw();
        assertThrows(IllegalStateException.class, lights::clear);
        assertThrows(IllegalStateException.class, textures::clear);

        failDestroy.set(false);
        lights.clear();
        dome.close();
        assertEquals(List.of("patch texture", "draw light", "destroy light", "destroy texture"), events);
    }
}
