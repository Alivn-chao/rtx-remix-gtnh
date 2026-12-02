package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.util.IIcon;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;

/** Finds the legacy grass equivalent of an upstream coplanar terrain decal. */
final class TerrainDecals {
    private TerrainDecals() {}

    static List<TerrainSurface> split(List<TerrainSurface> sources, IIcon base, IIcon overlay) {
        if (base == null || overlay == null) return sources;
        var bases = new HashSet<Face>();
        var corners = new Vector3f[]{new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
        for (var source : sources) {
            if (!canHaveGrass(source)) continue;
            var bytes = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            var format = source.format();
            int quadBytes = 4 * format.stride;
            for (int offset = 0; offset < bytes.limit(); offset += quadBytes) {
                if (!usesSprite(bytes, format, offset, base)) continue;
                var face = side(bytes, format, offset, corners);
                if (face != null) bases.add(face);
            }
        }
        if (bases.isEmpty()) return sources;

        var result = new ArrayList<TerrainSurface>(sources.size());
        for (var source : sources) {
            if (!canHaveGrass(source)) {
                result.add(source);
                continue;
            }
            var bytes = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            var format = source.format();
            int quadBytes = 4 * format.stride;
            int quads = bytes.limit() / quadBytes;
            var decals = new BitSet();
            for (int quad = 0; quad < quads; quad++) {
                int offset = quad * quadBytes;
                if (usesSprite(bytes, format, offset, overlay) && bases.contains(side(bytes, format, offset, corners))) {
                    decals.set(quad);
                }
            }
            if (decals.isEmpty()) {
                result.add(source);
                continue;
            }
            byte[] retained = new byte[(quads - decals.cardinality()) * quadBytes];
            byte[] separated = new byte[decals.cardinality() * quadBytes];
            int retainedOffset = 0, decalOffset = 0;
            for (int quad = 0; quad < quads; quad++) {
                if (decals.get(quad)) {
                    System.arraycopy(source.data(), quad * quadBytes, separated, decalOffset, quadBytes);
                    decalOffset += quadBytes;
                } else {
                    System.arraycopy(source.data(), quad * quadBytes, retained, retainedOffset, quadBytes);
                    retainedOffset += quadBytes;
                }
            }
            if (retained.length != 0) {
                result.add(new TerrainSurface(format, source.layer(), retained, false, source.media()));
            }
            result.add(new TerrainSurface(format, TerrainScene.Layer.DECAL, separated));
        }
        return result;
    }

    private static boolean canHaveGrass(TerrainSurface source) {
        return !source.prepared() && (source.layer() == TerrainScene.Layer.SOLID
                || source.layer() == TerrainScene.Layer.CUTOUT || source.layer() == TerrainScene.Layer.GRASS_BLOCK);
    }

    private static boolean usesSprite(ByteBuffer bytes, TerrainVertexFormat format, int offset, IIcon icon) {
        float tolerance = format == TerrainVertexFormat.COMPACT ? 1f / 131072 : 0f;
        for (int i = 0; i < 4; i++) {
            int vertex = offset + i * format.stride;
            float u = format.readUv(bytes, vertex, 0), v = format.readUv(bytes, vertex, 1);
            if (!(u >= icon.getMinU() - tolerance && u <= icon.getMaxU() + tolerance
                    && v >= icon.getMinV() - tolerance && v <= icon.getMaxV() + tolerance)) return false;
        }
        return true;
    }

    private static Face side(ByteBuffer bytes, TerrainVertexFormat format, int offset, Vector3f[] corners) {
        for (int i = 0; i < corners.length; i++) format.readPosition(bytes, offset + i * format.stride, corners[i]);
        // The legacy grass overlay is an axis-aligned side using the same four corners as its base.
        for (int axis = 0; axis <= 2; axis += 2) {
            float plane = corners[0].get(axis);
            if (plane != corners[1].get(axis) || plane != corners[2].get(axis)
                    || plane != corners[3].get(axis)) continue;
            int horizontalAxis = 2 - axis;
            float minH = Float.POSITIVE_INFINITY, maxH = Float.NEGATIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
            for (var corner : corners) {
                minH = Math.min(minH, corner.get(horizontalAxis));
                maxH = Math.max(maxH, corner.get(horizontalAxis));
                minY = Math.min(minY, corner.y);
                maxY = Math.max(maxY, corner.y);
            }
            if (!(maxH > minH && maxY > minY)) return null;
            float area = (corners[1].get(horizontalAxis) - corners[0].get(horizontalAxis)) * (corners[2].y - corners[0].y)
                    - (corners[2].get(horizontalAxis) - corners[0].get(horizontalAxis)) * (corners[1].y - corners[0].y);
            if (area == 0) return null;
            return new Face(area > 0 ? axis + 1 : -axis - 1, plane, minH, maxH, minY, maxY);
        }
        return null;
    }

    static void writeBounds(ByteBuffer vertices, int count, IIcon icon) {
        int min = HardcodedVertex.packHalf2x16(icon.getMinU(), icon.getMinV());
        int max = HardcodedVertex.packHalf2x16(icon.getMaxU(), icon.getMaxV());
        for (int offset = 0; offset < count * HardcodedVertex.STRIDE; offset += HardcodedVertex.STRIDE) {
            vertices.putInt(offset + 36, min).putInt(offset + 40, max);
        }
    }

    private record Face(int direction, float plane, float minH, float maxH, float minY, float maxY) {}
}
