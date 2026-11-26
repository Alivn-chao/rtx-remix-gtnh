package com.nvidia.rtxremix.core;

/** Render-thread barrier between replacing an atlas and accepting mesh UVs from the host. */
public final class TerrainReloadBarrier {
    private long requested;
    private long rebuilt;

    public void atlasChanged() { requested++; }

    public boolean pending() { return rebuilt != requested; }

    public long beginHostReload() { return requested; }

    public void endHostReload(long atlasGeneration) {
        rebuilt = Math.max(rebuilt, atlasGeneration);
    }

    public void cancel() { rebuilt = requested; }
}
