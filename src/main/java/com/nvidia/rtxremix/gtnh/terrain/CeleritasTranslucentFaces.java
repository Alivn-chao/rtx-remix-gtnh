package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.util.IIcon;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

/** The emitting block and selected atlas sprite for each quad in the published translucent vertex buffer. */
public final class CeleritasTranslucentFaces {
    public static final CeleritasTranslucentFaces EMPTY = new CeleritasTranslucentFaces(List.of());

    private final List<Face> faces;

    private CeleritasTranslucentFaces(List<Face> faces) {
        this.faces = List.copyOf(faces);
    }

    boolean covers(int quadCount) { return faces.size() == quadCount; }

    Face at(int quad) { return faces.get(quad); }

    record Face(int cell, CeleritasTranslucentCapture.SpriteBounds sprite) {
        int x() { return cell & 15; }
        int y() { return (cell >>> 4) & 15; }
        int z() { return cell >>> 8; }
    }

    /** Implemented by the Angelica/Celeritas build buffers when capture is enabled. */
    public interface Carrier {
        Builder remixGtnh$translucentFaces();
    }

    public static final class Builder {
        private final HashMap<Integer, ArrayList<Face>> buckets = new HashMap<>();
        private final IdentityHashMap<IIcon, CeleritasTranslucentCapture.SpriteBounds> sprites = new IdentityHashMap<>();
        private boolean complete = true;

        public void reset() {
            buckets.clear();
            sprites.clear();
            complete = true;
        }

        public void record(int bucket, int firstVertex, int x, int y, int z, IIcon sprite) {
            var bounds = sprites.computeIfAbsent(sprite, CeleritasTranslucentCapture.SpriteBounds::of);
            record(bucket, firstVertex, x, y, z, bounds);
        }

        void record(int bucket, int firstVertex, int x, int y, int z, CeleritasTranslucentCapture.SpriteBounds sprite) {
            if (!complete) return;
            var faces = buckets.computeIfAbsent(bucket, ignored -> new ArrayList<>());
            if (firstVertex != faces.size() * 4 || (x | y | z) < 0 || x >= 16 || y >= 16 || z >= 16) {
                complete = false;
                return;
            }
            faces.add(new Face(x | (y << 4) | (z << 8), sprite));
        }

        public CeleritasTranslucentFaces build(int... vertexCounts) {
            if (!complete || buckets.isEmpty()) return null;
            var merged = new ArrayList<Face>();
            int matchedBuckets = 0;
            for (int bucket = 0; bucket < vertexCounts.length; bucket++) {
                var faces = buckets.get(bucket);
                if (vertexCounts[bucket] != (faces == null ? 0 : faces.size() * 4)) return null;
                if (faces != null) {
                    merged.addAll(faces);
                    matchedBuckets++;
                }
            }
            return matchedBuckets == buckets.size() ? new CeleritasTranslucentFaces(merged) : null;
        }
    }
}
