package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.LightInfo;
import com.nvidia.rtxremix.RemixAPI;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.ToLongFunction;

/** Owns one scene scope's native lights and their texture references on the render thread. */
public final class RemixLightStore {
    private final RemixTextureStore textures;
    private final ToLongFunction<LightInfo> create;
    private final LongConsumer destroy;
    private final LongConsumer draw;
    private final Set<Light> live = new LinkedHashSet<>();
    private final List<RetainedLightRegistry<?, ?>> registries = new ArrayList<>();
    private long nextHash;

    RemixLightStore(RemixAPI api, RemixTextureStore textures, long firstHash) {
        this(textures, firstHash, api::createLight, api::destroyLight, api::drawLightInstance);
    }

    RemixLightStore(RemixTextureStore textures, long firstHash,
            ToLongFunction<LightInfo> create, LongConsumer destroy, LongConsumer draw) {
        this.textures = textures;
        this.nextHash = firstHash;
        this.create = create;
        this.destroy = destroy;
        this.draw = draw;
    }

    public <K, S> RetainedLightRegistry<K, S> registry(Function<S, LightInfo> describe) {
        var registry = new RetainedLightRegistry<K, S>(this, describe);
        registries.add(registry);
        return registry;
    }

    long allocateHash() { return nextHash++; }

    Light create(LightInfo description, long hash) {
        long texture = description.domeExt == null ? 0 : description.domeExt.colorTexture;
        var reference = texture == 0 ? null : textures.reference(texture);
        description.hash = hash;
        long handle = create.applyAsLong(description);
        if (handle == 0) throw new IllegalStateException("Remix returned an empty light handle");
        var light = new Light(handle, reference);
        if (reference != null) reference.retain();
        live.add(light);
        return light;
    }

    void clear() {
        SceneCleanup.runAll(live.stream().map(light -> (Runnable) light::close).toArray(Runnable[]::new));
        registries.forEach(RetainedLightRegistry::forget);
    }

    final class Light implements AutoCloseable {
        private long handle;
        private final RemixTextureStore.Texture texture;

        private Light(long handle, RemixTextureStore.Texture texture) {
            this.handle = handle;
            this.texture = texture;
        }

        boolean isAlive() { return handle != 0; }

        void draw() {
            if (isAlive()) draw.accept(handle);
        }

        void retireAfterReplacement(Light replacement) {
            if (!isAlive()) return;
            // The same handle already refers to the new native light.
            if (handle == replacement.handle) releaseReference();
            else close();
        }

        @Override
        public void close() {
            if (!isAlive()) return;
            destroy.accept(handle);
            releaseReference();
        }

        private void releaseReference() {
            handle = 0;
            live.remove(this);
            if (texture != null) texture.release();
        }
    }
}
