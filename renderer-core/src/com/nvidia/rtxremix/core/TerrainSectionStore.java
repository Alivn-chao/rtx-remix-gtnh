package com.nvidia.rtxremix.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Publishes render-thread section assets and retires replacements in dependency order. */
public final class TerrainSectionStore<A> {
    public record Resident<A>(TerrainSection section, int buildTime, A assets) {}

    private final Map<Long, Resident<A>> active = new HashMap<>();
    private final Iterable<Resident<A>> residents = Collections.unmodifiableCollection(active.values());
    private final Consumer<A> retire;
    private final Consumer<A> discard;
    private final Consumer<A> clearHostResources;
    private final BiConsumer<A, A> changed;
    private long generation;

    public TerrainSectionStore(Consumer<A> retire, Consumer<A> discard, Consumer<A> clearHostResources,
            BiConsumer<A, A> changed) {
        this.retire = retire;
        this.discard = discard;
        this.clearHostResources = clearHostResources;
        this.changed = changed;
    }

    public boolean accepts(TerrainSection section, int buildTime) {
        var current = active.get(section.key());
        return !section.isDisposed() && (current == null || current.section().owner() != section.owner()
                || current.buildTime() <= buildTime);
    }

    public void publish(TerrainSection section, int buildTime, Supplier<A> upload) {
        publish(section, buildTime, () -> true, upload);
    }

    void publish(TerrainSection section, int buildTime, BooleanSupplier currentCapture, Supplier<A> upload) {
        if (!accepts(section, buildTime)) return;
        long transactionGeneration = generation;
        var replacement = upload.get();
        if (generation != transactionGeneration || !currentCapture.getAsBoolean() || !accepts(section, buildTime)) {
            discard.accept(replacement);
            return;
        }
        long key = section.key();
        var old = active.get(key);
        if (old != null) {
            try {
                retire.accept(old.assets());
            } catch (RuntimeException | LinkageError error) {
                try {
                    discard.accept(replacement);
                } catch (RuntimeException | LinkageError cleanup) {
                    if (cleanup != error) error.addSuppressed(cleanup);
                }
                throw error;
            }
        }
        active.put(key, new Resident<>(section, buildTime, replacement));
        changed.accept(old == null ? null : old.assets(), replacement);
    }

    public void pruneDisposed() {
        for (var iterator = active.values().iterator(); iterator.hasNext();) {
            var resident = iterator.next();
            if (!resident.section().isDisposed()) continue;
            retire.accept(resident.assets());
            iterator.remove();
            changed.accept(resident.assets(), null);
        }
    }

    public Iterable<Resident<A>> residents() { return residents; }

    Resident<A> resident(long sectionKey) { return active.get(sectionKey); }

    public int size() { return active.size(); }

    /** The scene owns the native mesh teardown. Drop the remaining host resources separately. */
    public void clearHostResources() {
        generation++;
        var releases = new ArrayList<Runnable>(active.size());
        for (var resident : active.values()) {
            releases.add(() -> {
                clearHostResources.accept(resident.assets());
                active.remove(resident.section().key(), resident);
            });
        }
        SceneCleanup.runAll(releases.toArray(Runnable[]::new));
    }
}
