package com.nvidia.rtxremix.core;

import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Schedules captured sections and owns their render-thread residency. */
public final class ChunkManager<F, S, A> {
    public interface Host<F, S, A> {
        boolean prepareMaterials(F frame);
        List<S> splitSurfaces(List<S> surfaces);
        A buildSection(F frame, TerrainSection section, List<S> surfaces);
        void requestRebuild(F frame, TerrainSection section);
        void retireSection(A assets);
        void discardSection(A assets);
        void releaseHostSection(A assets);
        void sectionChanged(A previous, A replacement);
    }

    public record CaptureStatus(int pending, long bytes, boolean asynchronous, int preparing, int deferred) {}

    private final RemixMeshStore meshes;
    private final Host<F, S, A> host;
    private final SectionCapture<S> capture;
    private final TerrainSectionStore<A> sections;
    private long generation;

    ChunkManager(RemixMeshStore meshes, Host<F, S, A> host, boolean asynchronous, UnaryOperator<S> prepare) {
        this.meshes = meshes;
        this.host = host;
        capture = new SectionCapture<>(asynchronous, prepare);
        sections = new TerrainSectionStore<>(host::retireSection, host::discardSection, host::releaseHostSection,
                host::sectionChanged);
    }

    public boolean accepts(TerrainSection section, int buildTime) {
        return sections.accepts(section, buildTime) && !capture.hasNewerBuild(section, buildTime);
    }

    public void accept(TerrainSection section, int buildTime, long bytes, long preparedBytes, Supplier<List<S>> copy) {
        if (accepts(section, buildTime)) capture.accept(section, buildTime, bytes, preparedBytes, copy);
    }

    /** Runs before draw. A reentrant scene transition invalidates the old frame. */
    public boolean update(F frame, double x, double y, double z) {
        long frameGeneration = generation;
        meshes.releaseReady();
        capture.pruneDisposed();
        sections.pruneDisposed();
        if (capture.pendingCount() != 0 && host.prepareMaterials(frame) && generation == frameGeneration) {
            capture.upload(x, y, z, meshes::hasUploadBudget, host::splitSurfaces, (snapshot, surfaces) ->
                    sections.publish(snapshot.section(), snapshot.buildTime(),
                            () -> host.buildSection(frame, snapshot.section(), surfaces)));
        }
        if (generation != frameGeneration) return false;
        capture.drainRecaptures(meshes.hasUploadBudget(), section -> host.requestRebuild(frame, section));
        return generation == frameGeneration;
    }

    public Iterable<TerrainSectionStore.Resident<A>> residents() { return sections.residents(); }
    public int residentCount() { return sections.size(); }

    public CaptureStatus captureStatus() {
        return new CaptureStatus(capture.pendingCount(), capture.pendingBytes(), capture.async(),
                capture.preparingCount(), capture.deferredCount());
    }

    void discardCapture() {
        generation++;
        capture.clear();
    }

    void releaseResidents() { sections.clearHostResources(); }

    void closeCapture() { capture.close(); }
}
