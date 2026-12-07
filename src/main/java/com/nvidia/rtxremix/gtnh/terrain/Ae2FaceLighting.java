package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.core.TerrainSection;
import com.nvidia.rtxremix.core.TranslucentMediaBoundary;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** Resolves the client-side AE2 render state for a captured face while publishing its section. */
final class Ae2FaceLighting {
    enum Power { SPRITE, DISPLAY, DISPLAY_SIDE, DRIVE, DRIVE_CHASSIS, DRIVE_SLOT, CONTROLLER_BASE, CONTROLLER_OVERLAY }
    enum State { ON, OFF, UNRELATED }

    private static final ClassValue<Method> PART = method("getPart", ForgeDirection.class);
    private static final ClassValue<Method> POWERED = method("isPowered");
    private static final ClassValue<Method> DISPLAY_LIGHT = method("getLightLevel");

    private final World world;
    private final TerrainSection section;
    private final Map<Integer, TileEntity> tiles = new HashMap<>();
    private final Map<Integer, State> powered = new HashMap<>();

    Ae2FaceLighting(World world, TerrainSection section) {
        this.world = world;
        this.section = section;
    }

    State state(Power power, ByteBuffer vertices, int first) {
        if (power == Power.SPRITE || power == Power.CONTROLLER_BASE || power == Power.CONTROLLER_OVERLAY) {
            return State.ON;
        }
        boolean drivePart = power == Power.DRIVE || power == Power.DRIVE_CHASSIS || power == Power.DRIVE_SLOT;
        int x = TranslucentMediaBoundary.ownerCoordinate(vertices, first, 0);
        int y = TranslucentMediaBoundary.ownerCoordinate(vertices, first, 4);
        int z = TranslucentMediaBoundary.ownerCoordinate(vertices, first, 8);
        if ((x | y | z) >>> 4 != 0) return drivePart ? State.UNRELATED : State.OFF;
        int cell = x | y << 4 | z << 8;
        var side = drivePart ? ForgeDirection.UNKNOWN : mountSide(vertices, first, x, y, z);
        int key = cell | side.ordinal() << 12 | power.ordinal() << 15;
        return powered.computeIfAbsent(key, ignored -> {
            if (!tiles.containsKey(cell)) {
                var chunk = world.getChunkProvider();
                int wx = section.x() + x, wy = section.y() + y, wz = section.z() + z;
                // Chunk upload runs on the client thread. Only consult an already loaded chunk.
                tiles.put(cell, chunk.chunkExists(wx >> 4, wz >> 4) ? world.getTileEntity(wx, wy, wz) : null);
            }
            var tile = tiles.get(cell);
            if (drivePart) {
                if (tile == null || (!isClass(tile, "appeng.tile.storage.TileDrive")
                        && !isClass(tile, "appeng.tile.storage.TileChest"))) return State.UNRELATED;
                return Boolean.TRUE.equals(invoke(POWERED, tile)) ? State.ON : State.OFF;
            }
            if (tile == null || !isClass(tile, "appeng.tile.networking.TileCableBus")) return State.OFF;
            var part = invoke(PART, tile, side);
            if (part == null) return State.OFF;
            if (power == Power.DISPLAY_SIDE) return Boolean.TRUE.equals(invoke(POWERED, part)) ? State.ON : State.OFF;
            return isClass(part, "appeng.parts.reporting.AbstractPartReporting")
                    && invoke(DISPLAY_LIGHT, part) instanceof Number level && level.intValue() > 0 ? State.ON : State.OFF;
        });
    }

    static ForgeDirection mountSide(ByteBuffer vertices, int first, int x, int y, int z) {
        float dx = center(vertices, first, 0) - x - 0.5f;
        float dy = center(vertices, first, 4) - y - 0.5f;
        float dz = center(vertices, first, 8) - z - 0.5f;
        if (Math.abs(dx) >= Math.max(Math.abs(dy), Math.abs(dz))) return dx < 0 ? ForgeDirection.WEST : ForgeDirection.EAST;
        if (Math.abs(dy) >= Math.abs(dz)) return dy < 0 ? ForgeDirection.DOWN : ForgeDirection.UP;
        return dz < 0 ? ForgeDirection.NORTH : ForgeDirection.SOUTH;
    }

    private static float center(ByteBuffer vertices, int first, int axis) {
        int stride = HardcodedVertex.STRIDE;
        return (vertices.getFloat(first + axis) + vertices.getFloat(first + stride + axis)
                + vertices.getFloat(first + 2 * stride + axis) + vertices.getFloat(first + 3 * stride + axis)) * 0.25f;
    }

    private static boolean isClass(Object value, String name) {
        for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals(name)) return true;
        }
        return false;
    }

    private static ClassValue<Method> method(String name, Class<?>... args) {
        return new ClassValue<>() {
            @Override protected Method computeValue(Class<?> type) {
                try {
                    return type.getMethod(name, args);
                } catch (ReflectiveOperationException | LinkageError unavailable) {
                    return null;
                }
            }
        };
    }

    private static Object invoke(ClassValue<Method> methods, Object receiver, Object... args) {
        try {
            var method = methods.get(receiver.getClass());
            return method == null ? null : method.invoke(receiver, args);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
}
