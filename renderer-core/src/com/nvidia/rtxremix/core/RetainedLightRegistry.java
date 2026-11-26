package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.RemixAPI;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;

/** Render-thread ownership of analytic lights with stable Remix IDs. */
public final class RetainedLightRegistry<K, S> {
    private final Map<K, Light<S>> lights = new HashMap<>();
    private final LongSupplier allocateHash;
    private final Function<S, LightInfo> describe;
    private final ToLongFunction<LightInfo> create;
    private final LongConsumer destroy;
    private final LongConsumer draw;

    public RetainedLightRegistry(RemixAPI api, LongSupplier allocateHash, Function<S, LightInfo> describe) {
        this(allocateHash, describe, api::createLight, api::destroyLight, api::drawLightInstance);
    }

    RetainedLightRegistry(LongSupplier allocateHash, Function<S, LightInfo> describe,
            ToLongFunction<LightInfo> create, LongConsumer destroy, LongConsumer draw) {
        this.allocateHash = allocateHash;
        this.describe = describe;
        this.create = create;
        this.destroy = destroy;
        this.draw = draw;
    }

    public void reconcile(Map<K, S> selected) {
        var it = lights.entrySet().iterator();
        while (it.hasNext()) {
            var item = it.next();
            if (!selected.containsKey(item.getKey())) {
                release(item.getValue());
                it.remove();
            }
        }
        selected.forEach(this::update);
    }

    public void update(K key, S state) {
        var light = lights.computeIfAbsent(key, unused -> new Light<>(allocateHash.getAsLong()));
        if (light.handle != 0 && Objects.equals(state, light.state)) return;

        LightInfo info = describe.apply(state);
        info.hash = light.hash;
        // The SDK updates analytic lights by recreating them with the same hash.
        release(light);
        light.handle = create.applyAsLong(info);
        light.state = state;
    }

    public void drawAll() {
        for (var light : lights.values()) {
            if (light.handle != 0) draw.accept(light.handle);
        }
    }

    public void draw(K key) {
        var light = lights.get(key);
        if (light != null && light.handle != 0) draw.accept(light.handle);
    }

    public void remove(K key) {
        var light = lights.get(key);
        if (light == null) return;
        release(light);
        lights.remove(key);
    }

    public int size() { return lights.size(); }

    public void clear() {
        var cleanup = lights.keySet().stream()
                .map(key -> (Runnable) () -> remove(key)).toArray(Runnable[]::new);
        SceneCleanup.runAll(cleanup);
    }

    private void release(Light<S> light) {
        if (light.handle == 0) return;
        destroy.accept(light.handle);
        light.handle = 0;
    }

    private static final class Light<S> {
        private final long hash;
        private long handle;
        private S state;

        private Light(long hash) { this.hash = hash; }
    }
}
