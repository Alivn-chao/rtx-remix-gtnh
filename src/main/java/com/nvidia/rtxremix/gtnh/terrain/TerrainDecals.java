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

/** Finds legacy coplanar terrain decals before converting host vertex data. */
final class TerrainDecals {
    private TerrainDecals() {}

    static List<TerrainSurface> split(List<TerrainSurface> sources, IIcon base, IIcon overlay) {
        return split(sources, base, overlay, null);
    }

    static List<TerrainSurface> split(List<TerrainSurface> sources, IIcon base, IIcon overlay, SpriteLookup sprites) {
        boolean grass = base != null && overlay != null;
        if (!grass && sprites == null) return sources;
        var grassBases = new HashSet<Face>();
        var overlayFaces = new HashSet<Face>();
        var corners = new Vector3f[]{new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
        for (var source : sources) {
            if (!canHaveDecals(source)) continue;
            var bytes = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            var format = source.format();
            int quadBytes = 4 * format.stride;
            for (int offset = 0; offset < bytes.limit(); offset += quadBytes) {
                if (grass && usesSprite(bytes, format, offset, base)) {
                    var face = face(bytes, format, offset, corners);
                    if (face != null) grassBases.add(face);
                }
                if (sprites != null && isOverlay(bytes, format, offset, sprites)) {
                    var face = face(bytes, format, offset, corners);
                    if (face != null) overlayFaces.add(face);
                }
            }
        }
        var overlayBases = findOverlayBases(sources, sprites, overlayFaces, corners);
        if (grassBases.isEmpty() && overlayBases.isEmpty()) return sources;

        var result = new ArrayList<TerrainSurface>(sources.size());
        for (var source : sources) {
            if (!canHaveDecals(source)) {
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
                boolean grassDecal = !grassBases.isEmpty() && usesSprite(bytes, format, offset, overlay)
                        && grassBases.contains(face(bytes, format, offset, corners));
                boolean spriteDecal = !overlayBases.isEmpty() && isOverlay(bytes, format, offset, sprites)
                        && overlayBases.contains(face(bytes, format, offset, corners));
                if (grassDecal || spriteDecal) {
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

    private static HashSet<Face> findOverlayBases(List<TerrainSurface> sources, SpriteLookup sprites,
            HashSet<Face> overlayFaces, Vector3f[] corners) {
        var bases = new HashSet<Face>();
        if (overlayFaces.isEmpty()) return bases;
        for (var source : sources) {
            if (!canHaveDecals(source)) continue;
            var bytes = ByteBuffer.wrap(source.data()).order(ByteOrder.LITTLE_ENDIAN);
            var format = source.format();
            for (int offset = 0; offset < bytes.limit(); offset += 4 * format.stride) {
                var sprite = spriteAt(bytes, format, offset, sprites);
                if (sprite == null || sprite.overlay() || !usesSprite(bytes, format, offset, sprite.icon())) continue;
                var face = face(bytes, format, offset, corners);
                if (face != null && overlayFaces.contains(face)) bases.add(face);
            }
        }
        return bases;
    }

    private static boolean isOverlay(ByteBuffer bytes, TerrainVertexFormat format, int offset, SpriteLookup sprites) {
        var sprite = spriteAt(bytes, format, offset, sprites);
        return sprite != null && sprite.overlay() && usesSprite(bytes, format, offset, sprite.icon());
    }

    private static AtlasMaterials.DecalSprite spriteAt(ByteBuffer bytes, TerrainVertexFormat format, int first,
            SpriteLookup sprites) {
        int opposite = first + 2 * format.stride;
        return sprites.at((format.readUv(bytes, first, 0) + format.readUv(bytes, opposite, 0)) * 0.5f,
                (format.readUv(bytes, first, 1) + format.readUv(bytes, opposite, 1)) * 0.5f);
    }

    private static boolean canHaveDecals(TerrainSurface source) {
        return !source.prepared() && (source.layer() == TerrainScene.Layer.SOLID
                || source.layer() == TerrainScene.Layer.CUTOUT || source.layer() == TerrainScene.Layer.GRASS_BLOCK
                || source.layer() == TerrainScene.Layer.MACHINE);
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

    private static Face face(ByteBuffer bytes, TerrainVertexFormat format, int offset, Vector3f[] corners) {
        for (int i = 0; i < corners.length; i++) format.readPosition(bytes, offset + i * format.stride, corners[i]);
        // Grass, GregTech ores, and GregTech hatch overlays use axis-aligned quads with the same bounds as the base.
        for (int axis = 0; axis <= 2; axis++) {
            float plane = corners[0].get(axis);
            if (plane != corners[1].get(axis) || plane != corners[2].get(axis)
                    || plane != corners[3].get(axis)) continue;
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            float minA = Float.POSITIVE_INFINITY, maxA = Float.NEGATIVE_INFINITY;
            float minB = Float.POSITIVE_INFINITY, maxB = Float.NEGATIVE_INFINITY;
            for (var corner : corners) {
                minA = Math.min(minA, corner.get(a));
                maxA = Math.max(maxA, corner.get(a));
                minB = Math.min(minB, corner.get(b));
                maxB = Math.max(maxB, corner.get(b));
            }
            if (!(maxA > minA && maxB > minB)) return null;
            float area = (corners[1].get(a) - corners[0].get(a)) * (corners[2].get(b) - corners[0].get(b))
                    - (corners[2].get(a) - corners[0].get(a)) * (corners[1].get(b) - corners[0].get(b));
            if (area == 0) return null;
            return new Face(area > 0 ? axis + 1 : -axis - 1,
                    plane + 0.0f, minA + 0.0f, maxA + 0.0f, minB + 0.0f, maxB + 0.0f);
        }
        return null;
    }

    static void writeBounds(ByteBuffer vertices, int count, IIcon icon) {
        writeBounds(vertices, count, icon, (u, v) -> null);
    }

    static void writeBounds(ByteBuffer vertices, int count, IIcon grass, SpriteLookup sprites) {
        int stride = HardcodedVertex.STRIDE;
        for (int first = 0; first < count * stride; first += 4 * stride) {
            int opposite = first + 2 * stride;
            var sprite = sprites.at((vertices.getFloat(first + 24) + vertices.getFloat(opposite + 24)) * 0.5f,
                    (vertices.getFloat(first + 28) + vertices.getFloat(opposite + 28)) * 0.5f);
            IIcon icon = sprite != null && sprite.overlay() ? sprite.icon() : grass;
            if (icon == null) continue;
            int min = HardcodedVertex.packHalf2x16(icon.getMinU(), icon.getMinV());
            int max = HardcodedVertex.packHalf2x16(icon.getMaxU(), icon.getMaxV());
            for (int offset = first; offset < first + 4 * stride; offset += stride) {
                vertices.putInt(offset + 36, min).putInt(offset + 40, max);
            }
        }
    }

    interface SpriteLookup {
        AtlasMaterials.DecalSprite at(float u, float v);
    }

    private record Face(int direction, float plane, float minA, float maxA, float minB, float maxB) {}
}
