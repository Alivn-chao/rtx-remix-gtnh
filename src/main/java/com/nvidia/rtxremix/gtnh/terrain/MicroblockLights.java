package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Optional ForgeMultipart adapter. Its captured quads supply the light geometry. */
final class MicroblockLights {
    private static final ClassValue<PartAccess> PARTS = new ClassValue<>() {
        @Override protected PartAccess computeValue(Class<?> type) {
            for (Class<?> parent = type; parent != null; parent = parent.getSuperclass()) {
                if (parent.getName().equals("codechicken.microblock.Microblock")) {
                    try {
                        return new PartAccess(type.getMethod("getIMaterial"), type.getMethod("getBounds"));
                    } catch (NoSuchMethodException unavailable) {
                        return PartAccess.NONE;
                    }
                }
            }
            return PartAccess.NONE;
        }
    };

    private MicroblockLights() {}

    static List<Part> read(List<?> parts, AtlasMaterials atlas) {
        var lights = new ArrayList<Part>();
        for (int index = 0; index < parts.size(); index++) {
            var part = parts.get(index);
            if (part == null) continue;
            try {
                var access = PARTS.get(part.getClass());
                if (access == PartAccess.NONE) continue;
                var material = access.material().invoke(part);
                if (material == null) continue;
                var type = material.getClass();
                var block = (Block) type.getMethod("block").invoke(material);
                int meta = ((Number) type.getMethod("meta").invoke(material)).intValue();
                int level = Math.min(15, ((Number) type.getMethod("getLightValue").invoke(material)).intValue());
                var fixture = fixtureFor(block, meta, level, atlas);
                if (fixture == null) continue;

                var bounds = access.bounds().invoke(part);
                if (bounds == null) continue;
                var boundsType = bounds.getClass();
                var min = Point.read(boundsType.getField("min").get(bounds));
                var max = Point.read(boundsType.getField("max").get(bounds));
                if (!min.validMinimum(max)) continue;
                var icons = new IIcon[6];
                for (int side = 0; side < icons.length; side++) icons[side] = block.getIcon(side, meta);
                lights.add(new Part(index + 1, min, max, icons, fixture, true));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // Unknown parts keep their ordinary lighting path.
            }
        }
        return lights;
    }

    static ModLampColors.Fixture fixtureFor(Block block, int meta, int level, AtlasMaterials atlas) {
        if (block == null) return null;
        var kind = ModLampColors.kind(block);
        if (kind == ModLampColors.Kind.ANTI_BLOCK) {
            return ModLampColors.antiBlockPanel(meta, meta == 0 || atlas == null ? null : atlas.lightColor(block, meta));
        }
        int clamped = Math.min(15, level);
        if (clamped <= 0) return null;
        if (kind.isDecorative()) {
            return ModLampColors.tintedBlock(clamped, block.getRenderColor(meta & 15));
        }
        return texturedFixture(clamped, block, meta, atlas);
    }

    private static ModLampColors.Fixture texturedFixture(int level, Block block, int meta, AtlasMaterials atlas) {
        var color = atlas == null ? null : atlas.lightColor(block, meta);
        return new ModLampColors.Fixture(color == null ? BlockLightColor.NEUTRAL : color, level, -1, 0);
    }

    record Part(int partSlot, Point min, Point max, IIcon[] icons, ModLampColors.Fixture fixture, boolean screen) {
        boolean matches(TerrainFaceLayers.Face face, ByteBuffer vertices, int first, int owner) {
            int axis = Math.abs(face.direction()) - 1;
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            int plane = face.plane() - cell(owner, axis);
            int inside = plane - (face.direction() > 0 ? 1 : 0);
            if (inside < min.at(axis) || inside >= max.at(axis)
                    || face.minimumA() - cell(owner, a) < min.at(a) || face.maximumA() - cell(owner, a) > max.at(a)
                    || face.minimumB() - cell(owner, b) < min.at(b) || face.maximumB() - cell(owner, b) > max.at(b)) {
                return false;
            }
            var icon = icons[direction(face.direction()).ordinal()];
            return TerrainFaceLayers.usesIcon(vertices, first, icon);
        }
    }

    static ForgeDirection direction(int signedAxis) {
        return switch (signedAxis) {
            case -1 -> ForgeDirection.WEST;
            case 1 -> ForgeDirection.EAST;
            case -2 -> ForgeDirection.DOWN;
            case 2 -> ForgeDirection.UP;
            case -3 -> ForgeDirection.NORTH;
            default -> ForgeDirection.SOUTH;
        };
    }

    private static int cell(int owner, int axis) { return (owner >> (axis * 4) & 15) * 4096; }

    record Point(int x, int y, int z) {
        static Point read(Object vector) throws ReflectiveOperationException {
            var type = vector.getClass();
            return new Point(grid(type.getField("x").getDouble(vector)), grid(type.getField("y").getDouble(vector)),
                    grid(type.getField("z").getDouble(vector)));
        }

        private static int grid(double coordinate) {
            if (!(coordinate >= 0 && coordinate <= 1)) throw new IllegalArgumentException("Part leaves its cell");
            return (int) Math.round(coordinate * 4096);
        }

        int at(int axis) { return axis == 0 ? x : axis == 1 ? y : z; }

        boolean validMinimum(Point max) { return x < max.x && y < max.y && z < max.z; }
    }

    private record PartAccess(Method material, Method bounds) {
        private static final PartAccess NONE = new PartAccess(null, null);
    }
}
