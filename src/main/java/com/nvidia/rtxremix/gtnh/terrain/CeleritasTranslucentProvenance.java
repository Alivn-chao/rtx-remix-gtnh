package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.block.Block;

import java.util.HashMap;
import java.util.Map;

/**
 * Experimental mesh-version-bound Pass-1 block provenance for Angelica / Celeritas chunk builds.
 *
 * <p>Records the section-local {@link Block} identity and metadata read from the build's
 * {@code IBlockAccess} / {@code WorldSlice} when {@code AngelicaChunkBuilderMeshingTask#drawBlock}
 * emits Pass-1 {@code Tessellator} vertices, then binds an immutable snapshot to the output's
 * {@code buildTime} at {@code finalizeSection}.
 */
public final class CeleritasTranslucentProvenance {
    public static final String ENABLED_PROPERTY = "rtxremix.gtnh.celeritasTranslucentProvenance";
    private static final boolean ENABLED = Boolean.getBoolean(ENABLED_PROPERTY);

    private CeleritasTranslucentProvenance() {}

    public static boolean enabled() {
        return ENABLED;
    }

    /** Immutable per-cell Pass-1 observation recorded during chunk meshing. */
    public record Entry(Block block, int meta, boolean trusted) {
        public static final Entry AMBIGUOUS = new Entry(null, -1, false);

        public boolean matches(Block liveBlock, int liveMeta) {
            return trusted && block != null && block == liveBlock && meta == liveMeta;
        }
    }

    /** Immutable build-version-bound snapshot of Pass-1 block observations for one 16x16x16 section. */
    public static final class SectionSnapshot {
        private final int buildTime;
        private final Map<Integer, Entry> entries;

        SectionSnapshot(int buildTime, Map<Integer, Entry> entries) {
            this.buildTime = buildTime;
            this.entries = Map.copyOf(entries);
        }

        public boolean matchesBuild(int meshBuildTime) {
            return buildTime == meshBuildTime;
        }

        public Entry at(int localX, int localY, int localZ) {
            if ((localX | localY | localZ) < 0 || localX >= 16 || localY >= 16 || localZ >= 16) {
                return null;
            }
            return entries.get(cellKey(localX, localY, localZ));
        }

        public boolean matches(int meshBuildTime, int localX, int localY, int localZ,
                Block liveBlock, int liveMeta) {
            if (buildTime != meshBuildTime || liveBlock == null) return false;
            var entry = at(localX, localY, localZ);
            return entry != null && entry.matches(liveBlock, liveMeta);
        }

        public static SectionSnapshotBuilder builder() {
            return new SectionSnapshotBuilder();
        }

        private static int cellKey(int localX, int localY, int localZ) {
            return (localX & 15) | ((localY & 15) << 4) | ((localZ & 15) << 8);
        }
    }

    /**
     * Accumulates Pass-1 block observations during one section build. Any override texture,
     * null/torn read, or contradictory repeated observation at the same cell downgrades that
     * cell to {@link Entry#AMBIGUOUS}.
     */
    public static final class SectionSnapshotBuilder {
        private final Map<Integer, Entry> entries = new HashMap<>();

        SectionSnapshotBuilder() {}

        public void recordPass1Draw(int localX, int localY, int localZ,
                Block beforeBlock, int beforeMeta, boolean beforeOverride,
                Block afterBlock, int afterMeta, boolean afterOverride) {
            if ((localX | localY | localZ) < 0 || localX >= 16 || localY >= 16 || localZ >= 16) {
                return;
            }
            Entry observed = (beforeOverride || afterOverride || beforeBlock == null
                    || beforeBlock != afterBlock || beforeMeta < 0 || beforeMeta > 15 || beforeMeta != afterMeta)
                    ? Entry.AMBIGUOUS : new Entry(beforeBlock, beforeMeta, true);
            int key = SectionSnapshot.cellKey(localX, localY, localZ);
            entries.merge(key, observed, (prev, next) ->
                    prev.trusted() && next.trusted() && prev.block() == next.block() && prev.meta() == next.meta()
                            ? prev : Entry.AMBIGUOUS);
        }

        public SectionSnapshot build(int buildTime) {
            return new SectionSnapshot(buildTime, entries);
        }
    }
}
